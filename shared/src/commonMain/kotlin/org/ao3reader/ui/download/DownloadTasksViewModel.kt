package org.ao3reader.ui.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.download.PersistedDownloadTask
import org.ao3reader.core.data.repository.BatchCacheState
import org.ao3reader.core.data.repository.CacheRepository
import org.ao3reader.core.data.repository.DownloadedWork
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.WorkCacheProgress
import org.ao3reader.core.data.repository.WorkDownload
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.translation.TranslationCacheTask
import org.ao3reader.translation.TranslationTaskStatus

/** 任务页的一本作品：正文与翻译各一行，固定顺序。 */
data class DownloadTaskBook(
    val workId: Long,
    val title: String,
    val remoteId: String? = null,
    val body: WorkDownload?,
    val persisted: PersistedDownloadTask? = null,
    val inQueue: Boolean,
    val current: Boolean,
    val translation: TranslationCacheTask?,
    val progress: WorkCacheProgress? = null,
)

data class DownloadTasksState(
    val books: List<DownloadTaskBook> = emptyList(),
    val queue: BatchCacheState? = null,
    val challengeActive: Boolean = false,
)

class DownloadTasksViewModel(
    private val online: OnlineRepository,
    private val library: LibraryRepository,
    private val cache: CacheRepository,
    private val translationCache: TranslationCacheManager,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _downloaded = MutableStateFlow<List<DownloadedWork>>(emptyList())
    val downloaded: StateFlow<List<DownloadedWork>> = _downloaded

    private val _updateReview = MutableStateFlow<org.ao3reader.core.model.UpdateCheck?>(null)
    val updateReview: StateFlow<org.ao3reader.core.model.UpdateCheck?> = _updateReview

    // null 为关闭，空列表为核对中。单本失败仍保留书名及原因。
    private val _batchReview = MutableStateFlow<List<BatchReviewEntry>?>(null)
    internal val batchReview: StateFlow<List<BatchReviewEntry>?> = _batchReview
    private var reviewJob: Job? = null

    fun reviewBatch(ids: List<Long>) {
        if (ids.isEmpty() || _batchReview.value != null) return
        val books = state.value.books.associateBy { it.workId }
        _batchReview.value = emptyList()
        reviewJob = viewModelScope.launch {
            _batchReview.value = withContext(Dispatchers.IO) {
                ids.distinct().map { id ->
                    val book = books[id]
                    val title = book?.title?.takeIf { it.isNotBlank() } ?: "作品 $id"
                    if (book == null || bodyLine(book.body, book.persisted).action != DownloadAction.REVIEW_UPDATE) {
                        return@map BatchReviewEntry(id, title, problem = "任务已移除或状态已变化。")
                    }
                    val key = if (book.body != null) book.body.pendingUpdateKey else book.persisted?.pendingUpdateKey
                    try {
                        val check = online.latestUpdateCheck(id)
                        reviewEntry(id, title, check, key) { indexes -> library.countChapterNotes(id, indexes) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        BatchReviewEntry(id, title, problem = "无法读取更新或笔记信息，请单独重试。")
                    }
                }
            }
        }
    }

    fun closeBatchReview() {
        reviewJob?.cancel()
        _batchReview.value = null
    }

    internal fun confirmBatch(review: List<BatchReviewEntry>, skipRemovals: Boolean, notice: (String) -> Unit) {
        if (_batchReview.value !== review) return
        closeBatchReview()
        val tasks = online.downloadTasks.value.associateBy { it.workId }
        var skipped = 0
        review.selectedForDownload(skipRemovals).forEach { entry ->
            val approval = requireNotNull(entry.approval)
            val live = online.downloads.value[entry.workId]
            val saved = tasks[entry.workId]
            val key = if (live != null) live.pendingUpdateKey else saved?.pendingUpdateKey
            if (bodyLine(live, saved).action != DownloadAction.REVIEW_UPDATE ||
                (key != null && key != approval.confirmKey)) {
                skipped++
            } else {
                online.confirmDownloadUpdate(entry.workId, approval)
            }
        }
        if (skipped > 0) notice("有 $skipped 部作品的任务已变化，已跳过，请重新核对。")
    }

    private val bookBase = combine(
        online.downloads,
        online.downloadTasks,
        online.batchCache,
        translationCache.tasks,
        library.works,
    ) { downloads, persisted, queue, translations, works ->
        val tasksById = persisted.associateBy { it.workId }
        val ids = LinkedHashSet<Long>()
        queue?.ids?.filter { it !in queue.removed }?.forEach { ids += it }
        persisted.filter { it.state != DownloadTaskState.COMPLETED }.forEach { ids += it.workId }
        downloads.values
            .filter { !it.removed && !it.finished }
            .forEach { ids += it.workId }
        translations.forEach { (id, task) ->
            if (task.status != TranslationTaskStatus.COMPLETED) ids += id
        }
        val visible = ids.filter { id ->
            val task = tasksById[id]
            val bodyDone = task?.state == DownloadTaskState.COMPLETED || downloads[id]?.finished == true
            val bodyPending = task != null && task.state != DownloadTaskState.COMPLETED
            val translationPending = translations[id]?.status?.let {
                it != TranslationTaskStatus.COMPLETED
            } ?: false
            bodyPending || translationPending || !bodyDone
        }
        val titles = works.associate { it.id to it.title }
        val remoteIds = works.associate { it.id to it.remoteId }
        visible.map { id ->
            DownloadTaskBook(
                workId = id,
                title = titles[id]
                    ?: tasksById[id]?.title?.takeIf { it.isNotBlank() }
                    ?: translations[id]?.title
                    ?: queue?.takeIf { it.currentWorkId == id }?.currentTitle
                    ?: "作品 $id",
                remoteId = remoteIds[id],
                body = downloads[id],
                persisted = tasksById[id],
                inQueue = queue?.ids?.contains(id) == true,
                current = queue?.currentWorkId == id,
                translation = translations[id],
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val progressById = MutableStateFlow<Map<Long, WorkCacheProgress>>(emptyMap())

    private val books = combine(bookBase, progressById) { list, progress ->
        list.map { it.copy(progress = progress[it.workId]) }
    }

    val state: StateFlow<DownloadTasksState> = combine(
        books,
        online.batchCache,
        online.challenge,
        online.actionChallenge,
    ) { list, queue, challenge, actionChallenge ->
        DownloadTasksState(
            books = list,
            queue = queue,
            challengeActive = challenge != null || actionChallenge != null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadTasksState())

    init {
        refreshDownloaded()
        viewModelScope.launch {
            bookBase.collect { list ->
                progressById.value = runCatching {
                    cache.workProgress(list.map { it.workId })
                }.getOrDefault(emptyMap())
            }
        }
        // 正文下载完成后磁盘上才有文件：只在「已完成」数量变化时重扫，避免进度刷新时反复查库。
        viewModelScope.launch {
            online.downloads
                .map { map -> map.values.count { it.finished } }
                .distinctUntilChanged()
                .collect { refreshDownloaded() }
        }
        viewModelScope.launch {
            settings.translationSettings
                .distinctUntilChanged()
                .collect {
                    refreshDownloaded()
                    refreshProgress()
                }
        }
    }

    fun refreshDownloaded() = viewModelScope.launch {
        val list = runCatching { cache.downloadedWorks() }.getOrDefault(emptyList())
        _downloaded.value = list
        if (list.any { it.chapterCount > 0 && it.translatedChapters < it.totalChapters }) {
            translationCache.backfillChapterMarks(list.map { it.id })
            _downloaded.value = runCatching { cache.downloadedWorks() }.getOrDefault(list)
            refreshProgress()
        }
    }

    fun refreshProgress() = viewModelScope.launch {
        progressById.value = runCatching {
            cache.workProgress(bookBase.value.map { it.workId })
        }.getOrDefault(emptyMap())
    }

    fun pauseBody(
        workId: Long,
        onPaused: () -> Unit,
        onFailure: () -> Unit,
    ) {
        viewModelScope.launch {
            if (online.pauseDownloadAndPersist(workId)) onPaused() else onFailure()
        }
    }

    fun resumeBody(workId: Long) = online.resumeDownload(workId)

    fun reviewUpdate(workId: Long, onUnavailable: (String) -> Unit) {
        viewModelScope.launch {
            val check = runCatching { online.latestUpdateCheck(workId) }.getOrNull()
            if (check != null && check.hasSubstantiveUpdate && check.confirmKey != null) {
                _updateReview.value = check
            } else {
                onUnavailable(check?.errorMessage ?: "原更新已失效，未开始下载。")
            }
        }
    }

    fun retryUpdate(workId: Long) = online.startDownload(workId, update = true)

    fun confirmUpdateReview() {
        val check = _updateReview.value ?: return
        _updateReview.value = null
        viewModelScope.launch {
            val prepared = runCatching {
                online.prepareWorkUpdate(check, org.ao3reader.core.model.UpdateIntent.REDOWNLOAD)
            }.getOrNull()
            val approval = prepared?.approval
            if (approval != null && !prepared.stale) {
                online.confirmDownloadUpdate(check.workId, approval, update = true)
            } else {
                online.startDownload(check.workId, update = true)
            }
        }
    }

    /** 仅收起查看弹窗，不改变待确认任务与更新暂存状态。 */
    fun closeUpdateReview() {
        _updateReview.value = null
    }

    fun deferUpdateReview() {
        val check = _updateReview.value ?: return
        _updateReview.value = null
        viewModelScope.launch {
            online.deferWorkUpdate(check.workId, check.confirmKey)
        }
    }

    fun onLoginSuccess(workId: Long, name: String, session: String) {
        online.saveSession(name, session)
        resumeBody(workId)
    }

    fun onAdultConfirmed(workId: Long) {
        online.grantAdultConsent()
        resumeBody(workId)
    }

    fun republishChallenge(): Boolean = online.republishChallenge()

    fun pauseTranslation(workId: Long) = translationCache.pauseAsync(workId)

    fun resumeTranslation(workId: Long) = translationCache.resumeAsync(workId)

    fun restartTranslation(workId: Long) {
        translationCache.restartAsync(workId)
    }

    fun cancelTranslation(workId: Long) = translationCache.cancelAsync(workId)

    val challenge = online.challenge

    fun confirmChallenge() = online.confirmChallengeManually()

    fun clearChallenge() = online.clearChallenge()

    /** 验证完成后重试所有被挡住的作品。 */
    fun resumeBlocked() {
        state.value.books
            .filter {
                it.body?.blockReason != null ||
                    it.persisted?.blockReason != null
            }
            .forEach { resumeBody(it.workId) }
    }

    fun resumeQueue() = online.resumeQueue()

    fun cancelQueue() = online.cancelBatchCache()

    fun removeTasks(workIds: Collection<Long>) {
        val ids = workIds.distinct()
        if (ids.isEmpty()) return
        online.removeDownloads(ids)
        ids.forEach { translationCache.deleteAsync(it) }
    }

    fun deleteDownloaded(workIds: Collection<Long>) {
        val ids = workIds.distinct()
        if (ids.isEmpty()) return
        ids.forEach { translationCache.deleteAsync(it) }
        viewModelScope.launch {
            cache.deleteDownloaded(ids)
            refreshDownloaded()
        }
    }
}
