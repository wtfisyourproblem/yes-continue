package org.ao3reader.translation

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.platform.PlatformBackgroundManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.TranslationJobEntity
import org.ao3reader.core.data.repository.BatchCacheState
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.ReaderTranslationLookup
import org.ao3reader.core.data.repository.TranslationJobStore
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.repository.WorkDownload
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.ui.reader.CachedReaderChapter
import org.ao3reader.ui.reader.ReaderTranslationContextFactory
import org.ao3reader.ui.reader.ReaderTranslationPrefetch

const val TRANSLATION_SETTINGS_CHANGED = "翻译设置已变更"

enum class TranslationTaskStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    INTERRUPTED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean get() = this == QUEUED || this == RUNNING
}

data class TranslationCacheTask(
    val workId: Long,
    val title: String,
    val status: TranslationTaskStatus,
    val done: Int = 0,
    val total: Int = 0,
    val failedChapters: List<Int> = emptyList(),
    val lastError: String? = null,
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

private class SyncMap<K, V> {
    private val lock = PlatformLock()
    private val map = LinkedHashMap<K, V>()
    operator fun get(key: K): V? = lock.withSync { map[key] }
    operator fun set(key: K, value: V) { lock.withSync { map[key] = value } }
    fun put(key: K, value: V): V? = lock.withSync { map.put(key, value) }
    fun remove(key: K): V? = lock.withSync { map.remove(key) }
    fun clear() { lock.withSync { map.clear() } }
    fun valuesList(): List<V> = lock.withSync { map.values.toList() }
    val values: List<V> get() = valuesList()
    val keys: Set<K> get() = lock.withSync { map.keys.toSet() }
}

private class SyncSet<T> {
    private val lock = PlatformLock()
    private val set = LinkedHashSet<T>()
    fun add(v: T): Boolean = lock.withSync { set.add(v) }
    fun addAll(vs: Collection<T>) { lock.withSync { set.addAll(vs) } }
    fun remove(v: T): Boolean = lock.withSync { set.remove(v) }
    operator fun plusAssign(v: T) { add(v) }
    operator fun contains(v: T): Boolean = lock.withSync { v in set }
    fun isEmpty(): Boolean = lock.withSync { set.isEmpty() }
    fun toSet(): Set<T> = lock.withSync { set.toSet() }
    fun sortedByInt(): List<Int> = lock.withSync { set.filterIsInstance<Int>().sorted() }
    val size: Int get() = lock.withSync { set.size }
}

private class SyncInt(initial: Int) {
    private val lock = PlatformLock()
    private var v = initial
    fun get(): Int = lock.withSync { v }
    fun incrementAndGet(): Int = lock.withSync { ++v }
}

class TranslationCacheManager(
    private val context: PlatformContext,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
    private val translation: TranslationRepository,
    private val online: OnlineRepository,
    private val jobStore: TranslationJobStore,
    private val backgroundManager: PlatformBackgroundManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<Map<Long, TranslationCacheTask>>(emptyMap())
    val tasks: StateFlow<Map<Long, TranslationCacheTask>> = _tasks.asStateFlow()

    private val restored = CompletableDeferred<Unit>()
    private val gate = Mutex()
    private val jobs = SyncMap<Long, Job>()
    private val manualPaused = SyncSet<Long>()
    private val backfillAttempted = SyncSet<Long>()
    private val completedCache = SyncMap<Long, Set<Int>>()
    private val profiles = SyncMap<Long, TranslationProfile>()
    private val deleted = SyncSet<Long>()

    private data class TranslationProfile(
        val provider: String,
        val sourceLang: String,
        val targetLang: String,
        val aiModel: String,
        val aiBaseUrl: String,
        val aiTemperature: Float,
    ) {
        fun matches(settings: TranslationSettings): Boolean =
            provider == settings.provider.name &&
                sourceLang == settings.sourceLanguage &&
                targetLang == settings.targetLanguage &&
                (settings.provider != TranslationProviderType.AI ||
                    (aiModel == settings.aiModel &&
                        aiBaseUrl == settings.aiBaseUrl &&
                        aiTemperature == settings.aiTemperature))

        companion object {
            fun of(settings: TranslationSettings) = TranslationProfile(
                provider = settings.provider.name,
                sourceLang = settings.sourceLanguage,
                targetLang = settings.targetLanguage,
                aiModel = settings.aiModel,
                aiBaseUrl = settings.aiBaseUrl,
                aiTemperature = settings.aiTemperature,
            )
        }
    }

    init {
        scope.launch { restore() }
        scope.launch {
            settings.translationSettings.collect { config ->
                val active = _tasks.value.values.filter { it.status == TranslationTaskStatus.RUNNING }
                if (active.any { !sameProfile(it, config) }) {
                    pauseAll("翻译设置已变更")
                }
            }
        }
    }

    fun submit(workId: Long, waitForBook: Boolean) {
        scope.launch { enqueue(workId, waitForBook) }
    }

    fun resumeAsync(workId: Long) {
        scope.launch { resume(workId) }
    }

    fun restartAsync(workId: Long) {
        scope.launch { restart(workId) }
    }

    fun cancelAsync(workId: Long) {
        scope.launch { cancel(workId) }
    }

    fun pauseAsync(workId: Long) {
        scope.launch { pause(workId) }
    }

    fun deleteAsync(workId: Long) {
        scope.launch { delete(workId) }
    }

    fun observe(workId: Long): Flow<TranslationCacheTask?> =
        tasks.map { it[workId] }.distinctUntilChanged()

    suspend fun enqueue(workId: Long, waitForBook: Boolean) {
        restored.await()
        deleted.remove(workId)
        val work = library.work(workId) ?: return
        val current = _tasks.value[workId]
        if (current?.status?.isActive == true) return
        val config = settings.translationSettings.first()

        val task = newTask(
            workId = workId,
            title = work.title,
            status = TranslationTaskStatus.QUEUED,
            completed = emptySet(),
            config = config,
        )
        manualPaused.remove(workId)
        publishAndPersist(task)
        startService()
        jobs[workId]?.cancel()
        jobs[workId] = scope.launch {
            // 先等待正文就绪，再占用翻译并发名额。
            if (waitForBook && !awaitBookReady(workId)) return@launch
            val latest = _tasks.value[workId] ?: return@launch
            gate.withLock { execute(latest) }
        }
    }

    suspend fun resume(workId: Long) {
        restored.await()
        deleted.remove(workId)
        val current = _tasks.value[workId] ?: return
        if (current.status.isActive) return
        if (current.status == TranslationTaskStatus.COMPLETED) return
        val config = settings.translationSettings.first()
        val profile = profiles[workId]
        if (profile == null || !profile.matches(config)) {
            publishAndPersist(
                current.copy(
                    status = TranslationTaskStatus.INTERRUPTED,
                    lastError = TRANSLATION_SETTINGS_CHANGED,
                    updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                ),
            )
            return
        }

        ensureBodyDownload(workId)

        val task = current.copy(
            status = TranslationTaskStatus.QUEUED,
            failedChapters = emptyList(),
            lastError = null,
            updatedAt = org.ao3reader.core.model.currentTimeMillis(),
        )
        manualPaused.remove(workId)
        jobs.remove(workId)?.cancel()
        publishAndPersist(task)
        startService()
        jobs[workId] = scope.launch {
            if (!awaitBookReady(workId)) return@launch
            val latest = _tasks.value[workId] ?: return@launch
            gate.withLock { execute(latest) }
        }
    }

    suspend fun restart(workId: Long) {
        restored.await()
        deleted.remove(workId)
        val work = library.work(workId) ?: return
        val config = settings.translationSettings.first()
        ensureBodyDownload(workId)
        // 「重新翻译」：清掉当前配置的整章完成标记，让进度与任务一起从 0 开始。
        translation.clearChapterMarks(workId, config)
        val task = newTask(
            workId = workId,
            title = work.title,
            status = TranslationTaskStatus.QUEUED,
            completed = emptySet(),
            config = config,
        )
        manualPaused.remove(workId)
        jobs.remove(workId)?.cancel()
        publishAndPersist(task)
        startService()
        jobs[workId] = scope.launch {
            if (!awaitBookReady(workId)) return@launch
            val latest = _tasks.value[workId] ?: return@launch
            gate.withLock { execute(latest) }
        }
    }

    private suspend fun ensureBodyDownload(workId: Long) {
        val download = online.downloads.value[workId]
        when {
            download?.removed == true -> Unit
            download?.finished == true -> Unit
            download != null && !download.paused -> Unit
            download == null -> if (!hasLocalBody(workId)) online.startDownload(workId)
            download.failed || download.pausedByUser ->
                online.startDownload(workId, update = download.update)
            else -> online.batchCache.value
                ?.takeIf { it.paused && workId in it.ids }
                ?.let { online.resumeQueue() }
        }
    }

    suspend fun pause(workId: Long) {
        val task = _tasks.value[workId] ?: return
        if (!task.status.isActive) return
        manualPaused.add(workId)
        publishAndPersist(
            task.copy(
                status = TranslationTaskStatus.PAUSED,
                lastError = null,
                updatedAt = org.ao3reader.core.model.currentTimeMillis(),
            ),
        )
        jobs.remove(workId)?.cancel()
        translation.clearChapterLocks(workId)
        stopServiceIfIdle()
    }

    private suspend fun awaitBookReady(workId: Long): Boolean {
        val hasBody = hasLocalBody(workId)
        val (download, queue) = combine(online.downloads, online.batchCache) { downloads, batch ->
            downloads[workId] to batch
        }
            .distinctUntilChanged()
            .onEach { (entry, _) ->
                when {
                    entry?.removed == true -> Unit
                    entry?.finished == true -> Unit
                    entry?.failed == true -> Unit
                    entry?.paused == true ->
                        markWaiting(workId, if (entry.pausedByUser) "正文已暂停" else "等待正文下载")
                    hasBody -> Unit
                    else -> markWaiting(workId, "等待正文下载")
                }
            }
            .first { (entry, batch) ->
                entry?.removed == true || entry?.finished == true || entry?.failed == true ||
                    (entry == null && !queuedIn(batch, workId) && hasBody) ||
                    bodyAbandoned(workId, entry, batch)
            }

        if (download?.removed == true) {
            // 在应用作用域执行删除，避免任务等待自身结束。
            scope.launch { delete(workId) }
            return false
        }
        if (download?.failed == true) {
            val task = _tasks.value[workId] ?: return false
            finish(task, TranslationTaskStatus.INTERRUPTED, "正文下载未完成")
            return false
        }
        if (bodyAbandoned(workId, download, queue)) {
            val task = _tasks.value[workId] ?: return false
            finish(task, TranslationTaskStatus.INTERRUPTED, "正文下载已取消")
            return false
        }
        return true
    }

    private suspend fun hasLocalBody(workId: Long): Boolean =
        runCatching { library.chapterCharCounts(workId).any { it > 0 } }.getOrDefault(false)

    private fun queuedIn(queue: BatchCacheState?, workId: Long): Boolean =
        queue != null && workId in queue.ids && workId !in queue.removed

    private fun bodyAbandoned(workId: Long, entry: WorkDownload?, queue: BatchCacheState?): Boolean {
        if (entry != null || queue == null) return false
        if (workId !in queue.ids) return false
        if (workId in queue.removed) return true
        if (queue.cancelled) return true
        return !queue.running && !queue.paused && queue.stopReason != null
    }

    private suspend fun markWaiting(workId: Long, reason: String) {
        if (workId in deleted) return
        val snapshot = _tasks.updateAndGet { tasks ->
            val task = tasks[workId]
            if (task == null ||
                task.status != TranslationTaskStatus.QUEUED ||
                task.lastError == reason
            ) {
                tasks
            } else {
                tasks + (workId to task.copy(
                    lastError = reason,
                    updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                ))
            }
        }
        val task = snapshot[workId] ?: return
        if (task.status != TranslationTaskStatus.QUEUED || task.lastError != reason) return
        jobStore.save(task.toEntity())
    }

    suspend fun cancel(workId: Long) {
        val task = _tasks.value[workId] ?: return
        publishAndPersist(
            task.copy(
                status = TranslationTaskStatus.CANCELLED,
                updatedAt = org.ao3reader.core.model.currentTimeMillis(),
            ),
        )
        jobs.remove(workId)?.cancel()
        translation.clearChapterLocks(workId)
        stopServiceIfIdle()
    }

    suspend fun cancelAll() {
        _tasks.value.values
            .filter { it.status.isActive || it.status == TranslationTaskStatus.PAUSED }
            .forEach { cancel(it.workId) }
    }

    suspend fun pauseAll(reason: String) {
        _tasks.value.values
            .filter { it.status.isActive }
            .forEach { task ->
                publishAndPersist(
                    task.copy(
                        status = TranslationTaskStatus.INTERRUPTED,
                        lastError = reason,
                        updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                    ),
                )
                jobs.remove(task.workId)?.cancel()
            }
        stopServiceIfIdle()
    }

    suspend fun delete(workId: Long) {
        deleted += workId
        _tasks.update { it - workId }
        completedCache.remove(workId)
        profiles.remove(workId)
        createdAtCache.remove(workId)
        manualPaused.remove(workId)
        val job = jobs.remove(workId)
        job?.cancel()
        withContext(NonCancellable) { job?.join() }
        translation.clearChapterLocks(workId)
        jobStore.delete(workId)
        stopServiceIfIdle()
    }

    suspend fun backfillChapterMarks(workIds: Collection<Long>) {
        restored.await()
        workIds.distinct().forEach { workId ->
            if (workId <= 0L || !backfillAttempted.add(workId)) return@forEach
            try {
                backfillWork(workId)
            } catch (cancelled: CancellationException) {
                backfillAttempted.remove(workId)
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun backfillWork(workId: Long) {
        val config = settings.translationSettings.first()
        val work = library.work(workId) ?: return
        val rows = library.chapterListLite(workId)
        val limit = (work.publishedChapters?.takeIf { it > 0 } ?: rows.size)
            .let { if (it in 1..rows.size) it else rows.size }
        if (limit <= 0) return
        val marked = translation.completedChapterIndices(workId, config, limit).toSet()
        if (marked.size >= limit) return
        if (!translation.hasParagraphTranslations(workId, config)) return
        for (index in 0 until limit) {
            if (index in marked) continue
            val chapter = library.chapterAt(workId, index) ?: continue
            if (chapter.body.isBlank()) continue
            val entries = CachedReaderChapter(chapter)
            if (entries.items.isNotEmpty()) {
                val contexts = ReaderTranslationContextFactory(work, chapter)
                entries.sections(config.sectionCharacters)
                    .filter { it.items.isNotEmpty() }
                    .groupBy { it.items.first().field }
                    .forEach { (field, sections) ->
                        val lookups = sections.map { section ->
                            ReaderTranslationLookup(
                                texts = section.items.associate { it.index to it.text },
                                context = contexts.forSection(section),
                            )
                        }
                        val cached = translation.cachedReaderTranslations(
                            lookups, config, workId, index, field,
                        )
                        sections.forEach { section ->
                            section.items.forEach { item ->
                                cached[item.index]?.let { entries.texts[item.key] = it }
                            }
                        }
                    }
                if (!entries.complete) continue
            }
            translation.markChapterComplete(workId, index, config)
        }
    }

    private suspend fun restore() {
        runCatching {
            jobStore.interruptRunning()
            val rows = jobStore.all().filterNot { it.workId in deleted }
            _tasks.value = rows.associate { it.workId to it.toTask() }
        }
        restored.complete(Unit)
    }

    private suspend fun execute(
        initial: TranslationCacheTask,
    ): Boolean {
        var current = initial
        val job = currentCoroutineContext()[Job]
        try {
            if (initial.workId in deleted) return false
            val work = library.work(initial.workId)
            if (work == null) {
                finish(current, TranslationTaskStatus.CANCELLED, "作品不存在")
                return false
            }
            val config = settings.translationSettings.first()
            if (!sameProfile(initial, config)) {
                finish(
                    current,
                    TranslationTaskStatus.INTERRUPTED,
                    "翻译设置已变更",
                )
                return false
            }
            val aiKey = settings.aiApiKey()
            val counts = library.chapterCharCounts(initial.workId)
            val published = work.publishedChapters?.takeIf { it > 0 } ?: counts.size
            val available = counts.take(published)
            val indices = available.indices.filter { available[it] > 0 }
            if (published > 0 && (available.size < published || indices.size < published)) {
                finish(
                    current,
                    TranslationTaskStatus.INTERRUPTED,
                    "正文未完整，暂不能整本翻译",
                )
                return false
            }
            val validIndices = indices.toSet()
            val completed = SyncSet<Int>()
            completed.addAll(
                translation.completedChapterIndices(initial.workId, config, published)
                    .filter { it in validIndices },
            )
            current = current.copy(
                status = TranslationTaskStatus.RUNNING,
                done = completed.size,
                total = published,
                lastError = null,
                updatedAt = org.ao3reader.core.model.currentTimeMillis(),
            )
            publishAndPersist(current)
            if (indices.isEmpty()) {
                finish(current, TranslationTaskStatus.COMPLETED, null)
                return true
            }

            val failed = SyncSet<Int>()
            val prefetch = ReaderTranslationPrefetch(translation)
            val semaphore = Semaphore(CHAPTER_CONCURRENCY)
            val progress = SyncInt(completed.size)

            coroutineScope {
                indices.map { index ->
                    async {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            if (completed.contains(index)) return@withPermit
                            if (!isTaskActive(initial.workId)) return@withPermit
                            val chapter = library.chapterAt(initial.workId, index)
                            if (chapter == null || chapter.body.isBlank()) {
                                failed += index
                                return@withPermit
                            }
                            try {
                                val lock = translation.chapterLock(
                                    initial.workId,
                                    index,
                                    "chapter",
                                    config,
                                )
                                lock.withLock {
                                    prefetch.prefetch(
                                        work = work,
                                        chapter = chapter,
                                        settings = config,
                                        aiApiKey = aiKey,
                                        workId = initial.workId,
                                        shouldPersist = { isTaskActive(initial.workId) },
                                    )
                                }
                                if (isTaskActive(initial.workId)) {
                                    translation.markChapterComplete(initial.workId, index, config)
                                    completed += index
                                    progress.incrementAndGet()
                                    completedCache[initial.workId] = completed.toSet()
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                failed += index
                                current = current.copy(lastError = failure.message)
                            }
                            current = current.copy(
                                done = progress.get(),
                                failedChapters = failed.sortedByInt(),
                                updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                            )
                            if (isTaskActive(initial.workId)) {
                                publishAndPersist(current)
                            }
                        }
                    }
                }.awaitAll()
            }

            current = current.copy(done = progress.get(), failedChapters = failed.sortedByInt())
            completedCache[initial.workId] = completed.toSet()
            val status = if (failed.isEmpty()) {
                TranslationTaskStatus.COMPLETED
            } else {
                TranslationTaskStatus.FAILED
            }
            finish(current, status, current.lastError)
            return failed.isEmpty()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                val state = _tasks.value[initial.workId]
                if (state?.status == TranslationTaskStatus.RUNNING && jobs[initial.workId] === job) {
                    finish(state, TranslationTaskStatus.INTERRUPTED, "任务已中断")
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            finish(
                _tasks.value[initial.workId] ?: current,
                TranslationTaskStatus.FAILED,
                failure.message ?: "译文缓存失败",
            )
            return false
        }
    }

    private suspend fun finish(
        task: TranslationCacheTask,
        status: TranslationTaskStatus,
        error: String?,
    ) {
        val now = org.ao3reader.core.model.currentTimeMillis()
        publishAndPersist(
            task.copy(
                status = status,
                lastError = error,
                updatedAt = now,
            ),
        )
        if (status != TranslationTaskStatus.RUNNING) {
            jobs.remove(task.workId)
        }
        if (status == TranslationTaskStatus.COMPLETED) {
            backgroundManager?.notifyCompleted("译文缓存完成", "《${task.title}》整本翻译已完成。")
        } else if (status == TranslationTaskStatus.FAILED) {
            backgroundManager?.notifyFailed("译文缓存失败", "《${task.title}》${error ?: "部分章节翻译失败"}")
        }
        stopServiceIfIdle()
    }

    private fun newTask(
        workId: Long,
        title: String,
        status: TranslationTaskStatus,
        completed: Set<Int>,
        config: TranslationSettings,
    ) = TranslationCacheTask(
        workId = workId,
        title = title,
        status = status,
        done = completed.size,
        total = 0,
        updatedAt = org.ao3reader.core.model.currentTimeMillis(),
    ).also {
        completedCache[workId] = completed
        profiles[workId] = TranslationProfile.of(config)
        createdAtCache[workId] = org.ao3reader.core.model.currentTimeMillis()
    }

    private val createdAtCache = SyncMap<Long, Long>()

    private fun previousCompleted(task: TranslationCacheTask): Set<Int> =
        completedCache[task.workId].orEmpty()

    private fun isTaskActive(workId: Long): Boolean =
        _tasks.value[workId]?.status?.isActive == true

    private suspend fun publishAndPersist(task: TranslationCacheTask) {
        if (task.workId in deleted) return
        _tasks.update { it + (task.workId to task) }
        jobStore.save(task.toEntity())
    }

    private fun startService() {
        // Standard iOS notifications & background grace are driven by AppContainer / PlatformBackgroundManager.
    }

    private fun stopServiceIfIdle() {
        if (_tasks.value.values.none { it.status.isActive }) {
            backgroundManager?.endBackgroundGrace()
        }
    }

    private fun sameProfile(task: TranslationCacheTask, settings: TranslationSettings): Boolean =
        profiles[task.workId]?.matches(settings) == true

    private fun TranslationCacheTask.toEntity(): TranslationJobEntity {
        val profile = profiles[workId]
        return TranslationJobEntity(
            workId = workId,
            title = title,
            status = status.name,
            provider = profile?.provider ?: "",
            sourceLang = profile?.sourceLang ?: "",
            targetLang = profile?.targetLang ?: "",
            aiModel = profile?.aiModel ?: "",
            aiBaseUrl = profile?.aiBaseUrl ?: "",
            aiTemperature = profile?.aiTemperature ?: 0f,
            totalChapters = total,
            completedChapters = previousCompleted(this).sorted().joinToString(","),
            failedChapters = failedChapters.sorted().joinToString(","),
            lastError = lastError,
            createdAt = createdAtCache[workId] ?: updatedAt,
            updatedAt = updatedAt,
        )
    }

    private fun TranslationJobEntity.toTask(): TranslationCacheTask {
        profiles[workId] = TranslationProfile(
            provider = provider,
            sourceLang = sourceLang,
            targetLang = targetLang,
            aiModel = aiModel,
            aiBaseUrl = aiBaseUrl,
            aiTemperature = aiTemperature,
        )
        createdAtCache[workId] = createdAt
        val completed = parseChapters(completedChapters)
        completedCache[workId] = completed
        return TranslationCacheTask(
            workId = workId,
            title = title,
            status = runCatching { TranslationTaskStatus.valueOf(status) }
                .getOrDefault(TranslationTaskStatus.INTERRUPTED),
            done = completed.size,
            total = totalChapters,
            failedChapters = parseChapters(failedChapters).sorted(),
            lastError = lastError,
            updatedAt = updatedAt,
        )
    }

    private fun parseChapters(value: String): Set<Int> =
        value.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .toSet()

    private companion object {
        const val CHAPTER_CONCURRENCY = 2
    }
}
