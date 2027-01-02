package org.ao3reader.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "download_tasks",
    indices = [Index("batchId"), Index("queueOrder")],
)
data class DownloadTaskEntity(
    @PrimaryKey val workId: Long,
    val title: String = "",
    val state: String = DownloadTaskState.QUEUED.name,
    /** 被挡住的原因：CHALLENGE / LOGIN / ADULT；其他状态为 null。 */
    val blockReason: String? = null,
    val phase: String = DownloadPhase.INDEX.name,
    val done: Int = 0,
    val total: Int = 0,
    /** 每次开始 / 移除都会自增；晚到的协程回写必须带上同一个值才会生效。 */
    val attemptId: Long = 0L,
    val queueOrder: Int = -1,
    @ColumnInfo(name = "isUpdate") val update: Boolean = false,
    val message: String? = null,
    val updatedAt: Long = 0L,
    val partialFileSaved: Boolean = false,
    val batchId: String? = null,
    /** 持久化的待确认更新标识（作品+本地版本+目标快照+差异指纹）；恢复/重试时沿用同一确认范围。 */
    val pendingUpdateKey: String? = null,
)

@Entity(tableName = "download_batches")
data class DownloadBatchEntity(
    @PrimaryKey val batchId: String,
    val withTranslation: Boolean = false,
    val createdAt: Long = 0L,
    val total: Int = 0,
    val processed: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val paused: Boolean = false,
    val skipped: Int = 0,
    val awaitingConfirmation: Int = 0,
)

enum class DownloadTaskState {
    QUEUED,

    RUNNING,

    PAUSED_BY_USER,

    /** 移动网络下等待 Wi-Fi（设置要求先确认），连上 Wi-Fi 自动继续。 */
    PAUSED_WAITING_WIFI,

    BLOCKED,

    /** 失败，可重试。 */
    FAILED,

    COMPLETED,

    INTERRUPTED,

    AWAITING_UPDATE,
    ;

    val isRunning: Boolean get() = this == RUNNING

    val isActive: Boolean get() = this == RUNNING || this == QUEUED
}

enum class DownloadPhase {
    INDEX,
    EPUB,
    HTML,
    PARSING,
    CHAPTERS,
}

enum class DownloadBlockReason {
    CHALLENGE,
    LOGIN,
    ADULT,
}
