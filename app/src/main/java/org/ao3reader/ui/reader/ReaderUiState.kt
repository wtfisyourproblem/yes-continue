package org.ao3reader.ui.reader

import org.ao3reader.core.model.BookCharsIndex
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.RetainedChapter
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.Work

data class ParagraphTranslation(
    val loading: Boolean = false,
    val text: String? = null,
    val error: String? = null,
)

sealed interface FinishNotice {
    /** 完结作品读完：ordinal = 含当前这本的累计读完数。 */
    data class Finished(val ordinal: Int) : FinishNotice

    data object CaughtUp : FinishNotice
    data class LocalEnd(val pendingContent: Boolean) : FinishNotice
    data class Missing(val gaps: org.ao3reader.core.data.repository.ReaderCompletion.Missing) : FinishNotice
    data object Reload : FinishNotice
    data class Problem(val message: String) : FinishNotice
}

data class ReaderUiState(
    val readingVersion: Long? = null,
    val work: Work? = null,
    val chapters: List<Chapter> = emptyList(),
    val currentChapter: Int = 0,
    val startParagraph: Int = 0,
    val startOffset: Int = 0,
    val destination: ReaderDestination = ReaderDestination.ChapterStart,
    val pendingNavigation: ReaderNavigationRequest? = null,
    val jumpToken: Int = 0,
    val settings: ReaderSettings = ReaderSettings(),
    val translationSettings: TranslationSettings = TranslationSettings(),
    val notes: List<ReaderNote> = emptyList(),
    val detachedTitles: Map<Int, String> = emptyMap(),
    val bookChars: BookCharsIndex = BookCharsIndex.EMPTY,
    val chapterLoading: Boolean = false,
    val chapterError: String? = null,
    val chapterErrorTitle: String? = null,
    /** [chapterError] 是否应该给「重试」。 */
    val chapterErrorRetryable: Boolean = true,
    val images: Map<Int, ChapterImage> = emptyMap(),
    val imageVersion: Int = 0,
    val adultConsentUrl: String? = null,
    val loginRequired: Boolean = false,
    val challengeRequired: Boolean = false,
    val openRetryable: Boolean = false,
    val loading: Boolean = true,
    val error: String? = null,
    val updateAvailable: Boolean = false,
    val updateReview: org.ao3reader.core.model.UpdateCheck? = null,
    val retainedReader: RetainedReaderUiState? = null,
    val updateBusy: Boolean = false,
    val finishNotice: FinishNotice? = null,
)

data class RetainedReaderUiState(
    val workId: Long,
    val detachedIndex: Int,
    val requestId: Long,
    val origin: Origin,
    val chapter: RetainedChapter? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val paragraphIndex: Int = -1,
    val startOffset: Int = -1,
) {
    enum class Origin { TOC, NOTES }
}

internal fun RetainedReaderUiState?.accepts(requestId: Long, detachedIndex: Int): Boolean =
    this != null && this.requestId == requestId && this.detachedIndex == detachedIndex

/**
 * 注释类 section（摘要/章前注/章末注/后记）里图片的映射 key：负数编码，与正文段下标（≥0）共用
 * 同一张 [ReaderUiState.images] 表。编码刻意远离 `-1`——正文翻译上下文会计算「首段-1」。
 * [prefix] 取渲染端 appendSectionParagraphs 的段落前缀（summary / note / endnote / afterword）。
 */
internal fun sectionImageKey(prefix: String, index: Int): Int {
    val section = when (prefix) {
        "summary" -> 0
        "note" -> 1
        "endnote" -> 2
        "afterword" -> 3
        else -> 4
    }
    return -10_000 * (section + 1) - index.coerceAtLeast(0)
}

internal fun ReaderUiState.consumeNavigation(requestId: Long, chapterIndex: Int): ReaderUiState {
    val pending = pendingNavigation
    return if (
        pending == null ||
        pending.id != requestId ||
        pending.chapterIndex != chapterIndex ||
        currentChapter != chapterIndex
    ) {
        this
    } else {
        copy(
            pendingNavigation = null,
            destination = ReaderDestination.ChapterStart,
        )
    }
}

data class ReaderSectionProgress(val chapterIndex: Int, val ready: Int, val total: Int)

internal data class ReaderChapterContext(
    val index: Int,
    val chapters: List<Chapter>,
    val work: Work?,
    val translationSettings: TranslationSettings,
)

/** 最近一次上报的阅读位置；目录编号平移时用它把读者放回同一句。 */
internal data class ReaderSavedPosition(val chapter: Int, val paragraph: Int, val offset: Int)

