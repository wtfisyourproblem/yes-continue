package org.ao3reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.Ao3Comment
import org.ao3reader.core.model.CommentParagraph
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.BadgeText
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.LocalStatusBarCenter
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.SegmentText
import org.ao3reader.ui.common.StatusBarAction
import org.ao3reader.ui.common.StatusBarEntry
import org.ao3reader.ui.common.StatusBarHost
import org.ao3reader.ui.common.StatusBarSlot
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.TranslateButton
import org.ao3reader.ui.common.FilterTabs
import org.ao3reader.ui.common.buttonState
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.rememberLazyFlipController
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ReaderCommentsSheet(
    state: ReaderCommentsState,
    onView: (CommentView) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onDraftChange: (String) -> Unit,
    onPseud: (String) -> Unit,
    onReply: (Ao3Comment?) -> Unit,
    onTranslate: (String) -> Unit,
    onSubmit: () -> Unit,
    onAction: (CommentAction) -> Unit,
    onDismissMessage: () -> Unit,
    onDismissNotice: () -> Unit,
    onLogin: () -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.open) return
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.outlineVariant
    val listState = rememberLazyListState()
    val threads = remember(state.feed.comments) {
        buildCommentThreads(state.feed.comments)
    }

    val currentChapter = state.target as? CommentPostTarget.Chapter
    var scrolledForTarget by remember(state.target, state.view) { mutableStateOf(false) }
    LaunchedEffect(state.view, state.feed.comments, currentChapter) {
        if (state.view != CommentView.ALL || scrolledForTarget || currentChapter == null) return@LaunchedEffect
        if (threads.isEmpty()) return@LaunchedEffect
        val chapterTarget = currentChapter
        fun matchesCurrentChapter(comment: Ao3Comment): Boolean {
            val chapter = comment.chapter ?: return false
            return if (chapter.chapterId != null) {
                chapter.chapterId == chapterTarget.chapterId
            } else {
                chapter.position == chapterTarget.localIndex + 1
            }
        }
        val threadIndex = threads.indexOfFirst { thread ->
            thread.root?.let { matchesCurrentChapter(it) } == true ||
                thread.replies.any { matchesCurrentChapter(it) }
        }
        if (threadIndex < 0) return@LaunchedEffect
        if (threadIndex > 0) listState.scrollToItem(threadIndex)
        scrolledForTarget = true
    }

    val showInlineStatus = state.issue != null && state.feed.comments.isEmpty() && !state.feed.loading
    val statusBar = LocalStatusBarCenter.current
    LaunchedEffect(state.issue, state.notice, showInlineStatus) {
        val bars = statusBar ?: return@LaunchedEffect
        val issue = state.issue
        val notice = state.notice
        when {
            // 列表内已经有同一句说明：撤下浮层，避免屏幕里出现两遍。
            showInlineStatus -> bars.remove("comments")
            issue != null -> bars.transient(
                StatusBarEntry(
                    id = "comments",
                    slot = StatusBarSlot.TRANSIENT,
                    text = issue.message,
                    maxLines = 3,
                    timeoutMs = if (issue.action == null) 4_000L else 10_000L,
                    action = issue.action?.let { action ->
                        StatusBarAction(action.label()) { onAction(action) }
                    },
                    closeDescription = "关闭评论提示",
                    onClosed = onDismissMessage,
                ),
            )
            notice != null -> bars.transient(
                StatusBarEntry(
                    id = "comments",
                    slot = StatusBarSlot.TRANSIENT,
                    text = notice,
                    maxLines = 3,
                    timeoutMs = 4_000L,
                    closeDescription = "关闭评论提示",
                    onClosed = onDismissNotice,
                ),
            )
        }
    }

    BackHandler(enabled = !state.posting) { onDismiss() }

    Dialog(
        onDismissRequest = { if (!state.posting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = Inset.Page, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "评论",
                        fontSize = 20.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                    Spacer(Modifier.weight(1f))
                    TopTextAction(
                        label = "同步",
                        onClick = onRefresh,
                        enabled = !state.feed.loading && !state.feed.autoLoading && !state.posting,
                        trailing = true,
                        innerInset = 6.dp,
                    )
                    TopTextAction(
                        label = "完成",
                        onClick = onDismiss,
                        enabled = !state.posting,
                        trailing = true,
                    )
                }

                if (state.chapterViewAvailable) {
                    HorizontalDivider(color = line)
                    FilterTabs(
                        excludeTab = state.view == CommentView.ALL,
                        includeLabel = "本章",
                        excludeLabel = "全部",
                        onSelect = { exclude ->
                            onView(if (exclude) CommentView.ALL else CommentView.CHAPTER)
                        },
                    )
                }

                val commentAuthorById = remember(state.feed.comments) {
                    state.feed.comments.associate { it.id to it.author }
                }
                val commentsFlip = rememberLazyFlipController(listState, signature = state.view)
                EinkFlipFrame(commentsFlip, Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(
                            start = Inset.Page,
                            end = Inset.Page,
                            top = 4.dp,
                            bottom = 16.dp,
                        ),
                    ) {
                        if (state.feed.loading && state.feed.comments.isEmpty()) {
                            item("loading") {
                                Muted("正在读取评论…", Modifier.padding(vertical = 24.dp))
                            }
                        }
                        if (showInlineStatus) {
                            item("status") {
                                CommentStatusBlock(
                                    message = state.issue.message,
                                    actionLabel = state.issue.action?.label(),
                                    onAction = {
                                        state.issue.action?.let(onAction)
                                    },
                                )
                            }
                        }
                        if (!state.feed.loading && state.feed.comments.isEmpty() && !showInlineStatus) {
                            item("empty") {
                                Text(
                                    if (state.view == CommentView.CHAPTER) "本章暂无评论。" else "暂时没有可显示的评论。",
                                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                                    color = muted,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        itemsIndexed(
                            threads,
                            key = { _, thread ->
                                thread.root?.id ?: "reply-${thread.replies.first().id}"
                            },
                        ) { index, thread ->
                            if (index > 0) {
                                HorizontalDivider(
                                    Modifier.padding(bottom = 14.dp),
                                    color = line,
                                )
                            }
                            CommentThreadItem(
                                thread = thread,
                                accent = accent,
                                muted = muted,
                                chapterNameById = state.chapterNameById,
                                chapterIndexById = state.chapterIndexById,
                                replyingId = state.replyTo?.id,
                                actionsEnabled = state.signedIn && !state.posting,
                                replyVisible = state.signedIn,
                                commentAuthorById = commentAuthorById,
                                translations = state.translations,
                                displayMode = state.displayMode,
                                translationColor = state.translationColor.color(),
                                onReply = onReply,
                                onTranslate = onTranslate,
                                onOpenLink = onOpenLink,
                            )
                        }
                        if (state.issue == null && state.feed.comments.isNotEmpty()) {
                            item("footer") {
                                when {
                                    state.feed.autoLoading -> Muted(
                                        "正在载入其余评论…（${state.feed.loadedPages}/${state.feed.totalPages} 页）",
                                        Modifier.padding(vertical = 12.dp),
                                    )
                                    state.feed.hasMore -> Box(
                                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TopTextAction(
                                            label = "继续加载评论（${state.feed.loadedPages}/${state.feed.totalPages} 页）",
                                            onClick = onLoadMore,
                                            enabled = !state.posting,
                                        )
                                    }
                                    else -> Text(
                                        "已加载全部评论",
                                        Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                        color = muted,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }

                    statusBar?.let { bars ->
                        StatusBarHost(
                            center = bars,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = Inset.Page, vertical = 8.dp),
                            transientOnly = true,
                        )
                    }
                }
                }

                val blockingIssue = state.issue?.kind?.let { it in BLOCKING_ISSUE_KINDS } == true
                val hideComposerArea = blockingIssue && (showInlineStatus || !state.signedIn)
                if (!hideComposerArea) {
                    HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = line)
                    when {
                        !state.signedIn -> LoginComposer(muted = muted, onLogin = onLogin)
                        state.composer == null -> Text(
                            state.feed.statusMessage ?: "当前无法在应用内发表评论。",
                            Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                            color = muted,
                        )
                        state.replyTo != null -> ReplyComposer(
                            state = state,
                            accent = accent,
                            muted = muted,
                            line = line,
                            onDraftChange = onDraftChange,
                            onReply = onReply,
                            onSubmit = onSubmit,
                        )
                        else -> PublishComposer(
                            state = state,
                            accent = accent,
                            muted = muted,
                            onDraftChange = onDraftChange,
                            onPseud = onPseud,
                            onSubmit = onSubmit,
                        )
                    }
                }
            }
        }
    }
}

private fun CommentAction.label(): String = when (this) {
    CommentAction.LOGIN -> "登录 AO3"
    CommentAction.VERIFY -> "继续验证"
    CommentAction.ADULT_CONFIRM -> "确认成人内容"
    CommentAction.RETRY_LOAD -> "重新加载"
    CommentAction.RETRY_POST -> "重新提交"
    CommentAction.REFRESH -> "刷新核对"
}

private val BLOCKING_ISSUE_KINDS = setOf(
    CommentIssueKind.LOGIN,
    CommentIssueKind.VERIFICATION,
    CommentIssueKind.ADULT_GATE,
    CommentIssueKind.CLOSED,
    CommentIssueKind.RESTRICTED,
    CommentIssueKind.NOT_FOUND,
    CommentIssueKind.UNAVAILABLE,
    CommentIssueKind.TARGET_UNRESOLVED,
)

@Composable
private fun LoginComposer(muted: Color, onLogin: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Inset.Page),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "登录 AO3 后可发表评论",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
            color = muted,
        )
        TopTextAction(label = "登录", onClick = onLogin, trailing = true)
    }
}

