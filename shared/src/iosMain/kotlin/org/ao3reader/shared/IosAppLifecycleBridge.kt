@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.shared

import kotlinx.cinterop.ExperimentalForeignApi
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.platform.IOS_BG_PROCESSING_IDENTIFIER
import org.ao3reader.platform.enqueueIncomingIosFileUrl
import org.ao3reader.platform.warmUpIosWebSession
import platform.Foundation.NSURL
import platform.BackgroundTasks.BGProcessingTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * Lifecycle entrypoints invoked from `iosApp/iOSApp.swift` so standard iOS background tasks
 * (`beginBackgroundTask` ~30s grace and `BGProcessingTask`) cleanly pause/resume downloads.
 */
object IosAppLifecycleBridge {
    internal var onEnterBackground: (() -> Unit)? = null
    internal var onEnterForeground: (() -> Unit)? = null
    /** Starts background processing work and returns a cancellation callback invoked on expiration. */
    internal var onBackgroundProcessingRun: ((onDone: (Boolean) -> Unit) -> (() -> Unit))? = null

    private val notificationDelegate = object : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: platform.UserNotifications.UNNotification,
            withCompletionHandler: (ULong) -> Unit,
        ) {
            withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionSound)
        }
    }

    fun onAppDidFinishLaunching() {
        warmUpIosWebSession()
        UNUserNotificationCenter.currentNotificationCenter().delegate = notificationDelegate
        BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(
            identifier = IOS_BG_PROCESSING_IDENTIFIER,
            usingQueue = null,
        ) { task ->
            val processingTask = task as? BGProcessingTask
            val runner = onBackgroundProcessingRun
            if (processingTask == null || runner == null) {
                task?.setTaskCompletedWithSuccess(true)
                return@registerForTaskWithIdentifier
            }
            val lock = PlatformLock()
            var completed = false
            fun finish(success: Boolean) {
                val shouldFinish = lock.withSync {
                    if (completed) false else {
                        completed = true
                        true
                    }
                }
                if (shouldFinish) {
                    processingTask.setTaskCompletedWithSuccess(success)
                }
            }
            var cancelWork: (() -> Unit)? = null
            processingTask.expirationHandler = {
                runCatching { cancelWork?.invoke() }
                onEnterBackground?.invoke()
                finish(false)
            }
            cancelWork = runCatching {
                runner { success -> finish(success) }
            }.onFailure {
                finish(false)
            }.getOrNull()
        }
    }

    fun onAppDidEnterBackground() {
        onEnterBackground?.invoke()
    }

    fun onAppWillEnterForeground() {
        onEnterForeground?.invoke()
    }

    fun onOpenFileUrl(url: NSURL) {
        enqueueIncomingIosFileUrl(url)
    }
}
