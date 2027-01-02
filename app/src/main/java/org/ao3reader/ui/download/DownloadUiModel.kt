package org.ao3reader.ui.download

import org.ao3reader.core.data.db.DownloadBlockReason
import org.ao3reader.core.data.db.DownloadPhase
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.download.PersistedDownloadTask
import org.ao3reader.translation.TranslationCacheTask
import org.ao3reader.translation.TranslationTaskStatus
import org.ao3reader.core.data.repository.BatchCacheState
import org.ao3reader.core.data.repository.DownloadFailureAction
import org.ao3reader.core.data.repository.SyncPhase
import org.ao3reader.core.data.repository.WorkCacheProgress
import org.ao3reader.core.data.repository.WorkDownload

enum class DownloadTone { ACTIVE, MUTED, ERROR, WARNING }

enum class DownloadAction {
    PAUSE,
    RESUME,
    RETRY,
    VERIFY,
    LOGIN,
    CONFIRM_ADULT,
    RESTART_TRANSLATION,
    REVIEW_UPDATE,
    OPEN_DETAIL,
}

data class DownloadLineUi(
    val status: String,
    val action: DownloadAction? = null,
    val reason: String? = null,
    val tone: DownloadTone = DownloadTone.MUTED,
)

fun DownloadAction.label(): String = when (this) {
    DownloadAction.PAUSE -> "暂停"
    DownloadAction.RESUME -> "继续"
    DownloadAction.RETRY -> "重试"
    DownloadAction.VERIFY -> "去验证"
    DownloadAction.LOGIN -> "去登录"
    DownloadAction.CONFIRM_ADULT -> "去确认"
    DownloadAction.RESTART_TRANSLATION -> "重新翻译"
    DownloadAction.REVIEW_UPDATE -> "查看更新"
    DownloadAction.OPEN_DETAIL -> "查看"
}

fun chapterRatio(done: Int, total: Int): String =
    if (total > 0) " · ${done.coerceIn(0, total)}/$total 章" else ""

fun phaseLabel(phase: DownloadPhase, done: Int, total: Int): String = when (phase) {
    DownloadPhase.INDEX -> "同步目录…"
    DownloadPhase.EPUB -> "下载正文…"
    DownloadPhase.HTML -> "下载 HTML…"
    DownloadPhase.PARSING -> "解析…"
    DownloadPhase.CHAPTERS ->
        if (total > 0) "下载正文${chapterRatio(done, total)}" else "下载正文…"
}

fun phaseLabel(phase: SyncPhase, done: Int, total: Int): String = when (phase) {
    SyncPhase.INDEX -> "同步目录…"
    SyncPhase.EPUB -> "下载正文…"
    SyncPhase.HTML -> "下载 HTML…"
    SyncPhase.PARSING -> "解析…"
    SyncPhase.CHAPTERS ->
        if (total > 0) "下载正文${chapterRatio(done, total)}" else "下载正文…"
}

fun bodyLine(download: WorkDownload?, task: PersistedDownloadTask?): DownloadLineUi {
    if (download != null) {
        val ratio = chapterRatio(download.done, download.total)
        if (download.finished) return DownloadLineUi("已完成$ratio", tone = DownloadTone.MUTED)
        if (download.awaitingUpdate) {
            return DownloadLineUi(
                "更新待确认$ratio",
                DownloadAction.REVIEW_UPDATE,
                reason = null,
                DownloadTone.WARNING,
            )
        }
        if (download.paused) {
            val reason = download.message?.takeIf { it.isNotBlank() }
            return when {
                download.blockReason != null -> blockedLine(download.blockReason, reason, ratio)
                download.failed -> when (download.failureAction) {
                    DownloadFailureAction.RETRY ->
                        DownloadLineUi("失败$ratio", DownloadAction.RETRY, reason, DownloadTone.ERROR)
                    DownloadFailureAction.REVIEW ->
                        DownloadLineUi("需核对$ratio", DownloadAction.OPEN_DETAIL, reason, DownloadTone.WARNING)
                    DownloadFailureAction.NONE ->
                        DownloadLineUi("无法下载$ratio", action = null, reason = reason, tone = DownloadTone.ERROR)
                }
                download.pausedByUser -> DownloadLineUi("已暂停$ratio", DownloadAction.RESUME, tone = DownloadTone.MUTED)
                else -> DownloadLineUi(reason ?: "已中断$ratio", DownloadAction.RESUME, reason, DownloadTone.WARNING)
            }
        }
        return DownloadLineUi(
            phaseLabel(download.phase, download.done, download.total),
            DownloadAction.PAUSE,
            tone = DownloadTone.ACTIVE,
        )
    }
    if (task == null) return DownloadLineUi("未选择")
    return bodyLine(task)
}

