package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.DownloadBatchEntity
import org.ao3reader.core.data.db.DownloadTaskEntity

@Dao
abstract class DownloadDao {
    @Query("SELECT * FROM download_tasks ORDER BY queueOrder, updatedAt, workId")
    abstract fun observeDownloadTasks(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks ORDER BY queueOrder, updatedAt, workId")
    abstract suspend fun downloadTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE workId = :workId")
    abstract suspend fun downloadTask(workId: Long): DownloadTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertDownloadTask(task: DownloadTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertDownloadTasks(tasks: List<DownloadTaskEntity>)

    @Query("DELETE FROM download_tasks WHERE workId = :workId")
    abstract suspend fun deleteDownloadTask(workId: Long): Int

    @Query("DELETE FROM download_tasks WHERE workId IN (:workIds)")
    abstract suspend fun deleteDownloadTasks(workIds: Collection<Long>): Int

    @Query(
        "UPDATE download_tasks SET state = 'INTERRUPTED', " +
            "message = COALESCE(message, '应用已重启，下载未完成'), updatedAt = :now " +
            "WHERE state IN ('RUNNING', 'QUEUED')",
    )
    abstract suspend fun interruptRunningDownloadTasks(now: Long = org.ao3reader.core.model.currentTimeMillis())

    @Query("SELECT * FROM download_batches ORDER BY createdAt DESC LIMIT 1")
    abstract fun observeLatestDownloadBatch(): Flow<DownloadBatchEntity?>

    @Query("SELECT * FROM download_batches ORDER BY createdAt DESC LIMIT 1")
    abstract suspend fun latestDownloadBatch(): DownloadBatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertDownloadBatch(batch: DownloadBatchEntity)

    @Query("DELETE FROM download_batches")
    abstract suspend fun clearDownloadBatches(): Int
}
