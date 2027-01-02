package org.ao3reader.core.data.db

import androidx.room.Embedded

data class WorkWithProgress(
    @Embedded val work: WorkEntity,
    val progressChapter: Int?,
    val progressTotal: Int?,
    val currentVersionRead: Boolean? = null,
)

data class RemoteProgressRow(
    val remoteId: String?,
    val chapterIndex: Int,
    val total: Int,
    val currentVersionRead: Boolean? = null,
)

data class WorkRemoteStats(
    val remoteId: String,
    val remoteUpdatedAt: String?,
    val wordCount: Int,
    val kudos: Int?,
    val hits: Int?,
    val summary: String,
)

data class ReadingDayRow(val day: String, val seconds: Int)

data class ReadingBucketRow(
    val bucket: String,
    val seconds: Int,
    val works: Int,
)

data class ReadingWorkTagsRow(
    val workId: Long,
    val seconds: Int,
    val author: String,
    val language: String,
    val fandomsJson: String,
    val relationshipsJson: String,
    val additionalTagsJson: String,
    val uncategorizedTagsJson: String,
)

data class WorkSnapshotRow(val title: String, val author: String)

data class TopReadWorkRow(
    val workId: Long,
    val title: String,
    val author: String,
    val seconds: Int,
    val workExists: Boolean,
)

data class FinishedSummaryRow(
    val total: Int,
    val thisYear: Int,
    val thisMonth: Int,
    val totalWords: Long,
)

data class FinishedWorkRow(
    val id: Long,
    val title: String,
    val author: String,
    val finishedAt: Long,
    val wordCount: Int,
)

data class NoteBookSummaryRow(
    val workId: Long,
    val title: String,
    val author: String,
    val noteCount: Int,
    val chapterCount: Int,
    val lastEditedAt: Long,
)

data class NoteChapterMove(val noteId: Long, val chapterIndex: Int)

/** 章内图片的章号迁移：图片行按 chapter_order 存，章节换位时必须跟着搬。 */
data class ChapterOrderMove(val from: Int, val to: Int)

data class DetachedChapterSeed(
    val oldIndex: Int,
    val title: String,
    val remoteChapterId: String? = null,
    val body: String = "",
    val notes: String = "",
    val endNotes: String = "",
    val afterword: String = "",
    val formattingData: String = "",
    val audioData: String = "",
    val chapterSummary: String? = null,
    val contentHash: Int = 0,
    val sourceCacheFile: String? = null,
)

data class DetachedChapterTocRow(
    val workId: Long,
    val detachedIndex: Int,
    val title: String,
    val remoteChapterId: String?,
    val originalOrder: Int,
    val detachedAt: Long,
    val retainedAt: Long,
    val jumpDisabled: Boolean,
    val hasBody: Boolean,
)

data class ChapterAnchorUpdate(
    val noteId: Long,
    val paragraphIndex: Int,
    val startOffset: Int,
    val endParagraphIndex: Int?,
    val endOffset: Int,
)


/** 画像原料的一行：只读需要的列，避免把每本书的正文/摘要整表拉进内存。 */
data class RecommendBehaviorRow(
    val includeLibrary: Boolean = true,
    val language: String = "",
    val author: String = "",
    val fandomsJson: String = "[]",
    val relationshipsJson: String = "[]",
    val charactersJson: String = "[]",
    val additionalTagsJson: String = "[]",
    val kudosGiven: Boolean = false,
    val markedForLater: Boolean = false,
    val lastReadAt: Long? = null,
    val finishedAt: Long? = null,
)

data class TasteLibraryFingerprint(
    val workCount: Int = 0,
    val idSum: Long = 0,
    val kudosIdSum: Long = 0,
    val laterIdSum: Long = 0,
    val readIdSum: Long = 0,
    val finishedIdSum: Long = 0,
)

data class TasteSearchFingerprint(
    val searchCount: Int = 0,
    val searchMaxId: Long = 0,
)

data class UnshelvedWorkRow(
    val id: Long,
    val title: String,
    val kudosGiven: Boolean = false,
    val chapterCount: Int = 0,
    val noteCount: Int = 0,
) {
    val hasKudos: Boolean get() = kudosGiven
}

data class CachedWorkRow(
    val id: Long,
    val title: String,
    val cacheChapters: Int = 0,
    val totalChapters: Int = 0,
)

data class WorkProgressRow(
    val workId: Long,
    val publishedChapters: Int = 0,
    val bodyChapters: Int = 0,
    val translatedChapters: Int = 0,
)

data class ShadowSnapshotWrite(
    val workId: Long = 0L,
    val inShelf: Boolean = false,
    val needsMerge: Boolean = false,
)
