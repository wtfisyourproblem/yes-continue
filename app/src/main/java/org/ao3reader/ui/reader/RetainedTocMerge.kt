package org.ao3reader.ui.reader

import org.ao3reader.core.data.db.DetachedChapterTocRow
import org.ao3reader.core.model.Chapter

internal sealed interface TocRow {
    val key: String

    data class Normal(val chapterIndex: Int, val chapter: Chapter) : TocRow {
        override val key: String = "n:$chapterIndex"
    }

    data class Retained(
        val entry: DetachedChapterTocRow,
        val restored: Boolean = false,
    ) : TocRow {
        override val key: String = "r:${entry.workId}:${entry.detachedIndex}"
        val readable: Boolean get() = entry.hasBody && !entry.jumpDisabled
    }

    data class Group(val label: String) : TocRow {
        override val key: String = "g:$label"
    }
}

internal data class RetainedTocList(
    val rows: List<TocRow>,
    val currentRow: Int,
)

internal fun mergeTocRows(
    chapters: List<Chapter>,
    retained: List<DetachedChapterTocRow>,
    currentChapter: Int,
): RetainedTocList {
    val rows = ArrayList<TocRow>(chapters.size + retained.size)
    chapters.forEachIndexed { index, chapter -> rows += TocRow.Normal(index, chapter) }

    val liveRemoteIds = chapters.mapNotNull { it.remoteChapterId?.takeIf(String::isNotBlank) }.toSet()
    val stableRetained = retained
        .distinctBy { it.detachedIndex }
        .sortedWith(
            compareBy<DetachedChapterTocRow> { it.originalOrder < 0 }
                .thenBy { it.originalOrder.coerceAtLeast(0) }
                .thenBy { it.detachedAt }
                .thenBy { it.detachedIndex },
        )

    val unknown = ArrayList<DetachedChapterTocRow>()
    stableRetained.forEach { entry ->
        if (entry.originalOrder < 0) {
            unknown += entry
            return@forEach
        }
        val insertAt = entry.originalOrder.coerceIn(0, rows.size)
        rows.add(
            insertAt,
            TocRow.Retained(
                entry = entry,
                restored = entry.remoteChapterId?.let { it in liveRemoteIds } == true,
            ),
        )
    }
    if (unknown.isNotEmpty()) {
        rows += TocRow.Group("原位置不明")
        unknown.forEach { entry ->
            rows += TocRow.Retained(
                entry = entry,
                restored = entry.remoteChapterId?.let { it in liveRemoteIds } == true,
            )
        }
    }

    val currentRow = rows.indexOfFirst { row -> row is TocRow.Normal && row.chapterIndex == currentChapter }
    return RetainedTocList(rows = rows, currentRow = currentRow)
}

internal fun TocRow.Retained.displayTitle(): String = with(entry) {
    val base = title.trim().ifEmpty { "未命名章节" }
    if (originalOrder >= 0) "原第 ${originalOrder + 1} 章  $base" else base
}

internal fun TocRow.Retained.statusText(): String = with(entry) {
    val unknownSource = originalOrder < 0 && remoteChapterId == null && detachedAt == 0L
    when {
        unknownSource -> "本地保留的旧版章节 · ${if (readable) "本地可读" else "无本地正文"}"
        restored -> "旧版曾被作者删除 · ${if (readable) "本地保留" else "无本地正文"}"
        jumpDisabled -> "本章已被作者删除 · 正文已清理"
        !hasBody -> "本章已被作者删除 · 无本地正文"
        else -> "本章已被作者删除 · 本地可读"
    }
}
