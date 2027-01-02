package org.ao3reader.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.TextUnit
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.PunctuationCompression
import org.ao3reader.core.model.PunctuationMetrics
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.codePointAtUtf16
import org.ao3reader.core.model.isIdeographicCodePoint
import org.ao3reader.platform.PlatformFontKey
import org.ao3reader.platform.graphemeClusterBoundaries
import org.ao3reader.platform.lineBreakOpportunities
import org.ao3reader.platform.platformSystemHyphenationBreaks
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exact Android `MULTILINGUAL_BODY_LANGUAGES` whitelist (`MultilingualBreaks.kt`).
 */
internal val MULTILINGUAL_BODY_LANGUAGES = setOf(
    "fr", "de", "ru", "es", "pt", "it", "el", "ja", "ko",
    "uk", "pl", "nl", "tr", "id", "vi",
)

/**
 * Exact 1:1 KMP port of Android's `MixedLineBreaker` + `MultilingualBreaks`:
 *  - Uses shared `:core:model` `PunctuationMetrics` & `PunctuationCompression.Adjustment`.
 *  - Uses real HarfBuzz `Shaper` run advances and glyph ink bounds via [PlatformFontMeter].
 *  - Matches `edgeDelta`, `sameRun` whole-word shaping, `spaceExtra` (`0.8*sp`, max `1.8*sp`),
 *    CJK `canHyphenate`, Japanese `‥―` pairs, full-Unicode `isIdeographicCodePoint`,
 *    `\t` spaces, `resumed` indent rules, and `spreadLetters` ligature checks.
 */
