package org.ao3reader.ui.reader

import android.graphics.Typeface
import android.text.TextPaint
import org.ao3reader.core.model.EnglishLinePlanner
import org.ao3reader.core.model.IndentPolicy
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.ReaderBlockAlign
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal sealed interface EnglishLayoutOutcome {
    class Success(val layout: EnglishTextLayout) : EnglishLayoutOutcome
    class Fallback(val reason: EnglishFallbackReason, val detail: String?) : EnglishLayoutOutcome
}

/** 预检失败时整段回退到系统排版。 */
internal object EnglishCapability {

    fun check(
        text: String,
        block: LangBlock,
        paint: TextPaint,
        widthPx: Float,
        fontPx: Float,
        spans: List<LayoutSpan>,
        objects: List<LayoutObject>,
        policy: IndentPolicy,
    ): EnglishCapabilityResult {
        if (block.route != LanguageRoute.EN && block.route != LanguageRoute.ZH_HANS && !block.multilingual) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.NOT_CONFIRMED_ENGLISH)
        }
        if (block.kind != BlockKind.Body) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.UNSUPPORTED_AUTHOR_STYLE, "kind=${block.kind}")
        }
        if (block.preformatted || policy.preformatted) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.PREFORMATTED)
        }
        if (!block.alignment.isEnglishBodySupported()) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.UNSUPPORTED_AUTHOR_STYLE, "align=${block.alignment}")
        }
        if (!widthPx.isFinite() || widthPx <= 0f) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.INVALID_METRICS, "width=$widthPx")
        }
        if (!fontPx.isFinite() || fontPx <= 0f || !paint.textSize.isFinite() || paint.textSize <= 0f) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.INVALID_METRICS, "font=$fontPx")
        }
        val metrics = paint.fontMetrics
        if (!metrics.ascent.isFinite() || !metrics.descent.isFinite() || metrics.descent <= metrics.ascent) {
            return EnglishCapabilityResult(false, EnglishFallbackReason.INVALID_METRICS, "fontMetrics")
        }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isRightToLeft(cp) || cp in 0x2066..0x2069) {
                return EnglishCapabilityResult(false, EnglishFallbackReason.BIDI_REQUIRED, "rtl@$i")
            }
            i += Character.charCount(cp)
        }
        for (span in spans) {
            val size = span.style.fontSize
            if (!size.isFinite() || size <= 0f) {
                return EnglishCapabilityResult(false, EnglishFallbackReason.INVALID_METRICS, "spanSize@${span.range}")
            }
        }
        for (obj in objects) {
            if (!obj.advance.isFinite() || obj.advance < 0f ||
                !obj.ascent.isFinite() || !obj.descent.isFinite()
            ) {
                return EnglishCapabilityResult(false, EnglishFallbackReason.UNSUPPORTED_OBJECT, "object@${obj.range}")
            }
            if (obj.advance > widthPx + EnglishLayoutTuning.WIDTH_EPSILON) {
                return EnglishCapabilityResult(false, EnglishFallbackReason.UNSUPPORTED_OBJECT, "objectWidth")
            }
        }
        return EnglishCapabilityResult.OK
    }

    private fun isRightToLeft(c: Int): Boolean = when (Character.getDirectionality(c)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE,
        -> true
        else -> false
    }
}

internal class EnglishFallbackSignal(
    val reason: EnglishFallbackReason,
    val detail: String? = null,
) : RuntimeException(null, null, false, false)

