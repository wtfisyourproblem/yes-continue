package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter

internal fun chapterIdentity(chapter: Chapter): String =
    chapter.remoteChapterId?.let { "id:$it" } ?: "pos:${chapter.index}"

internal fun outlineSignature(chapters: List<Chapter>): List<String> =
    chapters.map { "${chapterIdentity(it)}|${it.title}" }

internal data class OutlineMerge(
    val chapters: List<Chapter>,
    val currentChapter: Int,
    val added: Int,
    val removed: Int,
    val currentRemoved: Boolean,
)

internal fun mergeOutline(
    current: List<Chapter>,
    incoming: List<Chapter>,
    currentChapter: Int,
): OutlineMerge? {
    if (current.isEmpty() || incoming.isEmpty()) return null
    if (outlineSignature(current) == outlineSignature(incoming)) return null

    val oldByIdentity = HashMap<String, Chapter>(current.size * 2)
    current.forEach { if (!oldByIdentity.containsKey(chapterIdentity(it))) oldByIdentity[chapterIdentity(it)] = it }
    val incomingIdentities = incoming.map { chapterIdentity(it) }
    val added = incomingIdentities.count { it !in oldByIdentity }
    val removed = current.count { chapterIdentity(it) !in incomingIdentities.toSet() }

    val merged = incoming.mapIndexed { position, row ->
        val old = oldByIdentity[chapterIdentity(row)]
        if (old == null) {
            // 新章：正文留空，读者翻到时按需抓取（与「在线作品按章懒加载」同一条原则）。
            row.copy(index = position)
        } else {
            old.copy(
                index = position,
                title = row.title,
                remoteChapterId = row.remoteChapterId,
            )
        }
    }

    val currentIdentity = current.getOrNull(currentChapter)?.let(::chapterIdentity)
    val relocated = currentIdentity?.let { identity ->
        merged.indexOfFirst { chapterIdentity(it) == identity }.takeIf { it >= 0 }
    }
    val resolvedCurrent = relocated
        ?: (currentChapter - 1).coerceIn(0, merged.lastIndex)

    return OutlineMerge(
        chapters = merged,
        currentChapter = resolvedCurrent,
        added = added,
        removed = removed,
        currentRemoved = currentIdentity != null && relocated == null,
    )
}