private fun bodyLine(task: PersistedDownloadTask): DownloadLineUi {
    val ratio = chapterRatio(task.done, task.total)
    val reason = task.message?.takeIf { it.isNotBlank() }
    return when (task.state) {
        DownloadTaskState.QUEUED -> DownloadLineUi(
            if (task.queuePosition > 0) "排队中 · 第 ${task.queuePosition} 位" else "排队中",
            tone = DownloadTone.MUTED,
        )
        DownloadTaskState.RUNNING -> DownloadLineUi(
            phaseLabel(task.phase, task.done, task.total),
            DownloadAction.PAUSE,
            tone = DownloadTone.ACTIVE,
        )
        DownloadTaskState.AWAITING_UPDATE ->
            DownloadLineUi("更新待确认$ratio", DownloadAction.REVIEW_UPDATE, reason = null, DownloadTone.WARNING)
        DownloadTaskState.PAUSED_BY_USER ->
            DownloadLineUi("已暂停$ratio", DownloadAction.RESUME, tone = DownloadTone.MUTED)
        DownloadTaskState.PAUSED_WAITING_WIFI ->
            DownloadLineUi("已中断$ratio", DownloadAction.RESUME, reason, DownloadTone.WARNING)
        DownloadTaskState.BLOCKED -> blockedLine(task.blockReason, reason, ratio)
        DownloadTaskState.FAILED ->
            DownloadLineUi("失败$ratio", DownloadAction.RETRY, reason, DownloadTone.ERROR)
        DownloadTaskState.COMPLETED ->
            if (task.fileMissing) {
                DownloadLineUi("文件缺失", tone = DownloadTone.ERROR, reason = "文件已被系统清理，可删除后重新下载")
            } else {
                DownloadLineUi("已完成$ratio", tone = DownloadTone.MUTED)
            }
        DownloadTaskState.INTERRUPTED ->
            DownloadLineUi("已中断$ratio", DownloadAction.RESUME, reason, DownloadTone.WARNING)
    }
}

private fun blockedLine(
    reason: DownloadBlockReason?,
    message: String?,
    ratio: String,
): DownloadLineUi = when (reason) {
    DownloadBlockReason.CHALLENGE ->
        DownloadLineUi("待验证$ratio", DownloadAction.VERIFY, message, DownloadTone.WARNING)
    DownloadBlockReason.LOGIN ->
        DownloadLineUi("待登录$ratio", DownloadAction.LOGIN, message, DownloadTone.WARNING)
    DownloadBlockReason.ADULT ->
        DownloadLineUi("待确认成人内容$ratio", DownloadAction.CONFIRM_ADULT, message, DownloadTone.WARNING)
    null -> DownloadLineUi("已暂停$ratio", DownloadAction.RESUME, message, DownloadTone.WARNING)
}

