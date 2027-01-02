package org.ao3reader.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.data.repository.ImportAbortedException
import org.ao3reader.core.data.repository.ImportOutcome
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.VerificationCoordinator
import org.ao3reader.core.model.RecommendEligibility
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.RecommendationBundle
import org.ao3reader.core.model.RecommendationMode
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.ReadingStatus
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.readingStatus
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.CardTranslationController

data class BatchImport(
    val round: Long = 0L,
    val done: Int = 0,
    val total: Int = 0,
    val currentTitle: String = "",
    val chapterDone: Int = 0,
    val chapterTotal: Int = 0,
)

data class BatchAdultConsent(
    val url: String,
    val remoteIds: Set<String>,
)

internal sealed interface ListingConsent {
    val url: String
    val showDialog: Boolean

    data class Search(
        override val url: String,
        val query: SearchQuery,
        val page: Int,
        override val showDialog: Boolean = true,
    ) : ListingConsent, SearchFailure

    data class Recommend(
        override val url: String,
        val mode: RecommendationMode,
        override val showDialog: Boolean = true,
    ) : ListingConsent
}

internal fun OnlineSearchPage.canGoTo(target: Int): Boolean = when {
    target < 1 || target == currentPage -> false
    target < currentPage -> true
    else -> hasNext && (!maxPageKnown || target <= maxPage)
}

private data class SubmittedSearch(val query: SearchQuery, val page: Int = 1)

internal sealed interface SearchFailure {
    data class Error(val message: String, val canRetry: Boolean) : SearchFailure
    data class Verification(val challenge: OnlineChallenge, val query: SearchQuery, val page: Int) : SearchFailure
}

internal fun searchFailureFor(
    failure: Throwable,
    active: OnlineChallenge?,
    query: SearchQuery,
    page: Int,
    afterConsent: Boolean = false,
): SearchFailure {
    if (failure is Ao3AdultConsentRequired) {
        return ListingConsent.Search(failure.workUrl, query, page, showDialog = !afterConsent)
    }
    if (failure is Ao3ChallengeRequiredException) {
        return SearchFailure.Verification(
            challenge = active ?: OnlineChallenge(failure.url, failure.message.orEmpty()),
            query = query,
            page = page,
        )
    }
    // 无效日期等参数错误只有修改输入才能恢复。网络、限流等仍可就地重试。
    return SearchFailure.Error(
        message = failure.message?.takeIf { it.isNotBlank() } ?: "搜索失败",
        canRetry = failure !is IllegalArgumentException,
    )
}

internal enum class ProfileResetState { Idle, Confirm, Clearing, Failed }

