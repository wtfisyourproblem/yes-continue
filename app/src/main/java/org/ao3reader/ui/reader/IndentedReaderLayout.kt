package org.ao3reader.ui.reader

import android.graphics.Canvas

/** Keeps every business offset in source coordinates, including copy, highlights and progress. */
internal class IndentedReaderLayout(
    override val text: String,
    private val display: ReaderTextLayout,
    private val map: DisplayOffsetMap,
    /** [display] 构造时传入的整章偏移 offsetBase。 */
    private val offsetBase: Int = 0,
) : ReaderTextLayout {
    override val lineCount get() = display.lineCount
    override fun getLineStart(line: Int) = map.toSource(display.getLineStart(line))
    override fun getLineEnd(line: Int) = map.toSource(display.getLineEnd(line))
    override fun getLineTop(line: Int) = display.getLineTop(line)
    override fun getLineBottom(line: Int) = display.getLineBottom(line)
    override fun getLineBaseline(line: Int) = display.getLineBaseline(line)
    override fun getLineLeft(line: Int) = display.getLineLeft(line)
    override fun getLineWidth(line: Int) = display.getLineWidth(line)
    override fun getLineRight(line: Int) = display.getLineRight(line)
    override fun getLineAlignment(line: Int) = display.getLineAlignment(line)
    override fun getLineForVertical(y: Int) = display.getLineForVertical(y)
    override fun getLineForOffset(offset: Int) = display.getLineForOffset(map.toDisplay(offset))
    override fun isRtlAt(offset: Int) = display.isRtlAt(map.toDisplay(offset))
    override fun bidiRanges(line: Int, from: Int, to: Int) =
        display.bidiRanges(line, map.toDisplay(from), map.toDisplayBoundary(to))
    override fun getPrimaryHorizontal(offset: Int) = display.getPrimaryHorizontal(map.toDisplay(offset))
    override fun getOffsetForHorizontal(line: Int, x: Float) = map.toSource(display.getOffsetForHorizontal(line, x))
    override fun visualWidthOf(line: Int) = display.visualWidthOf(line)
    override fun drawLines(canvas: Canvas, fromLine: Int, toLine: Int, painter: ClusterPainter) {
        display.drawLines(canvas, fromLine, toLine) { value, start, end, x, y, offset ->
            painter.draw(value, start, end, x, y, sourceOffsetOf(offset - offsetBase, offsetBase))
        }
    }

    /** 簇坐标 → 整章原文坐标。 */
    internal fun sourceOffsetOf(clusterStart: Int, base: Int): Int =
        map.toSource(base + clusterStart - offsetBase) + offsetBase
}
