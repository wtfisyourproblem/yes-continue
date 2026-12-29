package org.ao3reader.core.model

class BookCharsIndex private constructor(
    private val chars: IntArray,
    private val starts: IntArray,
    val total: Int,
) {
    val isEmpty: Boolean get() = total <= 0 || chars.isEmpty()

    val chapterCount: Int get() = chars.size

    fun charCountOf(chapter: Int): Int = chars.getOrElse(chapter) { 0 }

    fun startOf(chapter: Int): Int = starts.getOrElse(chapter) { total }

    fun chapterAt(charPos: Int): Int {
        if (chars.isEmpty()) return 0
        val pos = charPos.coerceIn(0, (total - 1).coerceAtLeast(0))
        var low = 0
        var high = chars.lastIndex
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (starts[mid] <= pos) low = mid else high = mid - 1
        }
        return low
    }

    fun fractionAt(chapter: Int, offsetInChapter: Int): Float {
        if (total <= 0) return 0f
        val safeChapter = chapter.coerceIn(0, (chars.size - 1).coerceAtLeast(0))
        val base = startOf(safeChapter)
        val span = charCountOf(safeChapter).coerceAtLeast(1)
        val within = offsetInChapter.coerceIn(0, span)
        return ((base + within).toFloat() / total).coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_CHAPTER_CHARS = 500

        val EMPTY = BookCharsIndex(IntArray(0), IntArray(1), 0)

        fun of(raw: List<Int>, chapterCount: Int): BookCharsIndex {
            val size = if (chapterCount > 0) chapterCount else raw.size
            if (size <= 0) return EMPTY
            val known = raw.asSequence().filter { it > 0 }.sorted().toList()
            val typical = if (known.isEmpty()) {
                MIN_CHAPTER_CHARS
            } else {
                known[known.size / 2].coerceAtLeast(MIN_CHAPTER_CHARS)
            }
            val chars = IntArray(size) { i -> raw.getOrNull(i)?.takeIf { it > 0 } ?: typical }
            val starts = IntArray(size + 1)
            var acc = 0
            for (i in 0 until size) {
                starts[i] = acc
                acc += chars[i]
            }
            starts[size] = acc
            return BookCharsIndex(chars, starts, acc)
        }
    }
}