/** 英文段落优先整段规划断点，遇到特殊原子、无解或超出预算时逐行排版。 */
internal class EnglishLayoutEngine(
    private val text: String,
    private val block: LangBlock,
    /** 本段切片在整章原文里的起点；绘制回调与 [EnglishTextLayout] 都用它换算全局坐标。 */
    private val offsetBase: Int,
    private val paint: TextPaint,
    private val widthPx: Float,
    private val fontPx: Float,
    private val lineHeightPx: Float,
    private val typeface: Typeface,
    private val textSpans: List<LayoutSpan>,
    private val inlineObjects: List<LayoutObject>,
    private val policy: IndentPolicy,
    private val cancel: LayoutCancelToken?,
    private val face: ReaderFontFace? = null,
) {
    private val locale = block.textLocale ?: localeOf(
        block.languageTag.takeUnless { block.languageEvidence == org.ao3reader.core.model.LanguageEvidence.WORK_LANGUAGE },
    )
    private val measurePaint = block.textLocale?.let { TextPaint(paint).apply { textLocale = it } } ?: paint
    private val measurer = EnglishTextMeasurer(text, measurePaint, typeface, fontPx, textSpans, cancel, face)
    private val shortBreaks by lazy(LazyThreadSafetyMode.NONE) { BooleanArray(text.length + 1) }
    private val legalBreaks by lazy(LazyThreadSafetyMode.NONE) {
        BooleanArray(text.length + 1).also { HyphenationRepository.collect("en", text, it, shortBreaks) }
    }
    private val operationBudget = EnglishLayoutTuning.operationBudget(text.length)
    private var operations = 0
    private val localSoftBreaks: Set<Int> =
        block.softBreakOffsets.mapNotNull { offset ->
            val local = offset - block.start
            if (local in 1 until text.length) local else null
        }.toHashSet()

    fun layout(): EnglishLayoutOutcome {
        val capability = EnglishCapability.check(
            text, block, paint, widthPx, fontPx, textSpans, inlineObjects, policy,
        )
        if (!capability.supported) {
            return EnglishLayoutOutcome.Fallback(
                capability.reason ?: EnglishFallbackReason.INTERNAL_INVARIANT,
                capability.detail,
            )
        }
        return try {
            EnglishLayoutOutcome.Success(build())
        } catch (fallback: EnglishFallbackSignal) {
            EnglishLayoutOutcome.Fallback(fallback.reason, fallback.detail)
        }
    }

    private fun build(): EnglishTextLayout {
        val segments = EnglishTokenizer.splitSegments(text)
        val lines = ArrayList<EnglishLine>()
        val mixed = block.multilingual || block.route == LanguageRoute.ZH_HANS ||
            (USE_MIXED_LAYOUT && block.alignment.allowsEnglishJustification() && MixedLineBreaker.containsHan(text))
        var lineTop = 0f
        for ((index, segment) in segments.withIndex()) {
            cancel?.checkpoint()
            val firstContentLeft = contentLeftFor(index, segment)
            if (mixed && segment.start < segment.end) {
                val breaker = MixedLineBreaker(
                    text, segment, measurer, fontPx, inlineObjects, cancel,
                    language = block.textLocale,
                    continues = block.multilingual && block.continues && segment.end == text.length,
                    fullWidth = widthPx,
                )
                var indent = firstContentLeft
                while (breaker.hasNext()) {
                    val row = breaker.next(widthPx - indent, widthPx)
                    val line = buildLine(
                        atoms = row.atoms,
                        picked = PickedLine(0, row.atoms.size, row.visibleEnd, 0f, 0),
                        indentLeft = indent + row.shift,
                        hyphenAllowed = !row.last,
                        lineTop = lineTop,
                        gaps = row.before,
                    )
                    lines += line
                    lineTop = line.bottom.toFloat()
                    indent = 0f
                }
                continue
            }
            val atoms = EnglishTokenizer
                .tokenize(text, segment, measurer, locale, inlineObjects, cancel)
                .toMutableList()
            if (atoms.isEmpty()) {
                val empty = buildEmptyLine(index, segment, 0f, lineTop)
                lines += empty
                lineTop = empty.bottom.toFloat()
                continue
            }
            if (block.alignment.allowsEnglishJustification()) {
                val planner = EnglishParagraphPlanner(text, atoms, legalBreaks, shortBreaks, measurer, cancel)
                val plan = planner.plan(widthPx, firstContentLeft, block.continues && segment.end == text.length)
                for ((i, row) in plan.withIndex()) {
                    val parts = planner.fragments(row)
                    val picked = candidateFor(parts, 0, parts.size, row.visibleEnd, row)
                    val line = buildLine(parts, picked, if (i == 0) firstContentLeft else 0f,
                        row.hyphenated, lineTop)
                    lines += line
                    lineTop = line.bottom.toFloat()
                }
                continue
            }
            var cursor = 0
            while (cursor < atoms.size) {
                cancel?.checkpoint()
                val indentLeft = if (cursor == 0) firstContentLeft else 0f
                val available = widthPx - indentLeft
                if (!available.isFinite() || available <= EnglishLayoutTuning.WIDTH_EPSILON) {
                    throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "available=$available")
                }
                val picked = pickLine(atoms, cursor, available)
                val line = buildLine(
                    atoms = atoms.subList(picked.start, picked.end),
                    picked = picked,
                    indentLeft = indentLeft,
                    hyphenAllowed = picked.end < atoms.size,
                    lineTop = lineTop,
                )
                lines += line
                lineTop = line.bottom.toFloat()
                cursor = picked.end
            }
        }
        if (lines.isEmpty()) {
            val empty = buildEmptyLine(0, EnglishSegment(0, 0), 0f, 0f)
            return EnglishTextLayout(text, listOf(empty), offsetBase, block.alignment, mixed)
        }
        return EnglishTextLayout(text, lines, offsetBase, block.alignment, mixed)
    }

    private fun contentLeftFor(index: Int, segment: EnglishSegment): Float {
        if (!policy.enabled || policy.preformatted) return 0f
        if (block.alignment != ReaderBlockAlign.DEFAULT) return 0f
        val em = fontPx
        return if (index == 0) {
            if (block.multilingual && block.resumed) return 0f
            if (block.indentFirstLine && policy.paragraphFirstLine) policy.paragraphFirstLineEm * em else 0f
        } else {
            val newlineOffset = segment.start - 1
            if (block.indentFirstLine && newlineOffset in localSoftBreaks && policy.softBreakContinuation &&
                shouldIndentAfterSoftBreak(text, newlineOffset)) {
                policy.softBreakContinuationEm * em
            } else {
                0f
            }
        }
    }

    private class PickedLine(
        val start: Int,
        val end: Int,
        val visibleEnd: Int,
        val naturalSpace: Float,
        val spaceCount: Int,
        val plan: EnglishLinePlanner.Row? = null,
    )

    private fun candidateFor(
        atoms: List<EnglishAtom>, start: Int, end: Int,
        visible: Int? = null, plan: EnglishLinePlanner.Row? = null,
    ): PickedLine {
        var visibleEnd = visible ?: atoms[start].start
        var naturalSpace = 0f
        var spaceCount = 0
        for (i in end - 1 downTo start) {
            val atom = atoms[i]
            when (atom.kind) {
                EnglishAtomKind.Space -> if (atom.end <= visibleEnd) {
                    naturalSpace += atom.width
                    spaceCount += atom.end - atom.start
                }
                EnglishAtomKind.Tab, EnglishAtomKind.SoftHyphen -> Unit
                else -> if (visible == null && visibleEnd == atoms[start].start) visibleEnd = atom.end
            }
        }
        return PickedLine(start, end, visibleEnd, naturalSpace, spaceCount, plan)
    }

    /** Centered and right-aligned blocks keep their natural spacing. */
    private fun pickLine(
        atoms: MutableList<EnglishAtom>,
        lineStart: Int,
        available: Float,
    ): PickedLine {
        var visual = 0f
        var pendingSpace = 0f
        var bestEnd = -1
        var j = lineStart
        while (j < atoms.size) {
            countOperation()
            val atom = atoms[j]
            if (atom.kind == EnglishAtomKind.SoftHyphen) {
                if (visual + pendingSpace + measurer.hyphen(atom.styleIndex).reservedWidth <= available) {
                    bestEnd = j + 1
                }
                j++
                continue
            }
            if (atom.kind == EnglishAtomKind.Space || atom.kind == EnglishAtomKind.Tab) {
                pendingSpace += atom.width
                j++
                if (atom.breakAfter || j == atoms.size) bestEnd = j
                continue
            }
            val candidate = visual + pendingSpace + atom.width
            if (candidate <= available + EnglishLayoutTuning.WIDTH_EPSILON) {
                visual = candidate
                pendingSpace = 0f
                j++
                if (atom.breakAfter || j == atoms.size) bestEnd = j
                continue
            }
            if (bestEnd > lineStart) break
            if (atom.kind == EnglishAtomKind.Word) {
                val remaining = available - visual - pendingSpace
                if (autoHyphenSplit(atoms, j, remaining - measurer.hyphen(atom.styleIndex).reservedWidth) >= 0f) {
                    bestEnd = j + 1
                    break
                }
                if (j == lineStart) emergencySplit(atoms, j, remaining)
            }
            bestEnd = maxOf(j, lineStart + 1)
            break
        }
        return candidateFor(atoms, lineStart, maxOf(bestEnd, lineStart + 1))
    }

    private fun emergencySplit(atoms: MutableList<EnglishAtom>, index: Int, available: Float): Float {
        val atom = atoms[index]
        val grams = atom.graphemes
        var bestK = -1
        var bestEnd = atom.start
        var bestWidth = 0f
        for (k in 1 until grams.size) {
            countOperation()
            val end = grams[k]
            val w = measurer.advance(atom.start, end)
            if (w <= available + EnglishLayoutTuning.WIDTH_EPSILON) {
                bestK = k
                bestEnd = end
                bestWidth = w
            } else {
                break
            }
        }
        if (bestK <= 0) {
            bestK = 1
            bestEnd = grams[1]
            bestWidth = measurer.advance(atom.start, bestEnd)
        }
        if (bestEnd >= atom.end) {
            return atom.width
        }
        val left = EnglishAtom(
            start = atom.start,
            end = bestEnd,
            kind = atom.kind,
            styleIndex = atom.styleIndex,
            width = bestWidth,
            breakAfter = false,
            graphemes = grams.copyOfRange(0, bestK + 1),
            objectSpan = atom.objectSpan,
        )
        val right = EnglishAtom(
            start = bestEnd,
            end = atom.end,
            kind = atom.kind,
            styleIndex = atom.styleIndex,
            width = max(0f, atom.width - bestWidth),
            breakAfter = atom.breakAfter,
            graphemes = grams.copyOfRange(bestK, grams.size),
            objectSpan = atom.objectSpan,
        )
        atoms[index] = left
        atoms.add(index + 1, right)
        return bestWidth
    }

    /** 多次拆分后仍使用原词中的断点偏移。 */
    private fun autoHyphenSplit(
        atoms: MutableList<EnglishAtom>,
        index: Int,
        remaining: Float,
    ): Float {
        if (remaining <= 0f) return -1f
        val atom = atoms[index]
        val grams = atom.graphemes
        var bestK = -1
        var bestEnd = atom.start
        var bestWidth = 0f
        // 两侧都至少留一个字符簇：切点之后必须还有内容，否则会产生空原子。
        for (k in 1 until grams.size - 1) {
            if (!legalBreaks[grams[k]]) continue
            countOperation()
            val end = grams[k]
            val w = measurer.advance(atom.start, end)
            if (w <= remaining) {
                bestK = k
                bestEnd = end
                bestWidth = w
            } else {
                break
            }
        }
        if (bestK <= 0) return -1f
        val rightWidth = measurer.advance(bestEnd, atom.end)
        val left = EnglishAtom(
            start = atom.start,
            end = bestEnd,
            kind = atom.kind,
            styleIndex = atom.styleIndex,
            width = bestWidth,
            breakAfter = true,
            graphemes = grams.copyOfRange(0, bestK + 1),
            objectSpan = atom.objectSpan,
            autoHyphen = true,
        )
        val right = EnglishAtom(
            start = bestEnd,
            end = atom.end,
            kind = atom.kind,
            styleIndex = atom.styleIndex,
            width = rightWidth,
            breakAfter = atom.breakAfter,
            graphemes = grams.copyOfRange(bestK, grams.size),
            objectSpan = atom.objectSpan,
        )
        atoms[index] = left
        atoms.add(index + 1, right)
        return bestWidth
    }

    private fun buildLine(
        atoms: List<EnglishAtom>,
        picked: PickedLine,
        indentLeft: Float,
        hyphenAllowed: Boolean,
        lineTop: Float,
        gaps: FloatArray? = null,
    ): EnglishLine {
        val lineStart = atoms.first().start
        val lineEnd = atoms.last().end
        val visibleEnd = picked.visibleEnd
        val plan = picked.plan
        val justified = plan?.justified == true

        val runs = ArrayList<EnglishRun>()
        val offsets = ArrayList<Int>()
        val xs = ArrayList<Float>()
        fun addBoundary(offset: Int, x: Float) {
            if (offsets.isNotEmpty() && offset <= offsets.last()) {
                if (offset == offsets.last()) xs[xs.size - 1] = max(xs.last(), x)
                return
            }
            offsets += offset
            xs += x
        }

        var cursor = 0f
        addBoundary(lineStart, cursor)
        var generatedHyphenAt = -1
        var generatedHyphenEnd = -1
        var hyphenX = 0f
        var hyphenAdvance = 0f
        var hyphenStyle = measurer.baseStyleIndex
        var visualRight = cursor

        for ((index, atom) in atoms.withIndex()) {
            if (atom.start >= visibleEnd && atom.kind != EnglishAtomKind.SoftHyphen) continue
            if (gaps != null) {
                cursor += gaps[index]
                // 间距计入后一个片段的起点，绘制和命中共用同一坐标。
                if (offsets.lastOrNull() == atom.start) xs[xs.lastIndex] = cursor
            }
            when (atom.kind) {
                EnglishAtomKind.Space, EnglishAtomKind.Tab -> {
                    if (atom.end > visibleEnd) continue
                    val effective = if (atom.kind == EnglishAtomKind.Space && plan != null) {
                        plan.spaceWidth(atom.width, atom.start > 0 && text[atom.start - 1] in ".,")
                    } else atom.width
                    val grams = atom.graphemes
                    for (k in 1 until grams.size) {
                        val fraction = k.toFloat() / (grams.size - 1).toFloat()
                        addBoundary(grams[k], cursor + effective * fraction)
                    }
                    cursor += effective
                }

                EnglishAtomKind.NoBreakSpace -> {
                    val grams = atom.graphemes
                    for (k in 1 until grams.size) {
                        val fraction = k.toFloat() / (grams.size - 1).toFloat()
                        addBoundary(grams[k], cursor + atom.width * fraction)
                    }
                    cursor += atom.width
                }

                EnglishAtomKind.SoftHyphen -> {
                    addBoundary(atom.end, cursor)
                    if (hyphenAllowed && atom.end >= lineEnd) {
                        generatedHyphenAt = atom.start
                        generatedHyphenEnd = atom.end
                        hyphenX = cursor
                        hyphenStyle = atom.styleIndex
                        hyphenAdvance = measurer.hyphen(atom.styleIndex).reservedWidth
                        cursor += hyphenAdvance
                    }
                }

                EnglishAtomKind.Object, EnglishAtomKind.Word -> {
                    countOperation()
                    val scale = if (atom.kind == EnglishAtomKind.Word) plan?.wordScale ?: 1f else 1f
                    val runWidth = if (gaps != null || atom.kind == EnglishAtomKind.Object) {
                        atom.objectSpan?.advance ?: atom.width
                    } else {
                        measurer.advance(atom.start, atom.end) * scale
                    }
                    val startX = cursor
                    val grams = atom.graphemes
                    addBoundary(atom.start, startX)
                    for (k in 1 until grams.size) {
                        val x = if (atom.kind == EnglishAtomKind.Object) {
                            startX + runWidth * (k.toFloat() / (grams.size - 1).toFloat())
                        } else {
                            startX + when {
                                gaps == null -> measurer.advance(atom.start, grams[k]) * scale
                                grams[k] == atom.end -> runWidth
                                else -> measurer.fragmentAdvance(atom.styleIndex, atom.start, atom.end, grams[k])
                            }
                        }
                        addBoundary(grams[k], x)
                    }
                    val last = runs.lastOrNull()
                    if (gaps == null && last != null && !last.isObject && atom.kind != EnglishAtomKind.Object &&
                        last.styleIndex == atom.styleIndex && last.end == atom.start &&
                        last.displayOverride == null
                    ) {
                        runs[runs.size - 1] = EnglishRun(
                            start = last.start,
                            end = atom.end,
                            x = last.x,
                            advance = last.advance + runWidth,
                            scaleX = scale,
                            styleIndex = last.styleIndex,
                        )
                    } else {
                        runs += EnglishRun(
                            start = atom.start,
                            end = atom.end,
                            x = startX - atom.leadingTrim,
                            advance = runWidth + atom.leadingTrim,
                            scaleX = scale,
                            styleIndex = atom.styleIndex,
                            isObject = atom.kind == EnglishAtomKind.Object,
                        )
                    }
                    cursor += runWidth
                    if (hyphenAllowed && atom.autoHyphen) {
                        generatedHyphenAt = atom.end
                        generatedHyphenEnd = atom.end
                        hyphenX = cursor
                        hyphenStyle = atom.styleIndex
                        hyphenAdvance = measurer.hyphen(atom.styleIndex).reservedWidth
                        cursor += hyphenAdvance
                        addBoundary(atom.end, cursor)
                    }
                }
            }
            visualRight = cursor
        }

        addBoundary(visibleEnd, visualRight)
        addBoundary(lineEnd, visualRight)

        val available = widthPx - indentLeft
        val horizontalShift = when (block.alignment) {
            ReaderBlockAlign.CENTER -> max(0f, (available - visualRight) / 2f)
            ReaderBlockAlign.RIGHT -> max(0f, available - visualRight)
            else -> 0f
        }
        val lineLeft = indentLeft + horizontalShift
        val shiftedRuns = if (lineLeft == 0f) {
            runs
        } else {
            runs.map { run ->
                EnglishRun(
                    start = run.start,
                    end = run.end,
                    x = run.x + lineLeft,
                    advance = run.advance,
                    styleIndex = run.styleIndex,
                    isObject = run.isObject,
                    displayOverride = run.displayOverride,
                    scaleX = run.scaleX,
                )
            }
        }
        val shiftedXs = FloatArray(xs.size) { xs[it] + lineLeft }
        val lineRight = lineLeft + visualRight

        if (generatedHyphenAt >= 0) {
            val hyphen = measurer.hyphen(hyphenStyle)
            if (hyphenX + lineLeft + hyphen.inkRight + hyphen.padding > widthPx + 0.01f) {
                throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "hyphen ink overflow")
            }
        }
        if ((gaps != null || generatedHyphenAt >= 0) && lineRight > widthPx + 0.01f) {
            throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "line overflow")
        }

        val metrics = lineMetrics(runs)
        val naturalHeight = metrics.second - metrics.first
        val targetHeight = max(naturalHeight, lineHeightPx)
        if (!targetHeight.isFinite() || targetHeight <= 0f) {
            throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "lineHeight=$targetHeight")
        }
        val extraLeading = targetHeight - naturalHeight
        val topLeading = floor(extraLeading / 2f)
        val baseline = lineTop + topLeading - metrics.first
        val bottom = lineTop + targetHeight

        return EnglishLine(
            start = lineStart,
            end = lineEnd,
            visibleEnd = visibleEnd,
            top = lineTop.roundToInt(),
            bottom = bottom.roundToInt().coerceAtLeast(lineTop.roundToInt() + 1),
            baseline = baseline.roundToInt(),
            contentLeft = lineLeft,
            visualRight = lineRight,
            naturalSpace = picked.naturalSpace,
            spaceCount = picked.spaceCount,
            justified = justified,
            generatedHyphenAt = generatedHyphenAt,
            generatedHyphenEnd = generatedHyphenEnd,
            hyphenX = hyphenX + lineLeft,
            hyphenAdvance = hyphenAdvance,
            hyphenStyle = hyphenStyle,
            runs = shiftedRuns,
            clusterOffsets = offsets.toIntArray(),
            clusterXs = shiftedXs,
        )
    }

    private fun lineMetrics(runs: List<EnglishRun>): Pair<Float, Float> {
        val base = measurer.styles[measurer.baseStyleIndex]
        var ascent = base.ascent
        var descent = base.descent
        for (run in runs) {
            val style = measurer.styles[run.styleIndex.coerceIn(0, measurer.styles.size - 1)]
            ascent = min(ascent, style.ascent)
            descent = max(descent, style.descent)
            if (run.isObject) {
                val obj = inlineObjects.firstOrNull { it.range.start == run.start } ?: continue
                // LayoutObject.ascent 是基线以上的高度（正数）。
                ascent = min(ascent, -obj.ascent)
                descent = max(descent, obj.descent)
            }
        }
        return ascent to descent
    }

    private fun buildEmptyLine(
        index: Int,
        segment: EnglishSegment,
        contentLeft: Float,
        lineTop: Float,
    ): EnglishLine {
        val base = measurer.styles[measurer.baseStyleIndex]
        val naturalHeight = base.descent - base.ascent
        val targetHeight = max(naturalHeight, lineHeightPx)
        val extraLeading = targetHeight - naturalHeight
        val topLeading = floor(extraLeading / 2f)
        val baseline = lineTop + topLeading - base.ascent
        val bottom = lineTop + targetHeight
        return EnglishLine(
            start = segment.start,
            end = segment.end,
            visibleEnd = segment.start,
            top = lineTop.roundToInt(),
            bottom = bottom.roundToInt().coerceAtLeast(lineTop.roundToInt() + 1),
            baseline = baseline.roundToInt(),
            contentLeft = contentLeft,
            visualRight = contentLeft,
            naturalSpace = 0f,
            spaceCount = 0,
            justified = false,
            generatedHyphenAt = -1,
            generatedHyphenEnd = -1,
            hyphenX = contentLeft,
            hyphenAdvance = 0f,
            hyphenStyle = measurer.baseStyleIndex,
            runs = emptyList(),
            clusterOffsets = intArrayOf(segment.start, segment.end),
            clusterXs = floatArrayOf(contentLeft, contentLeft),
        )
    }

    private fun countOperation() {
        operations++
        if (operations > operationBudget) {
            throw EnglishFallbackSignal(EnglishFallbackReason.OPERATION_BUDGET_EXCEEDED, "ops=$operations")
        }
    }

    companion object {
        fun localeOf(tag: String?): Locale {
            val raw = tag?.trim().orEmpty()
            if (raw.isEmpty()) return Locale.US
            val normalized = raw.replace('_', '-')
            if (normalized.startsWith("en-gb", ignoreCase = true) ||
                normalized.equals("en-uk", ignoreCase = true)
            ) {
                return Locale.UK
            }
            return Locale.US
        }
    }
}
