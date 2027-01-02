package org.ao3reader.core.model

/** 以字形底部是否落在内容区内决定行归属，[bottomGuardPx] 为抗锯齿预留空间。 */
object PageBreaker {
    fun pageStarts(
        lineTops: IntArray,
        lineBottoms: IntArray,
        contentHeight: Int,
        bottomGuardPx: Int = 0,
    ): IntArray {
        if (lineTops.isEmpty()) return IntArray(0)
        require(lineTops.size == lineBottoms.size) { "line metric arrays must have the same size" }
        val height = (contentHeight - bottomGuardPx.coerceAtLeast(0)).coerceAtLeast(1)
        val starts = mutableListOf(0)
        var pageStart = 0
        while (pageStart < lineTops.size) {
            val pageTop = lineTops[pageStart]
            var next = pageStart + 1
            while (next < lineTops.size && lineBottoms[next] - pageTop <= height) {
                next++
            }
            if (next >= lineTops.size) break
            starts += next
            pageStart = next
        }
        return starts.toIntArray()
    }
}
