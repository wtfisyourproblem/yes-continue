package org.ao3reader.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.isTransportFailure
import org.ao3reader.core.data.online.Ao3WorkRestricted
import org.ao3reader.core.data.online.Ao3WorkBundle
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.db.DetachedChapterTocRow
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.ManualSyncOutcome
import org.ao3reader.core.data.repository.CachedChapterStats
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.ShadowWriteResult
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.VerificationCoordinator
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.core.model.Work
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.translation.TranslationCacheTask
import org.ao3reader.translation.TranslationTaskStatus
import org.ao3reader.ui.common.StatusReviewSection
import org.ao3reader.ui.common.StatusReviewState
import org.ao3reader.ui.common.UiNotice

/** 详情页翻译的并发上限。 */
private const val TRANSLATION_GROUP_CONCURRENCY = 3

sealed interface DetailTarget {
    data class Local(val workId: Long) : DetailTarget

    data class Remote(val remoteId: String) : DetailTarget
}

data class ChapterSyncProgress(val done: Int, val total: Int)

enum class SyncAction(val label: String) {
    LOGIN("登录 AO3"),
    ADULT("确认成人内容"),
    CHALLENGE("继续验证"),
}

private fun Throwable.syncAction(): SyncAction? = when (this) {
    is Ao3AuthenticationRequired, is Ao3WorkRestricted -> SyncAction.LOGIN
    is Ao3AdultConsentRequired -> SyncAction.ADULT
    is Ao3ChallengeRequiredException -> SyncAction.CHALLENGE
    else -> null
}

data class DetailUiState(
    val work: Work? = null,
    val chapters: List<Chapter> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val inShelf: Boolean = true,
    val hasRow: Boolean = true,
    val cachedFormat: String? = null,
    val cachedChapterStats: CachedChapterStats? = null,
    val updateAvailable: Boolean = false,
    val pendingUpdate: org.ao3reader.core.model.UpdateCheck? = null,
    val updateDialog: org.ao3reader.core.model.UpdateCheck? = null,
    val retainedChapters: List<DetachedChapterTocRow> = emptyList(),
    val hasProgress: Boolean = false,
    val progress: ReadProgress? = null,
    val translationEnabled: Boolean = false,
    val translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    val translatedTitle: String? = null,
    val translatedRating: String? = null,
    val translatedSummary: String? = null,
    val translatedTags: Map<String, List<String>> = emptyMap(),
    val translating: Boolean = false,
    val translationFailed: Boolean = false,
    val importBusy: Boolean = false,
    val syncProgress: ChapterSyncProgress? = null,
    val syncDialog: SyncAction? = null,
    val actionBusy: Boolean = false,
    val kudosDone: Boolean = false,
    val laterDone: Boolean = false,
    /** 在线作品的订阅状态：null 表示无法判断（未登录 / 挑战页）。 */
    val subscribed: Boolean? = null,
    val actionDialog: String? = null,
    val statusReviewDialog: StatusReviewState? = null,
    val adultConsentUrl: String? = null,
    val loginRequired: Boolean = false,
    val challengeRequired: Boolean = false,
)

