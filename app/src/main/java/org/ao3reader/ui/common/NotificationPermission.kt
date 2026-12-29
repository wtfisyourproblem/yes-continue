package org.ao3reader.ui.common

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

object NotificationPermission {
    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    fun openSettings(context: Context) {
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", context.packageName, null)),
                )
            }
        }
    }
}

@Composable
fun rememberNotificationGate(
    asked: Boolean,
    onMarkAsked: suspend () -> Unit,
    onNotice: (UiNotice) -> Unit,
): (action: () -> Unit) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentNotice by rememberUpdatedState(onNotice)
    val currentMark by rememberUpdatedState(onMarkAsked)
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pending
        pending = null
        action?.invoke()
        if (!granted) currentNotice(notificationDeniedNotice(context))
    }

    return remember(context, asked) {
        val gate: (() -> Unit) -> Unit = { action ->
            if (pending == null) {
                when {
                    NotificationPermission.isGranted(context) -> action()
                    !asked -> {
                        pending = action
                        scope.launch { currentMark() }
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    else -> {
                        action()
                        currentNotice(notificationDeniedNotice(context))
                    }
                }
            }
        }
        gate
    }
}

private fun notificationDeniedNotice(context: Context) = UiNotice(
    text = "通知权限未开启，后台下载进度将不可见。",
    actionLabel = "去设置",
    long = true,
    onAction = { NotificationPermission.openSettings(context) },
)
