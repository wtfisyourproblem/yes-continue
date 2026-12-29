package org.ao3reader.ui.reader

import android.graphics.Canvas
import android.graphics.Paint
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.parsing.SentenceSplitter

internal const val MARK_BASELINE_SHIFT = 0.55f

internal const val SELECTION_OVERLAY_DAY = 0x33801F2D
internal val SELECTION_OVERLAY_EINK = 0xFFDCDCDC.toInt()

internal data class MarkRun(
    val line: Int,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val baseline: Float,
)

/** 把「整章偏移区间」拆成逐行的矩形。 */
internal fun markRuns(
    layout: ReaderTextLayout,
    contentWidth: Int,
    descent: Float,
    from: Int,
    to: Int,
    lines: IntRange,
    strokePx: Float,
    line0Hint: Int = -1,
    line1Hint: Int = -1,
): List<MarkRun> {
    val end = to.coerceAtMost(layout.text.length)
    val line0 = if (line0Hint >= 0) line0Hint else layout.getLineForOffset(from)
    val line1 = if (line1Hint >= line0) {
        line1Hint
    } else {
        layout.getLineForOffset((end - 1).coerceAtLeast(from))
    }
    val firstDraw = maxOf(line0, lines.first)
    val lastDraw = minOf(line1, lines.last)
    if (lastDraw < firstDraw) return emptyList()

    val out = ArrayList<MarkRun>(lastDraw - firstDraw + 1)
    for (line in firstDraw..lastDraw) {
        val visual = layout.bidiRanges(line, from, end)
        if (visual != null) {
            val baseline = layout.getLineBaseline(line).toFloat()
            val y = baseline + descent * MARK_BASELINE_SHIFT
            for (part in visual) out += MarkRun(line, part.start, part.endInclusive, y, y + strokePx, baseline)
            continue
        }
        val left = if (line == line0) {
            layout.getPrimaryHorizontal(from)
        } else {
            layout.getPrimaryHorizontal(layout.getLineStart(line))
        }
        val special = layout.getLineAlignment(line) != org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
        val right = when {
            line == line1 -> layout.selectionEndXOnLine(end, line)
            special -> layout.getLineRight(line)
            else -> contentWidth.toFloat()
        }
        val baseline = layout.getLineBaseline(line).toFloat()
        val y = baseline + descent * MARK_BASELINE_SHIFT
        out += MarkRun(line, left, right, y, y + strokePx, baseline)
    }
    return out
}

internal class MarkPainter(private val paint: Paint, private val tickWidth: Float) {

    fun draw(
        canvas: Canvas,
        layout: ReaderTextLayout,
        contentWidth: Int,
        descent: Float,
        lines: IntRange,
        from: Int,
        to: Int,
        strokePx: Float,
        tickStart: Boolean = false,
        tickEnd: Boolean = false,
        line0Hint: Int = -1,
        line1Hint: Int = -1,
    ) {
        if (to <= from) return
        if (from >= layout.text.length) return
        val end = to.coerceAtMost(layout.text.length)
        val line0 = if (line0Hint >= 0) line0Hint else layout.getLineForOffset(from)
        val line1 = if (line1Hint >= line0) {
            line1Hint
        } else {
            layout.getLineForOffset((end - 1).coerceAtLeast(from))
        }
        if (line1 < lines.first || line0 > lines.last) return

        val runs = markRuns(
            layout = layout,
            contentWidth = contentWidth,
            descent = descent,
            from = from,
            to = end,
            lines = lines,
            strokePx = strokePx,
            line0Hint = line0,
            line1Hint = line1,
        )
        runs.forEach { run ->
            if (run.right > run.left) {
                canvas.drawRect(run.left, run.top, run.right, run.bottom, paint)
            }
        }
        if (!tickStart && !tickEnd) return

        val first = runs.firstOrNull()
        if (tickStart && first != null && first.line == line0) {
            val startX = layout.getPrimaryHorizontal(from)
            canvas.drawRect(
                startX - tickWidth / 2,
                first.baseline,
                startX + tickWidth / 2,
                first.bottom,
                paint,
            )
        }
        val last = runs.lastOrNull()
        if (tickEnd && last != null && last.line == line1) {
            val endX = layout.selectionEndXOnLine(end, line1)
            canvas.drawRect(
                endX - tickWidth / 2,
                last.baseline,
                endX + tickWidth / 2,
                last.bottom,
                paint,
            )
        }
    }
}

