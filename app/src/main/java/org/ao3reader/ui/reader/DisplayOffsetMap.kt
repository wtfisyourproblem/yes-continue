package org.ao3reader.ui.reader

/** Sparse mapping: two display spaces per insertion, O(breaks) storage and O(log breaks) lookup. */
internal class DisplayOffsetMap(positions: List<Int>) {
    val insertions: IntArray = positions.distinct().sorted().toIntArray()
    /** Maps only real source characters, leaving inserted whitespace outside style ranges. */
    fun segments(start: Int, end: Int): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var lo = 0; var hi = insertions.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (insertions[mid] <= start) lo = mid + 1 else hi = mid }
        var cursor = start
        var i = lo
        while (i < insertions.size && insertions[i] <= end) {
            val at = insertions[i]
            val a = toDisplay(cursor); val b = at + i * 2
            if (a < b) result += a until b
            cursor = at; i++
        }
        val a = toDisplay(cursor); val b = toDisplay(end)
        if (cursor < end && a < b) result += a until b
        return result
    }
    fun toDisplay(source: Int): Int {
        var lo = 0; var hi = insertions.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (insertions[mid] <= source) lo = mid + 1 else hi = mid }
        return source + lo * 2
    }
    fun toSource(display: Int): Int {
        var lo = 0; var hi = insertions.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (insertions[mid] + mid * 2 <= display) lo = mid + 1 else hi = mid }
        if (lo == 0) return display
        val i = lo - 1
        val start = insertions[i] + i * 2
        return if (display < start + 2) insertions[i] else display - lo * 2
    }
    /** Block edges precede inserted whitespace; source character positions follow it. */
    fun toDisplayBoundary(source: Int): Int {
        var lo = 0; var hi = insertions.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (insertions[mid] < source) lo = mid + 1 else hi = mid }
        return source + lo * 2
    }
}