@Composable
private fun CommentStatusBlock(
    message: String,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null) {
            Spacer(Modifier.height(8.dp))
            TopTextAction(label = actionLabel, onClick = onAction)
        }
    }
}

private data class CommentThread(
    val root: Ao3Comment?,
    val replies: List<Ao3Comment>,
)

/** 按 depth-first 顺序把评论拆成「一楼 + 楼中楼」；分页开头的孤立回复单独成组。 */
private fun buildCommentThreads(comments: List<Ao3Comment>): List<CommentThread> {
    val result = mutableListOf<CommentThread>()
    var root: Ao3Comment? = null
    var replies = mutableListOf<Ao3Comment>()

    fun flush() {
        if (root != null || replies.isNotEmpty()) {
            result += CommentThread(root, replies)
        }
        root = null
        replies = mutableListOf()
    }

    comments.forEach { comment ->
        if (comment.depth == 0) {
            flush()
            root = comment
        } else {
            replies += comment
        }
    }
    flush()
    return result
}

/** 时间 / 游客 / 编辑于：主楼与楼中楼共用同一段文字。 */
private fun commentMetaLabel(comment: Ao3Comment): String {
    val time = commentTimeLabel(comment.date)
    return buildString {
        if (time.isNotBlank()) append(time)
        if (comment.guest) {
            if (isNotEmpty()) append(" · ")
            append("游客")
        }
        if (comment.edited != null) {
            if (isNotEmpty()) append(" · ")
            append("编辑于 ").append(comment.edited)
        }
    }
}

