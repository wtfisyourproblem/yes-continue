package org.ao3reader.core.data.repository

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.ao3reader.core.data.db.DownloadBatchEntity
import org.ao3reader.core.data.db.DownloadBlockReason
import org.ao3reader.core.data.db.DownloadPhase
import org.ao3reader.core.data.db.DownloadTaskEntity
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.db.dao.DownloadDao
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.TranslationDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.download.DownloadTaskStore
import org.ao3reader.core.data.download.PersistedDownloadTask
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.CacheStatus
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.UpdateApproval
import org.ao3reader.core.model.UpdateIntent
import org.ao3reader.core.model.WorkUpdateDiff

private fun WorkUpdateDiff?.downloadReviewMessage(): String =
    if (this != null && downloadTitleIssues.isNotEmpty()) "存在待核对的问题" else "发现更新，等待确认"

class DownloadCoordinator(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val notesDao: NotesDao,
    private val translationDao: TranslationDao,
    private val downloadDao: DownloadDao,
    private val library: LibraryRepository,
    private val sync: WorkSyncCoordinator,
    private val cacheStore: CachedWorkStore,
) {
    private val client: Ao3Client get() = session.client

    private val cachedWorkService = CachedWorkService(
        session = session,
        workDao = workDao,
        notesDao = notesDao,
        translationDao = translationDao,
        library = library,
        cacheStore = cacheStore,
        onProgress = { progress ->
            publishDownload(
                workId = progress.workId,
                done = progress.done,
                total = progress.total,
                indeterminate = progress.indeterminate,
                phase = progress.phase,
                finished = progress.finished,
                message = progress.message,
            )
        },
        recheckTarget = sync::recheckTarget,
        verifyBodies = sync::verifyBodiesLocked,
        onCommitted = { committedWorkId, appliedDiff ->
            sync.markDownloadedUpdateApplied(committedWorkId, appliedDiff)
        },
    )

    /** 下载状态落库的串行闸门：同一 workId 的写入排队，晚到的旧指纹写入被丢弃。 */
    private val downloadPersistGate = org.ao3reader.core.data.download.DownloadPersistGate()

    private val _downloadsReconciled = MutableStateFlow(false)

    val downloadsReconciled: StateFlow<Boolean> = _downloadsReconciled.asStateFlow()

    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val jobsLock = PlatformLock()

    private val downloadJobs = mutableMapOf<Long, Job>()

    private val activeDownloads = mutableSetOf<Long>()

    private val userPausedDownloads = mutableSetOf<Long>()

    private val removedDownloads = mutableSetOf<Long>()

    private val downloadGate = Semaphore(1)
    private val batchPersistGate = Semaphore(1)

    private val _downloads = MutableStateFlow<Map<Long, WorkDownload>>(emptyMap())

    val downloads: StateFlow<Map<Long, WorkDownload>> = _downloads.asStateFlow()

    private val _batchCache = MutableStateFlow<BatchCacheState?>(null)

    val batchCache: StateFlow<BatchCacheState?> = _batchCache.asStateFlow()

    private var batchCacheJob: Job? = null

    private val downloadTaskStore = DownloadTaskStore(workDao, downloadDao, cacheStore)

    val downloadTasks: StateFlow<List<PersistedDownloadTask>> =
        downloadTaskStore.tasks.stateIn(downloadScope, SharingStarted.Eagerly, emptyList())

    val downloadBatch: StateFlow<DownloadBatchEntity?> =
        downloadTaskStore.batch.stateIn(downloadScope, SharingStarted.Eagerly, null)

    /** 当前批次的 id；单本下载为 null。 */
    @Volatile
    private var currentBatchId: String? = null

    private val downloadAttempts = mutableMapOf<Long, Long>()

    suspend fun reconcileDownloads(): org.ao3reader.core.data.download.ReconcileResult {
        cacheStore.pruneAbandonedReviews()
        val result = downloadTaskStore.reconcileOnStartup()
        _downloadsReconciled.value = true
        return result
    }

    fun startDownload(workId: Long, update: Boolean = false) {
        startDownloadInternal(workId, update, fromQueue = false)
    }

    /** 用户确认了差异后继续待确认的下载；确认对象必须与当前待确认差异一致。 */
    fun confirmDownloadUpdate(workId: Long, approval: UpdateApproval, update: Boolean = true) {
        startDownloadInternal(workId, update, fromQueue = false, approval = approval)
    }

    /** 用户已知晓失效/错位风险后，重新拉取远端最新内容并强制替换本地正文。 */
    fun forceUpdateDownload(workId: Long) {
        startDownloadInternal(workId, update = true, fromQueue = false, forceReplace = true)
    }

    fun resumeDownload(workId: Long) {
        val update = _downloads.value[workId]?.update ?: false
        startDownload(workId, update)
    }

    private fun startDownloadInternal(
        workId: Long,
        update: Boolean,
        fromQueue: Boolean,
        approval: UpdateApproval? = null,
        forceReplace: Boolean = false,
    ) {
        if (workId <= 0L) return
        jobsLock.withSync {
            val state = _batchCache.value
            if (state != null && workId in state.removed) {
                if (fromQueue) return
                if (state.running && state.ids.indexOf(workId) >= state.nextIndex) {
                    val removed = state.removed - workId
                    _batchCache.value = state.copy(
                        removed = removed,
                        total = state.ids.count { it !in removed },
                    )
                }
            }
            if (!activeDownloads.add(workId)) {
                // 弹窗可能在等待状态落库前就被确认。仅允许接管同一条已暂停的确认任务。
                val pending = _downloads.value[workId]
                if (approval == null || pending?.awaitingUpdate != true ||
                    pending.pendingUpdateKey != approval.confirmKey) return
            }
            removedDownloads.remove(workId)
            userPausedDownloads.remove(workId)
            val attempt = (downloadAttempts[workId] ?: 0L) + 1L
            downloadAttempts[workId] = attempt
            downloadPersistGate.forget(workId)
            publishDownload(workId, update = update, clearMessage = true)
            downloadJobs[workId] = downloadScope.launch {
                var finished = false
                try {
                    downloadGate.withPermit { runDownload(workId, update, approval, forceReplace) }
                    finished = _downloads.value[workId]?.finished == true
                } catch (cancelled: CancellationException) {
                    if (jobsLock.withSync { downloadAttempts[workId] } != attempt) throw cancelled
                    publishDownload(
                        workId,
                        paused = true,
                        pausedByUser = jobsLock.withSync { workId in userPausedDownloads },
                    )
                    throw cancelled
                } catch (failure: Throwable) {
                    if (jobsLock.withSync { downloadAttempts[workId] } != attempt) return@launch
                    if (failure is CachedWorkService.ApprovalRequired) {
                        failure.check.confirmKey?.let { key ->
                            downloadScope.launch {
                                kotlinx.coroutines.delay(CachedWorkStore.REVIEW_LIFETIME_MS)
                                cacheStore.expireReview(workId, key)
                            }
                        }
                        publishDownload(
                            workId, paused = true, update = update, awaitingUpdate = true,
                            pendingUpdateKey = failure.check.confirmKey,
                            message = failure.check.diff.downloadReviewMessage(),
                        )
                        persistDownloadStateNow(workId, null)
                        return@launch
                    }
                    if (failure is CachedWorkService.CommitRejectedException) {
                        publishDownload(
                            workId,
                            paused = true,
                            failed = true,
                            failureAction = DownloadFailureAction.REVIEW,
                            canForceUpdate = failure.allowForceUpdate,
                            update = update,
                            message = failure.message ?: "更新已失效，请重新核对。",
                        )
                        return@launch
                    }
                    val challenged = failure is Ao3ChallengeRequiredException
                    val needsLogin = failure is org.ao3reader.core.data.online.Ao3AuthenticationRequired
                    val needsAdult = failure is Ao3AdultConsentRequired
                    val blocked = challenged || needsLogin || needsAdult
                    session.noteFailure(failure)
                    publishDownload(
                        workId,
                        paused = true,
                        pausedByUser = false,
                        failed = !blocked,
                        update = update,
                        blockReason = when {
                            challenged -> DownloadBlockReason.CHALLENGE
                            needsLogin -> DownloadBlockReason.LOGIN
                            needsAdult -> DownloadBlockReason.ADULT
                            else -> null
                        },
                        message = when {
                            challenged -> "AO3 需要验证，完成后重试。"
                            needsLogin -> "AO3 登录已失效，请先登录。"
                            needsAdult -> "需要先确认成人内容。"
                            else -> failure.toUserMessage()
                        },
                    )
                } finally {
                    jobsLock.withSync {
                        if (downloadAttempts[workId] == attempt) {
                            downloadJobs.remove(workId)
                            activeDownloads.remove(workId)
                        }
                    }
                }
                if (finished && !fromQueue) resumePausedBatchAfter(workId)
            }
        }
    }

    fun pauseAllDownloads() {
        cancelBatchCache()
        val ids = jobsLock.withSync { downloadJobs.keys.toList() }
        if (ids.isEmpty()) return
        downloadScope.launch {
            ids.forEach { pauseDownloadAndPersist(it) }
        }
    }

    fun pauseDownload(workId: Long) {
        downloadScope.launch { pauseDownloadAndPersist(workId) }
    }

    suspend fun pauseDownloadAndPersist(workId: Long): Boolean {
        if (workId <= 0L) return false
        val job = jobsLock.withSync {
            userPausedDownloads.add(workId)
            downloadJobs.remove(workId)
        }
        job?.cancel()
        val snapshot = publishDownload(workId, paused = true, pausedByUser = true)
        return persistDownloadStateNow(workId, snapshot)
    }

    fun cancelSync(workId: Long) {
        val job = jobsLock.withSync {
            activeDownloads.remove(workId)
            downloadJobs.remove(workId)
        }
        job?.cancel()
        publishDownload(workId, paused = true, message = "已取消")
    }

    fun removeDownloads(workIds: Collection<Long>) {
        val ids = workIds.distinct().filter { it > 0L }.toSet()
        if (ids.isEmpty()) return
        removeFromBatch(ids)
        ids.forEach { markDownloadRemoved(it) }
        refreshPendingCount()
        downloadScope.launch {
            downloadPersistGate.withLocks(ids) {
                val stillRemoved = jobsLock.withSync { ids.filter { it in removedDownloads } }
                if (stillRemoved.isNotEmpty()) runCatching { downloadTaskStore.remove(stillRemoved) }
            }
            persistBatch()
        }
    }

    private fun removeFromBatch(ids: Set<Long>) {
        jobsLock.withSync {
            val state = _batchCache.value
            if (state != null) {
                val inQueue = state.ids.filter { it in ids }.toSet()
                if (inQueue.isNotEmpty()) {
                    if (state.running) {
                        val removed = state.removed + inQueue
                        _batchCache.value = state.copy(
                            removed = removed,
                            total = state.ids.count { it !in removed },
                        )
                    } else {
                        val remaining = state.ids.filterNot { it in inQueue }
                        val next = state.ids.take(state.nextIndex).count { it !in inQueue }
                        _batchCache.value = if (remaining.isEmpty()) null else state.copy(
                            ids = remaining,
                            total = remaining.size,
                            nextIndex = next.coerceAtMost(remaining.size),
                            done = state.done.coerceAtMost(next),
                            currentWorkId = state.currentWorkId?.takeIf { it !in inQueue },
                            currentTitle = if (state.currentWorkId?.let { it in inQueue } == true) "" else state.currentTitle,
                        )
                    }
                }
            }
        }
    }

    /** 暂缓只结束同一差异对应的等待任务。移除信号也会让等待正文的译文任务退出。 */
    internal suspend fun dismissPendingDownload(workId: Long, key: String) {
        kotlinx.coroutines.withContext(Dispatchers.IO) { cacheStore.discardReview(workId, key) }
        downloadPersistGate.withLocks(listOf(workId)) {
            val saved = downloadTaskStore.task(workId)
            val dismissed = jobsLock.withSync {
                val current = _downloads.value[workId]
                val matches = if (current != null) {
                    current.awaitingUpdate && current.pendingUpdateKey == key
                } else {
                    saved?.state == DownloadTaskState.AWAITING_UPDATE && saved.pendingUpdateKey == key
                }
                if (matches) {
                    removeFromBatch(setOf(workId))
                    markDownloadRemoved(workId)
                }
                matches
            }
            if (dismissed) {
                downloadTaskStore.remove(workId)
                refreshPendingCount()
                persistBatch()
            }
        }
    }

    private fun markDownloadRemoved(workId: Long) {
        _downloads.value[workId]?.pendingUpdateKey?.let { key ->
            downloadScope.launch { cacheStore.discardReview(workId, key) }
        }
        val job = jobsLock.withSync {
            removedDownloads += workId
            userPausedDownloads.remove(workId)
            activeDownloads.remove(workId)
            downloadJobs.remove(workId)
        }
        job?.cancel()
        _downloads.update { map ->
            val previous = map[workId] ?: return@update map
            if (previous.finished) return@update map
            map + (workId to previous.copy(
                paused = true,
                pausedByUser = false,
                finished = false,
                failed = false,
                removed = true,
                awaitingUpdate = false,
                pendingUpdateKey = null,
                message = null,
            ))
        }
    }

    /** 提示已被界面消费，清掉避免重组时重复弹出。 */
    fun clearDownloadMessage(workId: Long) {
        _downloads.update { map ->
            val current = map[workId] ?: return@update map
            if (current.message == null) map else map + (workId to current.copy(message = null))
        }
    }

    fun isCached(workId: Long): Boolean = cachedWorkService.isCached(workId)

    fun cachedFormatLabel(workId: Long): String? = cachedWorkService.cachedFormatLabel(workId)

    suspend fun cachedChapterStats(workId: Long, settings: TranslationSettings): CachedChapterStats? =
        cachedWorkService.cachedChapterStats(workId, settings)

    fun isDownloading(workId: Long): Boolean =
        _downloads.value[workId]?.let { !it.removed && !it.finished && !it.paused } == true

    fun enqueueDownloads(workIds: List<Long>, withTranslation: Boolean = false) {
        val ids = workIds.distinct().filter { it > 0L }
        if (ids.isEmpty()) return
        jobsLock.withSync {
            val current = _batchCache.value
            if (current != null && (current.running || current.paused)) {
                val merged = (current.ids + ids).distinct()
                val added = merged - current.ids.toSet()
                val removed = current.removed - ids.toSet()
                _batchCache.value = current.copy(
                    ids = merged,
                    total = merged.count { it !in removed },
                    removed = removed,
                    withTranslation = current.withTranslation || withTranslation,
                    message = null,
                )
                persistQueuedRows(added, currentBatchId)
                persistBatch()
                if (current.paused && !current.running) resumeQueue()
                return
            }
            val batchId = "b${org.ao3reader.core.model.currentTimeMillis()}"
            currentBatchId = batchId
            _batchCache.value = BatchCacheState(
                ids = ids,
                total = ids.size,
                withTranslation = withTranslation,
            )
            persistQueuedRows(ids.toSet(), batchId)
            persistBatch()
            batchCacheJob = downloadScope.launch { runQueue(0) }
        }
    }

    fun resumeQueue() {
        jobsLock.withSync {
            val state = _batchCache.value ?: return
            if (state.running) return
            if (state.nextIndex >= state.ids.size) {
                _batchCache.value = null
                return
            }
            _batchCache.value = state.copy(
                running = true,
                paused = false,
                cancelled = false,
                stopReason = null,
                currentWorkId = null,
                currentTitle = "",
                message = null,
            )
            batchCacheJob = downloadScope.launch { runQueue(state.nextIndex) }
        }
    }

    private fun resumePausedBatchAfter(workId: Long) {
        var next = -1
        var remaining = 0
        jobsLock.withSync {
            val state = _batchCache.value ?: return
            if (state.running || !state.paused) return
            if (workId in state.removed) return
            if (state.ids.getOrNull(state.nextIndex) != workId) return

            var index = state.nextIndex + 1
            while (index < state.ids.size && state.ids[index] in state.removed) index++
            val total = state.ids.count { it !in state.removed }
            _batchCache.value = state.copy(
                done = if (state.done < total) state.done + 1 else state.done,
                nextIndex = index,
                currentWorkId = null,
                currentTitle = "",
                paused = false,
                stopReason = null,
                message = null,
            )
            next = index
            remaining = total
        }
        if (next >= remaining) {
            publishQueueFinished(next, cancelled = false, paused = false, stopReason = null)
        } else {
            resumeQueue()
        }
    }

    fun cancelBatchCache() {
        val current = _batchCache.value?.currentWorkId
        batchCacheJob?.cancel()
        if (current != null) {
            pauseDownload(current)
            clearDownloadMessage(current)
        }
    }

    fun clearBatchCache() {
        val state = _batchCache.value ?: return
        if (state.running) return
        if (state.paused || state.cancelled || state.awaitingConfirmation > 0 || state.nextIndex < state.ids.size) {
            _batchCache.value = state.copy(message = null)
            return
        }
        _batchCache.value = null
    }

    private fun persistQueuedRows(ids: Collection<Long>, batchId: String?) {
        if (ids.isEmpty()) return
        downloadScope.launch {
            val snapshot = _batchCache.value
            runCatching {
                // 读写任务状态须持有同一把 workId 锁，避免覆盖并发写入的暂停状态。
                downloadPersistGate.withLocks(ids) {
                    val rows = ids.mapNotNull { id ->
                        if (jobsLock.withSync { id in removedDownloads }) return@mapNotNull null
                        val existing = downloadTaskStore.task(id)
                        if (existing != null &&
                            existing.state != DownloadTaskState.QUEUED &&
                            existing.state != DownloadTaskState.INTERRUPTED
                        ) {
                            return@mapNotNull null
                        }
                        DownloadTaskEntity(
                            workId = id,
                            title = workDao.work(id)?.title.orEmpty(),
                            state = DownloadTaskState.QUEUED.name,
                            phase = DownloadPhase.INDEX.name,
                            attemptId = jobsLock.withSync { downloadAttempts[id] ?: 0L },
                            queueOrder = snapshot?.ids?.indexOf(id)?.takeIf { it >= 0 } ?: -1,
                            batchId = batchId,
                            updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                        )
                    }
                    downloadTaskStore.saveAll(rows)
                }
            }
        }
    }

    private fun persistBatch() {
        downloadScope.launch {
            batchPersistGate.withPermit {
                val batchId = currentBatchId ?: return@withPermit
                val state = _batchCache.value
                runCatching {
                    if (state == null) {
                        downloadTaskStore.clearBatch()
                        return@runCatching
                    }
                    val skipped = state.removed.count { it in state.ids }
                    val total = state.ids.count { it !in state.removed }
                    downloadTaskStore.saveBatch(
                        DownloadBatchEntity(
                            batchId = batchId,
                            withTranslation = state.withTranslation,
                            createdAt = org.ao3reader.core.model.currentTimeMillis(),
                            total = total,
                            processed = state.done.coerceIn(0, total),
                            succeeded = state.done.coerceIn(0, total),
                            failed = state.failed,
                            paused = state.paused || state.cancelled || state.nextIndex < state.ids.size,
                            skipped = skipped,
                            awaitingConfirmation = state.awaitingConfirmation,
                        ),
                    )
                }
            }
        }
    }

    private fun refreshPendingCount() {
        val previous = _batchCache.value?.awaitingConfirmation ?: return
        _batchCache.update { it?.withPendingCount(_downloads.value) }
        if (_batchCache.value?.awaitingConfirmation != previous) persistBatch()
    }

    private suspend fun runQueue(fromIndex: Int) {
        var index = fromIndex
        var consecutiveFailed = 0
        var stopReason: String? = null
        var paused = false
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val state = _batchCache.value ?: return
                if (index >= state.ids.size) break
                val id = state.ids[index]
                if (id in state.removed) {
                    index++
                    _batchCache.update { it?.copy(nextIndex = index) }
                    continue
                }
                val title = runCatching { workDao.work(id)?.title.orEmpty() }.getOrDefault("")
                _batchCache.update {
                    it?.copy(
                        currentWorkId = id,
                        currentTitle = title,
                        paused = false,
                        stopReason = null,
                    )
                }
                startDownloadInternal(id, update = false, fromQueue = true)
                val result = awaitDownloadTerminal(id)
                clearDownloadMessage(id)
                when (queueItemResult(result)) {
                    QueueItemResult.FINISHED -> {
                        index++
                        consecutiveFailed = 0
                        _batchCache.update { it?.copy(done = it.done + 1, nextIndex = index) }
                    }
                    QueueItemResult.REMOVED -> {
                        index++
                        _batchCache.update { it?.copy(nextIndex = index) }
                    }
                    QueueItemResult.USER_PAUSED -> {
                        index++
                        consecutiveFailed = 0
                        _batchCache.update { it?.copy(nextIndex = index) }
                    }
                    QueueItemResult.AWAITING_UPDATE -> {
                        index++
                        consecutiveFailed = 0
                        _batchCache.update { it?.copy(nextIndex = index)?.withPendingCount(_downloads.value) }
                    }
                    QueueItemResult.BLOCKED -> {
                        stopReason = result.message ?: "AO3 需要人工验证"
                        paused = true
                        _batchCache.update {
                            it?.copy(
                                currentWorkId = null,
                                currentTitle = "",
                                nextIndex = index,
                                paused = true,
                                stopReason = stopReason,
                            )
                        }
                        break
                    }
                    QueueItemResult.FAILED -> {
                        index++
                        consecutiveFailed++
                        _batchCache.update {
                            it?.copy(
                                failed = it.failed + 1,
                                nextIndex = index,
                            )
                        }
                        if (consecutiveFailed >= 3) {
                            stopReason = "连续失败，已停止"
                            val latest = _batchCache.value ?: state
                            runCatching {
                                interruptQueuedRows(
                                    ids = latest.ids.drop(index).filterNot { it in latest.removed },
                                    message = "队列已停止，未开始",
                                )
                            }
                            break
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            _batchCache.value?.currentWorkId?.let { clearDownloadMessage(it) }
            publishQueueFinished(index, cancelled = true, paused = false, stopReason = null)
            throw cancelled
        }
        publishQueueFinished(index, cancelled = false, paused = paused, stopReason = stopReason)
    }

    private suspend fun awaitDownloadTerminal(workId: Long): WorkDownload =
        _downloads.map { it[workId] }.filterNotNull().first { it.finished || it.paused }

    private fun publishQueueFinished(
        processed: Int,
        cancelled: Boolean,
        paused: Boolean,
        stopReason: String?,
    ) {
        val previous = _batchCache.value ?: return
        val total = previous.ids.count { it !in previous.removed }
        if (total == 0) {
            _batchCache.value = null
            return
        }
        val done = previous.done.coerceAtMost(total)
        val text = when {
            cancelled -> "已取消下载（完成 $done/$total）"
            paused -> "下载已暂停：${stopReason ?: "AO3 需要人工验证"}（完成 $done/$total）"
            stopReason != null -> "下载已停止：$stopReason（完成 $done/$total）"
            previous.awaitingConfirmation > 0 -> "已下载 $done/$total，待确认 ${previous.awaitingConfirmation} 部"
            done >= total -> "已下载 $done 部作品"
            else -> "下载完成 $done/$total"
        }
        _batchCache.value = previous.copy(
            done = done,
            total = total,
            nextIndex = processed.coerceAtMost(previous.ids.size),
            currentWorkId = null,
            currentTitle = "",
            running = false,
            paused = paused,
            cancelled = cancelled,
            stopReason = stopReason,
            message = text,
            messageSeq = previous.messageSeq + 1,
        ).withPendingCount(_downloads.value)
        if (cancelled) {
            downloadScope.launch {
                runCatching { interruptQueuedRows(previous.ids.drop(processed)) }
                persistBatch()
            }
        } else {
            persistBatch()
        }
    }

    private suspend fun interruptQueuedRows(
        ids: List<Long>,
        message: String = "已取消，未开始",
    ) {
        if (ids.isEmpty()) return
        val now = org.ao3reader.core.model.currentTimeMillis()
        val removedNow = _batchCache.value?.removed.orEmpty()
        val targets = ids.filterNot { it in removedNow }
        // 读写任务状态须持有同一把 workId 锁，避免覆盖并发写入的暂停状态。
        downloadPersistGate.withLocks(targets) {
            val rows = targets.mapNotNull { id ->
                val row = downloadTaskStore.task(id) ?: return@mapNotNull null
                if (row.state != DownloadTaskState.QUEUED) return@mapNotNull null
                DownloadTaskEntity(
                    workId = row.workId,
                    title = row.title,
                    state = DownloadTaskState.INTERRUPTED.name,
                    phase = row.phase.name,
                    done = row.done,
                    total = row.total,
                    attemptId = row.attemptId,
                    queueOrder = row.queueOrder,
                    update = row.update,
                    message = message,
                    updatedAt = now,
                    partialFileSaved = row.partialFileSaved,
                    batchId = row.batchId,
                )
            }
            downloadTaskStore.saveAll(rows)
        }
    }

    private fun publishDownload(
        workId: Long,
        done: Int? = null,
        total: Int? = null,
        indeterminate: Boolean = false,
        phase: SyncPhase? = null,
        paused: Boolean = false,
        pausedByUser: Boolean = false,
        finished: Boolean = false,
        failed: Boolean = false,
        failureAction: DownloadFailureAction = DownloadFailureAction.RETRY,
        canForceUpdate: Boolean = false,
        update: Boolean? = null,
        blockReason: DownloadBlockReason? = null,
        clearMessage: Boolean = false,
        message: String? = null,
        awaitingUpdate: Boolean = false,
        pendingUpdateKey: String? = null,
    ): WorkDownload? {
        if (jobsLock.withSync { workId in removedDownloads }) return null
        var persisted: WorkDownload? = null
        _downloads.update { map ->
            val previous = map[workId]
            val next = WorkDownload(
                workId = workId,
                done = done ?: previous?.done ?: 0,
                total = total ?: previous?.total ?: 0,
                indeterminate = indeterminate,
                phase = phase ?: previous?.phase ?: SyncPhase.INDEX,
                paused = paused,
                pausedByUser = paused && pausedByUser,
                finished = finished,
                failed = failed,
                failureAction = if (failed) failureAction else DownloadFailureAction.NONE,
                canForceUpdate = failed && canForceUpdate,
                update = update ?: previous?.update ?: false,
                blockReason = if (paused) blockReason else null,
                message = when {
                    clearMessage -> null
                    message != null -> message
                    else -> previous?.message
                },
                messageSeq = (previous?.messageSeq ?: 0L) + if (message != null) 1L else 0L,
                awaitingUpdate = awaitingUpdate,
                pendingUpdateKey = if (awaitingUpdate) {
                    pendingUpdateKey ?: previous?.pendingUpdateKey
                } else {
                    null
                },
            )
            persisted = next
            map + (workId to next)
        }
        if (awaitingUpdate || clearMessage) refreshPendingCount()
        persisted?.let { persistDownloadState(it) }
        return persisted
    }

    private fun persistDownloadState(down: WorkDownload) {
        val attempt = jobsLock.withSync { downloadAttempts[down.workId] ?: 0L }
        val state = downloadTaskState(down)
        val key = persistStateKey(down, state)
        val previousKey = downloadPersistGate.publish(down.workId, key)
        if (previousKey == key && !down.removed) return
        downloadScope.launch { writeDownloadState(down, attempt, state, key, force = false) }
    }

    private suspend fun persistDownloadStateNow(workId: Long, fallback: WorkDownload?): Boolean {
        val down = _downloads.value[workId] ?: fallback ?: return false
        val attempt = jobsLock.withSync { downloadAttempts[workId] ?: 0L }
        val state = downloadTaskState(down)
        val key = persistStateKey(down, state)
        downloadPersistGate.publish(workId, key)
        return writeDownloadState(down, attempt, state, key, force = true)
    }

    /** 在 workId 的串行锁内写一行任务状态。 */
    private suspend fun writeDownloadState(
        down: WorkDownload,
        attempt: Long,
        state: DownloadTaskState,
        key: String,
        force: Boolean,
    ): Boolean {
        val result = downloadPersistGate.write(
            workId = down.workId,
            guard = {
                when {
                    !down.removed && jobsLock.withSync { down.workId in removedDownloads } -> false
                    attempt != jobsLock.withSync { downloadAttempts[down.workId] ?: 0L } -> false
                    !force && !down.removed && downloadPersistGate.latestKey(down.workId) != key -> false
                    else -> true
                }
            },
        ) {
            if (down.removed) {
                runCatching { downloadTaskStore.remove(down.workId) }
                    .isSuccess
            } else {
                val batch = _batchCache.value
                val title = runCatching { workDao.work(down.workId)?.title }.getOrNull().orEmpty()
                runCatching {
                    downloadTaskStore.save(
                        DownloadTaskEntity(
                            workId = down.workId,
                            title = title,
                            state = state.name,
                            blockReason = down.blockReason?.name,
                            phase = down.phase.toDownloadPhase().name,
                            done = down.done,
                            total = down.total,
                            attemptId = attempt,
                            queueOrder = batch?.ids?.indexOf(down.workId)?.takeIf { it >= 0 } ?: -1,
                            update = down.update,
                            message = down.message,
                            updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                            partialFileSaved = cacheStore.isCached(down.workId),
                            batchId = currentBatchId?.takeIf { batch?.ids?.contains(down.workId) == true },
                            pendingUpdateKey = down.pendingUpdateKey,
                        ),
                    )
                }.isSuccess
            }
        }
        return result ?: false
    }

    private fun persistStateKey(down: WorkDownload, state: DownloadTaskState): String =
        state.name + ":" + down.phase.name + ":" + (down.done / 5) + ":" + down.message

    private fun SyncPhase.toDownloadPhase(): DownloadPhase = when (this) {
        SyncPhase.INDEX -> DownloadPhase.INDEX
        SyncPhase.EPUB -> DownloadPhase.EPUB
        SyncPhase.HTML -> DownloadPhase.HTML
        SyncPhase.PARSING -> DownloadPhase.PARSING
        SyncPhase.CHAPTERS -> DownloadPhase.CHAPTERS
    }

    private suspend fun runDownload(
        workId: Long,
        update: Boolean = false,
        approval: UpdateApproval? = null,
        forceReplace: Boolean = false,
    ) {
        val work = workDao.work(workId)
        if (work == null) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "这本作品已不在书库。",
            )
            return
        }
        if (work.shelfState != 1) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "请先入库后再下载。",
            )
            return
        }
        val remoteId = work.remoteId
        if (work.sourceType != SourceType.ONLINE.name || remoteId == null) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "这本作品没有可下载的在线正文。",
            )
            return
        }
        publishDownload(workId, indeterminate = true, phase = SyncPhase.INDEX)
        val syncOutcome = try {
            sync.syncWork(workId, bypassCache = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            val blockReason = when (failure) {
                is Ao3ChallengeRequiredException -> DownloadBlockReason.CHALLENGE
                is org.ao3reader.core.data.online.Ao3AuthenticationRequired -> DownloadBlockReason.LOGIN
                is Ao3AdultConsentRequired -> DownloadBlockReason.ADULT
                else -> null
            }
            if (blockReason != null) session.noteFailure(failure)
            publishDownload(
                workId,
                paused = true,
                failed = blockReason == null,
                blockReason = blockReason,
                message = when (blockReason) {
                    DownloadBlockReason.CHALLENGE -> "AO3 需要验证，未下载。完成后重试。"
                    DownloadBlockReason.LOGIN -> "AO3 登录已失效，请先登录。"
                    DownloadBlockReason.ADULT -> "需要先确认成人内容。"
                    else -> "目录同步失败，未下载：${failure.toUserMessage()}"
                },
            )
            return
        }
        val syncedWork = workDao.work(workId)
        if (syncedWork == null) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "这本作品已不在书库。",
            )
            return
        }
        if (syncedWork.shelfState != 1) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "请先入库后再下载。",
            )
            return
        }
        val chapters = workDao.chapterListLite(workId)
        val check = sync.latestUpdateCheck(workId)
        if (chapters.isEmpty() && check.target == null) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.NONE,
                message = "这本作品还没有章节。",
            )
            return
        }

        val approvalMatches = approval != null &&
            approval.workId == workId &&
            approval.localVersion == check.localVersion &&
            check.confirmKey != null &&
            approval.confirmKey == check.confirmKey &&
            approval.policy == check.adoptionPolicy &&
            check.hasSubstantiveUpdate
        if (!forceReplace && approval != null && !approvalMatches && !check.hasSubstantiveUpdate) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.REVIEW,
                message = "原更新已撤回，请重新同步",
            )
            return
        }
        if (!forceReplace && check.hasSubstantiveUpdate && !approvalMatches) {
            publishDownload(
                workId,
                paused = true,
                update = true,
                awaitingUpdate = true,
                pendingUpdateKey = check.confirmKey,
                message = check.diff.downloadReviewMessage(),
            )
            persistDownloadStateNow(workId, null)
            return
        }

        if (!cacheStore.hasFreeSpace(MIN_DOWNLOAD_FREE_SPACE)) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.REVIEW,
                message = "存储空间不足，请清理后重试。",
            )
            return
        }

        val cached = syncedWork.cacheStatus == CacheStatus.CACHED.name && cacheStore.isCached(workId)
        val target = check.target
        val expectedChapters = target?.publishedChapters?.takeIf { it > 0 }
            ?: syncedWork.publishedChapters?.takeIf { it > 0 }
            ?: chapters.size
        val bodyComplete = expectedChapters > 0 &&
            workDao.cachedBodyChapterCountBefore(workId, expectedChapters) >= expectedChapters
        val baselineExpired = runCatching { sync.isUpdateAvailable(workId) }.getOrDefault(false)
        val stale = check.hasSubstantiveUpdate || baselineExpired ||
            cacheUpdateAvailable(
                cacheChapters = syncedWork.cacheChapters,
                cacheWords = syncedWork.cacheWords,
                publishedChapters = target?.publishedChapters ?: syncedWork.publishedChapters,
                chapterCount = target?.totalChapters ?: syncedWork.chapterCount,
                wordCount = target?.wordCount ?: syncedWork.wordCount,
            )
        val effectiveUpdate = cached && (update || stale)

        if (!update && cached && bodyComplete && !stale) {
            publishDownload(workId, finished = true, message = "正文已是最新，未重复下载")
            return
        }

        val intent = when {
            update -> UpdateIntent.REDOWNLOAD
            cached -> UpdateIntent.BATCH_DOWNLOAD
            else -> UpdateIntent.FIRST_DOWNLOAD
        }
        val prepared = sync.prepareWorkUpdate(check, intent, forceReplace = forceReplace)
        if (prepared.stale || prepared.target == null || (!forceReplace && prepared.plan == null)) {
            publishDownload(
                workId,
                paused = true,
                failed = true,
                failureAction = DownloadFailureAction.REVIEW,
                update = update,
                message = prepared.blockedReason ?: "更新准备失败，请重新核对。",
            )
            return
        }
        if (!forceReplace && prepared.requiresConfirmation) {
            val expectedApproval = prepared.approval
            val matched = approvalMatches && expectedApproval != null &&
                approval != null &&
                approval.localVersion == expectedApproval.localVersion &&
                approval.confirmKey == expectedApproval.confirmKey &&
                approval.policy == expectedApproval.policy
            if (!matched) {
                publishDownload(
                    workId,
                    paused = true,
                    update = true,
                    awaitingUpdate = true,
                    pendingUpdateKey = prepared.confirmKey,
                    message = prepared.diff.downloadReviewMessage(),
                )
                persistDownloadStateNow(workId, null)
                return
            }
        }

        publishDownload(workId, indeterminate = true, phase = SyncPhase.EPUB)
        cachedWorkService.cacheWorkFile(
            workId = workId,
            remoteId = remoteId,
            summary = target?.summary?.trim()?.takeIf { it.isNotBlank() } ?: syncedWork.summary.trim(),
            chapterCount = expectedChapters,
            update = effectiveUpdate,
            prepared = prepared,
            approval = if (!forceReplace && prepared.requiresConfirmation) prepared.approval else null,
            forceReplace = forceReplace,
        )
    }
}
