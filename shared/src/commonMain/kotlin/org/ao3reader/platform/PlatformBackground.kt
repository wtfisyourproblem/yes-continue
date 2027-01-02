package org.ao3reader.platform

import org.ao3reader.core.data.platform.PlatformContext

/**
 * Standard platform notifications, keep-screen-awake control, and standard OS background task hooks.
 *
 * On iOS, strictly follows standard iOS APIs:
 * - `UNUserNotificationCenter` local notifications (completed / paused / failed / verification needed)
 * - `beginBackgroundTask` (~30s grace window with graceful pause on expiration)
 * - `UIApplication.idleTimerDisabled` for foreground keep-awake toggle
 * - `BGProcessingTask` (`org.ao3reader.ios.downloadSync`) for charging + Wi-Fi resume
 */
expect class PlatformBackgroundManager(context: PlatformContext) {
    fun requestNotificationPermission(onResult: (Boolean) -> Unit = {})
    fun checkNotificationPermission(onResult: (Boolean) -> Unit)
    fun openNotificationSettings()
    fun notifyCompleted(title: String, body: String)
    fun notifyPaused(title: String, body: String)
    fun notifyFailed(title: String, body: String)
    fun notifyVerificationRequired(title: String, body: String)
    fun setKeepScreenAwake(enabled: Boolean)
    fun beginBackgroundGrace(onExpiring: () -> Unit)
    fun endBackgroundGrace()
    fun scheduleBackgroundSyncIfNeeded()
}