fun translationLine(task: TranslationCacheTask?, progress: WorkCacheProgress?): DownloadLineUi {
    if (task == null) return DownloadLineUi("未选择")
    val ratio = chapterRatio(
        progress?.translatedChapters ?: task.done,
        progress?.publishedChapters ?: task.total,
    )
    return when (task.status) {
        TranslationTaskStatus.QUEUED -> DownloadLineUi(
            task.lastError ?: "排队中",
            DownloadAction.PAUSE,
            tone = DownloadTone.MUTED,
        )
        TranslationTaskStatus.RUNNING -> DownloadLineUi("翻译中$ratio", DownloadAction.PAUSE, tone = DownloadTone.ACTIVE)
        TranslationTaskStatus.PAUSED -> if (task.lastError != null) {
            DownloadLineUi(task.lastError, tone = DownloadTone.MUTED)
        } else {
            DownloadLineUi("已暂停$ratio", DownloadAction.RESUME, tone = DownloadTone.MUTED)
        }
        TranslationTaskStatus.INTERRUPTED -> if (task.lastError == org.ao3reader.translation.TRANSLATION_SETTINGS_CHANGED) {
            DownloadLineUi(
                org.ao3reader.translation.TRANSLATION_SETTINGS_CHANGED,
                DownloadAction.RESTART_TRANSLATION,
                tone = DownloadTone.WARNING,
            )
        } else {
            DownloadLineUi("已中断$ratio", DownloadAction.RESUME, task.lastError, DownloadTone.WARNING)
        }
        TranslationTaskStatus.FAILED ->
            DownloadLineUi("失败$ratio", DownloadAction.RETRY, task.lastError, DownloadTone.ERROR)
        TranslationTaskStatus.COMPLETED -> DownloadLineUi("已完成$ratio", tone = DownloadTone.MUTED)
        TranslationTaskStatus.CANCELLED -> DownloadLineUi("已取消", DownloadAction.RESUME, tone = DownloadTone.MUTED)
    }
}

/** 底部常驻条 / 设置页汇总：优先级 运行中 > 挡住 > 待确认 > 暂停。 */
data class DownloadSummary(
    val text: String,
    val blockReason: DownloadBlockReason? = null,
    val running: Boolean = false,
    val paused: Boolean = false,
    val reviewWorkId: Long? = null,
)

fun downloadSummary(
    tasks: Collection<PersistedDownloadTask>,
    queue: BatchCacheState?,
    reconciled: Boolean = true,
    activeWorkIds: Set<Long> = emptySet(),
    includePaused: Boolean = true,
): DownloadSummary? {
    val visible = if (reconciled) {
        tasks
    } else {
        tasks.filter { (it.state != DownloadTaskState.RUNNING && it.state != DownloadTaskState.QUEUED) || it.workId in activeWorkIds }
    }
    val running = visible.filter { it.state == DownloadTaskState.RUNNING }
    if (running.isNotEmpty()) {
        val current = running.first()
        val activeQueue = queue?.takeIf { it.running || it.paused }
        val batchTotal = activeQueue?.total ?: 0
        val batchDone = activeQueue?.done ?: 0
        val text = if (batchTotal > 0) {
            "下载任务 $batchDone/$batchTotal · 《${current.title}》"
        } else {
            "下载任务 · 《${current.title}》"
        }
        return DownloadSummary("$text\n${phaseLabel(current.phase, current.done, current.total)}", running = true)
    }
    val blocked = visible.firstOrNull { it.state == DownloadTaskState.BLOCKED }
    if (blocked != null) {
        return DownloadSummary("下载待验证 · 《${blocked.title}》", blockReason = blocked.blockReason)
    }
    val waiting = visible.filter { it.state == DownloadTaskState.AWAITING_UPDATE }
    if (waiting.isNotEmpty()) {
        val task = waiting.singleOrNull() ?: return DownloadSummary("有 ${waiting.size} 部作品待确认")
        val work = task.title.takeIf { it.isNotBlank() }?.let { "《$it》" } ?: "该作品"
        return DownloadSummary("下载$work${task.message ?: "有更新待确认"}", reviewWorkId = task.workId)
    }
    val interrupted = visible.firstOrNull {
        it.state == DownloadTaskState.PAUSED_BY_USER ||
            it.state == DownloadTaskState.INTERRUPTED ||
            it.state == DownloadTaskState.PAUSED_WAITING_WIFI
    }
    if (includePaused && interrupted != null) {
        return DownloadSummary("下载已暂停 · 《${interrupted.title}》", paused = true)
    }
    return null
}
