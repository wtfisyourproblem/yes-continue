@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.platform

import kotlinx.cinterop.ExperimentalForeignApi
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.currentTimeMillis
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

const val IOS_BG_PROCESSING_IDENTIFIER = "org.ao3reader.ios.downloadSync"

actual class PlatformBackgroundManager actual constructor(
    private val context: PlatformContext,
) {
    private val lock = PlatformLock()
    private var backgroundTaskId: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    actual fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
        val options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge
        UNUserNotificationCenter.currentNotificationCenter()
            .requestAuthorizationWithOptions(options) { granted, _ ->
                dispatch_async(dispatch_get_main_queue()) {
                    onResult(granted)
                }
            }
    }

    actual fun checkNotificationPermission(onResult: (Boolean) -> Unit) {
        UNUserNotificationCenter.currentNotificationCenter()
            .getNotificationSettingsWithCompletionHandler { settings ->
                val status = settings?.authorizationStatus
                val granted = status == UNAuthorizationStatusAuthorized ||
                    status == UNAuthorizationStatusProvisional ||
                    status == UNAuthorizationStatusEphemeral
                dispatch_async(dispatch_get_main_queue()) {
                    onResult(granted)
                }
            }
    }

    actual fun openNotificationSettings() {
        dispatch_async(dispatch_get_main_queue()) {
            val nsUrl = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return@dispatch_async
            UIApplication.sharedApplication.openURL(
                nsUrl,
                options = emptyMap<Any?, Any>(),
                completionHandler = null,
            )
        }
    }

    actual fun notifyCompleted(title: String, body: String) =
        postLocalNotification(id = "ao3-done-${currentTimeMillis()}", title = title, body = body)

    actual fun notifyPaused(title: String, body: String) =
        postLocalNotification(id = "ao3-pause", title = title, body = body)

    actual fun notifyFailed(title: String, body: String) =
        postLocalNotification(id = "ao3-fail-${currentTimeMillis()}", title = title, body = body)

    actual fun notifyVerificationRequired(title: String, body: String) =
        postLocalNotification(id = "ao3-verify", title = title, body = body)

    private fun postLocalNotification(id: String, title: String, body: String) {
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            setSound(UNNotificationSound.defaultSound())
        }
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = id,
            content = content,
            trigger = null,
        )
        UNUserNotificationCenter.currentNotificationCenter()
            .addNotificationRequest(request, withCompletionHandler = null)
    }

    actual fun setKeepScreenAwake(enabled: Boolean) {
        dispatch_async(dispatch_get_main_queue()) {
            UIApplication.sharedApplication.idleTimerDisabled = enabled
        }
    }

    actual fun beginBackgroundGrace(onExpiring: () -> Unit) {
        dispatch_async(dispatch_get_main_queue()) {
            val existing = lock.withSync { backgroundTaskId }
            if (existing != UIBackgroundTaskInvalid) return@dispatch_async
            var id: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
            id = UIApplication.sharedApplication.beginBackgroundTaskWithName("AO3DownloadGrace") {
                runCatching { onExpiring() }
                endBackgroundGrace()
            }
            lock.withSync { backgroundTaskId = id }
        }
    }

    actual fun endBackgroundGrace() {
        val id = lock.withSync {
            val current = backgroundTaskId
            backgroundTaskId = UIBackgroundTaskInvalid
            current
        }
        if (id != UIBackgroundTaskInvalid) {
            dispatch_async(dispatch_get_main_queue()) {
                UIApplication.sharedApplication.endBackgroundTask(id)
            }
        }
    }

    actual fun scheduleBackgroundSyncIfNeeded() {
        runCatching {
            val request = BGProcessingTaskRequest(identifier = IOS_BG_PROCESSING_IDENTIFIER).apply {
                requiresNetworkConnectivity = true
                requiresExternalPower = true
            }
            BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
        }
    }
}
