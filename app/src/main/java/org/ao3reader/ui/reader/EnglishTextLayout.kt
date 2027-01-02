package org.ao3reader.ui.reader

import android.graphics.Canvas
import org.ao3reader.core.model.ReaderBlockAlign
import kotlin.math.roundToInt

internal class EnglishTextLayout(
    override val text: String,
    internal val lines: List<EnglishLine>,
    private val offsetBase: Int = 0,
    private val alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    internal val mixed: Boolean = false,
) : ReaderTextLayout {

    override val lineCount: Int get() = lines.size

    override fun getLineStart(line: Int): Int = lines.getOrNull(line)?.start ?: text.length

    override fun getLineEnd(line: Int): Int = lines.getOrNull(line)?.end ?: text.length

    override fun getLineTop(line: Int): Int = lines.getOrNull(line)?.top ?: 0

    override fun getLineBottom(line: Int): Int = lines.getOrNull(line)?.bottom ?: 0

    override fun getLineBaseline(line: Int): Int = lines.getOrNull(line)?.baseline ?: 0

    override fun getLineLeft(line: Int): Float = lines.getOrNull(line)?.contentLeft ?: 0f

    override fun getLineWidth(line: Int): Float {
        val line = lines.getOrNull(line) ?: return 0f
        return (line.visualRight - line.contentLeft).coerceAtLeast(0f)
    }

    override fun getLineRight(line: Int): Float = lines.getOrNull(line)?.visualRight ?: 0f

    override fun getLineAlignment(line: Int): ReaderBlockAlign = alignment

    override fun visualWidthOf(line: Int): Float = getLineWidth(line)

    override fun getLineForVertical(y: Int): Int {
        if (lines.isEmpty()) return 0
        var lo = 0
        var hi = lines.lastIndex
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].top <= y) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    override fun getLineForOffset(offset: Int): Int {
        if (lines.isEmpty()) return -1
        val o = offset.coerceIn(0, text.length)
        if (o == text.length) return lines.lastIndex
        var lo = 0
        var hi = lines.lastIndex
        var idx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].start <= o) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        while (idx > 0 && lines[idx - 1].start == o && lines[idx - 1].end == o) idx--
        return idx
    }

    override fun getPrimaryHorizontal(offset: Int): Float {
        if (lines.isEmpty()) return 0f
        val line = getLineForOffset(offset.coerceIn(0, text.length)).coerceIn(0, lines.lastIndex)
        val row = lines[line]
        val offsets = row.clusterOffsets
        val xs = row.clusterXs
        if (offsets.isEmpty()) return row.contentLeft
        val o = offset.coerceIn(0, text.length)
        if (o <= offsets.first()) return xs.first()
        if (o >= offsets.last()) return xs.last()
        var lo = 0
        var hi = offsets.lastIndex
        var idx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (offsets[mid] <= o) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (offsets[idx] == o) return xs[idx]
        val next = (idx + 1).coerceAtMost(offsets.lastIndex)
        val span = offsets[next] - offsets[idx]
        if (span <= 0) return xs[next]
        val fraction = (o - offsets[idx]).toFloat() / span.toFloat()
        return xs[idx] + (xs[next] - xs[idx]) * fraction
    }

    override fun getOffsetForHorizontal(line: Int, x: Float): Int {
        val row = lines.getOrNull(line) ?: return 0
        if (x <= row.contentLeft) return row.start
        if (x >= row.visualRight) return row.visibleEnd.coerceAtLeast(row.start)
        if (row.generatedHyphenAt >= 0 && x >= row.hyphenX - EnglishLayoutTuning.WIDTH_EPSILON) {
            return row.generatedHyphenAt
        }
        val offsets = row.clusterOffsets
        val xs = row.clusterXs
        if (offsets.size < 2) return row.start
        var lo = 0
        var hi = xs.lastIndex
        var idx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] <= x) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx >= offsets.lastIndex) return offsets.last()
        val x0 = xs[idx]
        val x1 = xs[idx + 1]
        val a = offsets[idx]
        val b = offsets[idx + 1]
        if (x1 - x0 <= 0.0001f) return b
        val fraction = ((x - x0) / (x1 - x0)).coerceIn(0f, 1f)
        if (mixed) return if (fraction < 0.5f) a else b
        val delta = ((b - a) * fraction).roundToInt()
        return (a + delta).coerceIn(a, b)
    }

    override fun drawLines(canvas: Canvas, fromLine: Int, toLine: Int, painter: ClusterPainter) {
        if (lines.isEmpty()) return
        val lo = fromLine.coerceIn(0, lines.lastIndex)
        val hi = toLine.coerceIn(lo, lines.lastIndex)
        for (index in lo..hi) {
            val line = lines[index]
            for (run in line.runs) {
                val saved = if (run.scaleX != 1f) canvas.save() else null
                try {
                    if (saved != null) canvas.scale(run.scaleX, 1f, run.x, 0f)
                    val display = run.displayOverride
                    if (display == null) {
                        painter.draw(text, run.start, run.end, run.x, line.baseline.toFloat(), offsetBase + run.start)
                    } else {
                        painter.draw(display, 0, display.length, run.x, line.baseline.toFloat(), offsetBase + run.start)
                    }
                } finally {
                    if (saved != null) canvas.restoreToCount(saved)
                }
            }
            if (line.generatedHyphenAt >= 0) {
                val anchor = if (line.generatedHyphenAt == line.generatedHyphenEnd) {
                    (line.generatedHyphenAt - 1).coerceAtLeast(line.start)
                } else line.generatedHyphenAt
                painter.draw("-", 0, 1, line.hyphenX, line.baseline.toFloat(), offsetBase + anchor)
            }
        }
    }
}