@Composable
private fun CommentThreadItem(
    thread: CommentThread,
    accent: Color,
    muted: Color,
    chapterNameById: Map<String, String>,
    chapterIndexById: Map<String, Int>,
    replyingId: String?,
    actionsEnabled: Boolean,
    replyVisible: Boolean,
    commentAuthorById: Map<String, String>,
    translations: Map<String, CommentTranslation>,
    displayMode: TranslationDisplayMode,
    translationColor: Color,
    onReply: (Ao3Comment?) -> Unit,
    onTranslate: (String) -> Unit,
    onOpenLink: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        thread.root?.let { root ->
            CommentRow(
                comment = root,
                accent = accent,
                muted = muted,
                chapterNameById = chapterNameById,
                chapterIndexById = chapterIndexById,
                replyingThis = replyingId == root.id,
                actionsEnabled = actionsEnabled,
                replyVisible = replyVisible,
                translation = translations[root.id],
                displayMode = displayMode,
                translationColor = translationColor,
                onReply = { onReply(if (replyingId == root.id) null else root) },
                onTranslate = { onTranslate(root.id) },
                onOpenLink = onOpenLink,
            )
        }
        if (thread.replies.isNotEmpty()) {
            ReplyBox(
                threadKey = thread.root?.id ?: "reply-${thread.replies.first().id}",
                replies = thread.replies,
                accent = accent,
                muted = muted,
                replyingId = replyingId,
                actionsEnabled = actionsEnabled,
                replyVisible = replyVisible,
                commentAuthorById = commentAuthorById,
                translations = translations,
                displayMode = displayMode,
                translationColor = translationColor,
                onReply = onReply,
                onTranslate = onTranslate,
                onOpenLink = onOpenLink,
            )
        }
    }
}

