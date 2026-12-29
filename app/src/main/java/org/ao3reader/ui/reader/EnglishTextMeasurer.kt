package org.ao3reader.ui.reader

import android.graphics.Typeface
import android.text.TextPaint

internal class EnglishTextMeasurer(
    private val text: String,
    basePaint: TextPaint,
    baseTypeface: Typeface,
    baseFontPx: Float,
    spans: List<LayoutSpan>,
    private val cancel: LayoutCancelToken? = null,
    private val face: ReaderFontFace? = null,
) {
    /** 样式 0 恒为基础正文；span 样式从 1 开始。 */
    val styles: MutableList<EnglishStyle> = ArrayList()

    private class SpanInfo(val start: Int, val end: Int, val styleIndex: Int)

    private val spanInfos: List<SpanInfo>
    private val boundaryOffsets: IntArray

    private val contextStarts: IntArray
    private val contextEnds: IntArray

    /** 一次排版任务内的区间宽度缓存：同一个词在切分、行表、字符簇定位里要量多次。 */
    private val advanceCache = HashMap<Long, Float>()

    val baseStyleIndex: Int = 0

    init {
        val base = cloneStyle(basePaint, baseTypeface, baseFontPx)
        styles += base

        val clipped = spans.mapNotNull { span ->
            val s = span.range.start.coerceIn(0, text.length)
            val e = span.range.end.coerceIn(0, text.length)
            if (s >= e) null else Triple(s, e, span.style)
        }.sortedWith(compareBy({ it.first }, { it.second }))

        val infos = ArrayList<SpanInfo>(clipped.size)
        val boundaries = sortedSetOf(0, text.length)
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        starts += 0
        ends += text.length
        for ((s, e, style) in clipped) {
            val size = style.fontSize.takeIf { it.isFinite() && it > 0f } ?: baseFontPx
            val index = styles.size
            styles += cloneStyle(basePaint, baseTypeface, size, style.fontWeight, style.italic)
            infos += SpanInfo(s, e, index)
            boundaries += s
            boundaries += e
            starts += s
            ends += e
        }
        spanInfos = infos
        boundaryOffsets = boundaries.toIntArray()
        contextStarts = starts.toIntArray()
        contextEnds = ends.toIntArray()
    }

    private fun cloneStyle(
        basePaint: TextPaint,
        baseTypeface: Typeface,
        sizePx: Float,
        weight: Int = 400,
        italic: Boolean = false,
    ): EnglishStyle {
        val paint = TextPaint(basePaint)
        paint.textSize = sizePx
        paint.typeface = face?.typeface(weight >= 700, italic)
            ?: readerTypeface(baseTypeface, weight >= 700, italic)
        paint.style = android.graphics.Paint.Style.FILL
        paint.strokeWidth = 0f
        val metrics = paint.fontMetrics
        return EnglishStyle(sizePx, paint, metrics.ascent, metrics.descent)
    }

    fun styleAt(offset: Int): Int {
        if (spanInfos.isEmpty()) return baseStyleIndex
        val o = offset.coerceIn(0, text.length)
        var lo = 0
        var hi = spanInfos.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (spanInfos[mid].start <= o) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        var i = found
        while (i >= 0) {
            val info = spanInfos[i]
            if (o < info.end) return info.styleIndex
            if (info.start < o) break
            i--
        }
        return baseStyleIndex
    }

    fun isStyleBoundary(offset: Int): Boolean =
        boundaryOffsets.binarySearch(offset).let { it >= 0 }

    fun contextRange(index: Int): IntRange {
        val i = index.coerceIn(0, contextStarts.lastIndex)
        return contextStarts[i]..contextEnds[i]
    }

    /** `[start, end)` 的自然宽度：按样式边界切成若干段，每段一次 `getRunAdvance`。 */
    fun advance(start: Int, end: Int): Float {
        val s = start.coerceIn(0, text.length)
        val e = end.coerceIn(s, text.length)
        if (s >= e) return 0f
        val key = (s.toLong() shl 32) or (e.toLong() and 0xFFFF_FFFFL)
        advanceCache[key]?.let { return it }
        var total = 0f
        var cursor = s
        while (cursor < e) {
            cancel?.checkpoint()
            val index = styleAt(cursor)
            val styleEnd = styleEndFor(cursor, e)
            val context = contextRange(index)
            total += runAdvance(styles[index].paint, cursor, styleEnd, context.first, context.last + 1)
            cursor = styleEnd.coerceAtLeast(cursor + 1)
        }
        advanceCache[key] = total
        return total
    }

    private fun styleEndFor(from: Int, hardEnd: Int): Int {
        // 样式只会在 boundaryOffsets 上的位置变化；取 from 之后的下一个边界即可。
        val found = boundaryOffsets.binarySearch(from)
        val nextIndex = if (found >= 0) found + 1 else -(found + 1)
        val next = if (nextIndex < boundaryOffsets.size) boundaryOffsets[nextIndex] else hardEnd
        return minOf(next, hardEnd).coerceAtLeast(from + 1)
    }
    private fun runAdvance(paint: TextPaint, start: Int, end: Int, ctxStart: Int, ctxEnd: Int): Float {
        if (start >= end) return 0f
        val cs = ctxStart.coerceIn(0, text.length)
        val ce = ctxEnd.coerceIn(start, text.length)
        try {
            val value = paint.getRunAdvance(
                text,
                start,
                end,
                cs,
                ce.coerceAtLeast(end),
                false,
                end,
            )
            if (value.isFinite() && value > 0f) return value
        } catch (_: Throwable) {
        }
        try {
            val value = paint.measureText(text, start, end)
            if (value.isFinite() && value > 0f) return value
        } catch (_: Throwable) {
        }
        return (end - start) * paint.textSize * 0.5f
    }

    fun fragmentAdvance(style: Int, start: Int, end: Int, offset: Int = end): Float {
        val paint = styles[style].paint
        val advance = paint.getRunAdvance(text, start, end, start, end, false, offset)
        if (advance.isFinite() && advance >= 0f) return advance
        throw EnglishFallbackSignal(EnglishFallbackReason.INVALID_METRICS, "advance=$advance")
    }

    fun spaceWidth(index: Int): Float {
        val paint = styles[index.coerceIn(0, styles.size - 1)].paint
        try {
            val w = paint.measureText(" ")
            if (w.isFinite() && w > 0f) return w
        } catch (_: Throwable) {
        }
        return paint.textSize * 0.25f
    }

    private val hyphens = HashMap<Int, HyphenMetrics>()

    fun hyphen(index: Int): HyphenMetrics =
        hyphens.getOrPut(index) { HyphenMetrics.measure(styles[index]) }
}
