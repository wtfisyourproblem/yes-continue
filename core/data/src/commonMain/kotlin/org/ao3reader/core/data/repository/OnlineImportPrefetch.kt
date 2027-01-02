package org.ao3reader.core.data.repository

fun prefetchChapterIndexes(chapterCount: Int): List<Int> = when {
    chapterCount <= 0 -> emptyList()
    chapterCount == 1 -> listOf(0)
    else -> listOf(0, 1)
}
