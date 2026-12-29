package org.ao3reader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.ao3reader.Ao3ReaderApplication
import org.ao3reader.MainActivity
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.repository.OnlineRepository

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var foregroundStarted = false

    private var lastStartId = 0

    private val online: OnlineRepository
        get() = (application as Ao3ReaderApplication).container.online

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scope.launch {
            combine(online.downloads, online.downloadTasks, online.downloadBatch) { downloads, tasks, batch ->
                Triple(downloads, tasks, batch)
            }.collect { (downloads, tasks, batch) ->
                if (!foregroundStarted) return@collect
                val running = if (online.downloadsReconciled.value) {
                    tasks.filter {
                        it.state == DownloadTaskState.RUNNING || it.state == DownloadTaskState.QUEUED
                    }
                } else {
                    emptyList()
                }
                val singleRunning = downloads.values.any { !it.finished && !it.paused }
                if (running.isEmpty() && !singleRunning) {
                    stopForegroundCompat()
                    stopSelfResult(lastStartId)
                    return@collect
                }
                val current = running.firstOrNull { it.state == DownloadTaskState.RUNNING }
                    ?: running.firstOrNull()
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(current?.title, current?.done ?: 0, current?.total ?: 0, batch?.let { it.total to it.processed }))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForegroundCompat(currentNotification())
        foregroundStarted = true
        when (intent?.action) {
            ACTION_PAUSE_ALL -> scope.launch { online.pauseAllDownloads() }
        }
        if (!hasActiveTask()) {
            stopForegroundCompat()
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            online.pauseAllDownloads()
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            online.pauseAllDownloads()
        }
        stopSelf()
    }

    override fun onDestroy() {
        foregroundStarted = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasActiveTask(): Boolean {
        val batchRunning = online.downloadsReconciled.value && online.downloadTasks.value.any {
            it.state == DownloadTaskState.RUNNING || it.state == DownloadTaskState.QUEUED
        }
        if (batchRunning) return true
        return online.downloads.value.values.any { !it.finished && !it.paused }
    }

    /** 用当前快照拼通知，避免转前台时先闪一条「正在下载 / 准备中」。 */
    private fun currentNotification(): Notification {
        val running = online.downloadTasks.value.filter {
            it.state == DownloadTaskState.RUNNING || it.state == DownloadTaskState.QUEUED
        }
        val current = running.firstOrNull { it.state == DownloadTaskState.RUNNING }
            ?: running.firstOrNull()
        val batch = online.downloadBatch.value
        return buildNotification(
            current?.title,
            current?.done ?: 0,
            current?.total ?: 0,
            batch?.let { it.total to it.processed },
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "下载任务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示整本作品的下载进度，可随时暂停"
            setShowBadge(false)
        }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    private fun buildNotification(
        title: String?,
        done: Int,
        total: Int,
        batch: Pair<Int, Int>?,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val (batchTotal, batchDone) = batch ?: (0 to 0)
        val contentTitle = when {
            title.isNullOrBlank() -> "正在下载"
            batchTotal > 0 -> "下载任务 $batchDone/$batchTotal"
            else -> "正在下载《$title》"
        }
        val text = when {
            title.isNullOrBlank() -> "准备中"
            total > 0 -> "《$title》 ${done.coerceIn(0, total)}/$total 章"
            else -> "《$title》 下载中"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(contentTitle)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(total.coerceAtLeast(0), done.coerceAtLeast(0), total <= 0)
            .addAction(android.R.drawable.ic_media_pause, "暂停全部", pauseIntent)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    companion object {
        const val ACTION_START = "org.ao3reader.download.START"
        const val ACTION_PAUSE_ALL = "org.ao3reader.download.PAUSE_ALL"
        private const val CHANNEL_ID = "download_tasks"
        private const val NOTIFICATION_ID = 4204
    }
}
