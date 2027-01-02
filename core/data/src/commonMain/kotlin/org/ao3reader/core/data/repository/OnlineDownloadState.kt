package org.ao3reader.core.data.repository

import kotlinx.coroutines.flow.update
import org.ao3reader.core.data.db.DownloadBlockReason
import org.ao3reader.core.data.db.DownloadTaskState

internal const val MIN_DOWNLOAD_FREE_SPACE = 16L * 1024 * 1024

enum class SyncPhase { INDEX, EPUB, HTML, PARSING, CHAPTERS }

enum class DownloadFailureAction {
    /** 瞬时网络/服务错误：原地重试有意义 */
    RETRY,
    /** 需要用户核对更新、清理空间或去下载页查看情况 */
    REVIEW,
    /** 前置条件不满足或作品不可下载：原地重试无意义 */
    NONE,
}

data class WorkDownload(
    val workId: Long,
    val done: Int = 0,
    val total: Int = 0,
    val indeterminate: Boolean = false,
    val phase: SyncPhase = SyncPhase.INDEX,
    val paused: Boolean = false,
    val pausedByUser: Boolean = false,
    val finished: Boolean = false,
    val failed: Boolean = false,
    val failureAction: DownloadFailureAction = DownloadFailureAction.RETRY,
    val canForceUpdate: Boolean = false,
    val removed: Boolean = false,
    val update: Boolean = false,
    val blockReason: org.ao3reader.core.data.db.DownloadBlockReason? = null,
    val message: String? = null,
    val messageSeq: Long = 0L,
    val awaitingUpdate: Boolean = false,
    val pendingUpdateKey: String? = null,
)

fun downloadTaskState(down: WorkDownload): DownloadTaskState = when {
    down.finished -> DownloadTaskState.COMPLETED
    down.awaitingUpdate -> DownloadTaskState.AWAITING_UPDATE
    down.failed -> DownloadTaskState.FAILED
    down.paused && down.blockReason != null -> DownloadTaskState.BLOCKED
    down.paused && down.pausedByUser -> DownloadTaskState.PAUSED_BY_USER
    down.paused -> DownloadTaskState.INTERRUPTED
    else -> DownloadTaskState.RUNNING
}

internal enum class QueueItemResult {
    FINISHED,
    REMOVED,
    AWAITING_UPDATE,
    USER_PAUSED,
    BLOCKED,
    FAILED,
}

internal fun queueItemResult(result: WorkDownload): QueueItemResult = when {
    result.finished -> QueueItemResult.FINISHED
    result.removed -> QueueItemResult.REMOVED
    result.awaitingUpdate -> QueueItemResult.AWAITING_UPDATE
    result.pausedByUser -> QueueItemResult.USER_PAUSED
    !result.failed -> QueueItemResult.BLOCKED
    else -> QueueItemResult.FAILED
}

enum class BatchCachePhase { DOWNLOAD, TRANSLATE }

data class BatchCacheState(
    val ids: List<Long>,
    val total: Int,
    val done: Int = 0,
    val failed: Int = 0,
    val currentWorkId: Long? = null,
    val currentTitle: String = "",
    val running: Boolean = true,
    val cancelled: Boolean = false,
    val withTranslation: Boolean = false,
    val phase: BatchCachePhase = BatchCachePhase.DOWNLOAD,
    /** 当前书已完成的译文章节数 / 有正文的章节数；只在 [BatchCachePhase.TRANSLATE] 有意义。 */
    val translationDone: Int = 0,
    val translationTotal: Int = 0,
    val translated: Int = 0,
    val translationFailed: Int = 0,
    val paused: Boolean = false,
    val stopReason: String? = null,
    val nextIndex: Int = 0,
    val removed: Set<Long> = emptySet(),
    val message: String? = null,
    val messageSeq: Long = 0L,
    val awaitingConfirmation: Int = 0,
)

internal data class DownloadProgress(
    val workId: Long,
    val done: Int? = null,
    val total: Int? = null,
    val indeterminate: Boolean = false,
    val phase: SyncPhase? = null,
    val finished: Boolean = false,
    val message: String? = null,
)




/** 计数由仍在本批的任务状态推导，重试、确认和移除都能撤销待确认。 */
internal fun BatchCacheState.withPendingCount(downloads: Map<Long, WorkDownload>): BatchCacheState {
    val count = ids.count { id ->
        id !in removed && downloads[id]?.let { it.awaitingUpdate && !it.removed } == true
    }
    return if (count == awaitingConfirmation) this else copy(awaitingConfirmation = count)
}