@Composable
private fun ReplyBox(
    threadKey: String,
    replies: List<Ao3Comment>,
    accent: Color,
    muted: Color,
    replyingId: String?,
    actionsEnabled: Boolean,
    replyVisible: Boolean,
    commentAuthorById: Map<String, String>,
    translations: Map<String, CommentTranslation>,
    displayMode: TranslationDisplayMode,
    translationColor: Color,
    onReply: (Ao3Comment?) -> Unit,
    onTranslate: (String) -> Unit,
    onOpenLink: (String) -> Unit,
) {
    var expanded by rememberSaveable(threadKey) { mutableStateOf(false) }
    val visibleReplies = if (expanded || replies.size <= 3) replies else replies.take(3)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF5F5F5), RoundedCornerShape(8.dp)),
    ) {
        Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
            visibleReplies.forEach { reply ->
                ReplyRow(
                    comment = reply,
                    accent = accent,
                    muted = muted,
                    parentAuthor = reply.parentId?.let { commentAuthorById[it] },
                    replyingThis = replyingId == reply.id,
                    actionsEnabled = actionsEnabled,
                    replyVisible = replyVisible,
                    translation = translations[reply.id],
                    displayMode = displayMode,
                    translationColor = translationColor,
                    onReply = { onReply(if (replyingId == reply.id) null else reply) },
                    onTranslate = { onTranslate(reply.id) },
                    onOpenLink = onOpenLink,
                )
            }
            if (replies.size > 3) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .heightIn(min = 40.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${replies.size} 条回复",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 18.sp,
                        ),
                        color = muted,
                    )
                    Row(
                        Modifier
                            .heightIn(min = 32.dp)
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (expanded) "收起" else "展开",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            ),
                            color = muted,
                        )
                        Spacer(Modifier.width(2.dp))
                        AppGlyph(
                            kind = AppGlyphKind.ChevronDown,
                            modifier = Modifier.rotate(if (expanded) 180f else 0f),
                            size = 16.dp,
                            tint = Color(0xFF79747E),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyRow(
    comment: Ao3Comment,
    accent: Color,
    muted: Color,
    parentAuthor: String?,
    replyingThis: Boolean,
    actionsEnabled: Boolean,
    replyVisible: Boolean,
    translation: CommentTranslation?,
    displayMode: TranslationDisplayMode,
    translationColor: Color,
    onReply: () -> Unit,
    onTranslate: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (replyingThis) accent.copy(alpha = 0.06f) else Color.Transparent,
            )
            .padding(start = 12.dp, end = 12.dp, top = 1.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                comment.author,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                fontWeight = FontWeight.Medium,
                color = if (replyingThis) accent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TranslateButton(translation?.buttonState(), onTranslate)
            if (replyVisible && comment.canReply) {
                val actionColor = if (replyingThis) accent else muted
                Text(
                    if (replyingThis) "取消回复" else "回复",
                    Modifier
                        .heightIn(min = 32.dp)
                        .clickable(
                            enabled = actionsEnabled,
                            role = Role.Button,
                            onClick = onReply,
                        )
                        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    fontWeight = FontWeight.Medium,
                    color = if (actionsEnabled) actionColor else actionColor.copy(alpha = 0.35f),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        CommentBody(
            comment = comment,
            accent = accent,
            muted = muted,
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            prefixAuthor = parentAuthor?.takeIf { it.isNotBlank() },
            translation = translation,
            displayMode = displayMode,
            translationColor = translationColor,
            onOpenLink = onOpenLink,
        )
        val meta = commentMetaLabel(comment)
        if (meta.isNotBlank()) {
            Text(
                meta,
                Modifier.fillMaxWidth().padding(top = 1.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = muted,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun CommentRow(
    comment: Ao3Comment,
    accent: Color,
    muted: Color,
    chapterNameById: Map<String, String>,
    chapterIndexById: Map<String, Int>,
    replyingThis: Boolean,
    actionsEnabled: Boolean,
    replyVisible: Boolean,
    translation: CommentTranslation?,
    displayMode: TranslationDisplayMode,
    translationColor: Color,
    onReply: () -> Unit,
    onTranslate: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BadgeText(
                text = chapterBadgeLabel(comment, chapterNameById, chapterIndexById),
                color = if (comment.chapter == null) muted else accent,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                comment.author,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (replyingThis) accent else MaterialTheme.colorScheme.onSurface,
            )
            TranslateButton(translation?.buttonState(), onTranslate)
            if (replyVisible && comment.canReply) {
                TopTextAction(
                    label = if (replyingThis) "取消回复" else "回复",
                    onClick = onReply,
                    enabled = actionsEnabled,
                    color = if (replyingThis) accent else muted,
                    trailing = true,
                    innerInset = 0.dp,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        CommentBody(
            comment = comment,
            accent = accent,
            muted = muted,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            prefixAuthor = null,
            translation = translation,
            displayMode = displayMode,
            translationColor = translationColor,
            onOpenLink = onOpenLink,
        )
        val meta = commentMetaLabel(comment)
        if (meta.isNotBlank()) {
            Text(
                meta,
                Modifier.fillMaxWidth().padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = muted,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun CommentBody(
    comment: Ao3Comment,
    accent: Color,
    muted: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    prefixAuthor: String?,
    translation: CommentTranslation?,
    displayMode: TranslationDisplayMode,
    translationColor: Color,
    onOpenLink: (String) -> Unit,
) {
    var bodyExpanded by rememberSaveable(comment.id) { mutableStateOf(false) }
    var bodyClipped by remember(comment.id) { mutableStateOf(false) }
    val replace = displayMode == TranslationDisplayMode.REPLACE
    val translated = translation?.paragraphs
        ?.takeIf { translation.showing }
        ?.takeIf { parts -> parts.any { it.isNotBlank() } }

    fun translatedAt(index: Int): String? =
        translated?.getOrNull(index)?.takeIf { it.isNotBlank() }

    // 主文：仅译文且有译文时由译文顶替（空段回退原文）；否则保持原文与链接、引用样式。
    val body = buildAnnotatedString {
        if (prefixAuthor != null) {
            withStyle(SpanStyle(color = muted)) { append("回复 ") }
            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) {
                append("@$prefixAuthor")
            }
            withStyle(SpanStyle(color = muted)) { append("：") }
        }
        comment.paragraphs.forEachIndexed { index, paragraph ->
            if (index > 0) append("\n\n")
            val translatedText = translatedAt(index)
            if (replace && translatedText != null) {
                withStyle(
                    SpanStyle(
                        color = translationColor,
                        fontStyle = if (paragraph.quote) FontStyle.Italic else null,
                    ),
                ) { append(translatedText) }
            } else {
                val text = annotatedComment(paragraph, accent, onOpenLink)
                if (paragraph.quote) {
                    withStyle(SpanStyle(color = muted, fontStyle = FontStyle.Italic)) { append(text) }
                } else {
                    append(text)
                }
            }
        }
    }
    Text(
        body,
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        style = MaterialTheme.typography.bodyMedium.copy(fontSize = fontSize, lineHeight = lineHeight),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = if (bodyExpanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (bodyClipped != result.hasVisualOverflow) bodyClipped = result.hasVisualOverflow
        },
    )
    if (!replace && translated != null) {
        val secondary = buildAnnotatedString {
            var first = true
            comment.paragraphs.forEachIndexed { index, paragraph ->
                val text = translatedAt(index) ?: return@forEachIndexed
                if (!first) append("\n\n")
                first = false
                withStyle(
                    SpanStyle(
                        color = translationColor,
                        fontStyle = if (paragraph.quote) FontStyle.Italic else null,
                    ),
                ) { append(text) }
            }
        }
        if (secondary.isNotEmpty()) {
            Text(
                secondary,
                Modifier.fillMaxWidth().padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = fontSize, lineHeight = lineHeight),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (bodyExpanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (!bodyClipped && result.hasVisualOverflow) bodyClipped = true
                },
            )
        }
    }
    if (bodyClipped || bodyExpanded) {
        Box(
            Modifier.fillMaxWidth().padding(top = 2.dp, end = 8.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier.size(width = 40.dp, height = 22.dp).clickable {
                    bodyExpanded = !bodyExpanded
                },
                contentAlignment = Alignment.Center,
            ) {
                AppGlyph(
                    kind = AppGlyphKind.ChevronDown,
                    modifier = Modifier.rotate(if (bodyExpanded) 180f else 0f),
                    size = 16.dp,
                    tint = Color(0xFF79747E),
                )
            }
        }
    }
}

private fun chapterBadgeLabel(
    comment: Ao3Comment,
    chapterNameById: Map<String, String>,
    chapterIndexById: Map<String, Int>,
): String {
    val chapter = comment.chapter ?: return "作品"
    val index = chapter.chapterId?.let { chapterIndexById[it] }
    val title = chapter.chapterId?.let { chapterNameById[it] }
    return when {
        index != null -> "第 ${index + 1} 章"
        chapter.position != null -> "第 ${chapter.position} 章"
        title != null -> title
        else -> chapter.label ?: "章节"
    }
}

private fun annotatedComment(
    paragraph: CommentParagraph,
    linkColor: Color,
    onOpenLink: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    append(paragraph.text)
    paragraph.spans.forEach { span ->
        val start = span.start.coerceIn(0, paragraph.text.length)
        val end = span.end.coerceIn(start, paragraph.text.length)
        if (end <= start) return@forEach
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.SemiBold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            color = if (span.href != null) linkColor else Color.Unspecified,
            textDecoration = if (span.href != null) TextDecoration.Underline else null,
        )
        addStyle(style, start, end)
        val href = span.href ?: return@forEach
        addLink(
            LinkAnnotation.Clickable(
                tag = href,
                styles = TextLinkStyles(style = style),
                linkInteractionListener = { onOpenLink(href) },
            ),
            start,
            end,
        )
    }
}

@Composable
private fun PublishComposer(
    state: ReaderCommentsState,
    accent: Color,
    muted: Color,
    onDraftChange: (String) -> Unit,
    onPseud: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val composer = state.composer ?: return
    val canSend = !state.posting && state.draft.isNotBlank() && state.draft.length <= 10_000
    Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp)) {
        Text(
            "记在「${state.targetLabel.ifBlank { "本作品" }}」",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (composer.pseuds.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("署名", style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp), color = muted)
                Spacer(Modifier.width(8.dp))
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    composer.pseuds.forEach { pseud ->
                        SegmentText(
                            label = pseud.name,
                            selected = pseud.id == state.pseudId,
                            enabled = !state.posting,
                            onClick = { onPseud(pseud.id) },
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CommentField(
                value = state.draft,
                onValueChange = onDraftChange,
                placeholder = "写下你的评论…",
                enabled = !state.posting,
                modifier = Modifier.weight(1f),
            )
            SendArrowButton(enabled = canSend, onClick = onSubmit)
        }
        if (state.draft.length > 9_000) {
            Text(
                "${state.draft.length}/10000",
                Modifier.fillMaxWidth().padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 10.5.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = if (state.draft.length > 10_000) MaterialTheme.colorScheme.error else accent,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun ReplyComposer(
    state: ReaderCommentsState,
    accent: Color,
    muted: Color,
    line: Color,
    onDraftChange: (String) -> Unit,
    onReply: (Ao3Comment?) -> Unit,
    onSubmit: () -> Unit,
) {
    val target = state.replyTo ?: return
    val canSend = !state.posting && state.draft.isNotBlank() && state.draft.length <= 10_000
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(50.dp).padding(horizontal = Inset.Page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "写回复",
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
            Spacer(Modifier.weight(1f))
            TopTextAction(
                label = "取消",
                onClick = { onReply(null) },
                enabled = !state.posting,
                color = muted,
                trailing = true,
                innerInset = 0.dp,
            )
        }
        HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = line)
        ReplyQuote(
            comment = target,
            accent = accent,
            muted = muted,
            chapterNameById = state.chapterNameById,
            chapterIndexById = state.chapterIndexById,
        )
        HorizontalDivider(Modifier.padding(horizontal = Inset.Page, vertical = 6.dp), color = line)
        Row(
            Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CommentField(
                value = state.draft,
                onValueChange = onDraftChange,
                placeholder = "写下你的回复…",
                enabled = !state.posting,
                modifier = Modifier.weight(1f),
            )
            SendArrowButton(enabled = canSend, onClick = onSubmit)
        }
        if (state.draft.length > 9_000) {
            Text(
                "${state.draft.length}/10000",
                Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, bottom = 6.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 10.5.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = if (state.draft.length > 10_000) MaterialTheme.colorScheme.error else accent,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun ReplyQuote(
    comment: Ao3Comment,
    accent: Color,
    muted: Color,
    chapterNameById: Map<String, String>,
    chapterIndexById: Map<String, Int>,
) {
    var expanded by remember(comment.id) { mutableStateOf(false) }
    var clipped by remember(comment.id) { mutableStateOf(false) }
    val where = chapterBadgeLabel(comment, chapterNameById, chapterIndexById)
    val quote = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(comment.author) }
        append(" on ")
        append(where)
        append("\n")
        append(comment.plainText.trim())
    }
    Text(
        quote,
        Modifier
            .fillMaxWidth()
            .padding(start = Inset.Page, end = Inset.Page, top = 6.dp)
            .clickable(enabled = clipped || expanded) { expanded = !expanded },
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
        color = Color(0xFF777777),
        maxLines = if (expanded) Int.MAX_VALUE else 2,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (clipped != result.hasVisualOverflow) clipped = result.hasVisualOverflow
        },
    )
    if (clipped || expanded) {
        Text(
            if (expanded) "收起 ›" else "展开 ›",
            Modifier
                .fillMaxWidth()
                .padding(end = Inset.Page, top = 2.dp)
                .clickable { expanded = !expanded },
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = accent,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun CommentField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodyLarge.copy(
            fontSize = 15.sp,
            lineHeight = 24.sp,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        cursorBrush = SolidColor(accent),
        maxLines = if (singleLine) 1 else 6,
        modifier = modifier
            .heightIn(min = 44.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 24.sp),
                        color = muted,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun SendArrowButton(enabled: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(44.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(44.dp)) {
            drawCircle(if (enabled) accent else accent.copy(alpha = 0.35f))
            val scale = size.minDimension / 24f
            val arrow = Path().apply {
                moveTo(12f * scale, 5f * scale)
                lineTo(5f * scale, 12f * scale)
                lineTo(9f * scale, 12f * scale)
                lineTo(9f * scale, 19f * scale)
                lineTo(15f * scale, 19f * scale)
                lineTo(15f * scale, 12f * scale)
                lineTo(19f * scale, 12f * scale)
                close()
            }
            drawPath(arrow, Color.White.copy(alpha = if (enabled) 1f else 0.35f))
        }
    }
}

private val AO3_COMMENT_DATE: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE dd MMM yyyy hh:mma zzz", Locale.US)
private val COMMENT_TIME: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.getDefault())

private fun commentTimeLabel(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching {
        ZonedDateTime.parse(raw.trim(), AO3_COMMENT_DATE).format(COMMENT_TIME)
    }.getOrDefault(raw)
}
