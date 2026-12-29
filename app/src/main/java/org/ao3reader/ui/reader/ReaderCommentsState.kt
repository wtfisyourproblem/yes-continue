package org.ao3reader.ui.reader

import org.ao3reader.core.model.Ao3Comment
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPageStatus
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.ui.common.TranslateButtonState


enum class CommentView { CHAPTER, ALL }

data class CommentFeedState(
    val comments: List<Ao3Comment> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
    val loadedPages: Int = 0,
    val loading: Boolean = false,
    val autoLoading: Boolean = false,
    val status: CommentPageStatus? = null,
    val statusMessage: String? = null,
) {
    val allLoaded: Boolean get() = loadedPages >= totalPages
    val hasMore: Boolean get() = loadedPages < totalPages
}

data class CommentTranslation(
    val paragraphs: List<String>? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val showing: Boolean = true,
) {
    val hasResult: Boolean get() = paragraphs != null

    fun buttonState(): TranslateButtonState = TranslateButtonState(
        loading = loading,
        error = error,
        hasResult = hasResult,
        showing = showing,
    )
}

data class ReaderCommentsState(
    val open: Boolean = false,
    val signedIn: Boolean = false,
    val target: CommentPostTarget? = null,
    val targetLabel: String = "",
    val view: CommentView = CommentView.CHAPTER,
    val chapterViewAvailable: Boolean = false,
    val feed: CommentFeedState = CommentFeedState(),
    val chapterNameById: Map<String, String> = emptyMap(),
    val chapterIndexById: Map<String, Int> = emptyMap(),
    val composer: CommentComposer? = null,
    val pseudId: String? = null,
    val replyTo: Ao3Comment? = null,
    val draft: String = "",
    /** 正在提交：期间禁用提交按钮与关闭动作，保证迟到的失败一定被看见。 */
    val posting: Boolean = false,
    val issue: CommentIssue? = null,
    val notice: String? = null,
    val translations: Map<String, CommentTranslation> = emptyMap(),
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    val translationColor: TranslationTextColor = TranslationTextColor.GRAY,
) {
    val canCompose: Boolean get() = composer != null && !posting
}

data class CommentIssue(
    val kind: CommentIssueKind,
    val message: String,
    val action: CommentAction?,
)

enum class CommentAction { LOGIN, VERIFY, ADULT_CONFIRM, RETRY_LOAD, RETRY_POST, REFRESH }

enum class CommentIssueKind {
    NETWORK, LOGIN, VERIFICATION, ADULT_GATE, CLOSED, RESTRICTED, NOT_FOUND,
    UNAVAILABLE, TARGET_UNRESOLVED, REJECTED, UNCERTAIN, LOAD_FAILED,
}
