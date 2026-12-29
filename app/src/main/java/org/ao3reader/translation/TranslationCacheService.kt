package org.ao3reader.translation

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
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.ao3reader.Ao3ReaderApplication
import org.ao3reader.MainActivity

class TranslationCacheService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var foregroundStarted = false

    private var lastStartId = 0

    private val manager: TranslationCacheManager
        get() = (application as Ao3ReaderApplication).container.translationCache

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scope.launch {
            manager.tasks.collect { tasks ->
                if (!foregroundStarted) return@collect
                val active = tasks.values
                    .filter { it.status.isActive }
                    .sortedBy { if (it.status == TranslationTaskStatus.RUNNING) 0 else 1 }
                if (active.isEmpty()) {
                    stopForegroundCompat()
                    stopSelfResult(lastStartId)
                    return@collect
                }
                val current = active.first()
                val notification = buildNotification(current)
                val notificationManager =
                    getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForegroundCompat(currentNotification())
        foregroundStarted = true

        when (intent?.action) {
            ACTION_CANCEL -> {
                val workId = intent.getLongExtra(EXTRA_WORK_ID, -1L)
                scope.launch {
                    if (workId > 0) manager.cancel(workId) else manager.cancelAll()
                }
            }
        }
        if (manager.tasks.value.values.none { it.status.isActive }) {
            stopForegroundCompat()
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            manager.pauseAll("从最近任务划掉")
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            manager.pauseAll("系统限制后台运行时长")
        }
        stopSelf()
    }

    override fun onDestroy() {
        foregroundStarted = false
        if (manager.tasks.value.values.any { it.status.isActive }) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                manager.pauseAll("前台服务已停止")
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 用当前快照拼通知，避免转前台时先闪一条「准备中」。 */
    private fun currentNotification(): Notification {
        val active = manager.tasks.value.values
            .filter { it.status.isActive }
            .sortedBy { if (it.status == TranslationTaskStatus.RUNNING) 0 else 1 }
        return buildNotification(active.firstOrNull())
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后台译文缓存",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示译文缓存进度，可随时取消"
            setShowBadge(false)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(task: TranslationCacheTask?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TranslationCacheService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_WORK_ID, task?.workId ?: -1L)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val running = task?.status == TranslationTaskStatus.RUNNING
        val total = task?.total ?: 0
        val done = task?.done ?: 0
        val title = when (task?.status) {
            TranslationTaskStatus.RUNNING -> "正在后台下载译文"
            TranslationTaskStatus.QUEUED -> "后台译文下载排队中"
            TranslationTaskStatus.PAUSED -> "后台译文下载已暂停"
            else -> "后台译文下载"
        }
        val text = when {
            task == null -> "准备中"
            task.status == TranslationTaskStatus.QUEUED && !task.lastError.isNullOrBlank() ->
                "《${task.title}》 ${task.lastError}"
            total <= 0 -> "《${task.title}》 等待开始"
            else -> "《${task.title}》 $done/$total 章"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(total.coerceAtLeast(0), done.coerceAtLeast(0), !running)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消", cancelIntent)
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
        const val ACTION_START = "org.ao3reader.translation.START"
        const val ACTION_CANCEL = "org.ao3reader.translation.CANCEL"
        const val EXTRA_WORK_ID = "workId"
        private const val CHANNEL_ID = "translation_cache"
        private const val NOTIFICATION_ID = 4203
    }
}
