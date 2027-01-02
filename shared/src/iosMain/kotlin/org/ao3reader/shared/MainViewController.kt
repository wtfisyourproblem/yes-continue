package org.ao3reader.shared

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.ao3reader.AppContainer
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.platform.IosPlatformContext
import org.ao3reader.translation.TranslationTaskStatus
import platform.UIKit.UIViewController

private val bgProcessingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private val iosContainer: AppContainer by lazy {
    AppContainer(IosPlatformContext).also { container ->
        IosAppLifecycleBridge.onEnterBackground = { container.onEnterBackground() }
        IosAppLifecycleBridge.onEnterForeground = { container.onEnterForeground() }
        IosAppLifecycleBridge.onBackgroundProcessingRun = { onDone ->
            val job = bgProcessingScope.launch {
                runCatching {
                    container.online.resumeQueue()
                    container.translationCache.tasks.value.values
                        .filter { it.status == TranslationTaskStatus.PAUSED }
                        .forEach { container.translationCache.resumeAsync(it.workId) }
                    delay(600L)
                    combine(
                        container.online.downloads,
                        container.online.downloadTasks,
                        container.translationCache.tasks,
                    ) { downloads, tasks, translationTasks ->
                        val activeDownloads = downloads.values.any { !it.finished && !it.paused && !it.removed }
                        val activeTasks = tasks.any {
                            it.state == DownloadTaskState.RUNNING || it.state == DownloadTaskState.QUEUED
                        }
                        val activeTranslations = translationTasks.values.any { it.status.isActive }
                        activeDownloads || activeTasks || activeTranslations
                    }.first { stillRunning -> !stillRunning }
                }.onSuccess {
                    onDone(true)
                }.onFailure {
                    onDone(false)
                }
            }
            val cancel: () -> Unit = {
                job.cancel()
                container.online.pauseAllDownloads()
                bgProcessingScope.launch {
                    runCatching {
                        container.translationCache.pauseAll("后台处理时间结束，已保存进度")
                    }
                }
            }
            cancel
        }
    }
}

fun MainViewController(): UIViewController = ComposeUIViewController {
    Ao3SharedApp(container = iosContainer)
}
