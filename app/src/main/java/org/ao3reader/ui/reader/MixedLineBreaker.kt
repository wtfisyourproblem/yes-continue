package org.ao3reader.ui.reader

import android.graphics.Rect
import android.icu.text.BreakIterator
import java.util.Locale
import kotlin.math.min

internal class MixedLineBreaker(
    private val text: String,
    private val segment: EnglishSegment,
    private val measurer: EnglishTextMeasurer,
    private val em: Float,
    objects: List<LayoutObject>,
    private val cancel: LayoutCancelToken?,
    language: Locale? = null,
    private val continues: Boolean = false,
    private val fullWidth: Float = 0f,
) {
    companion object {
        private const val OPEN = "（〔［【《〈「『“‘〖([{"
        private const val CLOSE = "，。！？、：；）〕］】》〉」』”’〗％‰℃,.!?:;%)]}"
        private const val PAIRS = "…—"
        private const val JA_NONSTART = "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶー々ゝゞヽヾ・〻゛゜〜～ｧｨｩｪｫｯｬｭｮｰ･ㇰㇱㇲㇳㇴㇵㇶㇷㇸㇹㇺㇻㇼㇽㇾㇿ"
        private const val CROSS_EM = 0.125f
        private const val MAX_CROSS_EM = 0.20f
        private const val EXTRA_SPACE_RATIO = 0.5f
        private const val LETTER_LIMIT_EM = 0.04f
        private const val HANGUL_LIMIT_EM = 0.09f
        private const val MIN_TRACKING_EM = 0.004f
        private const val MAX_TRACKED_CLUSTERS = 64
        private const val MAX_CHOICES = 4
        private const val MAX_PATHS = 8
        private val protectedEdges = setOf(Kind.SOFT, Kind.GLUE, Kind.SPACE)

        fun containsHan(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                if (Character.isIdeographic(cp)) return true
                i += Character.charCount(cp)
            }
            return false
        }
    }

    private enum class Kind { HAN, LETTER, DIGIT, OPEN, CLOSE, PAIR, SPACE, GLUE, SOFT, OBJECT, OTHER }

    private val rules = language?.let { MultilingualBreaks(text, segment, it, measurer, fullWidth) }
    private val lang = language?.language

    private fun attachedSpace(at: Int): Boolean {
        if (at <= segment.start || at + 1 >= segment.end) return false
        val before = text[at - 1]
        val after = text[at + 1]
        return when (lang) {
            "fr" -> before in "«‹" || after in "»›!?:;%"
            "ru", "uk" -> after == '—' || (at == segment.start + 1 && before == '—')
            "es" -> before in "¿¡"
            else -> false
        }
    }

    private fun quoteKind(at: Int): Kind? {
        val c = text[at]
        if (c in "'’" && at > segment.start && at + 1 < segment.end &&
            text[at - 1].isLetter() && text[at + 1].isLetter()) return Kind.OTHER
        if (c == '"' || c == '\'' || (lang == "de" && c in "«»‹›")) {
            return if (at == segment.start || text[at - 1].isWhitespace() || text[at - 1] in OPEN)
                Kind.OPEN else Kind.CLOSE
        }
        return when {
            c in "«‹¿¡„‚" -> Kind.OPEN
            c in "»›" || (lang == "de" && c in "“‘") -> Kind.CLOSE
            lang == "el" && c in "··;" -> Kind.CLOSE
            lang == "ja" && c in "｡､｣〕〙〗〟‼⁇⁈⁉" -> Kind.CLOSE
            lang == "ja" && c in "｢〘〝" -> Kind.OPEN
            else -> null
        }
    }

    private val offsets: IntArray
    private val kinds: Array<Kind>
    private val styles: IntArray
    // 同一位置在扫描、标点收紧和最终定位时共用度量，避免逐字重复调用系统。
    private val widths: FloatArray
    private val edgeGuards: FloatArray
    private val marks: Array<PunctuationMetrics?>
    private val images = objects.associateBy { it.range.start }
    private val bounds = Rect()
    private val size: Int get() = kinds.size

    init {
        val it = BreakIterator.getCharacterInstance(language ?: Locale.CHINA)
        it.setText(text.substring(segment.start, segment.end))
        val stops = IntArray(segment.end - segment.start + 1)
        var count = 0
        var p = it.first()
        while (p != BreakIterator.DONE) {
            if (count % 128 == 0) cancel?.checkpoint()
            stops[count++] = segment.start + p
            p = it.next()
        }
        offsets = stops.copyOf(count)
        marks = arrayOfNulls(count - 1)
        widths = FloatArray(count - 1) { -1f }
        edgeGuards = FloatArray(count - 1) { -1f }
        styles = IntArray(count - 1) { i -> measurer.styleAt(offsets[i]) }
        kinds = Array(count - 1) { i ->
            val at = offsets[i]
            val cp = text.codePointAt(at)
            val punctuation = if (rules != null) quoteKind(at) else null
            when {
                at in images -> Kind.OBJECT
                punctuation != null -> punctuation
                rules != null && text[at] == ' ' && attachedSpace(at) -> Kind.GLUE
                text[at] in OPEN -> Kind.OPEN
                text[at] in CLOSE -> Kind.CLOSE
                text[at] in PAIRS || (lang == "ja" && text[at] in "‥―") -> Kind.PAIR
                text[at] in " \t" -> Kind.SPACE
                text[at] in "\u00a0\u202f\u2007\u2060" -> Kind.GLUE
                text[at] == '\u00ad' -> Kind.SOFT
                rules?.japanese == true && (cp in 0x3040..0x30ff || cp in 0xff66..0xff9f) -> Kind.HAN
                Character.isIdeographic(cp) -> Kind.HAN
                Character.isDigit(cp) -> Kind.DIGIT
                Character.isLetter(cp) -> when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.LATIN -> Kind.LETTER
                    Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK ->
                        if (rules != null) Kind.LETTER else unsupportedScript(at)
                    Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                    Character.UnicodeScript.HANGUL, Character.UnicodeScript.COMMON -> Kind.OTHER
                    else -> unsupportedScript(at)
                }
                else -> Kind.OTHER
            }
        }
    }

    private fun unsupportedScript(at: Int): Nothing =
        throw EnglishFallbackSignal(EnglishFallbackReason.UNSUPPORTED_AUTHOR_STYLE, "script@$at")

    private fun isWord(i: Int) = kinds.getOrNull(i) == Kind.LETTER || kinds.getOrNull(i) == Kind.DIGIT

    private fun safeBoundary(left: Int, right: Int): Boolean {
        if (right == size) return true
        if (kinds[left] == Kind.OPEN || kinds[right] == Kind.CLOSE ||
            kinds[left] == Kind.GLUE || kinds[right] == Kind.GLUE || kinds[right] == Kind.SOFT
        ) return false
        if (kinds[left] == Kind.PAIR && text[offsets[left]] == text[offsets[right]]) return false
        if (rules?.japanese == true) {
            val next = text[offsets[right]]
            if (next in JA_NONSTART) return false
            if (kinds[left] == Kind.DIGIT && next in "年月日時分秒円回階章頁歳人％") return false
            if (text[offsets[left]] in "第￥＄" && kinds[right] == Kind.DIGIT) return false
        }
        if (rules != null && (text[offsets[left]] in "'’‑" || text[offsets[right]] in "'’‑") &&
            right == left + 1 && (isWord(left) || isWord(right))
        ) return false
        return true
    }

    private fun mayBreak(left: Int, right: Int): Boolean {
        if (right == size) return true
        if (!safeBoundary(left, right)) return false
        if (rules != null) {
            if (kinds[left] == Kind.SOFT) return true
            return rules.canBreak(offsets[right])
        }
        if (right == left + 1) {
            if (isWord(left) && isWord(right)) return false
            if (text[offsets[right]] in "'’." && isWord(left) && isWord(right + 1)) return false
            if (text[offsets[left]] in "'’." && isWord(left - 1) && isWord(right)) return false
        }
        return true
    }

    private fun canHyphenate(end: Int) =
        kinds[end - 1] == Kind.LETTER && kinds.getOrNull(end) == Kind.LETTER &&
            (rules == null || rules.canHyphenate(offsets[end]))

    private fun hyphenPenalty(start: Int, end: Int, previousHyphen: Boolean): Float {
        if (rules?.local == true) {
            val nearEnd = !continues && size - end <= 5 && (end until size).none { kinds[it] == Kind.SPACE }
            val shortPart = end - start < 3 || kinds[end - 3] != Kind.LETTER ||
                kinds.getOrNull(end + 2) != Kind.LETTER
            if (lang == "ru") {
                return em * ((if (previousHyphen) 4.5f else 0.6f) +
                    (if (shortPart) 0.85f else 0f) + (if (nearEnd) 20f else 0f))
            }
            return em * ((if (previousHyphen) 4f else 0.55f) +
                (if (shortPart) 0.35f else 0f) + (if (nearEnd) 20f else 0f))
        }
        val shortPrefix = end - start < 2 || kinds[end - 2] != Kind.LETTER
        val shortSuffix = kinds.getOrNull(end + 1) != Kind.LETTER
        // 一个字母的片段只在保留完整词会留下明显空洞时考虑，尤其避免段末单独剩下「r。」。
        val orphan = shortSuffix && end + 3 >= size
        return em * ((if (previousHyphen) 0.65f else 0.35f) +
            (if (shortPrefix || shortSuffix) 1.1f else 0f) + (if (orphan) 2f else 0f))
    }

    private fun crossGap(i: Int): Float {
        if (rules != null) return 0f
        if (kinds[i - 1] == Kind.HAN && isWord(i) || isWord(i - 1) && kinds[i] == Kind.HAN) {
            return min(em * CROSS_EM, measurer.spaceWidth(styles[i]) * 0.5f)
        }
        return 0f
    }

    private fun spaceExtra(i: Int): Float =
        if (rules == null && kinds[i - 1] == Kind.SPACE && text[offsets[i - 1]] == ' ') {
            EnglishLayoutTuning.preferredSpaceExtra(measurer.spaceWidth(styles[i - 1]), 1, em)
        } else 0f

    private fun hanGap(i: Int): Boolean {
        if (rules?.japanese == true) {
            if (kinds[i - 1] != Kind.HAN && kinds[i] != Kind.HAN) return false
            return safeBoundary(i - 1, i) && rules.canBreak(offsets[i]) && !paired(i)
        }
        if (rules != null) return false
        val a = kinds[i - 1]
        val b = kinds[i]
        return a == Kind.HAN && b == Kind.HAN || a == Kind.CLOSE && b == Kind.HAN ||
            a == Kind.HAN && b == Kind.OPEN
    }

    private fun punctuationExtra(i: Int): Float = when {
        rules != null && kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.SPACE ->
            em * (if (text[offsets[i - 1]] in ".!?…;:") 0.085f else 0.055f)
        rules != null && kinds[i - 1] == Kind.SPACE && kinds[i] == Kind.OPEN -> em * 0.06f
        rules != null && kinds[i - 1] == Kind.PAIR && kinds[i] == Kind.SPACE -> em * 0.05f
        rules?.korean == true && kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.OTHER -> em * 0.04f
        kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.HAN -> mark(i - 1).expansion
        kinds[i - 1] == Kind.HAN && kinds[i] == Kind.OPEN -> mark(i).expansion
        else -> 0f
    }

    private fun otherGap(i: Int): Boolean {
        if (rules != null) return kinds[i - 1] == Kind.SPACE && text[offsets[i - 1]] == ' '
        val a = kinds[i - 1]
        val b = kinds[i]
        return (a == Kind.SPACE && text[offsets[i - 1]] == ' ') ||
            (a == Kind.HAN && (isWord(i) || b == Kind.OTHER || b == Kind.PAIR)) ||
            (b == Kind.HAN && (isWord(i - 1) || a == Kind.OTHER || a == Kind.PAIR))
    }

    private fun paired(i: Int) =
        kinds[i - 1] == Kind.CLOSE && (kinds[i] == Kind.CLOSE || kinds[i] == Kind.OPEN)

    private fun mark(i: Int): PunctuationMetrics {
        if (kinds[i] != Kind.CLOSE && kinds[i] != Kind.OPEN && kinds[i] != Kind.PAIR) {
            return PunctuationMetrics.NONE
        }
        marks[i]?.let { return it }
        val style = measurer.styles[styles[i]]
        style.paint.getTextBounds(text, offsets[i], offsets[i + 1], bounds)
        val advance = width(i, i + 1)
        val result = if (rules != null && !bounds.isEmpty) {
            val guard = inkPadding(style.fontSizePx)
            val left = (bounds.left - guard).coerceAtLeast(0f)
            val right = (advance - bounds.right - guard).coerceAtLeast(0f)
            val limit = advance * when {
                rules.japanese && text[offsets[i]] in "、。！？，：；「」『』【】（）" -> 0.5f
                advance >= style.fontSizePx * 0.75f -> 0.35f
                text[offsets[i]] in "«»‹›„“”¿¡" -> 0.18f
                else -> 0.14f
            }
            PunctuationMetrics(
                if (kinds[i] == Kind.OPEN) min(left, limit) else 0f,
                if (kinds[i] == Kind.CLOSE) min(right, limit) else 0f,
                bounds.right + guard - advance, style.fontSizePx * 0.05f,
            )
        } else PunctuationMetrics.measure(text[offsets[i]], advance, style.fontSizePx, bounds)
        marks[i] = result
        return result
    }

    private fun width(first: Int, end: Int): Float {
        if (end == first + 1 && widths[first] >= 0f) return widths[first]
        val result = when (kinds[first]) {
            Kind.OBJECT -> images.getValue(offsets[first]).advance
            Kind.SOFT -> 0f
            Kind.SPACE -> measurer.spaceWidth(styles[first]) * if (text[offsets[first]] == '\t') 4f else 1f
            else -> measurer.fragmentAdvance(styles[first], offsets[first], offsets[end])
        }
        if (end == first + 1) widths[first] = result
        return result
    }

    private fun edgeDelta(first: Int, i: Int, advance: Float): Float {
        if (kinds[i] == Kind.OBJECT || kinds[i] == Kind.SOFT) return 0f
        val punctuation = mark(i)
        if (punctuation !== PunctuationMetrics.NONE) return punctuation.edgeDelta
        if (first == i && edgeGuards[i] >= 0f) return edgeGuards[i]
        val style = measurer.styles[styles[i]]
        style.paint.getTextBounds(text, offsets[first], offsets[i + 1], bounds)
        // 普通字的整数墨迹边界只需覆盖描边半径的向上取整。多留整像素会使恰好 能容纳 N 个全角字的行因零点几像素丢掉整整一个字。
        val padding = kotlin.math.ceil(style.fontSizePx * INK_BUDGET_RATIO / 2f)
        if (rules != null && !bounds.isEmpty) return bounds.right + padding - advance
        return (bounds.right + padding - advance).coerceAtLeast(0f)
            .also { if (first == i) edgeGuards[i] = it }
    }

    private fun sameRun(a: Int, b: Int) = isWord(a) && isWord(b) && styles[a] == styles[b]

    private data class Candidate(
        val end: Int,
        val visible: Int,
        val hyphen: Boolean,
        val adjustment: PunctuationCompression.Adjustment,
        val edgeDelta: Float,
        val cost: Float,
        val wordPriority: Int? = null,
        var wideSpaces: FloatArray? = null,
    ) {
        val rank: Int get() = wordPriority ?: when {
            adjustment.residual <= 0.001f -> 0
            adjustment.slots > 0 -> 1
            else -> 2
        }
    }

    internal class Line(
        val atoms: List<EnglishAtom>,
        val before: FloatArray,
        val visibleEnd: Int,
        val last: Boolean,
        val shift: Float = 0f,
    )

    private var cursor = 0
    private var previousHyphen = false
    private var streak = 0
    private var previous: Candidate? = null
    fun hasNext() = cursor < size

    private data class Start(val index: Int, val afterHyphen: Boolean)
    private val continuations = HashMap<Start, List<Candidate>>()

    fun next(available: Float, fullWidth: Float): Line {
        val choices = if (available == fullWidth) choicesAt(cursor, previousHyphen, fullWidth)
            else scan(cursor, previousHyphen, available)
        val chosen = when (choices.size) {
            0 -> throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "cluster wider than line")
            1 -> choices.first()
            else -> if (rules == null) plan(choices, fullWidth) else balanced(choices)
        }
        val result = place(chosen)
        cursor = chosen.end
        previousHyphen = chosen.hyphen
        if (rules != null) {
            streak = if (chosen.hyphen) streak + 1 else 0
            previous = chosen
        }
        continuations.keys.removeAll { it.index < cursor }
        return result
    }

    private fun choicesAt(start: Int, afterHyphen: Boolean, width: Float): List<Candidate> =
        continuations.getOrPut(Start(start, afterHyphen)) { scan(start, afterHyphen, width) }

    private data class Path(val first: Candidate, val tail: Candidate, val cost: Float)

    // 只在本行同级断点间比较。短段看至段尾，长段滚动前瞻，限制分支数。
    private data class Option(val first: Candidate, val tail: Candidate, val cost: Float, val streak: Int)

    private fun transition(prev: Candidate?, row: Candidate, consecutive: Int): Float {
        if (prev == null) return row.cost
        val delta = (prev.adjustment.tracking - row.adjustment.tracking) / em
        var cost = row.cost + if (row.end == size && !continues) 0f else 1.5f * delta * delta
        if (consecutive >= 2 && row.hyphen) cost += if (lang == "ru") 36f else 14f
        // 估算大空格中心，避免上下行多个宽空格落在同一竖带。
        val above = prev.wideSpaces ?: return cost
        val below = row.wideSpaces ?: return cost
        var j = 0
        for (x in below) {
            while (j < above.size && above[j] < x - em * 0.3f) j++
            if (j < above.size && above[j] <= x + em * 0.3f) cost += 0.8f
        }
        return cost
    }

    private fun balanced(choices: List<Candidate>): Candidate {
        var paths = choices.map {
            Option(it, it, transition(previous, it, streak), if (it.hyphen) streak + 1 else 0)
        }
        for (weight in floatArrayOf(0.94f, 0.85f, 0.75f, 0.65f, 0.55f)) {
            val next = ArrayList<Option>()
            for (path in paths) {
                if (path.tail.end == size) {
                    next += path
                    continue
                }
                for (row in choicesAt(path.tail.end, path.tail.hyphen, fullWidth)) {
                    val cost = path.cost + weight * transition(path.tail, row, path.streak)
                    next += Option(path.first, row, cost, if (row.hyphen) path.streak + 1 else 0)
                }
            }
            if (next.isEmpty()) break
            paths = next.sortedBy { it.cost }.take(MAX_PATHS)
            if (paths.all { it.tail.end == size } || paths.all { it.first === paths.first().first }) break
        }
        return paths.minBy { it.cost }.first
    }

    /** 看当前行及后两行，优先保留可用自然字距贴齐的断点。只为胜出的一行构造原子。 */
    private fun plan(choices: List<Candidate>, fullWidth: Float): Candidate {
        var paths = choices.map { Path(it, it, it.cost) }
        for (weight in listOf(0.65f, 0.35f)) {
            val next = ArrayList<Path>()
            for (path in paths) {
                val tail = path.tail
                if (tail.end == size) {
                    next += path
                    continue
                }
                for (row in choicesAt(tail.end, tail.hyphen, fullWidth)) {
                    next += Path(path.first, row, path.cost + weight * row.cost)
                }
            }
            if (next.isEmpty()) break
            paths = next.sortedBy { it.cost }.take(MAX_PATHS)
            if (paths.all { it.first === paths.first().first }) break
        }
        return paths.first().first
    }

    private fun hangul(i: Int) = i in kinds.indices && text[offsets[i]] in '가'..'힣'

    private fun scan(start: Int, afterHyphen: Boolean, available: Float): List<Candidate> {
        var natural = 0f
        var cross = 0f
        var crossExtra = 0f
        var punctuation = 0f
        var otherCount = 0
        var syllableGaps = 0
        var letterGaps = 0
        var koreanWordFits = false
        val centers = if (rules != null) ArrayList<Float>() else null
        var spaces = 0f
        var hanCount = 0
        var pairedTrim = 0f
        var singleTrim = 0f
        val head = if (kinds[start] == Kind.OPEN) mark(start).leading else 0f
        natural -= head
        var runStart = start
        var runWidth = 0f
        val choices = ArrayList<Candidate>(MAX_CHOICES + 1)
        var emergency: Candidate? = null
        var safeEmergency: Candidate? = null
        for (i in start until size) {
            cancel?.checkpoint()
            if (i > start) {
                val gap = crossGap(i)
                cross += gap
                if (gap > 0f) crossExtra += em * MAX_CROSS_EM - gap
                punctuation += punctuationExtra(i)
                if (otherGap(i)) otherCount++
                if (lang == "ru" && kinds[i] == Kind.LETTER && kinds[i - 1] == Kind.LETTER &&
                    styles[i] == styles[i - 1]) letterGaps++
                if (rules?.korean == true && hangul(i - 1) && hangul(i) && styles[i - 1] == styles[i]) {
                    syllableGaps++
                }
                spaces += spaceExtra(i)
                if (hanGap(i)) hanCount++
                val trim = mark(i - 1).trailing + mark(i).leading
                if (paired(i)) pairedTrim += trim else singleTrim += trim
            }
            if (i > start && sameRun(i - 1, i)) {
                natural -= runWidth
            } else {
                runStart = i
            }
            runWidth = width(runStart, i + 1)
            natural += runWidth
            val squeeze = pairedTrim + singleTrim
            // 当前闭标点的尾部仍可回收。先算其安全右边界，再决定是否停止扫描。
            if (natural - squeeze + min(0f, mark(i).edgeDelta) > available + (if (rules == null) 0f else em)) break
            if (kinds[i] == Kind.SPACE) {
                if (text[offsets[i]] == ' ') centers?.add(fullWidth - available + natural - runWidth / 2)
                continue
            }
            var end = i + 1
            while (end < size && kinds[end] == Kind.SPACE) end++
            val auto = end == i + 1 && canHyphenate(end) &&
                (rules?.local != true || end - start >= 2)
            val soft = kinds[i] == Kind.SOFT && end < size && end == i + 1
            val extra = if (auto || soft) measurer.hyphen(styles[i]).reservedWidth else 0f
            val fitsHyphen = natural + extra - squeeze <= available
            val withHyphen = (auto || soft) && fitsHyphen
            val legal = (!(auto || soft) || fitsHyphen) && (auto || mayBreak(i, end))
            val edge = if (withHyphen) 0f else edgeDelta(runStart, i, runWidth)
            val last = end == size && !continues
            val delta = if (last && edge < 0f) maxOf(edge, min(0f, available - natural)) else edge
            val occupied = natural + delta + if (withHyphen) extra else 0f
            if (occupied - squeeze > available) continue
            val adjustment = PunctuationCompression.Adjustment(
                available - occupied, pairedTrim, singleTrim, cross, crossExtra, spaces,
                punctuation, hanCount, otherCount, last,
            )
            val cost = if (last) {
                if (rules == null || start == 0) 0f else {
                    val shortage = (1f - occupied / (available * 0.25f)).coerceIn(0f, 1f)
                    44f * shortage
                }
            } else {
                val residual = adjustment.residual / em
                val spread = adjustment.tracking / em
                val hyphenCost = if (auto) hyphenPenalty(start, end, afterHyphen) / em else 0f
                val orphanCost = if (end == size - 1) 0.3f else 0f
                val spacing = if (rules == null) residual * residual + 4f * spread * spread
                    else 0.8f * residual * residual + 9f * spread * spread +
                        otherCount * ((spread - 0.22f) * 8f).coerceIn(0f, 1.25f)
                val wideCost = if (lang == "ru" && otherCount > 0) {
                    val estimated = (residual - letterGaps * LETTER_LIMIT_EM) / otherCount
                    val extreme = (estimated - 0.8f).coerceAtLeast(0f)
                    (estimated - 0.28f).coerceAtLeast(0f) * 4f * otherCount + 60f * extreme * extreme
                } else 0f
                spacing + wideCost +
                    adjustment.squeeze / em * 0.10f + hyphenCost + orphanCost
            }
            val priority = when {
                rules == null -> null
                kotlin.math.abs(available - occupied) <= 0.001f -> 0
                adjustment.residual <= 0.001f -> 1
                adjustment.slots > 0 || i > start -> 2
                else -> 3
            }
            val inside = rules?.korean == true && end == i + 1 && hangul(i) && hangul(end)
            if (rules?.korean == true && legal && !inside) {
                val excess = adjustment.residual - syllableGaps * em * HANGUL_LIMIT_EM
                koreanWordFits = koreanWordFits || excess <= otherCount * em * 0.30f
            }
            val shortPiece = inside && (i == start || !hangul(i - 1) || !hangul(end + 1))
            val tinyTail = inside && !continues && size - end <= 5 &&
                (end until size).count { hangul(it) } <= 2
            val rank = when {
                tinyTail -> priority?.plus(12)
                shortPiece -> priority?.plus(8)
                inside && koreanWordFits -> priority?.plus(4)
                else -> priority
            }
            val penalty = when {
                !inside -> 0f
                shortPiece -> 10f
                else -> 3f
            }
            val candidate = Candidate(end, i + 1, legal && auto, adjustment, delta, cost + penalty, rank)
            if (legal) {
                if (end == size) return listOf(candidate)
                val bestRank = choices.firstOrNull()?.rank ?: candidate.rank
                if (candidate.rank > bestRank) continue
                if (candidate.rank < bestRank) choices.clear()
                val index = choices.indexOfFirst { it.cost >= cost }.let { if (it < 0) choices.size else it }
                if (index < MAX_CHOICES) {
                    if (centers != null && adjustment.tracking > 0.25f * em) {
                        candidate.wideSpaces = FloatArray(centers.size) { k ->
                            centers[k] + (k + 0.5f) * adjustment.tracking
                        }
                    }
                    choices.add(index, candidate)
                    if (choices.size > MAX_CHOICES) choices.removeAt(MAX_CHOICES)
                }
            }
            if (!soft || fitsHyphen) {
                emergency = candidate
                if (rules != null && safeBoundary(i, end)) safeEmergency = candidate
            }
        }
        if (choices.isNotEmpty()) {
            val limit = choices.first().cost + when {
                rules == null -> 0.9f
                lang == "ru" -> 52f
                else -> 36f
            }
            return choices.takeWhile { it.cost <= limit }
        }
        if (safeEmergency != null) return listOf(safeEmergency)
        if (emergency != null) return listOf(emergency)
        if (kinds[start] != Kind.SPACE) return emptyList()
        var end = start + 1
        while (end < size && kinds[end] == Kind.SPACE) end++
        val empty = PunctuationCompression.Adjustment(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, true)
        return listOf(Candidate(end, start, false, empty, 0f, 0f))
    }

    private fun spreadUnspaced(c: Candidate, atoms: List<EnglishAtom>, gaps: FloatArray): Line {
        val visible = offsets[c.visible]
        val remaining = c.adjustment.residual
        val slots = ArrayList<Int>()
        fun boundary(left: Int, right: Int): Boolean {
            if (rules?.japanese == true && !safeBoundary(left, right)) return false
            if (kinds[left] in protectedEdges || kinds[right] in protectedEdges) return false
            if (kinds[left] == Kind.OPEN || kinds[right] == Kind.CLOSE || paired(right)) return false
            if (text[offsets[left]] in "'’‑" || text[offsets[right]] in "'’‑") return false
            return true
        }
        var pos = cursor
        for ((index, atom) in atoms.withIndex()) {
            if (atom.start >= visible) break
            if (index > 0 && boundary(pos - 1, pos) &&
                (kinds[pos] == Kind.HAN || kinds[pos - 1] == Kind.HAN ||
                    kinds[pos] == Kind.OTHER || kinds[pos - 1] == Kind.OTHER ||
                    rules!!.canBreak(atom.start))
            ) slots += index
            pos += atom.graphemes.size - 1
        }
        if (slots.isNotEmpty()) {
            for (slot in slots) gaps[slot] += remaining / slots.size
            return Line(atoms, gaps, visible, false)
        }

        return spreadLetters(c, atoms, gaps, remaining)
    }

    private fun spreadLetters(
        c: Candidate, atoms: List<EnglishAtom>, gaps: FloatArray, remaining: Float,
    ): Line {
        val visible = offsets[c.visible]
        val spaced = c.adjustment.slots > 0
        val slots = ArrayList<Int>()
        val spaces = ArrayList<Int>()
        val expanded = ArrayList<EnglishAtom>()
        val before = FloatArray(c.end - cursor)
        var difference = 0f
        for ((index, atom) in atoms.withIndex()) {
            before[expanded.size] = gaps[index]
            if (spaced && atom.start < visible && index > 0) {
                val prev = atoms[index - 1]
                if (prev.kind == EnglishAtomKind.Space && text[prev.start] == ' ') {
                    spaces += expanded.size
                } else if (rules?.korean == true && prev.styleIndex == atom.styleIndex &&
                    text[prev.start] in '가'..'힣' && text[atom.start] in '가'..'힣'
                ) {
                    slots += expanded.size
                }
            }
            val stops = atom.graphemes
            if (stops.size <= 2 || atom.kind != EnglishAtomKind.Word || (spaced && !canTrackWord(stops))) {
                expanded += atom
                continue
            }
            var first = 0
            var widthLeft = atom.width
            fun natural(a: Int, b: Int) = measurer.fragmentAdvance(atom.styleIndex, stops[a], stops[b])
            var intact = natural(first, stops.lastIndex)
            for (k in 1 until stops.lastIndex) {
                if (spaced && text[stops[k - 1]] == 'f' && text[stops[k]] in "filt") continue
                val left = natural(first, k)
                val right = natural(k, stops.lastIndex)
                val error = left + right - intact
                if (left <= 0f || right <= 0f || kotlin.math.abs(error) > 0.001f) continue
                expanded += EnglishAtom(stops[first], stops[k], atom.kind, atom.styleIndex, left,
                    false, stops.copyOfRange(first, k + 1))
                slots += expanded.size
                widthLeft -= left
                difference += error
                intact = right
                first = k
            }
            expanded += EnglishAtom(stops[first], atom.end, atom.kind, atom.styleIndex, widthLeft,
                atom.breakAfter, stops.copyOfRange(first, stops.size), autoHyphen = atom.autoHyphen)
        }
        if (spaced) {
            if (slots.isEmpty() || spaces.size != c.adjustment.slots || difference > remaining) {
                return Line(atoms, gaps, visible, false)
            }
            val smallest = slots.minOf { measurer.styles[expanded[it].styleIndex].fontSizePx }
            val limit = min(em, smallest) * (if (rules?.korean == true) HANGUL_LIMIT_EM else LETTER_LIMIT_EM)
            val widening = min(limit, remaining / slots.size)
            if (widening < em * MIN_TRACKING_EM) return Line(atoms, gaps, visible, false)
            val reduction = widening * slots.size / spaces.size
            for (space in spaces) before[space] -= reduction
            for (slot in slots) before[slot] += widening
            return Line(expanded, before, visible, false)
        }
        if (slots.isEmpty() || difference > remaining) {
            return Line(atoms, gaps, visible, false, remaining)
        }
        for (slot in slots) before[slot] += remaining / slots.size
        return Line(expanded, before, visible, false)
    }

    private fun canTrackWord(stops: IntArray): Boolean {
        // 韩文音节在上层已分开。排除数字和极长串，限制重复塑形成本。
        if (rules?.korean == true || stops.lastIndex > MAX_TRACKED_CLUSTERS) return false
        return (0 until stops.lastIndex).all { Character.isLetter(text.codePointAt(stops[it])) }
    }

    private fun place(c: Candidate): Line {
        val adjust = c.adjustment
        fun ratio(i: Int) = if (paired(i)) adjust.pairRatio else adjust.singleRatio
        val atoms = ArrayList<EnglishAtom>()
        val before = FloatArray(c.end - cursor)
        var i = cursor
        while (i < c.end) {
            var j = i + 1
            while (j < c.end && sameRun(j - 1, j)) j++
            if (i > cursor && i < c.visible) {
                val gap = crossGap(i)
                val stretch = if (adjust.useOther) otherGap(i) else hanGap(i)
                before[atoms.size] = gap * adjust.crossRatio +
                    (if (gap > 0f) (em * MAX_CROSS_EM - gap) * adjust.crossExtraRatio else 0f) +
                    spaceExtra(i) * adjust.spaceRatio + punctuationExtra(i) * adjust.punctuationRatio +
                    (if (stretch) adjust.tracking else 0f)
            }
            val mark = mark(i)
            val left = when {
                i > cursor -> mark.leading * ratio(i)
                kinds[i] == Kind.OPEN -> mark.leading
                else -> 0f
            }
            val right = when {
                j == c.visible -> c.edgeDelta
                j < c.visible -> -mark.trailing * ratio(j)
                else -> 0f
            }
            val kind = when (kinds[i]) {
                Kind.SPACE -> EnglishAtomKind.Space
                Kind.GLUE -> EnglishAtomKind.NoBreakSpace
                Kind.SOFT -> EnglishAtomKind.SoftHyphen
                Kind.OBJECT -> EnglishAtomKind.Object
                else -> EnglishAtomKind.Word
            }
            atoms += EnglishAtom(
                offsets[i], offsets[j], kind, styles[i], width(i, j) - left + right, true,
                offsets.copyOfRange(i, j + 1), images[offsets[i]], autoHyphen = c.hyphen && j == c.visible,
                leadingTrim = left,
            )
            i = j
        }
        if (rules != null && adjust.slots == 0 && adjust.residual > 0f) {
            return spreadUnspaced(c, atoms, before)
        }
        if (rules != null && !rules.japanese && adjust.slots > 0 && adjust.tracking > 0f) {
            // 空格本身的宽度已包含在原子中。只回收 tracking，保留标点阶段的预算。
            val naturalSpace = atoms.maxOf {
                if (it.kind == EnglishAtomKind.Space && it.start < offsets[c.visible] && text[it.start] == ' ')
                    it.width else 0f
            }
            val excess = adjust.tracking - naturalSpace * EXTRA_SPACE_RATIO
            if (excess >= em * MIN_TRACKING_EM) return spreadLetters(c, atoms, before, excess * adjust.slots)
        }
        return Line(atoms, before, offsets[c.visible], c.end == size && !continues)
    }
}