class OnlineViewModel(
    private val repository: OnlineRepository,
    library: LibraryRepository,
    private val settings: SettingsRepository,
    private val verification: VerificationCoordinator,
    private val translationController: CardTranslationController,
    syncRevision: StateFlow<Int>,
    private val recommendRevision: MutableStateFlow<Int>,
    initialScreen: OnlineTab = OnlineTab.Recommend,
    initialRecommendEnabled: Boolean = true,
) : ViewModel() {
    private val recommendEnabled = MutableStateFlow(initialRecommendEnabled)
    val preferences: StateFlow<RecommendPreferences> = repository.recommendPreferences()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecommendPreferences())

    private val _signedIn = MutableStateFlow(repository.signedIn)
    val signedIn: StateFlow<Boolean> = _signedIn

    val recommendProfileEnabled: StateFlow<Boolean> = settings.recommendProfileEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val challenge: StateFlow<OnlineChallenge?> = repository.challenge

    private val _screen = MutableStateFlow(initialScreen)
    val screen: StateFlow<OnlineTab> = _screen

    fun showSearch() {
        _screen.value = OnlineTab.Search
    }

    fun showRecommend() {
        _screen.value = OnlineTab.Recommend
    }

    private var tagStarterDone = false

    fun startFromTag(field: String, value: String) {
        if (tagStarterDone) return
        tagStarterDone = true
        showSearch()
        searchWithTag(field, value)
    }

    /** 卡片译文：key = remoteId；状态与串行队列由 App 级 [CardTranslationController] 持有。 */
    val cardTranslations: StateFlow<Map<String, CardTranslation>> = translationController.states

    private val _markedForLater = MutableStateFlow<List<OnlineWork>>(emptyList())
    val markedForLater: StateFlow<List<OnlineWork>> = _markedForLater
    private val _subscribed = MutableStateFlow<List<OnlineWork>>(emptyList())
    val subscribed: StateFlow<List<OnlineWork>> = _subscribed
    private val _subscribedWithUpdates = MutableStateFlow<Set<String>>(emptySet())
    val subscribedWithUpdates: StateFlow<Set<String>> = _subscribedWithUpdates
    private var pendingSync = false

    /** 状态行归属：0 = 推荐刷新，1 = 后两页同步（避免把一页的提示显示到另一页）。 */
    private val _refreshPage = MutableStateFlow(0)
    val refreshPage: StateFlow<Int> = _refreshPage

    private val _listTopRequests = MutableStateFlow(0)
    val listTopRequests: StateFlow<Int> = _listTopRequests


    fun translateCard(work: OnlineWork) {
        translationController.toggle(
            key = work.remoteId,
            summary = work.summary,
            tags = work.additionalTags,
            title = work.title,
            fandoms = work.fandoms,
            relationships = work.relationships,
        )
    }

    fun clearChallenge() {
        verification.remove(recommendVerifyKey)
        verification.remove(searchVerifyKey)
        repository.clearChallenge()
    }

    fun confirmChallenge() = repository.confirmChallengeManually()

    fun manualConfirmAgoMs(): Long = repository.manualConfirmAgoMs()

    fun retryPending() {
        onVerificationPassed()
        verification.retryAll()
    }

    /** 清掉与验证相关的残留提示，避免"验证完了还显示需要验证"。 */
    fun onVerificationPassed() {
        _refreshError.value = null
        _refreshStatus.value = null
    }

    private val _recommendations = MutableStateFlow<RecommendationBundle?>(null)
    val recommendations: StateFlow<RecommendationBundle?> = _recommendations
    private val _recommendationLoading = MutableStateFlow(false)
    val recommendationLoading: StateFlow<Boolean> = _recommendationLoading

    private val _syncLoading = MutableStateFlow(false)
    val syncLoading: StateFlow<Boolean> = _syncLoading

    private val _refreshStatus = MutableStateFlow<String?>(null)
    val refreshStatus: StateFlow<String?> = _refreshStatus

    /** 上一次刷新失败的原因；下一次刷新开始时清空。 */
    private val _refreshError = MutableStateFlow<String?>(null)
    val refreshError: StateFlow<String?> = _refreshError

    private var pendingMode: RecommendationMode? = null
    private val _recommendConsent = MutableStateFlow<ListingConsent.Recommend?>(null)
    internal val recommendConsent: StateFlow<ListingConsent.Recommend?> = _recommendConsent

    private val recommendVerifyKey = "recommend:" + org.ao3reader.platform.randomUuidString()

    private var recommendGeneration = 0L

    private val _catalog = MutableStateFlow(SearchCatalog())
    val catalog: StateFlow<SearchCatalog> = _catalog

    private val _query = MutableStateFlow(SearchQuery())
    val query: StateFlow<SearchQuery> = _query

    private var submittedSearch: SubmittedSearch? = null

    /** 保留完整分页信息，作品与页码随同一次响应更新。 */
    private val _searchPage = MutableStateFlow<OnlineSearchPage?>(null)
    val searchPage: StateFlow<OnlineSearchPage?> = _searchPage

    private val _searchReadingStatuses = MutableStateFlow<Set<ReadingStatus>>(emptySet())
    val searchReadingStatuses: StateFlow<Set<ReadingStatus>> = _searchReadingStatuses
    private val _searchLoading = MutableStateFlow(false)
    val searchLoading: StateFlow<Boolean> = _searchLoading
    private val searchVerifyKey = "search:" + org.ao3reader.platform.randomUuidString()
    private val _searchFailure = MutableStateFlow<SearchFailure?>(null)
    internal val searchFailure: StateFlow<SearchFailure?> = _searchFailure

    private val _hasSearched = MutableStateFlow(false)
    val hasSearched: StateFlow<Boolean> = _hasSearched

    private val _workCode = MutableStateFlow("")
    val workCode: StateFlow<String> = _workCode

    fun updateWorkCode(value: String) {
        _workCode.value = value
    }

    private val _openWork = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openWork = _openWork.asSharedFlow()

    private val _cachingRemoteId = MutableStateFlow<String?>(null)

    private val _inLibrary = MutableStateFlow<Set<String>>(emptySet())
    val inLibrary: StateFlow<Set<String>> = _inLibrary

    val progressByRemoteId: StateFlow<Map<String, ReadProgress>> = library.progressByRemoteId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** 已读完/追平的在线作品（key = remoteId），与进度一起决定卡片显示哪一态。 */
    val finishedRemoteIds: StateFlow<Set<String>> = library.finishedRemoteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val visibleResults: StateFlow<List<OnlineWork>> = combine(
        _searchPage,
        _searchReadingStatuses,
        progressByRemoteId,
        finishedRemoteIds,
    ) { page, statuses, progress, finished ->
        val results = page?.works.orEmpty()
        if (statuses.isEmpty()) {
            results
        } else {
            results.filter { work ->
                work.readingStatus(
                    progress = progress[work.remoteId],
                    finished = work.remoteId in finished,
                ) in statuses
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setSearchReadingStatuses(statuses: Set<ReadingStatus>) {
        _searchReadingStatuses.value = statuses
    }

    private val _selectionMode = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = _selectionMode

    /** 按 remoteId 保存完整作品信息，入库时复用为 summaryHint。 */
    private val _selected = MutableStateFlow<Map<String, OnlineWork>>(emptyMap())
    val selectedOnline: StateFlow<Map<String, OnlineWork>> = _selected

    private val _batch = MutableStateFlow<BatchImport?>(null)
    val batch: StateFlow<BatchImport?> = _batch

    private val _batchAdultConsent = MutableStateFlow<BatchAdultConsent?>(null)
    val batchAdultConsent: StateFlow<BatchAdultConsent?> = _batchAdultConsent

    private val _syncAdultConsentUrl = MutableStateFlow<String?>(null)
    val syncAdultConsentUrl: StateFlow<String?> = _syncAdultConsentUrl

    private var rememberConsentOnSyncSuccess = false

    private val _batchSummary = MutableStateFlow<String?>(null)
    val batchSummary: StateFlow<String?> = _batchSummary

    private var importJob: Job? = null
    private var batchRound = 0L

    init {
        viewModelScope.launch {
            settings.recommendEnabled.collect { enabled ->
                val wasEnabled = recommendEnabled.value
                recommendEnabled.value = enabled
                if (enabled && !wasEnabled) {
                    val generation = recommendGeneration
                    val cached = repository.cachedRecommendations()
                    if (generation != recommendGeneration) return@collect
                    if (cached != null) {
                        _recommendations.value = cached
                    } else {
                        refreshRecommendations()
                    }
                }
            }
        }
        viewModelScope.launch { _catalog.value = repository.catalog() }
        viewModelScope.launch {
            repository.libraryRemoteIdFlow().collect { _inLibrary.value = it }
        }
        viewModelScope.launch {
            repository.sessionRevision.drop(1).collect {
                // 登录身份变化时先丢弃旧推荐/同步结果，再读取新账号分区。
                recommendGeneration++
                _signedIn.value = repository.signedIn
                _markedForLater.value = emptyList()
                _subscribed.value = emptyList()
                _subscribedWithUpdates.value = emptySet()
                _recommendations.value = null
                _recommendConsent.value = null
                refreshSavedLists()
            }
        }
        refreshSavedLists()
        viewModelScope.launch {
            if (!settings.recommendEnabled.first()) return@launch
            val generation = recommendGeneration
            val cached = repository.cachedRecommendations()
            if (generation != recommendGeneration) return@launch
            if (cached != null) {
                _recommendations.value = cached
            } else {
                refreshRecommendations()
            }
        }
        viewModelScope.launch {
            syncRevision.drop(1).collect {
                if (!recommendEnabled.value) return@collect
                val generation = recommendGeneration
                repository.cachedRecommendations()?.let { fresh ->
                    if (generation == recommendGeneration) _recommendations.value = fresh
                }
            }
        }
        viewModelScope.launch {
            recommendRevision.drop(1).collect {
                lastRecordedSearch = null
                recommendGeneration++
                _recommendations.value = null
                _recommendConsent.value = null
                if (!recommendEnabled.value) {
                    _recommendationLoading.value = false
                    _refreshStatus.value = null
                    pendingMode = null
                    return@collect
                }
                refreshRecommendations(RecommendationMode.RELOAD)
            }
        }
    }

    fun refreshSavedLists() {
        viewModelScope.launch {
            val revision = repository.sessionRevision.value
            val signedIn = repository.signedIn
            _signedIn.value = signedIn
            if (!signedIn) {
                _markedForLater.value = emptyList()
                _subscribed.value = emptyList()
                _subscribedWithUpdates.value = emptySet()
                return@launch
            }
            runCatching { repository.savedRecommendationLists() }.onSuccess { lists ->
                if (revision != repository.sessionRevision.value || !repository.signedIn) return@onSuccess
                _markedForLater.value = lists.markedForLater
                _subscribed.value = lists.subscribed
                _subscribedWithUpdates.value = lists.subscribedWithUpdates
            verification.remove("sync")
            }
        }
    }

    fun refresh(page: Int = 0): Job =
        if (page == 0) refreshRecommendations() else syncSubscriptions()

    /** 失败已经交给全局底部提示条：清掉页面状态，避免重组或返回时重复弹。 */
    fun dismissRefreshError() {
        _refreshError.value = null
    }

    fun goBackBatch(): Job = refreshRecommendations(RecommendationMode.BACK)

    fun refreshRecommendations(mode: RecommendationMode = RecommendationMode.NEXT): Job =
        runRecommendations(mode, afterConsent = false)

    private fun runRecommendations(mode: RecommendationMode, afterConsent: Boolean): Job = viewModelScope.launch {
        if (!settings.recommendEnabled.first()) {
            recommendEnabled.value = false
            return@launch
        }
        if (_recommendationLoading.value) {
            pendingMode = mode
            return@launch
        }
        _listTopRequests.value++
        _recommendConsent.value = null
        _recommendationLoading.value = true
        _refreshPage.value = 0
        _refreshError.value = null
        val generation = ++recommendGeneration
        // 全局验证也可能由搜索或同步触发。只重试确实被挡住的推荐，并合并验证期间的重复点击。
        var blocked = false
        var confirmedDuringLoad = false
        verification.await(recommendVerifyKey) {
            if (generation == recommendGeneration) {
                if (blocked) refreshRecommendations(mode) else confirmedDuringLoad = true
            }
        }
        try {
            _refreshStatus.value = if (mode == RecommendationMode.BACK) "回到上一批…" else "正在刷新推荐"
            val useProfile = settings.recommendProfileEnabled.first()
            val next = repository.recommendations(mode, useProfile) { message ->
                if (generation == recommendGeneration) _refreshStatus.value = message
            }
            if (generation != recommendGeneration) return@launch
            _recommendations.value = merge(_recommendations.value, next)
            blocked = next.emptyReason == "CHALLENGE_REQUIRED"
            next.adultConsentUrl?.let { url ->
                _recommendConsent.value = ListingConsent.Recommend(url, mode, showDialog = !afterConsent)
                pendingMode = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (generation == recommendGeneration) {
                blocked = failure is Ao3ChallengeRequiredException
                if (!blocked) _refreshError.value = failure.message ?: "刷新失败"
            }
        } finally {
            if (!blocked) verification.remove(recommendVerifyKey)
            if (generation == recommendGeneration) {
                _recommendationLoading.value = false
                _refreshStatus.value = null
                if (blocked) pendingMode = if (confirmedDuringLoad) mode else null
            }
            pendingMode?.let { next ->
                pendingMode = null
                _recommendationLoading.value = false
                refreshRecommendations(next)
            }
        }
    }

    fun syncSubscriptions(): Job = viewModelScope.launch {
        if (!repository.signedIn) {
            _signedIn.value = false
            _markedForLater.value = emptyList()
            _subscribed.value = emptyList()
            _subscribedWithUpdates.value = emptySet()
            return@launch
        }
        if (_syncLoading.value) {
            pendingSync = true
            return@launch
        }
        verification.await("sync") { syncSubscriptions() }
        val sessionRevision = repository.sessionRevision.value
        _listTopRequests.value++
        _syncLoading.value = true
        _refreshPage.value = 1
        _refreshError.value = null
        try {
            _refreshStatus.value = "同步中…"
            val result = repository.syncAll { message -> _refreshStatus.value = message }
            if (result.needsAdultConsent) {
                verification.remove("sync")
                _syncAdultConsentUrl.value = result.adultConsentUrl
                return@launch
            }
            if (result.error != null) {
                _refreshError.value = result.error
                if (!result.needsVerification) verification.remove("sync")
                return@launch
            }
            if (sessionRevision != repository.sessionRevision.value || !repository.signedIn) return@launch
            _refreshStatus.value = "读取中…"
            val lists = repository.savedRecommendationLists()
            if (sessionRevision != repository.sessionRevision.value || !repository.signedIn) return@launch
            _markedForLater.value = lists.markedForLater
            _subscribed.value = lists.subscribed
            _subscribedWithUpdates.value = lists.subscribedWithUpdates
            verification.remove("sync")
            // 确认后的同步成功时才保存成人内容偏好。
            if (rememberConsentOnSyncSuccess) {
                rememberConsentOnSyncSuccess = false
                repository.rememberAdultConsent()
            }
        } catch (failure: Exception) {
            _refreshError.value = failure.message ?: "同步失败"
        } finally {
            _syncLoading.value = false
            _refreshStatus.value = null
            if (pendingSync) {
                pendingSync = false
                syncSubscriptions()
            }
        }
    }

    private fun merge(old: RecommendationBundle?, next: RecommendationBundle): RecommendationBundle =
        if (next.recommended.isEmpty() && old?.recommended?.isNotEmpty() == true) {
            next.copy(
                recommended = old.recommended,
                scores = old.scores,
                trustedTags = old.trustedTags,
                relaxationLevels = old.relaxationLevels,
                fetchedAt = old.fetchedAt,
                fromCache = old.fromCache,
                stale = old.stale,
            )
        } else {
            next
        }

    fun applyRecommendPreferences(
        preferences: RecommendPreferences,
        profileEnabled: Boolean,
    ) = viewModelScope.launch {
        val normalized = preferences.copy(profileEnabled = profileEnabled).normalized()
        val current = repository.recommendPreferencesOnce()
        if (normalized.sameContentAs(current)) return@launch

        settings.setRecommendProfileEnabled(profileEnabled)
        repository.saveRecommendPreferences(normalized)
        recommendGeneration++
        _recommendations.value = null
        refreshRecommendations(RecommendationMode.RELOAD)
    }

    private val _profileReset = MutableStateFlow(ProfileResetState.Idle)
    internal val profileReset: StateFlow<ProfileResetState> = _profileReset

    internal fun requestProfileReset() {
        _profileReset.compareAndSet(ProfileResetState.Idle, ProfileResetState.Confirm)
    }

    internal fun dismissProfileReset() {
        if (_profileReset.value != ProfileResetState.Clearing) _profileReset.value = ProfileResetState.Idle
    }

    internal fun clearRecommendProfile() {
        if (!_profileReset.compareAndSet(ProfileResetState.Confirm, ProfileResetState.Clearing)) return
        viewModelScope.launch {
            try {
                repository.clearRecommendProfile()
                recommendRevision.value += 1
                _profileReset.value = ProfileResetState.Idle
            } catch (cancelled: CancellationException) {
                _profileReset.value = ProfileResetState.Idle
                throw cancelled
            } catch (_: Exception) {
                _profileReset.value = ProfileResetState.Failed
            }
        }
    }

    fun updateQuery(transform: (SearchQuery) -> SearchQuery) {
        _query.value = transform(_query.value)
    }

    private var searchSeq = 0

    /** 只有主动搜索才读取草稿和作品编码，新条件始终从第一页开始。 */
    fun search(): Job = runSearch(SubmittedSearch(_query.value), code = _workCode.value.trim())

    fun goToSearchPage(page: Int): Job? {
        val submitted = submittedSearch ?: return null
        val current = _searchPage.value ?: return null
        if (_searchLoading.value || !current.canGoTo(page)) return null
        return runSearch(submitted.copy(page = page))
    }

    fun retrySearch(): Job? {
        if ((_searchFailure.value as? SearchFailure.Error)?.canRetry != true) return null
        val failed = submittedSearch ?: return null
        return runSearch(failed)
    }

    internal fun resumeVerifiedSearch(blocked: SearchFailure.Verification) {
        if (_searchFailure.value === blocked) runSearch(SubmittedSearch(blocked.query, blocked.page))
    }

    internal fun showListingConsent(pending: ListingConsent, show: Boolean) {
        when (pending) {
            is ListingConsent.Search -> _searchFailure.compareAndSet(pending, pending.copy(showDialog = show))
            is ListingConsent.Recommend -> _recommendConsent.compareAndSet(pending, pending.copy(showDialog = show))
        }
    }

    internal fun confirmListingConsent(pending: ListingConsent) {
        when (pending) {
            is ListingConsent.Search -> {
                if (!_searchFailure.compareAndSet(pending, null)) return
                repository.grantAdultConsent()
                runSearch(SubmittedSearch(pending.query, pending.page), afterConsent = true)
            }
            is ListingConsent.Recommend -> {
                if (!_recommendConsent.compareAndSet(pending, null)) return
                repository.grantAdultConsent()
                runRecommendations(pending.mode, afterConsent = true)
            }
        }
    }

    private fun runSearch(
        request: SubmittedSearch,
        code: String = "",
        afterConsent: Boolean = false,
    ): Job = viewModelScope.launch {
        verification.remove(searchVerifyKey)
        _searchFailure.value = null
        if (code.isNotEmpty()) {
            searchSeq++
            _searchLoading.value = false
            _hasSearched.value = true
            if (code.all(Char::isDigit)) {
                _workCode.value = ""
                _openWork.tryEmit(code)
            } else {
                _searchFailure.value = SearchFailure.Error("搜索失败", canRetry = false)
            }
            return@launch
        }
        val profileRevision = repository.profileRevision
        val seq = ++searchSeq
        _hasSearched.value = true
        _listTopRequests.value++
        _searchLoading.value = true
        val (query, page) = request
        val previousPage = _searchPage.value?.takeIf { submittedSearch?.query == query }
        submittedSearch = request
        if (previousPage == null || (page == 1 && previousPage.currentPage == 1)) {
            _searchPage.value = null
        }
        val outcome = try {
            Result.success(repository.search(query, page))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
        if (seq != searchSeq) return@launch
        outcome.onSuccess {
            if (afterConsent) repository.rememberAdultConsent()
            if (profileRevision == repository.profileRevision) recordSearchOnce(page, query, profileRevision)
            _searchPage.value = it
        }.onFailure { failure ->
            val active = challenge.value
            val problem = searchFailureFor(failure, active, query, page, afterConsent)
            if (problem is ListingConsent.Search) _searchPage.value = previousPage
            _searchFailure.value = problem
            if (problem is SearchFailure.Verification && active != null) {
                verification.await(searchVerifyKey) { resumeVerifiedSearch(problem) }
            }
        }
        _searchLoading.value = false
    }

    private var lastRecordedSearch: String? = null

    private fun recordSearchOnce(page: Int, query: SearchQuery, revision: Long) {
        if (page != 1) return
        val key = query.toString()
        if (key == lastRecordedSearch) return
        lastRecordedSearch = key
        viewModelScope.launch { runCatching { repository.recordSearchBehavior(query, revision) } }
    }

    fun searchWithAuthor(author: String) {
        val name = author.trim()
        if (name.isEmpty() || name.equals("Unknown creator", ignoreCase = true)) return
        _workCode.value = ""
        _query.value = SearchQuery(creator = name)
        search()
    }

    fun searchWithTag(field: String, value: String) {
        // 书库/首页的作者入口复用同一条「标签搜索层」导航：field = creator 时按作者搜索。
        if (field == "creator") {
            searchWithAuthor(value)
            return
        }
        _workCode.value = ""
        _query.value = when (field) {
            "fandom" -> _query.value.copy(fandoms = value)
            "relationship" -> _query.value.copy(relationships = value)
            "freeform" -> _query.value.copy(additionalTags = value)
            "character" -> _query.value.copy(characters = value)
            else -> _query.value
        }
        search()
    }

    suspend fun suggestions(type: String, term: String): TagSuggestionResult = repository.suggestions(type, term)

    fun enterSelectionMode() = enterSelection(initial = null)

    fun startSelection(work: OnlineWork) = enterSelection(initial = work)

    private fun enterSelection(initial: OnlineWork?) {
        _selectionMode.value = true
        if (initial != null && initial.remoteId !in _inLibrary.value) {
            _selected.value = _selected.value + (initial.remoteId to initial)
        }
        viewModelScope.launch {
            val ids = repository.libraryRemoteIds()
            _inLibrary.value = ids
            if (initial != null && initial.remoteId in ids) {
                _selected.value = _selected.value - initial.remoteId
            }
        }
    }

    fun exitSelectionMode() {
        verification.remove(IMPORT_VERIFY_KEY)
        _selectionMode.value = false
        _selected.value = emptyMap()
    }

    fun toggleOnlineSelected(work: OnlineWork) {
        if (!_selectionMode.value) return
        if (work.remoteId in _inLibrary.value) return
        val current = _selected.value
        _selected.value = if (work.remoteId in current) {
            current - work.remoteId
        } else {
            current + (work.remoteId to work)
        }
    }

    fun selectableIn(visible: List<OnlineWork>): List<OnlineWork> =
        visible.filterNot { it.remoteId in _inLibrary.value }

    fun toggleSelectAll(visible: List<OnlineWork>) {
        val selectable = selectableIn(visible)
        if (selectable.isEmpty()) return
        val current = _selected.value
        val allSelected = selectable.all { it.remoteId in current }
        _selected.value = if (allSelected) {
            current - selectable.map { it.remoteId }.toSet()
        } else {
            current + selectable.associateBy { it.remoteId }
        }
    }

    fun clearBatchSummary() {
        _batchSummary.value = null
    }

    /** 把选中的作品串行入库。 */
    fun importSelected() {
        if (importJob?.isActive == true) return
        startImport(_selected.value.values.toList(), rememberConsentOnSuccess = false)
    }

    private fun startImport(works: List<OnlineWork>, rememberConsentOnSuccess: Boolean) {
        if (works.isEmpty()) return
        val round = ++batchRound
        importJob = viewModelScope.launch {
            _batch.value = BatchImport(round = round, total = works.size)
            try {
                val outcomes = repository.addManyToLibrary(works, _inLibrary.value) { done, total, current, chapterDone, chapterTotal ->
                    _batch.value = BatchImport(
                        round = round,
                        done = done,
                        total = total,
                        currentTitle = current.title,
                        chapterDone = chapterDone,
                        chapterTotal = chapterTotal,
                    )
                }
                verification.remove(IMPORT_VERIFY_KEY)
                finishBatch(outcomes, aborted = false)
                if (rememberConsentOnSuccess && outcomes.any { it.ok }) {
                    repository.rememberAdultConsent()
                }
            } catch (aborted: ImportAbortedException) {
                finishBatch(aborted.done, aborted = true)
                verification.await(IMPORT_VERIFY_KEY) { importSelected() }
            } catch (cancelled: CancellationException) {
                verification.remove(IMPORT_VERIFY_KEY)
                _batch.value = null
                throw cancelled
            }
        }
    }

    fun confirmBatchAdultConsent() {
        val pending = _batchAdultConsent.value ?: return
        _batchAdultConsent.value = null
        val works = pending.remoteIds.mapNotNull { _selected.value[it] }
        if (works.isEmpty()) return
        repository.grantAdultConsent()
        startImport(works, rememberConsentOnSuccess = true)
    }

    fun dismissBatchAdultConsent() {
        _batchAdultConsent.value = null
    }

    fun confirmSyncAdultConsent() {
        _syncAdultConsentUrl.value = null
        repository.grantAdultConsent()
        rememberConsentOnSyncSuccess = true
        syncSubscriptions()
    }

    fun dismissSyncAdultConsent() {
        _syncAdultConsentUrl.value = null
        rememberConsentOnSyncSuccess = false
    }

    fun cancelImport() {
        verification.remove(IMPORT_VERIFY_KEY)
        importJob?.cancel()
        importJob = null
        _batch.value = null
    }

    private fun finishBatch(outcomes: List<ImportOutcome>, aborted: Boolean) {
        val imported = outcomes.filter { it.ok }.map { it.remoteId }.toSet()
        _inLibrary.value = _inLibrary.value + imported
        _selected.value = _selected.value - imported
        _batch.value = null
        _batchSummary.value = batchMessage(outcomes, aborted)
        if (!aborted) {
            val consent = outcomes.filter { it.needsAdultConsent }
            val url = consent.firstNotNullOfOrNull { it.adultConsentUrl }
            if (url != null) {
                _batchAdultConsent.value = BatchAdultConsent(
                    url = url,
                    remoteIds = consent.map { it.remoteId }.toSet(),
                )
            }
        }
        if (!aborted && _selected.value.isEmpty()) exitSelectionMode()
    }

    private fun batchMessage(outcomes: List<ImportOutcome>, aborted: Boolean): String {
        val ok = outcomes.count { it.ok }
        val skipped = outcomes.count { it.skipped }
        val consent = outcomes.count { it.needsAdultConsent }
        val failed = outcomes.count { !it.ok && !it.skipped && !it.needsAdultConsent }
        val parts = mutableListOf("已入库 $ok 本")
        if (skipped > 0) parts += "跳过 $skipped 本"
        if (consent > 0) parts += "$consent 本需确认成人内容"
        if (failed > 0) parts += "失败 $failed 本"
        return parts.joinToString("，") +
            if (aborted) "；确认验证后将自动继续剩余 ${_selected.value.size} 本" else ""
    }

    override fun onCleared() {
        verification.remove(recommendVerifyKey)
        verification.remove(searchVerifyKey)
        verification.remove(IMPORT_VERIFY_KEY)
        super.onCleared()
    }

    fun addToLibrary(remoteId: String, onAdded: (Long) -> Unit, onError: (String) -> Unit): Job = viewModelScope.launch {
        if (_cachingRemoteId.value != null) return@launch
        verification.await("addToLibrary:$remoteId") { addToLibrary(remoteId, onAdded, onError) }
        _cachingRemoteId.value = remoteId
        runCatching { repository.addToLibrary(remoteId) }
            .onSuccess {
                verification.remove("addToLibrary:$remoteId")
                _inLibrary.value = _inLibrary.value + remoteId
                onAdded(it)
            }
            .onFailure { onError(it.message ?: "加入书库失败") }
        _cachingRemoteId.value = null
    }

    private companion object {
        const val IMPORT_VERIFY_KEY = "importSelected"
    }
}

