package org.ao3reader.ui.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3NetworkException
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.data.online.Ao3WorkRestricted
import org.ao3reader.core.data.repository.CommentTargetResolution
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.Ao3Comment
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPageStatus
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostStatus
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.CommentThread
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.Work
import org.ao3reader.ui.common.takeIfTranslatedFrom

internal class ReaderCommentsController(
    private val workId: Long,
    private val online: OnlineRepository,
    private val translation: TranslationRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val chapterContext: () -> ReaderChapterContext,
) {
    private val _state = MutableStateFlow(ReaderCommentsState())
    val state: StateFlow<ReaderCommentsState> = _state

    private var commentsJob: Job? = null

    private var commentsToken = 0

    private val feedCache = mutableMapOf<CommentView, CommentFeedState>()

    private val commentDrafts = mutableMapOf<Int, String>()

    private data class CommentTranslationRequest(
        val commentId: String,
        val paragraphs: List<String>,
        val settings: TranslationSettings,
    )

    private val commentTranslationQueue = ArrayDeque<CommentTranslationRequest>()
    private val commentTranslationQueued = mutableSetOf<String>()
    private var commentTranslationWorker: Job? = null

    /** 与卡片的 100 张上限同理：只保留最近若干条，避免长会话无限增长。 */
    private val commentTranslationCap = 200

    fun openComments() {
        if (!isAvailable()) return
        val chapterIndex = chapterContext().index
        commentsJob?.cancel()
        feedCache.clear()
        val previousTranslations = _state.value.translations
        val token = ++commentsToken
        val translationSettings = chapterContext().translationSettings
        _state.update {
            ReaderCommentsState(
                open = true,
                signedIn = online.signedIn,
                draft = commentDrafts[chapterIndex].orEmpty(),
                displayMode = translationSettings.displayMode,
                translationColor = translationSettings.textColor,
                translations = previousTranslations,
            )
        }
        commentsJob = scope.launch {
            val resolutionResult = runCatching { online.resolveCommentTarget(workId, chapterIndex) }
            if (token != commentsToken) return@launch
            val resolution = resolutionResult.getOrNull()
            if (resolution == null) {
                _state.update {
                    it.copy(
                        issue = resolutionResult.exceptionOrNull()?.toCommentIssue()
                            ?: CommentIssue(
                                CommentIssueKind.TARGET_UNRESOLVED,
                                "无法确认本章的 AO3 评论目标。",
                                null,
                            ),
                    )
                }
                return@launch
            }
            when (resolution) {
                is CommentTargetResolution.Missing -> _state.update {
                    it.copy(
                        issue = CommentIssue(
                            CommentIssueKind.TARGET_UNRESOLVED,
                            "无法确认本章的 AO3 评论目标：${resolution.reason}",
                            null,
                        ),
                    )
                }
                is CommentTargetResolution.Resolved -> {
                    val target = resolution.target
                    val chapters = chapterContext().chapters
                    val nameById = chapters.mapNotNull { chapter ->
                        chapter.remoteChapterId?.takeIf { it.matches(Regex("\\d+")) }
                            ?.let { it to chapter.title }
                    }.toMap()
                    val indexById = chapters.mapIndexedNotNull { index, chapter ->
                        chapter.remoteChapterId?.takeIf { it.matches(Regex("\\d+")) }?.let { it to index }
                    }.toMap()
                    val chapterViewAvailable = target is CommentPostTarget.Chapter
                    val view = if (chapterViewAvailable) CommentView.CHAPTER else CommentView.ALL
                    _state.update {
                        it.copy(
                            target = target,
                            targetLabel = target.displayLabel(),
                            view = view,
                            chapterViewAvailable = chapterViewAvailable,
                            chapterNameById = nameById,
                            chapterIndexById = indexById,
                        )
                    }
                    loadFeed(target, view, token, refresh = true)
                }
            }
        }
    }

    fun closeComments() {
        if (_state.value.posting) return
        commentsJob?.cancel()
        commentsToken++
        val chapterIndex = chapterContext().index
        commentDrafts[chapterIndex] = _state.value.draft
        _state.update {
            it.copy(open = false, replyTo = null, issue = null)
        }
    }

    fun selectCommentView(view: CommentView) {
        val current = _state.value
        if (!current.open || current.posting || current.view == view) return
        if (view == CommentView.CHAPTER && !current.chapterViewAvailable) return
        val target = current.target ?: return
        feedCache[current.view] = current.feed
        commentsJob?.cancel()
        val token = ++commentsToken
        val cached = feedCache[view]
        _state.update {
            it.copy(view = view, feed = cached ?: CommentFeedState(), issue = null, replyTo = null)
        }
        if (cached != null && cached.loadedPages > 0) return
        commentsJob = scope.launch { loadFeed(target, view, token, refresh = true) }
    }

    fun refreshComments() {
        val current = _state.value
        if (current.posting) return
        val target = current.target
        if (target == null) {
            openComments()
            return
        }
        feedCache.remove(current.view)
        commentsJob?.cancel()
        val token = ++commentsToken
        commentsJob = scope.launch { loadFeed(target, current.view, token, refresh = true) }
    }

    /** 自动续拉被上限/失败中断后手动继续。 */
    fun loadMoreComments() {
        val current = _state.value
        val target = current.target ?: return
        val remoteId = chapterContext().work?.remoteId ?: return
        if (current.posting || current.feed.loading || current.feed.autoLoading || current.feed.allLoaded) return
        val token = commentsToken
        val view = current.view
        val next = current.feed.loadedPages + 1
        commentsJob = scope.launch {
            val thread = runCatching { fetchFeedPage(remoteId, target, view, next, refresh = false) }.getOrNull()
            if (token != commentsToken) return@launch
            if (thread == null) {
                _state.update {
                    it.copy(issue = CommentIssue(CommentIssueKind.NETWORK, "部分评论加载失败，请重试。", CommentAction.RETRY_LOAD))
                }
                return@launch
            }
            _state.update { state ->
                state.copy(
                    feed = state.feed.copy(
                        comments = (state.feed.comments + thread.comments).distinctBy { comment -> comment.id },
                        page = next,
                        totalPages = thread.totalPages,
                        loadedPages = next,
                    ),
                )
            }
            saveFeedCache()
        }
    }

    fun onCommentDraftChange(text: String) {
        _state.update { it.copy(draft = text, notice = null) }
    }

    fun selectCommentPseud(id: String) {
        _state.update { it.copy(pseudId = id) }
    }

    fun replyToComment(comment: Ao3Comment?) {
        _state.update { it.copy(replyTo = comment, notice = null, issue = null) }
    }

    fun toggleCommentTranslation(id: String) {
        val state = _state.value
        if (!state.open) return
        val comment = state.feed.comments.firstOrNull { it.id == id } ?: return
        val current = state.translations[id]
        if (current?.hasResult == true) {
            updateCommentTranslation(id, current.copy(showing = !current.showing))
            return
        }
        if (current?.loading == true || id in commentTranslationQueued) return
        commentTranslationQueued += id
        commentTranslationQueue.addLast(
            CommentTranslationRequest(
                commentId = id,
                paragraphs = comment.paragraphs.map { it.text },
                settings = chapterContext().translationSettings,
            ),
        )
        if (commentTranslationWorker?.isActive != true) {
            commentTranslationWorker = scope.launch { drainCommentTranslations() }
        }
    }

    private fun cancelCommentTranslations() {
        commentTranslationWorker?.cancel()
        commentTranslationWorker = null
        commentTranslationQueue.clear()
        commentTranslationQueued.clear()
    }

    private fun updateCommentTranslation(id: String, value: CommentTranslation) {
        _state.update { state ->
            val next = state.translations + (id to value)
            state.copy(
                translations = if (next.size <= commentTranslationCap) {
                    next
                } else {
                    next.entries.drop(next.size - commentTranslationCap)
                        .associate { it.key to it.value }
                },
            )
        }
    }

    /** 串行消费评论翻译：一次一条，逐条上屏；仅在换章 / 配置变化时由调用方取消。 */
    private suspend fun drainCommentTranslations() {
        while (true) {
            val request = commentTranslationQueue.removeFirstOrNull() ?: break
            commentTranslationQueued -= request.commentId
            updateCommentTranslation(request.commentId, CommentTranslation(loading = true))
            runCatching {
                translation.translateComment(
                    commentId = request.commentId,
                    paragraphs = request.paragraphs,
                    settings = request.settings,
                    aiApiKey = settings.aiApiKey(),
                    workId = workId,
                )
            }.onSuccess { result ->
                if (!translation.hasSameTranslationProfile(request.settings, chapterContext().translationSettings)) {
                    return@onSuccess
                }
                val translated = request.paragraphs.mapIndexed { index, original ->
                    result.texts[index]?.trim().takeIfTranslatedFrom(original)
                }
                updateCommentTranslation(
                    request.commentId,
                    if (translated.any { it != null }) {
                        CommentTranslation(paragraphs = translated.map { it.orEmpty() })
                    } else {
                        CommentTranslation(error = result.errors.values.firstOrNull() ?: "翻译失败")
                    },
                )
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                if (!translation.hasSameTranslationProfile(request.settings, chapterContext().translationSettings)) {
                    return@onFailure
                }
                updateCommentTranslation(
                    request.commentId,
                    CommentTranslation(error = failure.message?.takeIf { it.isNotBlank() } ?: "翻译失败"),
                )
            }
        }
    }

    fun dismissCommentMessage() {
        _state.update { it.copy(issue = null, notice = null) }
    }

    fun dismissCommentNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun confirmCommentsChallenge() {
        online.confirmChallengeManually()
        _state.update { it.copy(issue = null) }
        refreshComments()
    }

    fun confirmCommentAdultConsent() {
        online.rememberAdultConsent()
        _state.update { it.copy(issue = null) }
        refreshComments()
    }

    fun retryCommentPost() = submitComment()

    fun submitComment() {
        val work = chapterContext().work ?: return
        val remoteId = work.remoteId ?: return
        val current = _state.value
        if (current.posting || !current.open) return
        if (!current.signedIn) return
        val target = current.target ?: return
        val text = current.draft.trim()
        if (text.isEmpty()) {
            _state.update {
                it.copy(issue = CommentIssue(CommentIssueKind.REJECTED, "评论内容不能为空。", CommentAction.RETRY_POST))
            }
            return
        }
        val chapterIndex = chapterContext().index
        val replyToId = current.replyTo?.id
        _state.update { it.copy(posting = true, issue = null, notice = null) }

        scope.launch {
            val result = runCatching {
                online.postComment(
                    remoteId = remoteId,
                    target = target,
                    text = text,
                    pseudId = current.pseudId,
                    parentId = replyToId,
                )
            }.getOrElse { failure ->
                CommentPostResult(
                    status = CommentPostStatus.UNCONFIRMED,
                    message = failure.message ?: "提交结果暂时无法确认，请刷新评论后核对。",
                )
            }

            val latest = _state.value
            if (!latest.open || latest.target != target || chapterContext().index != chapterIndex) {
                _state.update { it.copy(posting = false) }
                return@launch
            }

            when (result.status) {
                CommentPostStatus.POSTED, CommentPostStatus.PENDING_REVIEW -> {
                    commentDrafts.remove(chapterIndex)
                    feedCache.clear() // 两个视图都可能有新评论，下次切换重新取
                    _state.update {
                        it.copy(
                            posting = false,
                            draft = "",
                            replyTo = null,
                            notice = result.message,
                            issue = null,
                        )
                    }
                    refreshComments()
                }
                else -> _state.update {
                    it.copy(posting = false, issue = result.toCommentIssue(), notice = null)
                }
            }
        }
    }

    private suspend fun loadFeed(target: CommentPostTarget, view: CommentView, token: Int, refresh: Boolean) {
        val remoteId = chapterContext().work?.remoteId ?: return
        if (!refresh) {
            val cached = feedCache[view]
            if (cached != null && cached.loadedPages > 0 && cached.status == CommentPageStatus.OPEN) {
                if (token != commentsToken) return
                _state.update { it.copy(feed = cached, issue = null) }
                return
            }
        }
        _state.update { it.copy(feed = CommentFeedState(loading = true), issue = null) }

        val firstResult = runCatching { fetchFeedPage(remoteId, target, view, 1, refresh = true) }
        if (token != commentsToken) return
        val first = firstResult.getOrNull()
        if (first == null) {
            _state.update {
                it.copy(
                    feed = it.feed.copy(loading = false, autoLoading = false),
                    issue = firstResult.exceptionOrNull()?.toCommentIssue()
                        ?: CommentIssue(CommentIssueKind.LOAD_FAILED, "无法加载评论。", CommentAction.RETRY_LOAD),
                )
            }
            return
        }
        _state.update {
            it.copy(
                feed = CommentFeedState(
                    comments = first.comments,
                    page = 1,
                    totalPages = first.totalPages,
                    loadedPages = 1,
                    loading = false,
                    autoLoading = first.status == CommentPageStatus.OPEN && first.totalPages > 1,
                    status = first.status,
                    statusMessage = first.message,
                ),
                issue = first.status.toCommentIssue(),
            )
        }
        first.composer?.let { applyComposer(it) }
        saveFeedCache()
        if (first.status != CommentPageStatus.OPEN) return

        if (online.signedIn && _state.value.composer == null) {
            val composerResult = runCatching { online.loadCommentComposer(remoteId, target) }
            if (token != commentsToken) return
            val composer = composerResult.getOrNull()
            if (composer != null) {
                applyComposer(composer)
            } else {
                val failure = composerResult.exceptionOrNull()
                _state.update { state ->
                    state.copy(
                        issue = failure?.toCommentIssue()
                            ?: state.issue
                            ?: CommentIssue(
                                CommentIssueKind.UNAVAILABLE,
                                "当前无法在应用内发表评论。",
                                null,
                            ),
                    )
                }
            }
        }

        // 自动续拉：首屏先上，后台逐页补齐（受共享协调器 800ms 限速约束）。
        var page = 2
        while (token == commentsToken && page <= first.totalPages && page <= AUTO_PAGE_CAP) {
            val thread = runCatching { fetchFeedPage(remoteId, target, view, page, refresh = false) }.getOrNull()
            if (token != commentsToken) return
            if (thread == null) {
                _state.update {
                    it.copy(issue = CommentIssue(CommentIssueKind.NETWORK, "部分评论加载失败，请重试。", CommentAction.RETRY_LOAD))
                }
                break
            }
            _state.update { state ->
                state.copy(
                    feed = state.feed.copy(
                        comments = (state.feed.comments + thread.comments).distinctBy { comment -> comment.id },
                        page = page,
                        totalPages = thread.totalPages,
                        loadedPages = page,
                    ),
                )
            }
            saveFeedCache()
            page++
        }
        if (token == commentsToken) _state.update { it.copy(feed = it.feed.copy(autoLoading = false)) }
        saveFeedCache()
    }

    private suspend fun fetchFeedPage(
        remoteId: String,
        target: CommentPostTarget,
        view: CommentView,
        page: Int,
        refresh: Boolean,
    ): CommentThread {
        val useTarget = (view == CommentView.CHAPTER && target is CommentPostTarget.Chapter) ||
            target is CommentPostTarget.Work
        return online.loadComments(remoteId, if (useTarget) target else null, page, refresh)
    }

    private fun applyComposer(composer: CommentComposer) {
        if (!online.signedIn) return
        _state.update { state ->
            state.copy(
                composer = composer,
                pseudId = state.pseudId?.takeIf { id -> composer.pseuds.any { it.id == id } }
                    ?: composer.defaultPseudId,
            )
        }
    }

    private fun saveFeedCache() {
        val state = _state.value
        feedCache[state.view] = state.feed
        if (state.translations.isEmpty()) return
        val alive = buildSet {
            feedCache.values.forEach { cache -> cache.comments.forEach { add(it.id) } }
        }
        if (state.translations.keys.any { it !in alive }) {
            _state.update { current ->
                current.copy(translations = current.translations.filterKeys { it in alive })
            }
        }
    }

    fun isAvailable(): Boolean {
        val work = chapterContext().work ?: return false
        return work.sourceType == SourceType.ONLINE && !work.remoteId.isNullOrBlank()
    }

    internal fun onSignedIn() {
        if (_state.value.open) {
            _state.update { it.copy(signedIn = true) }
            refreshComments()
        }
    }

    internal fun applyTranslationAppearance(displayMode: TranslationDisplayMode, color: TranslationTextColor) {
        _state.update { it.copy(displayMode = displayMode, translationColor = color) }
    }

    internal fun clearTranslations() {
        cancelCommentTranslations()
        _state.update { it.copy(translations = emptyMap()) }
    }

    internal fun onChapterChanged(previousChapter: Int) {
        val current = _state.value
        commentsJob?.cancel()
        cancelCommentTranslations()
        commentsToken++
        if (!current.open || current.posting) return
        if (previousChapter != chapterContext().index) {
            commentDrafts[previousChapter] = current.draft
            feedCache.clear()
            _state.update {
                it.copy(open = false, replyTo = null, issue = null, translations = emptyMap())
            }
        }
    }

    private fun CommentPostTarget.displayLabel(): String = when (this) {
        is CommentPostTarget.Chapter -> "第 ${localIndex + 1} 章"
        CommentPostTarget.Work -> "本作品"
    }

    private fun CommentPageStatus?.toCommentIssue(): CommentIssue? = when (this) {
        CommentPageStatus.VERIFICATION_REQUIRED -> CommentIssue(
            CommentIssueKind.VERIFICATION,
            "AO3 要求完成一次人工浏览器验证后才能读取评论。",
            CommentAction.VERIFY,
        )
        CommentPageStatus.RESTRICTED -> CommentIssue(
            CommentIssueKind.ADULT_GATE,
            "需要在 AO3 确认成人内容后才能查看评论。",
            CommentAction.ADULT_CONFIRM,
        )
        CommentPageStatus.LOGIN_REQUIRED -> CommentIssue(
            CommentIssueKind.LOGIN,
            "这部作品的评论需要登录 AO3 后才能查看。",
            CommentAction.LOGIN,
        )
        CommentPageStatus.COMMENTS_CLOSED -> CommentIssue(
            CommentIssueKind.CLOSED,
            "作者关闭了这部作品的评论。",
            null,
        )
        CommentPageStatus.UNAVAILABLE -> CommentIssue(
            CommentIssueKind.UNAVAILABLE,
            "AO3 返回的页面无法识别评论区。",
            null,
        )
        CommentPageStatus.OPEN, null -> null
    }

    private fun Throwable.toCommentIssue(): CommentIssue = when (this) {
        is Ao3ChallengeRequiredException -> CommentIssue(
            CommentIssueKind.VERIFICATION,
            "AO3 要求完成一次人工浏览器验证后才能读取评论。",
            CommentAction.VERIFY,
        )
        is Ao3AdultConsentRequired -> CommentIssue(
            CommentIssueKind.ADULT_GATE,
            "需要在 AO3 确认成人内容后才能评论。",
            CommentAction.ADULT_CONFIRM,
        )
        is Ao3RateLimitedException -> CommentIssue(
            CommentIssueKind.NETWORK,
            message ?: "AO3 正在限流，请稍后重试。",
            CommentAction.RETRY_LOAD,
        )
        is Ao3AuthenticationRequired -> CommentIssue(
            CommentIssueKind.LOGIN,
            message ?: "需要重新登录 AO3 才能查看评论。",
            CommentAction.LOGIN,
        )
        is Ao3WorkRestricted -> CommentIssue(
            CommentIssueKind.LOGIN,
            "这篇作品需要登录 AO3 后才能查看评论。",
            CommentAction.LOGIN,
        )
        is Ao3NetworkException -> CommentIssue(
            CommentIssueKind.NETWORK,
            message ?: "无法连接 AO3。",
            CommentAction.RETRY_LOAD,
        )
        else -> CommentIssue(CommentIssueKind.LOAD_FAILED, message ?: "无法加载评论。", CommentAction.RETRY_LOAD)
    }

    private fun CommentPostResult.toCommentIssue(): CommentIssue = when (status) {
        CommentPostStatus.NEEDS_LOGIN -> CommentIssue(CommentIssueKind.LOGIN, message, CommentAction.LOGIN)
        CommentPostStatus.NEEDS_ADULT_CONFIRM ->
            CommentIssue(CommentIssueKind.ADULT_GATE, message, CommentAction.ADULT_CONFIRM)
        CommentPostStatus.VERIFICATION_REQUIRED ->
            CommentIssue(CommentIssueKind.VERIFICATION, message, CommentAction.VERIFY)
        CommentPostStatus.REJECTED -> CommentIssue(CommentIssueKind.REJECTED, message, CommentAction.RETRY_POST)
        CommentPostStatus.UNCONFIRMED -> CommentIssue(CommentIssueKind.UNCERTAIN, message, CommentAction.REFRESH)
        CommentPostStatus.UNAVAILABLE -> CommentIssue(CommentIssueKind.UNAVAILABLE, message, CommentAction.RETRY_LOAD)
        CommentPostStatus.POSTED, CommentPostStatus.PENDING_REVIEW ->
            CommentIssue(CommentIssueKind.LOAD_FAILED, message, action = null)
    }

    private companion object {
        /** 评论列表自动续拉上限（页）。 */
        const val AUTO_PAGE_CAP = 20
    }
}
