package org.ao3reader.core.model

enum class CommentTargetType { WORK, CHAPTER }

enum class CommentScope { WORK, CHAPTER }

data class CommentChapterRef(
    val chapterId: String? = null,
    val label: String? = null,
    /** 从 label 解析出的序号（1 起）。 */
    val position: Int? = null,
)

sealed interface CommentPostTarget {
    data class Chapter(val chapterId: String, val localIndex: Int) : CommentPostTarget
    data object Work : CommentPostTarget
}

data class CommentParagraph(
    val text: String,
    val quote: Boolean = false,
    val spans: List<CommentSpan> = emptyList(),
)

/** [CommentParagraph.text] 内的一段行内样式区间（UTF-16 偏移，与 Compose AnnotatedString 一致）。 */
data class CommentSpan(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val href: String? = null,
)

data class Ao3Comment(
    val id: String,
    val author: String,
    val date: String,
    val paragraphs: List<CommentParagraph>,
    val depth: Int = 0,
    val parentId: String? = null,
    val canReply: Boolean = false,
    /** 作者主页；游客评论为 null。 */
    val authorUrl: String? = null,
    val guest: Boolean = false,
    val edited: String? = null,
    /** 章节归属；null = 作品级评论（或 1/1 单章作品的章节评论，按产品规则并入作品）。 */
    val chapter: CommentChapterRef? = null,
) {
    val plainText: String
        get() = paragraphs.joinToString("\n\n") { it.text }

    val scope: CommentScope
        get() = if (chapter != null) CommentScope.CHAPTER else CommentScope.WORK
}

data class CommentPseud(val id: String, val name: String)

enum class CommentPageStatus {
    OPEN,

    COMMENTS_CLOSED,

    /** 需要登录才能查看或评论（登录墙 / 会话失效）。 */
    LOGIN_REQUIRED,

    RESTRICTED,

    VERIFICATION_REQUIRED,

    UNAVAILABLE,
}

data class CommentComposer(
    val target: CommentPostTarget,
    val pseuds: List<CommentPseud> = emptyList(),
    val defaultPseudId: String? = null,
    val guestForm: Boolean = false,
)

data class CommentThread(
    val comments: List<Ao3Comment> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
    val status: CommentPageStatus = CommentPageStatus.UNAVAILABLE,
    val composer: CommentComposer? = null,
    val message: String? = null,
) {
    val hasMore: Boolean get() = page < totalPages
}

enum class CommentPostStatus {
    POSTED,

    PENDING_REVIEW,

    NEEDS_LOGIN,

    NEEDS_ADULT_CONFIRM,

    REJECTED,

    VERIFICATION_REQUIRED,

    UNCONFIRMED,

    UNAVAILABLE,
}

data class CommentPostResult(
    val status: CommentPostStatus,
    val message: String,
) {
    val success: Boolean
        get() = status == CommentPostStatus.POSTED || status == CommentPostStatus.PENDING_REVIEW
}
