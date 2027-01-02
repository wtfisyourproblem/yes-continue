package org.ao3reader.platform

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.ao3reader.core.data.platform.PlatformContext

actual class PlatformBackgroundManager actual constructor(
    private val context: PlatformContext,
) {
    actual fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
        checkNotificationPermission(onResult)
    }

    actual fun checkNotificationPermission(onResult: (Boolean) -> Unit) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        onResult(granted)
    }

    actual fun openNotificationSettings() {
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    actual fun notifyCompleted(title: String, body: String) = Unit

    actual fun notifyPaused(title: String, body: String) = Unit

    actual fun notifyFailed(title: String, body: String) = Unit

    actual fun notifyVerificationRequired(title: String, body: String) = Unit

    actual fun setKeepScreenAwake(enabled: Boolean) = Unit

    actual fun beginBackgroundGrace(onExpiring: () -> Unit) = Unit

    actual fun endBackgroundGrace() = Unit

    actual fun scheduleBackgroundSyncIfNeeded() = Unit
}