internal class PlannedMixedBlockLayout private constructor(
    text: String,
    lines: List<PlannedTextLine>,
    underlineDescentPx: Float,
    wordCache: WordMeasureCache? = null,
    bakedBaseColor: Color = Color.Unspecified,
    linkColor: Color = Color.Unspecified,
) : PositionedLinesBlockLayout(text, lines, underlineDescentPx, wordCache, bakedBaseColor, linkColor) {

    companion object {
        private const val OPEN = "（〔［【《〈「『“‘〖([{"
        private const val CLOSE = "，。！？、：；）〕］】》〉」』”’〗％‰℃,.!?:;%)]}"
        private const val PAIRS = "…—"
        private const val JA_NONSTART =
            "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶー々ゝゞヽヾ・〻゛゜〜～ｧｨｩｪｫｯｬｭｮｰ･ㇰㇱㇲㇳㇴㇵㇶㇷㇸㇹㇺㇻㇼㇽㇾㇿ"

        private const val CROSS_EM = 0.125f
        private const val MAX_CROSS_EM = 0.20f
        private const val EXTRA_SPACE_RATIO = 0.8f
        private const val LETTER_LIMIT_EM = 0.04f
        private const val HANGUL_LIMIT_EM = 0.09f
        private const val MIN_TRACKING_EM = 0.004f
        private const val MAX_TRACKED_CLUSTERS = 64
        private const val MAX_CHOICES = 4
        private const val MAX_PATHS = 8

        private enum class Kind { HAN, LETTER, DIGIT, OPEN, CLOSE, PAIR, SPACE, GLUE, SOFT, OTHER }

        private val protectedEdges = setOf(Kind.SOFT, Kind.GLUE, Kind.SPACE)

        private class UnsupportedScriptSignal : RuntimeException(null, null)

        private fun isCyrillic(cp: Int): Boolean = cp in 0x0400..0x052F
        private fun isGreek(cp: Int): Boolean = cp in 0x0370..0x03FF || cp in 0x1F00..0x1FFF
        private fun isLatin(cp: Int): Boolean =
            cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in 0x00C0..0x024F || cp in 0x1E00..0x1EFF
        private fun isKana(cp: Int): Boolean = cp in 0x3040..0x30FF || cp in 0xFF66..0xFF9F
        private fun isHangul(cp: Int): Boolean =
            cp in '가'.code..'힣'.code || cp in 0x1100..0x11FF || cp in 0x3130..0x318F

        private fun isUnsupportedScriptCp(cp: Int, ch: Char, multilingual: Boolean): Boolean {
            if (!ch.isLetter() && cp < 0x10000) return false
            if (isIdeographicCodePoint(cp) || isLatin(cp) || isKana(cp) || isHangul(cp)) return false
            if (multilingual && (isCyrillic(cp) || isGreek(cp))) return false
            if (cp >= 0x10000) return false
            return true
        }

        private fun isWord(k: Kind): Boolean = k == Kind.LETTER || k == Kind.DIGIT

        fun buildOrNull(
            text: String,
            baseStyle: TextStyle,
            bodyFont: ReaderBodyFont,
            blockKind: BlockKind,
            format: ParagraphFormat?,
            links: List<LinkFormat>,
            linkColor: Color,
            surfaceColor: Color,
            contentWidthPx: Float,
            firstLineIndentPx: Float,
            softBreakIndentPx: Float,
            fontSizePx: Float,
            lineHeightPx: Float,
            cache: WordMeasureCache,
            platformContext: PlatformContext?,
            multilingualLang: String? = null,
            languageTag: String? = null,
            continues: Boolean = false,
            resumed: Boolean = false,
            lineHeightMultiplier: Float = 0f,
        ): PlannedMixedBlockLayout? {
            if (text.isBlank() || contentWidthPx <= 40f) return null
            if (text.any { it == '\r' }) return null

            val lang = multilingualLang?.lowercase()?.takeIf { it in MULTILINGUAL_BODY_LANGUAGES }
            val multilingual = lang != null

            val cleanBase = baseStyle.copy(
                lineHeight = TextUnit.Unspecified,
                textAlign = TextAlign.Start,
                textIndent = TextIndent.None,
            )
            val styleAtChar = buildPerCharStyleMap(
                text = text,
                baseStyle = cleanBase,
                format = format,
                links = links,
                linkColor = linkColor,
                surfaceColor = surfaceColor,
            )
            val fontKeys = buildPerCharFontKeys(
                text = text,
                bodyFont = bodyFont,
                baseFontPx = fontSizePx,
                baseBold = cleanBase.fontWeight == FontWeight.Bold,
                baseItalic = cleanBase.fontStyle == FontStyle.Italic,
                format = format,
                languageTag = languageTag ?: lang,
            )
            val baseFontKey = PlatformFontKey(
                bodyFont = bodyFont,
                sizePx = fontSizePx,
                bold = cleanBase.fontWeight == FontWeight.Bold,
                italic = cleanBase.fontStyle == FontStyle.Italic,
                languageTag = languageTag ?: lang,
            )
            val baseMetrics = cache.fontMetrics(baseFontKey)
            if (!baseMetrics.ascent.isFinite() || !baseMetrics.descent.isFinite() ||
                baseMetrics.descent <= baseMetrics.ascent
            ) return null

            val hyphenLang = if (multilingual) ReaderHyphenator.resolveLanguage(lang, isChinese = false) else null
            val localHyphens = if (multilingual && hyphenLang != null && text.length >= 5) {
                BooleanArray(text.length + 1)
            } else null
            val hasLocalHyphen = localHyphens != null &&
                ReaderHyphenator.hasLocalHyphenator(platformContext, hyphenLang, text, localHyphens)
            val legalHyphens = when {
                hasLocalHyphen -> localHyphens
                multilingual && lang != "ja" && lang != "ko" && text.length >= 5 ->
                    platformSystemHyphenationBreaks(text, languageTag ?: lang!!)
                else -> null
            }

            val targetBlockLineH = if (lineHeightMultiplier > 0f) {
                ReaderType.lineHeightOf(blockKind, fontSizePx, baseMetrics.naturalHeight * lineHeightMultiplier)
            } else {
                lineHeightPx
            }

            val segments = splitTextSegments(text)
            val builtLines = ArrayList<PlannedTextLine>(segments.size * 2)
            var topY = 0f

            try {
                segments.forEachIndexed { segIdx, seg ->
                    val segIndent = when {
                        // Exact Android EnglishLayoutEngine.contentLeftFor rule:
                        // only multilingual suppresses first-line indent on resumed slices.
                        segIdx == 0 -> if (multilingual && resumed) 0f else firstLineIndentPx
                        softBreakIndentPx > 0f && shouldIndentAfterSoftBreak(text, seg.start - 1) -> softBreakIndentPx
                        else -> 0f
                    }
                    val segContinues = continues && segIdx == segments.lastIndex
                    if (seg.start >= seg.end) {
                        val naturalHeight = baseMetrics.descent - baseMetrics.ascent
                        val targetHeight = max(naturalHeight, targetBlockLineH)
                        val topLeading = floor((targetHeight - naturalHeight) / 2f)
                        val topInt = topY.roundToInt()
                        val bottomInt = (topY + targetHeight).roundToInt().coerceAtLeast(topInt + 1)
                        val baseline = (topY + topLeading - baseMetrics.ascent).roundToInt()
                        builtLines += PlannedTextLine(
                            start = seg.start,
                            visibleEnd = seg.start,
                            top = topInt.toFloat(),
                            bottom = bottomInt.toFloat(),
                            baseline = baseline.toFloat(),
                            contentLeft = segIndent,
                            visualRight = segIndent,
                            runs = emptyList(),
                        )
                        topY = bottomInt.toFloat()
                        return@forEachIndexed
                    }

                    topY = layoutSegment(
                        text = text,
                        segStart = seg.start,
                        segEnd = seg.end,
                        styles = styleAtChar,
                        fontKeys = fontKeys,
                        baseAscent = baseMetrics.ascent,
                        baseDescent = baseMetrics.descent,
                        legalHyphens = legalHyphens,
                        hasLocalHyphen = hasLocalHyphen,
                        lang = lang,
                        languageTag = languageTag ?: lang,
                        widthPx = contentWidthPx,
                        firstIndentPx = segIndent,
                        em = fontSizePx,
                        targetBlockLineH = targetBlockLineH,
                        continues = segContinues,
                        cache = cache,
                        startTopY = topY,
                        outLines = builtLines,
                    )
                }
            } catch (_: UnsupportedScriptSignal) {
                return null
            }

            if (builtLines.isEmpty()) return null
            return PlannedMixedBlockLayout(text, builtLines, baseMetrics.descent, cache, baseStyle.color, linkColor)
        }

        private fun layoutSegment(
            text: String,
            segStart: Int,
            segEnd: Int,
            styles: Array<TextStyle>,
            fontKeys: Array<PlatformFontKey>,
            baseAscent: Float,
            baseDescent: Float,
            legalHyphens: BooleanArray?,
            hasLocalHyphen: Boolean,
            lang: String?,
            languageTag: String?,
            widthPx: Float,
            firstIndentPx: Float,
            em: Float,
            targetBlockLineH: Float,
            continues: Boolean,
            cache: WordMeasureCache,
            startTopY: Float,
            outLines: MutableList<PlannedTextLine>,
        ): Float {
            val multilingual = lang != null
            val japanese = lang == "ja"
            val korean = lang == "ko"
            val segText = text.substring(segStart, segEnd)

            val localStops = graphemeClusterBoundaries(segText, languageTag ?: if (multilingual) "en" else "zh-CN")
            if (localStops.size < 2) return startTopY
            val size = localStops.size - 1
            val offsets = IntArray(localStops.size) { i -> segStart + localStops[i] }
            val icuBreaks = if (multilingual) lineBreakOpportunities(segText, languageTag) else null

            fun attachedSpace(at: Int): Boolean {
                if (!multilingual || at <= segStart || at + 1 >= segEnd) return false
                val before = text[at - 1]
                val after = text[at + 1]
                return when (lang) {
                    "fr" -> before in "«‹" || after in "»›!?:;%"
                    "ru", "uk" -> after == '—' || (at == segStart + 1 && before == '—')
                    "es" -> before in "¿¡"
                    else -> false
                }
            }

            fun quoteKind(at: Int): Kind? {
                if (!multilingual) return null
                val c = text[at]
                if (c in "'’" && at > segStart && at + 1 < segEnd &&
                    text[at - 1].isLetter() && text[at + 1].isLetter()
                ) return Kind.OTHER
                if (c == '"' || c == '\'' || (lang == "de" && c in "«»‹›")) {
                    return if (at == segStart || text[at - 1].isWhitespace() || text[at - 1] in OPEN)
                        Kind.OPEN else Kind.CLOSE
                }
                return when {
                    c in "«‹¿¡„‚" -> Kind.OPEN
                    c in "»›" || (lang == "de" && c in "“‘") -> Kind.CLOSE
                    lang == "el" && c in "··;" -> Kind.CLOSE
                    japanese && c in "｡､｣〕〙〗〟‼⁇⁈⁉" -> Kind.CLOSE
                    japanese && c in "｢〘〝" -> Kind.OPEN
                    else -> null
                }
            }

            val kinds = Array(size) { i ->
                val at = offsets[i]
                val c = text[at]
                val cp = codePointAtUtf16(text, at)
                val qk = quoteKind(at)
                when {
                    qk != null -> qk
                    multilingual && c == ' ' && attachedSpace(at) -> Kind.GLUE
                    c in OPEN -> Kind.OPEN
                    c in CLOSE -> Kind.CLOSE
                    c in PAIRS || (japanese && c in "‥―") -> Kind.PAIR
                    c in " \t" -> Kind.SPACE
                    c in "\u00A0\u202F\u2007\u2060" -> Kind.GLUE
                    c == '\u00AD' -> Kind.SOFT
                    japanese && isKana(cp) -> Kind.HAN
                    isIdeographicCodePoint(cp) -> Kind.HAN
                    c.isDigit() -> Kind.DIGIT
                    c.isLetter() -> when {
                        isLatin(cp) -> Kind.LETTER
                        isCyrillic(cp) || isGreek(cp) ->
                            if (multilingual) Kind.LETTER else throw UnsupportedScriptSignal()
                        isKana(cp) || isHangul(cp) -> Kind.OTHER
                        else -> if (isUnsupportedScriptCp(cp, c, multilingual)) throw UnsupportedScriptSignal() else Kind.OTHER
                    }
                    else -> Kind.OTHER
                }
            }

            val widths = FloatArray(size) { -1f }
            val edgeGuards = FloatArray(size) { -1f }
            val marks = arrayOfNulls<PunctuationMetrics>(size)

            fun width(first: Int, end: Int): Float {
                if (end == first + 1 && widths[first] >= 0f) return widths[first]
                val fk = fontKeys[offsets[first]]
                val result = when (kinds[first]) {
                    Kind.SOFT -> 0f
                    Kind.SPACE -> cache.spaceWidth(fk) * if (text[offsets[first]] == '\t') 4f else 1f
                    Kind.GLUE -> if (text[offsets[first]] == '\u2060') 0f else cache.spaceWidth(fk)
                    else -> cache.advance(text, offsets[first], offsets[end], offsets[first], offsets[end], fk)
                }
                if (end == first + 1) widths[first] = result
                return result
            }

            fun mark(i: Int): PunctuationMetrics {
                val k = kinds[i]
                if (k != Kind.CLOSE && k != Kind.OPEN && k != Kind.PAIR) return PunctuationMetrics.NONE
                marks[i]?.let { return it }
                val fk = fontKeys[offsets[i]]
                val bounds = cache.textBounds(text, offsets[i], offsets[i + 1], fk)
                val adv = width(i, i + 1)
                val result = if (multilingual) {
                    PunctuationMetrics.measureMultilingual(
                        char = text[offsets[i]],
                        width = adv,
                        fontPx = fk.sizePx,
                        boundsLeft = bounds.left,
                        boundsRight = bounds.right,
                        boundsEmpty = bounds.isEmpty,
                        isOpen = k == Kind.OPEN,
                        isClose = k == Kind.CLOSE,
                        japanese = japanese,
                    )
                } else {
                    PunctuationMetrics.measure(
                        char = text[offsets[i]],
                        width = adv,
                        fontPx = fk.sizePx,
                        boundsLeft = bounds.left,
                        boundsRight = bounds.right,
                        boundsEmpty = bounds.isEmpty,
                    )
                }
                marks[i] = result
                return result
            }

            fun edgeDelta(first: Int, i: Int, advance: Float): Float {
                if (kinds[i] == Kind.SOFT) return 0f
                val punctuation = mark(i)
                if (punctuation !== PunctuationMetrics.NONE) return punctuation.edgeDelta
                if (first == i && edgeGuards[i] >= 0f) return edgeGuards[i]
                val fk = fontKeys[offsets[i]]
                val bounds = cache.textBounds(text, offsets[first], offsets[i + 1], fk)
                val padding = ceil(fk.sizePx * ReaderInk.budgetRatio / 2f)
                if (multilingual && !bounds.isEmpty) return bounds.right + padding - advance
                val delta = if (bounds.isEmpty) 0f else (bounds.right + padding - advance).coerceAtLeast(0f)
                if (first == i) edgeGuards[i] = delta
                return delta
            }

            fun sameRun(a: Int, b: Int): Boolean =
                isWord(kinds[a]) && isWord(kinds[b]) &&
                    fontKeys[offsets[a]] == fontKeys[offsets[b]] &&
                    styles[offsets[a]] == styles[offsets[b]]

            fun hangul(i: Int): Boolean = i in 0 until size && text[offsets[i]] in '가'..'힣'
            fun paired(i: Int): Boolean =
                i > 0 && kinds[i - 1] == Kind.CLOSE && (kinds[i] == Kind.CLOSE || kinds[i] == Kind.OPEN)

            fun crossGap(i: Int): Float {
                if (multilingual || i <= 0) return 0f
                val a = kinds[i - 1]
                val b = kinds[i]
                if ((a == Kind.HAN && isWord(b)) || (isWord(a) && b == Kind.HAN)) {
                    return min(em * CROSS_EM, cache.spaceWidth(fontKeys[offsets[i]]) * 0.5f)
                }
                return 0f
            }

            fun spaceExtra(i: Int): Float {
                if (multilingual || i <= 0 || kinds[i - 1] != Kind.SPACE || text[offsets[i - 1]] != ' ') return 0f
                val nat = cache.spaceWidth(fontKeys[offsets[i - 1]])
                return EXTRA_SPACE_RATIO * nat
            }

            fun safeBoundary(left: Int, right: Int): Boolean {
                if (right >= size) return true
                if (kinds[left] == Kind.OPEN || kinds[right] == Kind.CLOSE ||
                    kinds[left] == Kind.GLUE || kinds[right] == Kind.GLUE || kinds[right] == Kind.SOFT
                ) return false
                if (kinds[left] == Kind.PAIR && text[offsets[left]] == text[offsets[right]]) return false
                if (japanese) {
                    val next = text[offsets[right]]
                    if (next in JA_NONSTART) return false
                    if (kinds[left] == Kind.DIGIT && next in "年月日時分秒円回階章頁歳人％") return false
                    if (text[offsets[left]] in "第￥＄" && kinds[right] == Kind.DIGIT) return false
                }
                if (multilingual && (text[offsets[left]] in "'’‑" || text[offsets[right]] in "'’‑") &&
                    right == left + 1 && (isWord(kinds[left]) || isWord(kinds[right]))
                ) return false
                return true
            }

            fun mayBreak(left: Int, right: Int): Boolean {
                if (right >= size) return true
                if (!safeBoundary(left, right)) return false
                if (multilingual) {
                    if (kinds[left] == Kind.SOFT) return true
                    return icuBreaks?.get(offsets[right] - segStart) ?: true
                }
                if (right == left + 1) {
                    if (isWord(kinds[left]) && isWord(kinds[right])) return false
                    if (text[offsets[right]] in "'’." && isWord(kinds[left]) &&
                        right + 1 < size && isWord(kinds[right + 1])
                    ) return false
                    if (text[offsets[left]] in "'’." && left > 0 &&
                        isWord(kinds[left - 1]) && isWord(kinds[right])
                    ) return false
                }
                return true
            }

            fun hanGap(i: Int): Boolean {
                if (i <= 0) return false
                if (japanese) {
                    if (kinds[i - 1] != Kind.HAN && kinds[i] != Kind.HAN) return false
                    return safeBoundary(i - 1, i) && (icuBreaks?.get(offsets[i] - segStart) != false) && !paired(i)
                }
                if (multilingual) return false
                val a = kinds[i - 1]
                val b = kinds[i]
                return (a == Kind.HAN && b == Kind.HAN) ||
                    (a == Kind.CLOSE && b == Kind.HAN) ||
                    (a == Kind.HAN && b == Kind.OPEN)
            }

            fun punctExtra(i: Int): Float = when {
                i <= 0 -> 0f
                multilingual && kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.SPACE ->
                    em * (if (text[offsets[i - 1]] in ".!?…;:") 0.085f else 0.055f)
                multilingual && kinds[i - 1] == Kind.SPACE && kinds[i] == Kind.OPEN -> em * 0.06f
                multilingual && kinds[i - 1] == Kind.PAIR && kinds[i] == Kind.SPACE -> em * 0.05f
                korean && kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.OTHER -> em * 0.04f
                kinds[i - 1] == Kind.CLOSE && kinds[i] == Kind.HAN -> mark(i - 1).expansion
                kinds[i - 1] == Kind.HAN && kinds[i] == Kind.OPEN -> mark(i).expansion
                else -> 0f
            }

            fun otherGap(i: Int): Boolean {
                if (i <= 0) return false
                if (multilingual) return kinds[i - 1] == Kind.SPACE && text[offsets[i - 1]] == ' '
                val a = kinds[i - 1]
                val b = kinds[i]
                return (a == Kind.SPACE && text[offsets[i - 1]] == ' ') ||
                    (a == Kind.HAN && (isWord(b) || b == Kind.OTHER || b == Kind.PAIR)) ||
                    (b == Kind.HAN && (isWord(a) || a == Kind.OTHER || a == Kind.PAIR))
            }

            // Exact Android MixedLineBreaker.canHyphenate:
            // CJK mode allows arbitrary letter breaks; multilingual checks legalHyphens.
            fun canHyphenate(end: Int): Boolean =
                end > 0 && end < size &&
                    kinds[end - 1] == Kind.LETTER && kinds[end] == Kind.LETTER &&
                    (!multilingual || legalHyphens?.get(offsets[end]) == true)

            fun hyphenPenalty(start: Int, end: Int, previousHyphen: Boolean): Float {
                if (hasLocalHyphen) {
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
                val orphan = shortSuffix && end + 3 >= size
                return em * ((if (previousHyphen) 0.65f else 0.35f) +
                    (if (shortPrefix || shortSuffix) 1.1f else 0f) + (if (orphan) 2f else 0f))
            }

            class Candidate(
                val end: Int,
                val visible: Int,
                val hyphen: Boolean,
                val adj: PunctuationCompression.Adjustment,
                val edgeDelta: Float,
                val cost: Float,
                val wordPriority: Int? = null,
                var wideSpaces: FloatArray? = null,
            ) {
                val rank: Int get() = wordPriority ?: when {
                    adj.residual <= 0.001f -> 0
                    adj.slots > 0 -> 1
                    else -> 2
                }
            }

            data class StartKey(val index: Int, val afterHyphen: Boolean)
            val continuations = HashMap<StartKey, List<Candidate>>(64)

            // Exact Android MixedLineBreaker.scan (no subtracted inkGuard, no +0.5f slack, whole-word sameRun).
            fun scan(start: Int, afterHyphen: Boolean, available: Float): List<Candidate> {
                var natural = 0f
                var cross = 0f
                var crossExtra = 0f
                var punctuation = 0f
                var otherCount = 0
                var syllableGaps = 0
                var letterGaps = 0
                var koreanWordFits = false
                val centers = if (multilingual) ArrayList<Float>() else null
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
                    if (i > start) {
                        val gap = crossGap(i)
                        cross += gap
                        if (gap > 0f) crossExtra += em * MAX_CROSS_EM - gap
                        punctuation += punctExtra(i)
                        if (otherGap(i)) otherCount++
                        if (lang == "ru" && kinds[i] == Kind.LETTER && kinds[i - 1] == Kind.LETTER &&
                            fontKeys[offsets[i]] == fontKeys[offsets[i - 1]]
                        ) letterGaps++
                        if (korean && hangul(i - 1) && hangul(i) &&
                            fontKeys[offsets[i - 1]] == fontKeys[offsets[i]]
                        ) syllableGaps++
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
                    if (natural - squeeze + min(0f, mark(i).edgeDelta) > available + (if (!multilingual) 0f else em)) break
                    if (kinds[i] == Kind.SPACE) {
                        if (text[offsets[i]] == ' ') centers?.add(widthPx - available + natural - runWidth / 2f)
                        continue
                    }

                    var end = i + 1
                    while (end < size && kinds[end] == Kind.SPACE) end++
                    val auto = end == i + 1 && canHyphenate(end) && (!hasLocalHyphen || end - start >= 2)
                    val soft = kinds[i] == Kind.SOFT && end < size && end == i + 1
                    val extra = if (auto || soft) cache.hyphenMetrics(fontKeys[offsets[i]]).reservedWidth else 0f
                    val fitsHyphen = natural + extra - squeeze <= available
                    val withHyphen = (auto || soft) && fitsHyphen
                    val legal = (!(auto || soft) || fitsHyphen) && (auto || mayBreak(i, end))
                    val edge = if (withHyphen) 0f else edgeDelta(runStart, i, runWidth)
                    val last = end == size && !continues
                    val delta = if (last && edge < 0f) maxOf(edge, min(0f, available - natural)) else edge
                    val occupied = natural + delta + if (withHyphen) extra else 0f
                    if (occupied - squeeze > available) continue

                    val adj = PunctuationCompression.Adjustment(
                        available - occupied, pairedTrim, singleTrim, cross, crossExtra, spaces,
                        punctuation, hanCount, otherCount, last,
                    )
                    val cost = if (last) {
                        if (!multilingual || start == 0) 0f else {
                            val shortage = (1f - occupied / (available * 0.25f)).coerceIn(0f, 1f)
                            44f * shortage
                        }
                    } else {
                        val residual = adj.residual / em
                        val spread = adj.tracking / em
                        val hyphenCost = if (auto) hyphenPenalty(start, end, afterHyphen) / em else 0f
                        val orphanCost = if (end == size - 1) 0.3f else 0f
                        val spacing = if (!multilingual) {
                            residual * residual + 4f * spread * spread
                        } else {
                            0.8f * residual * residual + 9f * spread * spread +
                                otherCount * ((spread - 0.22f) * 8f).coerceIn(0f, 1.25f)
                        }
                        val wideCost = if (lang == "ru" && otherCount > 0) {
                            val estimated = (residual - letterGaps * LETTER_LIMIT_EM) / otherCount
                            val extreme = (estimated - 0.8f).coerceAtLeast(0f)
                            (estimated - 0.28f).coerceAtLeast(0f) * 4f * otherCount + 60f * extreme * extreme
                        } else 0f
                        spacing + wideCost + adj.squeeze / em * 0.10f + hyphenCost + orphanCost
                    }

                    val priority = when {
                        !multilingual -> null
                        abs(available - occupied) <= 0.001f -> 0
                        adj.residual <= 0.001f -> 1
                        adj.slots > 0 || i > start -> 2
                        else -> 3
                    }
                    val inside = korean && end == i + 1 && hangul(i) && hangul(end)
                    if (korean && legal && !inside) {
                        val excess = adj.residual - syllableGaps * em * HANGUL_LIMIT_EM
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
                    val cand = Candidate(end, i + 1, legal && auto, adj, delta, cost + penalty, rank)
                    if (legal) {
                        if (end == size) return listOf(cand)
                        val bestRank = choices.firstOrNull()?.rank ?: cand.rank
                        if (cand.rank > bestRank) continue
                        if (cand.rank < bestRank) choices.clear()
                        val insertAt = choices.indexOfFirst { it.cost >= cand.cost }.let { if (it < 0) choices.size else it }
                        if (insertAt < MAX_CHOICES) {
                            if (centers != null && adj.tracking > 0.25f * em) {
                                cand.wideSpaces = FloatArray(centers.size) { k ->
                                    centers[k] + (k + 0.5f) * adj.tracking
                                }
                            }
                            choices.add(insertAt, cand)
                            if (choices.size > MAX_CHOICES) choices.removeAt(MAX_CHOICES)
                        }
                    }
                    if (!soft || fitsHyphen) {
                        emergency = cand
                        if (multilingual && safeBoundary(i, end)) safeEmergency = cand
                    }
                }

                if (choices.isNotEmpty()) {
                    val limit = choices.first().cost + when {
                        !multilingual -> 0.9f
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

            fun choicesAt(start: Int, afterHyphen: Boolean, width: Float): List<Candidate> =
                continuations.getOrPut(StartKey(start, afterHyphen)) { scan(start, afterHyphen, width) }

            data class Path(val first: Candidate, val tail: Candidate, val cost: Float)
            data class Option(val first: Candidate, val tail: Candidate, val cost: Float, val streak: Int)

            fun transition(prev: Candidate?, row: Candidate, consecutive: Int): Float {
                if (prev == null) return row.cost
                val delta = (prev.adj.tracking - row.adj.tracking) / em
                var cost = row.cost + if (row.end == size && !continues) 0f else 1.5f * delta * delta
                if (consecutive >= 2 && row.hyphen) cost += if (lang == "ru") 36f else 14f
                val above = prev.wideSpaces ?: return cost
                val below = row.wideSpaces ?: return cost
                var j = 0
                for (x in below) {
                    while (j < above.size && above[j] < x - em * 0.3f) j++
                    if (j < above.size && above[j] <= x + em * 0.3f) cost += 0.8f
                }
                return cost
            }

            fun planChinese(choices: List<Candidate>): Candidate {
                var paths = choices.map { Path(it, it, it.cost) }
                for (weight in floatArrayOf(0.65f, 0.35f)) {
                    val next = ArrayList<Path>(paths.size * MAX_CHOICES)
                    for (path in paths) {
                        val tail = path.tail
                        if (tail.end >= size) {
                            next += path
                            continue
                        }
                        for (row in choicesAt(tail.end, tail.hyphen, widthPx)) {
                            next += Path(path.first, row, path.cost + weight * row.cost)
                        }
                    }
                    if (next.isEmpty()) break
                    paths = next.sortedBy { it.cost }.take(MAX_PATHS)
                    if (paths.all { it.first === paths.first().first }) break
                }
                return paths.first().first
            }

            fun planBalanced(choices: List<Candidate>, prev: Candidate?, prevStreak: Int): Candidate {
                var paths = choices.map {
                    Option(it, it, transition(prev, it, prevStreak), if (it.hyphen) prevStreak + 1 else 0)
                }
                for (weight in floatArrayOf(0.94f, 0.85f, 0.75f, 0.65f, 0.55f)) {
                    val next = ArrayList<Option>(paths.size * MAX_CHOICES)
                    for (path in paths) {
                        if (path.tail.end >= size) {
                            next += path
                            continue
                        }
                        for (row in choicesAt(path.tail.end, path.tail.hyphen, widthPx)) {
                            val cost = path.cost + weight * transition(path.tail, row, path.streak)
                            next += Option(path.first, row, cost, if (row.hyphen) path.streak + 1 else 0)
                        }
                    }
                    if (next.isEmpty()) break
                    paths = next.sortedBy { it.cost }.take(MAX_PATHS)
                    if (paths.all { it.tail.end >= size } || paths.all { it.first === paths.first().first }) break
                }
                return paths.minBy { it.cost }.first
            }

            class AtomItem(
                val startIdx: Int,
                val endIdx: Int,
                val kind: Kind,
                val width: Float,
                val leadingTrim: Float,
                val autoHyphen: Boolean,
            )

            fun canTrackWord(startIdx: Int, endIdx: Int): Boolean {
                if (korean || endIdx - startIdx > MAX_TRACKED_CLUSTERS) return false
                for (k in startIdx until endIdx) {
                    if (!text[offsets[k]].isLetter()) return false
                }
                return true
            }

            fun spreadLetters(
                c: Candidate,
                baseAtoms: List<AtomItem>,
                gaps: FloatArray,
                remaining: Float,
            ): Triple<List<AtomItem>, FloatArray, Float> {
                val visible = offsets[c.visible]
                val spaced = c.adj.slots > 0
                val slots = ArrayList<Int>()
                val spaces = ArrayList<Int>()
                val expanded = ArrayList<AtomItem>(baseAtoms.size + 16)
                val before = FloatArray(c.end - baseAtoms.first().startIdx + 4)
                var difference = 0f

                for ((index, atom) in baseAtoms.withIndex()) {
                    before[expanded.size] = gaps[index]
                    val aStart = offsets[atom.startIdx]
                    if (spaced && aStart < visible && index > 0) {
                        val prev = baseAtoms[index - 1]
                        if (prev.kind == Kind.SPACE && text[offsets[prev.startIdx]] == ' ') {
                            spaces += expanded.size
                        } else if (korean && fontKeys[offsets[prev.startIdx]] == fontKeys[aStart] &&
                            text[offsets[prev.startIdx]] in '가'..'힣' && text[aStart] in '가'..'힣'
                        ) {
                            slots += expanded.size
                        }
                    }
                    val clusterCount = atom.endIdx - atom.startIdx
                    if (clusterCount <= 1 || !isWord(atom.kind) || (spaced && !canTrackWord(atom.startIdx, atom.endIdx))) {
                        expanded += atom
                        continue
                    }
                    val fk = fontKeys[aStart]
                    var first = atom.startIdx
                    var widthLeft = atom.width
                    fun nat(a: Int, b: Int) = cache.advance(text, offsets[a], offsets[b], offsets[a], offsets[b], fk)
                    var intact = nat(first, atom.endIdx)
                    for (k in (atom.startIdx + 1) until atom.endIdx) {
                        if (spaced && text[offsets[k - 1]] == 'f' && text[offsets[k]] in "filt") continue
                        val left = nat(first, k)
                        val right = nat(k, atom.endIdx)
                        val error = left + right - intact
                        if (left <= 0f || right <= 0f || abs(error) > 0.001f) continue
                        expanded += AtomItem(first, k, atom.kind, left, 0f, false)
                        slots += expanded.size
                        widthLeft -= left
                        difference += error
                        intact = right
                        first = k
                    }
                    expanded += AtomItem(first, atom.endIdx, atom.kind, widthLeft, atom.leadingTrim, atom.autoHyphen)
                }

                if (spaced) {
                    if (slots.isEmpty() || spaces.size != c.adj.slots || difference > remaining) {
                        return Triple(baseAtoms, gaps, 0f)
                    }
                    val smallest = slots.minOf { fontKeys[offsets[expanded[it].startIdx]].sizePx }
                    val limit = min(em, smallest) * (if (korean) HANGUL_LIMIT_EM else LETTER_LIMIT_EM)
                    val widening = min(limit, remaining / slots.size)
                    if (widening < em * MIN_TRACKING_EM) return Triple(baseAtoms, gaps, 0f)
                    val reduction = widening * slots.size / spaces.size
                    for (sp in spaces) before[sp] -= reduction
                    for (sl in slots) before[sl] += widening
                    return Triple(expanded, before, 0f)
                }
                if (slots.isEmpty() || difference > remaining) {
                    return Triple(baseAtoms, gaps, remaining)
                }
                for (sl in slots) before[sl] += remaining / slots.size
                return Triple(expanded, before, 0f)
            }

            fun spreadUnspaced(
                c: Candidate,
                baseAtoms: List<AtomItem>,
                gaps: FloatArray,
            ): Triple<List<AtomItem>, FloatArray, Float> {
                val visible = offsets[c.visible]
                val remaining = c.adj.residual
                val slots = ArrayList<Int>()
                fun boundary(left: Int, right: Int): Boolean {
                    if (japanese && !safeBoundary(left, right)) return false
                    if (kinds[left] in protectedEdges || kinds[right] in protectedEdges) return false
                    if (kinds[left] == Kind.OPEN || kinds[right] == Kind.CLOSE || paired(right)) return false
                    if (text[offsets[left]] in "'’‑" || text[offsets[right]] in "'’‑") return false
                    return true
                }
                for ((index, atom) in baseAtoms.withIndex()) {
                    if (offsets[atom.startIdx] >= visible) break
                    val pos = atom.startIdx
                    if (index > 0 && boundary(pos - 1, pos) &&
                        (kinds[pos] == Kind.HAN || kinds[pos - 1] == Kind.HAN ||
                            kinds[pos] == Kind.OTHER || kinds[pos - 1] == Kind.OTHER ||
                            (icuBreaks?.get(offsets[pos] - segStart) == true))
                    ) slots += index
                }
                if (slots.isNotEmpty()) {
                    for (sl in slots) gaps[sl] += remaining / slots.size
                    return Triple(baseAtoms, gaps, 0f)
                }
                return spreadLetters(c, baseAtoms, gaps, remaining)
            }

            var cursor = 0
            var previousHyphen = false
            var streak = 0
            var previous: Candidate? = null
            var topY = startTopY
            var lineIdx = 0

            while (cursor < size) {
                val indent = if (lineIdx == 0) firstIndentPx else 0f
                val available = widthPx - indent
                val choices = if (available == widthPx) choicesAt(cursor, previousHyphen, widthPx)
                else scan(cursor, previousHyphen, available)
                val chosen = when (choices.size) {
                    0 -> throw UnsupportedScriptSignal()
                    1 -> choices.first()
                    else -> if (!multilingual) planChinese(choices) else planBalanced(choices, previous, streak)
                }

                // Exact Android MixedLineBreaker.place: group sameRun atoms, apply leadingTrim & edgeDelta.
                val adj = chosen.adj
                fun ratio(i: Int) = if (paired(i)) adj.pairRatio else adj.singleRatio
                val baseAtoms = ArrayList<AtomItem>(chosen.end - cursor)
                val baseGaps = FloatArray(chosen.end - cursor + 1)
                var i = cursor
                while (i < chosen.end) {
                    var j = i + 1
                    while (j < chosen.end && sameRun(j - 1, j)) j++
                    if (i > cursor && i < chosen.visible) {
                        val gap = crossGap(i)
                        val stretch = if (adj.useOther) otherGap(i) else hanGap(i)
                        baseGaps[baseAtoms.size] = gap * adj.crossRatio +
                            (if (gap > 0f) (em * MAX_CROSS_EM - gap) * adj.crossExtraRatio else 0f) +
                            spaceExtra(i) * adj.spaceRatio +
                            punctExtra(i) * adj.punctuationRatio +
                            (if (stretch) adj.tracking else 0f)
                    }
                    val m = mark(i)
                    val left = when {
                        i > cursor -> m.leading * ratio(i)
                        kinds[i] == Kind.OPEN -> m.leading
                        else -> 0f
                    }
                    val right = when {
                        j == chosen.visible -> chosen.edgeDelta
                        j < chosen.visible -> -m.trailing * ratio(j)
                        else -> 0f
                    }
                    baseAtoms += AtomItem(
                        startIdx = i,
                        endIdx = j,
                        kind = kinds[i],
                        width = width(i, j) - left + right,
                        leadingTrim = left,
                        autoHyphen = chosen.hyphen && j == chosen.visible,
                    )
                    i = j
                }

                val (finalAtoms, finalGaps, shift) = when {
                    multilingual && adj.slots == 0 && adj.residual > 0f -> spreadUnspaced(chosen, baseAtoms, baseGaps)
                    multilingual && !japanese && adj.slots > 0 && adj.tracking > 0f -> {
                        val natSpace = baseAtoms.maxOfOrNull {
                            if (it.kind == Kind.SPACE && offsets[it.startIdx] < offsets[chosen.visible] &&
                                text[offsets[it.startIdx]] == ' '
                            ) it.width else 0f
                        } ?: 0f
                        val excess = adj.tracking - natSpace * EXTRA_SPACE_RATIO
                        if (excess >= em * MIN_TRACKING_EM) {
                            spreadLetters(chosen, baseAtoms, baseGaps, excess * adj.slots)
                        } else {
                            Triple(baseAtoms, baseGaps, 0f)
                        }
                    }
                    else -> Triple(baseAtoms, baseGaps, 0f)
                }

                val lineLeft = indent + shift
                var cx = 0f
                val runs = ArrayList<PositionedRun>(finalAtoms.size)
                var hyphenX = 0f
                var hyphenLayout: TextLayoutResult? = null
                val visEndOffset = offsets[chosen.visible]
                var visualRight = 0f
                var maxAscent = baseAscent
                var maxDescent = baseDescent

                for ((idx, atom) in finalAtoms.withIndex()) {
                    val aStart = offsets[atom.startIdx]
                    val aEnd = offsets[atom.endIdx]
                    if (aStart >= visEndOffset && atom.kind != Kind.SOFT) continue
                    cx += finalGaps[idx]
                    when (atom.kind) {
                        Kind.SPACE, Kind.GLUE -> {
                            if (aEnd <= visEndOffset) {
                                if (atom.kind == Kind.GLUE && text[aStart] !in "\u00A0\u202F\u2007\u2060 ") {
                                    val st = styles[aStart]
                                    val layout = cache.measure(text.substring(aStart, aEnd), st)
                                    runs += PositionedRun(aStart, aEnd, cx + lineLeft, atom.width, layout, fontSizePx = em)
                                }
                                cx += atom.width
                            }
                        }
                        Kind.SOFT -> Unit
                        else -> {
                            val st = styles[aStart]
                            val fk = fontKeys[aStart]
                            val fm = cache.fontMetrics(fk)
                            maxAscent = min(maxAscent, fm.ascent)
                            maxDescent = max(maxDescent, fm.descent)
                            val layout = cache.measure(text.substring(aStart, aEnd), st)
                            val singleWeight = ReaderFonts.isSingleWeightFamily(st.fontFamily)
                            runs += PositionedRun(
                                start = aStart,
                                end = aEnd,
                                x = cx + lineLeft - atom.leadingTrim,
                                advance = atom.width + atom.leadingTrim,
                                layout = layout,
                                syntheticBold = singleWeight && (st.fontWeight?.weight ?: 400) >= FontWeight.Bold.weight,
                                syntheticItalic = singleWeight && st.fontStyle == FontStyle.Italic,
                                fontSizePx = em,
                                leadingTrim = atom.leadingTrim,
                            )
                            cx += atom.width
                            if (atom.autoHyphen) {
                                hyphenX = cx + lineLeft
                                hyphenLayout = cache.measure("-", st)
                                cx += cache.hyphenMetrics(fk).reservedWidth
                            }
                        }
                    }
                    visualRight = cx
                }

                val lineRight = lineLeft + visualRight
                if (lineRight > widthPx + 0.01f) throw UnsupportedScriptSignal()

                val naturalHeight = maxDescent - maxAscent
                val targetHeight = max(naturalHeight, targetBlockLineH)
                val extraLeading = targetHeight - naturalHeight
                val topLeading = floor(extraLeading / 2f)
                val topInt = topY.roundToInt()
                val bottomInt = (topY + targetHeight).roundToInt().coerceAtLeast(topInt + 1)
                val baseline = (topY + topLeading - maxAscent).roundToInt()

                outLines += PlannedTextLine(
                    start = offsets[cursor],
                    visibleEnd = visEndOffset,
                    top = topInt.toFloat(),
                    bottom = bottomInt.toFloat(),
                    baseline = baseline.toFloat(),
                    contentLeft = lineLeft,
                    visualRight = lineRight,
                    runs = runs,
                    hyphenX = hyphenX,
                    hyphenLayout = hyphenLayout,
                )

                topY = bottomInt.toFloat()
                cursor = chosen.end.coerceAtLeast(cursor + 1)
                previousHyphen = chosen.hyphen
                if (multilingual) {
                    streak = if (chosen.hyphen) streak + 1 else 0
                    previous = chosen
                }
                continuations.keys.removeAll { it.index < cursor }
                lineIdx++
            }
            return topY
        }
    }
}
