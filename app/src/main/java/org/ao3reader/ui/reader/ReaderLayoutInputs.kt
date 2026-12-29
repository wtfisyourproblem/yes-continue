package org.ao3reader.ui.reader

internal data class LayoutRange(val start: Int, val end: Int)
internal data class LayoutStyle(val fontSize: Float, val fontWeight: Int = 400, val italic: Boolean = false)
internal data class LayoutSpan(val range: LayoutRange, val style: LayoutStyle)
internal data class LayoutObject(val range: LayoutRange, val advance: Float, val ascent: Float, val descent: Float)

/** 两个阅读视图共用同一张样式表。词中链接的两端也必须切分绘制片段。 */
internal fun BuiltText.layoutSpans(fontSize: Float): List<LayoutSpan> {
    val edges = links.flatMap { listOf(it.from, it.to) }.toSortedSet()
    val result = ArrayList<LayoutSpan>(styles.size + edges.size)
    for (run in styles) {
        val style = LayoutStyle(fontSize * run.scale, if (run.weight == Weight.Bold) 700 else 400, run.italic)
        var start = run.start
        if (edges.isNotEmpty() && start < run.end) {
            for (end in edges.subSet(start + 1, run.end)) {
                result += LayoutSpan(LayoutRange(start, end), style)
                start = end
            }
        }
        if (start < run.end) result += LayoutSpan(LayoutRange(start, run.end), style)
    }
    return result
}