/** 触点偏移 → 长按取句的选区。 */
internal fun sentenceSelectionAt(
    ranges: List<IntRange>,
    paragraphs: List<String>,
    offset: Int,
): ReaderSelection? {
    var index = ranges.indexOfLast { offset >= it.first }
    if (index < 0) return null
    if (offset > ranges[index].last + 1) {
        val next = ranges.getOrNull(index + 1) ?: return null
        if (offset < next.first - 2) return null
        index += 1
    }
    val original = ranges[index]
    val total = original.last - original.first + 1
    if (total <= 0) return null
    val paragraph = paragraphs.getOrNull(index).orEmpty()
    if (paragraph.isEmpty()) return null
    val local = (offset - original.first).coerceIn(0, paragraph.length - 1)
    val sentence = SentenceSplitter.sentenceRangeAt(paragraph, local)
    if (sentence.length <= 0) return null
    val quote = paragraph.substring(sentence.start, sentence.endExclusive)
    if (quote.isBlank()) return null
    // 选区偏移量的是屏幕上这段字：把它的字数一并带上，落库时才知道该按哪个长度换算。
    return ReaderSelection.single(index, sentence.start, sentence.endExclusive, quote, paragraph.length)
}

internal fun layeredSelectionAt(
    ranges: List<IntRange>,
    paragraphs: List<String>,
    offset: Int,
    text: CharSequence,
    contentSpans: List<ReaderContentSpan>,
    profile: String,
): ReaderSelection? {
    val span = contentSpans.lastOrNull { it.translated && offset >= it.start && offset < it.end }
    if (span != null) {
        val paragraph = contentKeyParagraph(span.key) ?: return null
        val translated = text.subSequence(span.start, span.end).toString().trim()
        if (translated.isEmpty()) return null
        val local = (offset - span.start).coerceIn(0, translated.length - 1)
        val sentence = SentenceSplitter.sentenceRangeAt(translated, local)
        if (sentence.length <= 0) return null
        val quote = translated.substring(sentence.start, sentence.endExclusive)
        if (quote.isBlank()) return null
        return ReaderSelection.single(
            paragraphIndex = paragraph,
            startOffset = sentence.start,
            endOffset = sentence.endExclusive,
            quote = quote,
            displayLength = translated.length,
            layer = HighlightAnchorLayer.TRANSLATION,
            translationKey = span.key,
            translationProfile = profile,
        )
    }
    return sentenceSelectionAt(ranges, paragraphs, offset)
}

internal fun highlightIdAt(marks: List<ResolvedMark>, offset: Int, selected: Long? = null): Long? {
    val hits = marks.filter { it.id != null && offset >= it.from && offset < it.to }
        .sortedBy { it.to - it.from }.mapNotNull { it.id }.distinct()
    if (selected == null) return hits.firstOrNull()
    val index = hits.indexOf(selected)
    if (index < 0 || hits.size < 2) return null
    return hits[(index + 1) % hits.size]
}

internal data class OverlayRun(
    val line: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal fun selectionOverlayRuns(
    layout: ReaderTextLayout,
    contentWidth: Int,
    from: Int,
    to: Int,
    lines: IntRange,
    padX: Float,
    padY: Float = 0f,
): List<OverlayRun> {
    if (to <= from || contentWidth <= 0 || layout.text.isEmpty()) return emptyList()
    val end = to.coerceAtMost(layout.text.length)
    if (from < 0 || from >= end) return emptyList()
    val line0 = layout.getLineForOffset(from)
    val line1 = layout.getLineForOffset((end - 1).coerceAtLeast(from))
    val first = maxOf(line0, lines.first)
    val last = minOf(line1, lines.last)
    if (last < first) return emptyList()
    val out = ArrayList<OverlayRun>(last - first + 1)
    for (line in first..last) {
        val visual = layout.bidiRanges(line, from, end)
        if (visual != null) {
            val top = layout.getLineTop(line) + padY
            val bottom = layout.getLineBottom(line) - padY
            if (bottom > top) for (part in visual) {
                out += OverlayRun(line, (part.start - padX).coerceAtLeast(0f), top,
                    (part.endInclusive + padX).coerceAtMost(contentWidth.toFloat()), bottom)
            }
            continue
        }
        val left = if (line == line0) {
            layout.getPrimaryHorizontal(from)
        } else {
            layout.getPrimaryHorizontal(layout.getLineStart(line))
        }
        val special = layout.getLineAlignment(line) != org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
        val right = when {
            line == line1 -> layout.selectionEndXOnLine(end, line)
            special -> layout.getLineRight(line)
            else -> contentWidth.toFloat()
        }
        if (right <= left) continue
        val top = layout.getLineTop(line).toFloat() + padY
        val bottom = layout.getLineBottom(line).toFloat() - padY
        if (bottom <= top) continue
        out += OverlayRun(
            line = line,
            left = (left - padX).coerceAtLeast(0f),
            top = top,
            right = (right + padX).coerceAtMost(contentWidth.toFloat()),
            bottom = bottom,
        )
    }
    return out
}

internal fun selectionOverlapsSaved(
    selection: ReaderSelection,
    bodyIndex: BodySelectionIndex,
    marks: List<ResolvedMark>,
): Boolean {
    val saved = marks.filter { it.id != null }
    if (saved.isEmpty()) return false
    return selection.segments.any { segment ->
        val range = bodyIndex.range(segment) ?: return@any false
        saved.any { mark -> range.from < mark.to && mark.from < range.to }
    }
}