data class TranslationCacheUiState(
    val running: Boolean = false,
    val queued: Boolean = false,
    val interrupted: Boolean = false,
    val failed: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val failedChapter: Int? = null,
    val failedCount: Int = 0,
    val status: TranslationTaskStatus? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(
    private val target: DetailTarget,
    private val library: LibraryRepository,
    private val online: OnlineRepository,
    private val verification: VerificationCoordinator,
    private val settings: SettingsRepository,
    private val translation: TranslationRepository,
    private val translationCacheManager: TranslationCacheManager,
    private val notice: (UiNotice) -> Unit,
) : ViewModel() {
    private val _state = MutableStateFlow(DetailUiState())

    private val _translationCache = MutableStateFlow(TranslationCacheUiState())

    val translationCache: StateFlow<TranslationCacheUiState> = _translationCache

    init {
        viewModelScope.launch {
            _state.map { it.work?.id }
                .distinctUntilChanged()
                .flatMapLatest { workId ->
                    if (workId == null || workId <= 0L) {
                        flowOf(null)
                    } else {
                        translationCacheManager.observe(workId)
                    }
                }
                .collect { task ->
                    val previous = _translationCache.value
                    val next = task.toUiState()
                    _translationCache.value = next
                    if (previous.status != null && previous.status != next.status) {
                        when (next.status) {
                            TranslationTaskStatus.COMPLETED -> notice(
                                UiNotice("译文缓存完成 ${next.done}/${next.total} 章"),
                            )
                            TranslationTaskStatus.FAILED -> {
                                val chapters = _state.value.chapters
                                val failedLines = task?.failedChapters.orEmpty().sorted().map { idx ->
                                    val title = chapters.getOrNull(idx)?.title?.takeIf { it.isNotBlank() }
                                    if (title != null) "第 ${idx + 1} 章 · $title" else "第 ${idx + 1} 章"
                                }
                                val errorReason = task?.lastError?.takeIf { it.isNotBlank() }
                                val review = StatusReviewState(
                                    title = "核对译文缓存",
                                    sections = buildList {
                                        add(StatusReviewSection("已完成", "${next.done}/${next.total} 章"))
                                        add(
                                            StatusReviewSection(
                                                title = "失败章节",
                                                summary = "${next.failedCount} 章失败",
                                                lines = failedLines.ifEmpty { listOf("有 ${next.failedCount} 章未完成翻译。") },
                                                risk = true,
                                                initiallyExpanded = true,
                                            ),
                                        )
                                        if (errorReason != null) {
                                            add(
                                                StatusReviewSection(
                                                    title = "失败原因",
                                                    summary = "详情",
                                                    lines = listOf(errorReason),
                                                    initiallyExpanded = true,
                                                ),
                                            )
                                        }
                                    },
                                    notices = listOf(
                                        "失败可能是网络波动、翻译额度限制或章节过长所致。你可以先确认失败原因，再决定是否重新翻译这些章节。",
                                    ),
                                    confirmLabel = "重试失败章节",
                                    dismissLabel = "暂不重试",
                                    needsNotificationPermission = true,
                                    onConfirm = { retryTranslationCache() },
                                )
                                notice(
                                    UiNotice(
                                        text = "译文缓存完成，${next.failedCount} 章失败",
                                        actionLabel = "查看",
                                        long = true,
                                        onAction = { _state.update { it.copy(statusReviewDialog = review) } },
                                    ),
                                )
                            }
                            else -> Unit
                        }
                    }
                }
        }
    }

    private var lastTranslationProfile: TranslationSettings? = null

    private var translateDetailsJob: Job? = null

    /** 打开页面后的静默核对：同一时刻只跑一条，避免反复进出页面叠请求。 */
    private var silentSyncJob: Job? = null
    private var pendingSyncAction: SyncAction? = null
    private var syncConsentGeneration: Long? = null

    val actionChallenge: StateFlow<OnlineChallenge?> = online.actionChallenge

    val readChallenge: StateFlow<OnlineChallenge?> = online.challenge

    fun confirmChallenge() = online.confirmChallengeManually()

    fun retryPending() = verification.retryAll()

    fun cancelChallenge() = online.clearActionChallenge()

    fun confirmReadChallenge() {
        online.confirmChallengeManually()
        _state.update { it.copy(challengeRequired = false) }
        if (pendingSyncAction == SyncAction.CHALLENGE) retrySilentSync() else retry()
    }

    fun dismissReadChallenge() {
        online.clearChallenge()
        _state.update { it.copy(challengeRequired = false, syncDialog = null) }
    }

    fun manualConfirmAgoMs(): Long = online.manualConfirmAgoMs()

    val state: StateFlow<DetailUiState> = _state

    private var previewBundle: Ao3WorkBundle? = null

    private var shadowWriteNoticeShown = false

    private var adultAttempts = 0

    private var pendingAdultPersist = false

    val importRunning: StateFlow<Boolean> = online.importRunning

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            online.downloads.collect { downloads ->
                val workId = _state.value.work?.id ?: return@collect
                val entry = downloads[workId] ?: return@collect
                if (entry.awaitingUpdate && entry.pendingUpdateKey != _state.value.pendingUpdate?.confirmKey) {
                    val next = online.latestUpdateCheck(workId)
                    val prompt = next.takeUnless { it.deferredSameDiff || !it.diff?.downloadTitleIssues.isNullOrEmpty() }
                    _state.update { it.copy(pendingUpdate = next, updateDialog = prompt) }
                }
                if (!entry.finished) return@collect
                runCatching { applyLocalSnapshot(workId) }
                val latest = runCatching { online.latestUpdateCheck(workId) }.getOrNull()
                runCatching {
                    _state.update {
                        it.copy(
                            pendingUpdate = latest?.takeIf { check ->
                                check.hasSubstantiveUpdate && check.confirmKey != null
                            },
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            settings.translationSettings.collect { config ->
                val previous = lastTranslationProfile
                lastTranslationProfile = config
                val profileChanged = previous != null && !translation.hasSameTranslationProfile(previous, config)
                _state.update { state ->
                    state.copy(
                        translationColor = config.textColor,
                        displayMode = config.displayMode,
                        translatedTitle = if (profileChanged) null else state.translatedTitle,
                        translatedRating = if (profileChanged) null else state.translatedRating,
                        translatedSummary = if (profileChanged) null else state.translatedSummary,
                        translatedTags = if (profileChanged) emptyMap() else state.translatedTags,
                    )
                }
                if (profileChanged) {
                    // 取消旧配置的在途请求，避免迟到结果写进新的显示状态。
                    translateDetailsJob?.cancel()
                    translateDetailsJob = null
                    _state.update { it.copy(translating = false) }
                    if (_state.value.translationEnabled) translateDetails()
                    val workId = _state.value.work?.id ?: 0L
                    val stats = if (workId > 0L) loadCachedChapterStats(workId, config) else null
                    _state.update { it.copy(cachedChapterStats = stats) }
                }
            }
        }
    }

    fun retry() = viewModelScope.launch { load() }

    fun confirmAdultConsent() {
        _state.update { it.copy(adultConsentUrl = null) }
        pendingAdultPersist = true
        online.grantAdultConsent()
        retry()
    }

    fun dismissAdultConsent() {
        pendingAdultPersist = false
        adultAttempts = 0
        _state.update {
            it.copy(
                adultConsentUrl = null,
                error = "这篇作品标记为成人内容，需要先确认才能查看。",
            )
        }
    }

    fun onLoggedIn(username: String, session: String) {
        online.saveSession(username, session)
        _state.update { it.copy(loginRequired = false) }
        if (_state.value.syncDialog == SyncAction.LOGIN) retrySilentSync() else retry()
    }

    fun dismissSyncDialog() {
        _state.update { it.copy(syncDialog = null) }
    }

    fun confirmSyncAdultConsent() {
        if (_state.value.syncDialog != SyncAction.ADULT) return
        online.grantAdultConsent()
        syncConsentGeneration = SiteEndpoint.generation
        retrySilentSync()
    }

    private fun retrySilentSync() {
        val workId = _state.value.work?.id ?: return
        checkRemoteSilently(workId, bypassCache = true)
    }

    private fun handleSyncAction(action: SyncAction?) {
        if (pendingSyncAction != action) return
        if (action == null || (action == SyncAction.CHALLENGE && readChallenge.value == null)) {
            retrySilentSync()
        } else {
            _state.update { it.copy(syncDialog = action) }
        }
    }

    private suspend fun load() {
        val source = target
        _state.update {
            it.copy(loading = true, error = null, loginRequired = false, challengeRequired = false)
        }
        runCatching {
            when (source) {
                is DetailTarget.Local -> loadLocal(source.workId)
                is DetailTarget.Remote -> loadRemote(source.remoteId)
            }
        }.onFailure { failure ->
            if (failure is Ao3AdultConsentRequired) {
                // 只在「用户已经点过完成确认」之后才计数。
                if (pendingAdultPersist) adultAttempts += 1
                if (adultAttempts < 1) {
                    _state.update { it.copy(loading = false, error = null, adultConsentUrl = failure.workUrl) }
                } else {
                    _state.update {
                        it.copy(
                            loading = false,
                            adultConsentUrl = null,
                            error = "仍被 AO3 挡住这篇作品。可以退出后重新进入这篇作品再确认一次，或稍后重试。",
                        )
                    }
                }
            } else if (failure is Ao3WorkRestricted || failure is Ao3AuthenticationRequired) {
                _state.update {
                    it.copy(
                        loading = false,
                        adultConsentUrl = null,
                        loginRequired = true,
                        error = if (failure is Ao3WorkRestricted) {
                            "这篇作品仅限登录用户阅读。登录 AO3 后会自动重新加载。"
                        } else {
                            failure.message
                        },
                    )
                }
            } else if (failure is Ao3ChallengeRequiredException) {
                _state.update {
                    it.copy(
                        loading = false,
                        adultConsentUrl = null,
                        challengeRequired = true,
                        error = failure.message ?: "AO3 要求完成一次人工浏览器验证。",
                    )
                }
            } else {
                _state.update { it.copy(loading = false, error = failure.message ?: "无法打开作品详情") }
            }
        }.onSuccess {
            adultAttempts = 0
            _state.update { it.copy(loginRequired = false, challengeRequired = false) }
            if (pendingAdultPersist) {
                pendingAdultPersist = false
                online.rememberAdultConsent()
            }
            val current = _state.value
            val workId = current.work?.id ?: 0L
            if ((current.inShelf || previewBundle == null) && workId > 0L && current.work?.sourceType == SourceType.ONLINE) {
                checkRemoteSilently(workId)
            }
        }
    }

    private suspend fun loadLocal(workId: Long) {
        val work = library.work(workId) ?: error("作品不存在。")
        val chapters = library.chapterList(workId)
        val progress = library.progress(workId)
        val cachedFormat = online.cachedFormatLabel(workId)
        val updateAvailable = online.isUpdateAvailable(workId)
        val cachedChapterStats = loadCachedChapterStats(workId)
        val pendingUpdate = runCatching { online.latestUpdateCheck(workId) }.getOrNull()
            ?.takeIf { it.hasSubstantiveUpdate && it.confirmKey != null }
        val retainedChapters = runCatching { library.observeRetainedToc(workId).first() }.getOrDefault(emptyList())
        _state.update {
            it.copy(
                work = work,
                chapters = chapters,
                inShelf = true,
                hasRow = true,
                pendingUpdate = pendingUpdate,
                retainedChapters = retainedChapters,
                hasProgress = progress != null,
                progress = progress?.let { ReadProgress(it.first, chapters.size) },
                kudosDone = work.kudosGiven,
                laterDone = work.markedForLater,
                subscribed = work.subscribed,
                cachedFormat = cachedFormat,
                cachedChapterStats = cachedChapterStats,
                updateAvailable = updateAvailable,
                loading = false,
                error = null,
            )
        }
    }

    private suspend fun loadCachedChapterStats(
        workId: Long,
        config: TranslationSettings? = null,
    ): CachedChapterStats? {
        if (workId <= 0L) return null
        val profile = config ?: settings.translationSettings.first()
        return online.cachedChapterStats(workId, profile)
    }

    /** 复用进详情页时已发出的核对，避免用户在差异返回前先确认一次下载。 */
    suspend fun awaitDownloadReview() {
        silentSyncJob?.join()
    }

    fun refreshCachedChapterStats() = viewModelScope.launch {
        val workId = _state.value.work?.id ?: return@launch
        var stats = runCatching { loadCachedChapterStats(workId) }.getOrNull()
        _state.update { it.copy(cachedChapterStats = stats) }
        if (stats != null && stats.bodyChapters > 0) {
            translationCacheManager.backfillChapterMarks(listOf(workId))
            stats = runCatching { loadCachedChapterStats(workId) }.getOrNull()
            _state.update { it.copy(cachedChapterStats = stats) }
        }
    }

    private suspend fun loadRemote(remoteId: String) {
        val preview = online.preview(remoteId)
        previewBundle = preview.bundle
        val shadowResult = preview.bundle?.let { online.ensureShadow(remoteId, it) }
        val shadowId = when (shadowResult) {
            is ShadowWriteResult.Written -> shadowResult.workId
            is ShadowWriteResult.ExistingInShelf -> shadowResult.workId
            else -> 0L
        }
        val rowId = if (shadowId > 0L) shadowId else preview.work.id
        val hasRow = rowId > 0L
        if (shadowResult != null && shadowId <= 0L) notifyShadowWriteOnce(hasRow)
        val chapters = if (rowId > 0L && rowId != preview.work.id) {
            preview.chapters.map { it.copy(workId = rowId) }
        } else {
            preview.chapters
        }
        val work = if (rowId > 0L) preview.work.copy(id = rowId) else preview.work
        val progress = if (preview.inShelf) library.progress(rowId) else null
        val cachedFormat = if (hasRow && preview.inShelf) online.cachedFormatLabel(rowId) else null
        val updateAvailable = if (hasRow && preview.inShelf) online.isUpdateAvailable(rowId) else false
        val cachedChapterStats = if (hasRow && preview.inShelf) loadCachedChapterStats(rowId) else null
        val pendingUpdate = if (hasRow && preview.inShelf) {
            runCatching { online.latestUpdateCheck(rowId) }.getOrNull()
                ?.takeIf { it.hasSubstantiveUpdate && it.confirmKey != null }
        } else {
            null
        }
        val retainedChapters = if (hasRow && preview.inShelf) {
            runCatching { library.observeRetainedToc(rowId).first() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        _state.update {
            it.copy(
                work = work,
                chapters = chapters,
                inShelf = preview.inShelf,
                hasRow = hasRow,
                pendingUpdate = pendingUpdate,
                updateDialog = null,
                retainedChapters = retainedChapters,
                hasProgress = progress != null,
                progress = progress?.let { ReadProgress(it.first, preview.chapters.size) },
                kudosDone = work.kudosGiven,
                laterDone = work.markedForLater,
                subscribed = runCatching { online.subscriptionState(remoteId) }.getOrNull()
                    ?: work.subscribed,
                cachedFormat = cachedFormat,
                cachedChapterStats = cachedChapterStats,
                updateAvailable = updateAvailable,
                loading = false,
                error = null,
            )
        }
    }

    private fun notifyShadowWriteOnce(hasRow: Boolean) {
        if (shadowWriteNoticeShown) return
        shadowWriteNoticeShown = true
        notice(
            UiNotice(
                text = if (hasRow) {
                    "本地目录未能更新，已保留原有数据。"
                } else {
                    "本地缓存写入失败，Kudos / 待阅读等操作可能暂时不可用。"
                },
                long = true,
            ),
        )
    }

    fun enterLibrary(onEntered: (Long) -> Unit) = viewModelScope.launch {
        val source = target as? DetailTarget.Remote ?: return@launch
        val current = _state.value
        if (current.importBusy || current.inShelf || current.work == null) return@launch
        if (online.importRunning.value) {
            _state.update { it.copy(actionDialog = "列表正在批量入库，等这一批跑完再试。") }
            return@launch
        }
        _state.update { it.copy(importBusy = true) }
        runCatching { online.addToLibrary(source.remoteId, bundle = previewBundle) }
            .onSuccess { id ->
                previewBundle = null
                if (_state.value.subscribed == true) {
                    library.setSubscribed(id, true)
                    runCatching {
                        online.applySavedMembership(source.remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, true)
                    }
                }
                val work = library.work(id)
                val chapters = library.chapterListLite(id)
                _state.update {
                    it.copy(
                        importBusy = false,
                        inShelf = true,
                        hasRow = true,
                        work = work ?: it.work?.copy(id = id),
                        chapters = chapters.ifEmpty { it.chapters },
                    )
                }
                onEntered(id)
            }
            .onFailure { failure ->
                _state.update {
                    it.copy(
                        importBusy = false,
                        actionDialog = "入库失败：" + (failure.message ?: "请稍后重试。"),
                    )
                }
            }
    }

    fun toggleDetailsTranslation() {
        val enabled = !_state.value.translationEnabled
        _state.update { it.copy(translationEnabled = enabled, translationFailed = false) }
        if (enabled) translateDetails()
    }

    fun translateDetails() {
        translateDetailsJob?.cancel()
        translateDetailsJob = viewModelScope.launch {
        val work = _state.value.work ?: return@launch
        val cacheId = work.id
        _state.update { it.copy(translating = true, translationFailed = false) }
        val settingsValue: TranslationSettings = settings.translationSettings.first()
        val aiKey = settings.aiApiKey()
        runCatching {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val permits = Semaphore(TRANSLATION_GROUP_CONCURRENCY)

                    val summaryJob = async {
                        val value = if (work.summary.isBlank()) {
                            ""
                        } else {
                            permits.withPermit {
                                translation.translate(
                                    text = work.summary,
                                    settings = settingsValue,
                                    aiApiKey = aiKey,
                                    workId = cacheId,
                                    chapterIndex = -1,
                                    paragraphIndex = -1,
                                    fieldType = "summary",
                                )
                            }
                        }
                        _state.update { it.copy(translatedSummary = value) }
                        value
                    }

                    val titleJob = async {
                        val value = if (work.title.isBlank()) {
                            ""
                        } else {
                            permits.withPermit {
                                translation.translate(
                                    text = work.title,
                                    settings = settingsValue,
                                    aiApiKey = aiKey,
                                    workId = cacheId,
                                    chapterIndex = -1,
                                    paragraphIndex = -1,
                                    fieldType = "work_title",
                                )
                            }
                        }
                        _state.update { it.copy(translatedTitle = value) }
                        value
                    }

                    val ratingJob = async {
                        val value = if (work.rating.isBlank()) {
                            ""
                        } else {
                            permits.withPermit {
                                translation.translate(
                                    text = work.rating,
                                    settings = settingsValue,
                                    aiApiKey = aiKey,
                                    workId = cacheId,
                                    chapterIndex = -1,
                                    paragraphIndex = -1,
                                    fieldType = "work_rating",
                                )
                            }
                        }
                        _state.update { it.copy(translatedRating = value) }
                        value
                    }

                    val tagGroups = linkedMapOf(
                        "fandoms" to work.fandoms,
                        "relationships" to work.relationships,
                        "characters" to work.characters,
                        "warnings" to work.warnings,
                        "additionalTags" to work.additionalTags,
                    )
                    val tagJobs = tagGroups.map { (key, values) ->
                        async {
                            val list = if (values.isEmpty()) {
                                emptyList()
                            } else {
                                permits.withPermit {
                                    translation.translateTags(
                                        tags = values,
                                        settings = settingsValue,
                                        aiApiKey = aiKey,
                                        workId = cacheId,
                                        fieldType = "tag:$key",
                                    )
                                }
                            }
                            _state.update {
                                it.copy(translatedTags = it.translatedTags + (key to list))
                            }
                            list
                        }
                    }

                    val title = titleJob.await()
                    val summary = summaryJob.await()
                    ratingJob.await()
                    // tagJobs 按 tagGroups 的迭代顺序生成。
                    val tags = tagGroups.keys.zip(tagJobs.map { it.await() }).toMap()
                    Triple(title, summary, tags)
                }
            }
        }.onSuccess { (title, summary, tags) ->
            _state.update {
                it.copy(
                    translating = false,
                    translatedTitle = title,
                    translatedSummary = summary,
                    translatedTags = tags,
                )
            }
        }.onFailure { failure ->
            if (failure is CancellationException) throw failure
            // 失败分两处交代：底部条给一次结果（10 秒），简介区留可点的重试入口。
            _state.update { it.copy(translating = false, translationFailed = true) }
            notice(
                UiNotice(
                    text = "详情翻译失败：" + (failure.message ?: "请稍后重试。"),
                    actionLabel = "重试",
                    long = true,
                    onAction = { translateDetails() },
                ),
            )
        }
        }
    }

    fun kudos(onMessage: (String) -> Unit = {}): Job = viewModelScope.launch {
        val work = _state.value.work ?: return@launch
        val remoteId = work.remoteId ?: return@launch
        if (_state.value.actionBusy) {
            return@launch
        }
        if (_state.value.kudosDone) {
            onMessage("你已经给这部作品点过 Kudos 了。")
            return@launch
        }
        _state.update { it.copy(actionBusy = true) }
        val result = online.performAction(remoteId, "kudos")
        if (result.needsVerification) {
            _state.update { it.copy(actionBusy = false) }
            verification.await("action:kudos:$remoteId") { kudos(onMessage) }
            return@launch
        }
        if (result.success) {
            if (result.alreadyDone) {
                // 服务端已经存在，只补本地标记，避免把 Kudos 计数多加一次。
                library.markKudosGiven(work.id)
                _state.update { it.copy(actionBusy = false, kudosDone = true) }
            } else {
                library.markKudosGivenAndIncrement(work.id)
                _state.update { state ->
                    val updated = state.work?.copy(kudos = (state.work.kudos ?: 0) + 1)
                    state.copy(actionBusy = false, kudosDone = true, work = updated ?: state.work)
                }
            }
            onMessage(result.message)
        } else {
            _state.update { it.copy(actionBusy = false, actionDialog = result.message) }
        }
    }

    fun markForLater(onMessage: (String) -> Unit = {}): Job = viewModelScope.launch {
        val work = _state.value.work ?: return@launch
        val remoteId = work.remoteId ?: return@launch
        if (_state.value.actionBusy) return@launch
        val desired = !_state.value.laterDone
        _state.update { it.copy(actionBusy = true) }
        val result = online.performAction(remoteId, if (desired) "later_on" else "later_off")
        if (result.needsVerification) {
            _state.update { it.copy(actionBusy = false) }
            verification.await("action:later:$remoteId") { markForLater(onMessage) }
            return@launch
        }
        if (result.success) {
            library.setMarkedForLater(work.id, desired)
            runCatching { online.applySavedMembership(remoteId, Ao3Client.COLLECTION_LATER, desired) }
            _state.update { it.copy(actionBusy = false, laterDone = desired) }
            onMessage(if (desired) "已加入标记待阅读。" else "已取消标记待阅读。")
        } else {
            _state.update { it.copy(actionBusy = false, actionDialog = result.message) }
        }
    }

    fun toggleSubscription(onMessage: (String) -> Unit = {}): Job = viewModelScope.launch {
        val work = _state.value.work ?: return@launch
        val remoteId = work.remoteId ?: return@launch
        if (_state.value.actionBusy) return@launch
        val desired = _state.value.subscribed != true
        _state.update { it.copy(actionBusy = true) }
        val result = online.performAction(remoteId, if (desired) "subscribe" else "unsubscribe")
        if (result.needsVerification) {
            _state.update { it.copy(actionBusy = false) }
            verification.await("action:subscribe:$remoteId") { toggleSubscription(onMessage) }
            return@launch
        }
        if (result.success) {
            // 写本地列（影子行写库失败、id = 0 时 repository 里会跳过）。
            library.setSubscribed(work.id, desired)
            runCatching {
                online.applySavedMembership(remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, desired)
            }
            _state.update { it.copy(actionBusy = false, subscribed = desired) }
            onMessage(result.message)
        } else {
            _state.update { it.copy(actionBusy = false, actionDialog = result.message) }
        }
    }

    fun refreshChapters(onNotice: (UiNotice) -> Unit): Job = viewModelScope.launch {
        if (_state.value.importBusy) return@launch
        if (!_state.value.inShelf && (previewBundle != null || !_state.value.hasRow)) {
            refreshPreview(onNotice)
            return@launch
        }
        val workId = (_state.value.work?.id ?: 0L).takeIf { it > 0L } ?: return@launch
        val syncing = online.downloads.value[workId]
            ?.let { !it.finished && !it.paused } == true
        if (syncing) return@launch
        _state.update { it.copy(importBusy = true) }
        val retry: () -> Unit = { refreshChapters(onNotice) }
        try {
            online.syncWork(workId, bypassCache = true)
            onSyncSucceeded()
            val check = online.latestUpdateCheck(workId)
            if (check.hasSubstantiveUpdate && check.confirmKey != null) {
                _state.update { it.copy(pendingUpdate = check, updateDialog = check) }
                return@launch
            }
            if (online.isCached(workId)) {
                online.startDownload(workId, update = true)
                return@launch
            }
            val result = online.syncDownloadedChapters(workId) { done, total ->
                _state.update { it.copy(syncProgress = ChapterSyncProgress(done, total)) }
            }
            applyLocalSnapshot(workId)
            val verified = online.latestUpdateCheck(workId)
            if (verified.confirmKey != null) {
                _state.update { it.copy(syncProgress = null, pendingUpdate = verified, updateDialog = verified) }
                return@launch
            }
            val text = if (result.total == 0) {
                manualSyncMessage(result)
            } else {
                "已核对 ${result.total} 章本地正文，未发现变化。"
            }
            _state.update { it.copy(syncProgress = null) }
            onNotice(UiNotice(text))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            _state.update { it.copy(syncProgress = null) }
            onNotice(
                UiNotice(
                    text = "同步失败：" + (failure.message ?: "请稍后重试。"),
                    actionLabel = "重试",
                    long = true,
                    onAction = retry,
                ),
            )
        } finally {
            _state.update { it.copy(importBusy = false, syncProgress = null) }
        }
    }

    private fun manualSyncMessage(result: ManualSyncOutcome): String {
        val sync = result.sync
        return when {
            // 远端删章是本应用里唯一会丢本地内容的同步动作，必须明确说出来。
            sync.removedChapters > 0 && sync.addedChapters > 0 ->
                "已同步：目录已更新（新增 ${sync.addedChapters} 章，移除 ${sync.removedChapters} 章）。"
            sync.removedChapters > 0 ->
                "已同步：AO3 删除了 ${sync.removedChapters} 章，本地目录已同步移除。"
            sync.structureChanged -> "已同步：目录已更新，新章节打开时加载。"
            sync.versionChanged -> "已同步：AO3 有正文更新，打开章节时刷新。"
            sync.detailsChanged -> "已同步：作品详情有更新。"
            else -> "已是最新，没有需要更新的内容。"
        }
    }

    private fun onSyncSucceeded() {
        pendingSyncAction = null
        dismissSyncDialog()
        // 本地详情加载成功不代表 AO3 已接受确认，等远端检查成功后再记住。
        if (syncConsentGeneration == SiteEndpoint.generation) online.rememberAdultConsent()
        syncConsentGeneration = null
    }

    private fun checkRemoteSilently(workId: Long, bypassCache: Boolean = false) {
        if (silentSyncJob?.isActive == true) return
        silentSyncJob = viewModelScope.launch {
            pendingSyncAction = null
            dismissSyncDialog()
            val outcome = try {
                online.syncWork(workId, bypassCache)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (hasReadableFullCache(workId) && failure.isTransportFailure()) {
                    return@launch
                }
                val action = failure.syncAction()
                pendingSyncAction = action
                notice(
                    UiNotice(
                        text = "同步失败：" + (failure.message ?: "请稍后重试。"),
                        actionLabel = action?.label ?: "重试",
                        long = true,
                        onAction = { handleSyncAction(action) },
                    ),
                )
                return@launch
            }
            onSyncSucceeded()
            val check = online.latestUpdateCheck(workId)
            if (check.hasSubstantiveUpdate && check.confirmKey != null) {
                val promptFirstTime = !check.deferredSameDiff && check.diff?.downloadTitleIssues.isNullOrEmpty()
                _state.update {
                    it.copy(
                        updateAvailable = true,
                        pendingUpdate = check,
                        updateDialog = if (promptFirstTime) check else it.updateDialog,
                    )
                }
                return@launch
            }
            if (!outcome.changed && !outcome.updateAvailable) {
                _state.update { it.copy(pendingUpdate = null, updateDialog = null, updateAvailable = false) }
                return@launch
            }
            applyLocalSnapshot(workId)
            if (outcome.updateAvailable) {
                _state.update {
                    it.copy(
                        updateAvailable = true,
                        pendingUpdate = check,
                    )
                }
            }
        }
    }

    fun openUpdateDialog() {
        val workId = _state.value.work?.id ?: return
        viewModelScope.launch {
            val latest = runCatching { online.latestUpdateCheck(workId) }.getOrNull()
            if (latest == null || latest.errorKind != null) {
                notice(UiNotice(latest?.errorMessage ?: "无法读取更新信息，请稍后重试。"))
            } else if (latest.hasSubstantiveUpdate && latest.confirmKey != null) {
                _state.update { it.copy(pendingUpdate = latest, updateDialog = latest) }
            } else {
                val available = online.isUpdateAvailable(workId)
                _state.update { it.copy(pendingUpdate = null, updateDialog = null, updateAvailable = available) }
                notice(UiNotice(if (available) "暂无具体差异，可选择重新下载以核对正文。" else "当前没有待确认的更新。"))
            }
        }
    }

    fun dismissUpdateDialog(
        dialog: org.ao3reader.core.model.UpdateCheck? = _state.value.updateDialog,
        defer: Boolean = true,
    ) {
        dialog ?: return
        val key = dialog.confirmKey
        _state.update { if (it.updateDialog?.confirmKey == key) it.copy(updateDialog = null) else it }
        if (!defer) return
        viewModelScope.launch {
            if (key != null) runCatching { online.deferWorkUpdate(dialog.workId, key) }
        }
    }

    fun confirmUpdateDialog(onNotice: (UiNotice) -> Unit) {
        val dialog = _state.value.updateDialog ?: return
        _state.update { it.copy(updateDialog = null, importBusy = true) }
        viewModelScope.launch {
            try {
                val cached = !dialog.diff?.downloadTitleIssues.isNullOrEmpty() || online.isCached(dialog.workId) ||
                    online.downloads.value[dialog.workId]?.awaitingUpdate == true
                val intent = if (cached) {
                    org.ao3reader.core.model.UpdateIntent.REDOWNLOAD
                } else {
                    org.ao3reader.core.model.UpdateIntent.MANUAL_SYNC
                }
                val prepared = runCatching { online.prepareWorkUpdate(dialog, intent) }.getOrNull()
                if (prepared == null || prepared.stale || prepared.target == null) {
                    _state.update { it.copy(importBusy = false) }
                    onNotice(UiNotice(prepared?.blockedReason ?: "更新准备已失效，请重新核对。"))
                    return@launch
                }
                if (cached) {
                    val approval = if (prepared.requiresConfirmation) prepared.approval else null
                    if (prepared.requiresConfirmation && approval == null) {
                        _state.update { it.copy(importBusy = false) }
                        onNotice(UiNotice("更新确认已失效，请重新核对。"))
                        return@launch
                    }
                    if (approval != null) {
                        online.confirmDownloadUpdate(dialog.workId, approval, update = true)
                    } else {
                        online.startDownload(dialog.workId, update = true)
                    }
                    _state.update { it.copy(importBusy = false) }
                    onNotice(UiNotice("已开始下载新版，当前阅读中的旧版可继续阅读。"))
                    return@launch
                }
                val approval = if (prepared.requiresConfirmation) prepared.approval else null
                if (prepared.requiresConfirmation && approval == null) {
                    _state.update { it.copy(importBusy = false) }
                    onNotice(UiNotice("更新确认已失效，请重新核对。"))
                    return@launch
                }
                when (val result = online.commitWorkUpdate(prepared, approval)) {
                    is org.ao3reader.core.model.CommitResult.Committed -> {
                        applyLocalSnapshot(dialog.workId)
                        _state.update {
                            it.copy(
                                importBusy = false,
                                updateAvailable = false,
                                pendingUpdate = null,
                                updateDialog = null,
                                retainedChapters = runCatching {
                                    library.observeRetainedToc(dialog.workId).first()
                                }.getOrDefault(it.retainedChapters),
                            )
                        }
                        onNotice(UiNotice("已更新到新版，当前阅读将使用最新内容。"))
                    }
                    is org.ao3reader.core.model.CommitResult.NeedsRecheck -> {
                        _state.update { it.copy(importBusy = false) }
                        onNotice(UiNotice(result.message))
                        refreshChapters(onNotice)
                    }
                    is org.ao3reader.core.model.CommitResult.NeedsReconfirm -> {
                        val next = result.check
                        _state.update {
                            it.copy(
                                importBusy = false,
                                updateAvailable = next.hasSubstantiveUpdate,
                                pendingUpdate = next.takeIf { c -> c.hasSubstantiveUpdate },
                                updateDialog = next.takeIf { c -> c.hasSubstantiveUpdate && c.confirmKey != null },
                            )
                        }
                        if (next.hasSubstantiveUpdate) {
                            onNotice(UiNotice("远端证据已变化，请重新确认差异。"))
                        } else {
                            onNotice(UiNotice("远端内容再次变化，原更新方案已取消。"))
                        }
                    }
                    is org.ao3reader.core.model.CommitResult.Failed -> {
                        _state.update { it.copy(importBusy = false) }
                        onNotice(UiNotice(result.message))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _state.update { it.copy(importBusy = false) }
                onNotice(UiNotice("更新失败：" + (failure.message ?: "请稍后重试。")))
            }
        }
    }

    fun deleteRetainedChapter(workId: Long, detachedIndex: Int, onNotice: (UiNotice) -> Unit) {
        viewModelScope.launch {
            val ok = runCatching { library.deleteRetainedChapterContent(workId, detachedIndex) }.getOrDefault(false)
            if (ok) runCatching { translation.deleteChapterTranslations(workId, detachedIndex) }
            val retained = runCatching { library.observeRetainedToc(workId).first() }.getOrDefault(emptyList())
            _state.update { it.copy(retainedChapters = retained) }
            onNotice(UiNotice(if (ok) "已删除本地保留章正文，笔记与摘录仍保留。" else "删除本地保留章失败，请重试。"))
        }
    }

    private fun hasReadableFullCache(workId: Long): Boolean {
        val snapshot = _state.value
        return online.isCached(workId) && (snapshot.cachedChapterStats?.bodyChapters ?: 0) > 0
    }

    private suspend fun applyLocalSnapshot(workId: Long) {
        val work = library.work(workId) ?: return
        val chapters = library.chapterListLite(workId)
        val progress = library.progress(workId)
        val cachedFormat = online.cachedFormatLabel(workId)
        val updateAvailable = online.isUpdateAvailable(workId)
        val cachedChapterStats = loadCachedChapterStats(workId)
        _state.update {
            it.copy(
                work = work,
                chapters = chapters,
                // 目录可能刚被同步加长：y 必须跟着新目录走，否则芯片会一直停在旧的 20/20。
                hasProgress = progress != null,
                progress = progress?.let { p -> ReadProgress(p.first, chapters.size) },
                cachedFormat = cachedFormat,
                cachedChapterStats = cachedChapterStats,
                updateAvailable = updateAvailable,
            )
        }
    }

    /** 显式「缓存」：下载整本文件（EPUB 优先，失败回退 HTML）并补齐缺少正文的章节。 */
    fun cacheBook(
        withTranslation: Boolean = false,
        reviewed: org.ao3reader.core.model.UpdateCheck? = null,
        redownload: Boolean = false,
        onMessage: (String) -> Unit = {},
    ) {
        val state = _state.value
        if (!state.inShelf) {
            onMessage("请先入库后再下载。")
            return
        }
        val workId = (state.work?.id ?: 0L).takeIf { it > 0L } ?: return
        val running = online.downloads.value[workId]
            ?.let { !it.finished && !it.paused } == true
        if (running || state.importBusy || _translationCache.value.running || _translationCache.value.queued) return
        when {
            reviewed != null -> {
                val key = reviewed.confirmKey
                if (reviewed.workId != workId || key == null || reviewed.errorKind != null) {
                    onMessage("更新信息已变化，请重新核对。")
                    return
                }
                _state.update { it.copy(updateDialog = null) }
                online.confirmDownloadUpdate(workId,
                    org.ao3reader.core.model.UpdateApproval(
                        workId, reviewed.localVersion, key,
                        reviewed.adoptionPolicy ?: org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD,
                    ),
                    update = redownload)
            }
            redownload -> online.startDownload(workId, update = true)
            else -> online.enqueueDownloads(listOf(workId))
        }
        if (withTranslation) {
            onMessage("下载与译文已加入后台")
            translationCacheManager.submit(workId, waitForBook = true)
        }
    }

    fun retryTranslationCache(onMessage: (String) -> Unit = {}) {
        val workId = (_state.value.work?.id ?: 0L).takeIf { it > 0L } ?: return
        if (_translationCache.value.running || _translationCache.value.queued) return
        translationCacheManager.resumeAsync(workId)
    }

    fun cancelTranslationCache() {
        val workId = (_state.value.work?.id ?: 0L).takeIf { it > 0L } ?: return
        translationCacheManager.cancelAsync(workId)
    }

    private fun TranslationCacheTask?.toUiState(): TranslationCacheUiState {
        if (this == null) return TranslationCacheUiState()
        return TranslationCacheUiState(
            running = status == TranslationTaskStatus.RUNNING,
            queued = status == TranslationTaskStatus.QUEUED,
            interrupted = status == TranslationTaskStatus.INTERRUPTED,
            failed = status == TranslationTaskStatus.FAILED,
            done = done,
            total = total,
            failedChapter = failedChapters.firstOrNull()?.plus(1),
            failedCount = failedChapters.size,
            status = status,
        )
    }

    private suspend fun refreshPreview(onNotice: (UiNotice) -> Unit) {
        val remoteId = (target as? DetailTarget.Remote)?.remoteId ?: return
        _state.update { it.copy(importBusy = true) }
        runCatching { online.preview(remoteId, force = true) }
            .onSuccess { preview ->
                previewBundle = preview.bundle
                val shadowResult = preview.bundle?.let { online.ensureShadow(remoteId, it) }
                val shadowId = when (shadowResult) {
                    is ShadowWriteResult.Written -> shadowResult.workId
                    is ShadowWriteResult.ExistingInShelf -> shadowResult.workId
                    else -> 0L
                }
                val rowId = if (shadowId > 0L) shadowId else preview.work.id
                val work = if (rowId > 0L) preview.work.copy(id = rowId) else preview.work
                val chapters = if (rowId > 0L) {
                    preview.chapters.map { it.copy(workId = rowId) }
                } else {
                    preview.chapters
                }
                _state.update {
                    it.copy(
                        importBusy = false,
                        work = work,
                        chapters = chapters,
                        inShelf = preview.inShelf,
                        hasRow = rowId > 0L,
                    )
                }
                val shadowFailure = when (shadowResult) {
                    is ShadowWriteResult.SkippedIncomplete -> "AO3 返回的目录不完整"
                    is ShadowWriteResult.Failed -> shadowResult.reason ?: "本地写入失败"
                    else -> null
                }
                if (shadowFailure != null) {
                    val incomplete = shadowResult is ShadowWriteResult.SkippedIncomplete
                    val review = StatusReviewState(
                        title = "目录未更新",
                        sections = listOf(
                            StatusReviewSection(
                                title = "在线预览",
                                summary = "${preview.chapters.size} 章",
                                lines = listOf("已拉取最新在线信息，当前页面显示刷新后的预览。"),
                            ),
                            StatusReviewSection(
                                title = "本地目录",
                                summary = "未更新",
                                lines = listOf(shadowFailure),
                                risk = true,
                                initiallyExpanded = true,
                            ),
                        ),
                        notices = listOf(
                            if (incomplete) {
                                "AO3 返回的目录不完整，为避免破坏本地目录和笔记定位，本次未写入本地。"
                            } else {
                                "本地目录写入未完成，原有章节和阅读位置未受影响。"
                            },
                        ),
                        confirmLabel = "重新刷新",
                        dismissLabel = "保留当前",
                        onConfirm = {
                            viewModelScope.launch { refreshPreview(onNotice) }
                        },
                    )
                    onNotice(
                        UiNotice(
                            text = "已刷新，但本地目录未能更新：$shadowFailure",
                            actionLabel = "查看",
                            long = true,
                            onAction = { _state.update { it.copy(statusReviewDialog = review) } },
                        ),
                    )
                } else {
                    val check = if (rowId > 0L) {
                        runCatching { online.latestUpdateCheck(rowId) }.getOrNull()
                    } else {
                        null
                    }
                    val hasPending = check?.hasSubstantiveUpdate == true && check.confirmKey != null
                    _state.update {
                        it.copy(
                            updateAvailable = hasPending,
                            pendingUpdate = check.takeIf { hasPending },
                            updateDialog = check.takeIf { hasPending },
                        )
                    }
                    if (!hasPending) {
                        onNotice(UiNotice("已刷新（共 ${preview.chapters.size} 章）"))
                    }
                }
            }
            .onFailure { failure ->
                _state.update { it.copy(importBusy = false) }
                onNotice(
                    UiNotice(
                        text = "检查更新失败：" + (failure.message ?: "请稍后重试。"),
                        actionLabel = "重试",
                        long = true,
                        onAction = {
                            viewModelScope.launch { refreshPreview(onNotice) }
                        },
                    ),
                )
            }
    }

    fun dismissActionDialog() {
        _state.update { it.copy(actionDialog = null) }
    }

    fun dismissStatusReviewDialog() {
        _state.update { it.copy(statusReviewDialog = null) }
    }
}
