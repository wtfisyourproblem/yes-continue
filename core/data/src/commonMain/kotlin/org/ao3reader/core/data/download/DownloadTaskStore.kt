package org.ao3reader.core.data.download

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.ao3reader.core.data.db.DownloadBatchEntity
import org.ao3reader.core.data.db.DownloadBlockReason
import org.ao3reader.core.data.db.DownloadPhase
import org.ao3reader.core.data.db.DownloadTaskEntity
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.db.dao.DownloadDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.epub.CachedWorkFormat
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.model.CacheStatus

data class PersistedDownloadTask(
    val workId: Long,
    val title: String,
    val state: DownloadTaskState,
    val blockReason: DownloadBlockReason?,
    val phase: DownloadPhase,
    val done: Int,
    val total: Int,
    val attemptId: Long,
    val queueOrder: Int,
    val update: Boolean,
    val message: String?,
    val updatedAt: Long,
    val partialFileSaved: Boolean,
    val batchId: String?,
    val format: CachedWorkFormat? = null,
    val pendingUpdateKey: String? = null,
) {
    val fileMissing: Boolean get() = state == DownloadTaskState.COMPLETED && format == null

    val queuePosition: Int get() = if (state == DownloadTaskState.QUEUED) queueOrder + 1 else 0
}

class DownloadTaskStore(
    private val workDao: WorkDao,
    private val downloadDao: DownloadDao,
    private val cacheStore: CachedWorkStore,
) {
    val tasks: Flow<List<PersistedDownloadTask>> = downloadDao.observeDownloadTasks().map { rows ->
        rows.map { it.toDomain() }
    }

    val batch: Flow<DownloadBatchEntity?> =
        combine(downloadDao.observeLatestDownloadBatch(), downloadDao.observeDownloadTasks()) { batch, tasks ->
            batch?.copy(awaitingConfirmation = tasks.count {
                it.batchId == batch.batchId && it.state == DownloadTaskState.AWAITING_UPDATE.name
            })
        }

    suspend fun save(task: DownloadTaskEntity) {
        downloadDao.upsertDownloadTask(task)
    }

    suspend fun saveAll(tasks: List<DownloadTaskEntity>) {
        if (tasks.isNotEmpty()) downloadDao.upsertDownloadTasks(tasks)
    }

    suspend fun remove(workId: Long) {
        downloadDao.deleteDownloadTask(workId)
    }

    suspend fun remove(workIds: Collection<Long>) {
        if (workIds.isNotEmpty()) downloadDao.deleteDownloadTasks(workIds)
    }

    suspend fun task(workId: Long): PersistedDownloadTask? = downloadDao.downloadTask(workId)?.toDomain()

    suspend fun all(): List<PersistedDownloadTask> = downloadDao.downloadTasks().map { it.toDomain() }

    suspend fun saveBatch(batch: DownloadBatchEntity) = downloadDao.upsertDownloadBatch(batch)

    suspend fun clearBatch() = downloadDao.clearDownloadBatches()

    suspend fun reconcileOnStartup(): ReconcileResult {
        downloadDao.interruptRunningDownloadTasks()

        val cachedRows = workDao.cachedWorkRows()
        val cachedIds = cachedRows.map { it.id }.toSet()
        var adopted = 0
        var orphanDeleted = 0

        val storedIds = cacheStore.cachedWorkIds()
        storedIds.filterNot { it in cachedIds }.forEach { workId ->
            val published = workDao.publishedChapterCount(workId) ?: 0
            val bodies = if (published > 0) {
                workDao.cachedBodyChapterCountBefore(workId, published)
            } else {
                0
            }
            if (published > 0 && bodies >= published) {
                workDao.setCacheStatus(workId, CacheStatus.CACHED.name)
                adopted++
            } else {
                cacheStore.delete(workId)
                workDao.setCacheStatus(workId, CacheStatus.NONE.name)
                workDao.setCacheVersion(workId, 0, 0)
                orphanDeleted++
            }
        }
        return ReconcileResult(adopted = adopted, orphanDeleted = orphanDeleted)
    }

    private suspend fun DownloadTaskEntity.toDomain(): PersistedDownloadTask {
        val state = runCatching { DownloadTaskState.valueOf(state) }
            .getOrDefault(DownloadTaskState.INTERRUPTED)
        val resolvedPhase = runCatching { DownloadPhase.valueOf(phase) }
            .getOrDefault(DownloadPhase.INDEX)
        val reason = blockReason?.let { raw ->
            runCatching { DownloadBlockReason.valueOf(raw) }.getOrNull()
        }
        val format = if (state == DownloadTaskState.COMPLETED) cacheStore.cachedFormat(workId) else null
        return PersistedDownloadTask(
            workId = workId,
            title = title,
            state = state,
            blockReason = reason,
            phase = resolvedPhase,
            done = done,
            total = total,
            attemptId = attemptId,
            queueOrder = queueOrder,
            update = update,
            message = message,
            updatedAt = updatedAt,
            partialFileSaved = partialFileSaved,
            batchId = batchId,
            format = format,
            pendingUpdateKey = pendingUpdateKey,
        )
    }
}

data class ReconcileResult(val adopted: Int, val orphanDeleted: Int)
