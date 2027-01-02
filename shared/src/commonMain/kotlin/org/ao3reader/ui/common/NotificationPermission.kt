package org.ao3reader.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.PlatformBackgroundManager

@Composable
fun rememberNotificationGate(
    asked: Boolean,
    onMarkAsked: suspend () -> Unit,
    onNotice: (UiNotice) -> Unit,
): (action: () -> Unit) -> Unit {
    val context = LocalPlatformContext.current
    val manager = remember(context) { PlatformBackgroundManager(context) }
    val scope = rememberCoroutineScope()
    val currentNotice by rememberUpdatedState(onNotice)
    val currentMark by rememberUpdatedState(onMarkAsked)

    return remember(context, asked) {
        { action ->
            manager.checkNotificationPermission { granted ->
                when {
                    granted -> action()
                    !asked -> {
                        scope.launch { currentMark() }
                        manager.requestNotificationPermission { allowed ->
                            action()
                            if (!allowed) currentNotice(notificationDeniedNotice(manager))
                        }
                    }
                    else -> {
                        action()
                        currentNotice(notificationDeniedNotice(manager))
                    }
                }
            }
        }
    }
}

private fun notificationDeniedNotice(manager: PlatformBackgroundManager) = UiNotice(
    text = "通知权限未开启，后台暂停与下载完成提醒将不可见。",
    actionLabel = "去设置",
    long = true,
    onAction = { manager.openNotificationSettings() },
)
