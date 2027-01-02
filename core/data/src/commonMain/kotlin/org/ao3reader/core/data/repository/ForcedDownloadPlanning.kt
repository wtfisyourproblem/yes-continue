package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.RemoteChapterRef
import org.ao3reader.core.model.RemoteWorkSnapshot
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.parsing.ao3ChapterTitleKey

internal data class ForcedDownloadPlan(
    val target: RemoteWorkSnapshot,
    val plan: SyncPlan,
    val chapters: List<ParsedChapter>,
    val diff: WorkUpdateDiff,
)

/** Called with the work write lock held, using the latest local rows. */
internal fun planForcedDownload(
    work: WorkEntity,
    oldRows: List<ChapterEntity>,
    observed: RemoteWorkSnapshot,
    book: ParsedBook,
): ForcedDownloadPlan {
    fun reject(message: String): Nothing = throw CachedWorkService.CommitRejectedException(message, false)
    val parsed = book.chapters.sortedBy { it.index }
    if (parsed.isEmpty()) reject("下载文件没有可用章节，已保留旧版。")
    if (book.publishedChapters != null && book.publishedChapters != parsed.size) {
        reject("下载文件声明 ${book.publishedChapters} 章，但只解析到 ${parsed.size} 章，已保留旧版。")
    }
    val sourceId = book.sourceUrl?.let { Regex("/works/(\\d+)").find(it)?.groupValues?.get(1) }
    if (sourceId != null && sourceId != work.remoteId) reject("下载文件属于其他作品，已保留旧版。")
    if (parsed.any { it.body.isBlank() || it.body.trim() == observed.summary.trim() }) {
        reject("下载文件存在空章或只有简介，已保留旧版。")
    }
    val observedByTitle = observed.chapters.withIndex().groupBy { ao3ChapterTitleKey(it.value.title, it.index) }
    val parsedKeys = parsed.mapIndexed { i, chapter -> ao3ChapterTitleKey(chapter.title, i) }
    val counts = parsedKeys.groupingBy { it }.eachCount()
    val candidates = parsed.mapIndexed { i, chapter ->
        val key = parsedKeys[i]
        val matched = observedByTitle[key]?.singleOrNull()?.value
        // A unique matching title can recover identity; position alone cannot.
        chapter.copy(index = i, remoteChapterId = chapter.remoteChapterId?.takeIf { it.isNotBlank() }
            ?: matched?.remoteChapterId?.takeIf { key.isNotBlank() && key != "chapter${i + 1}" && counts[key] == 1 })
    }
    val idCounts = candidates.mapNotNull { it.remoteChapterId }.groupingBy { it }.eachCount()
    val chapters = candidates.map { chapter ->
        chapter.copy(remoteChapterId = chapter.remoteChapterId?.takeIf { idCounts[it] == 1 })
    }
    val target = observed.copy(
        chapters = chapters.map { RemoteChapterRef(it.remoteChapterId, it.title) },
        publishedChapters = chapters.size,
        totalChapters = (book.chapterCount ?: observed.totalChapters)?.takeIf { it >= chapters.size },
        wordCount = book.wordCount,
        completion = book.completion.takeUnless { it == org.ao3reader.core.model.WorkCompletion.UNKNOWN } ?: observed.completion,
    )
    val diff = computeWorkUpdateDiff(work, oldRows, target).withBodyEvidence(oldRows, chapters)
    val base = planSync(work, oldRows, target.toOutline())
    val plan = if (diff.identityUncertain) {
        // No positional compatibility guesses when a whole replacement has uncertain identities.
        base.copy(
            chapters = chapters.map { ChapterEntity(work.id, it.index, it.title, "", remoteChapterId = it.remoteChapterId) },
            structureChanged = true,
            noteMoves = emptyList(),
            removedChapters = oldRows.map { it.orderIndex },
            droppedChapters = emptyList(),
        )
    } else base
    return ForcedDownloadPlan(target, plan, chapters, diff)
}
