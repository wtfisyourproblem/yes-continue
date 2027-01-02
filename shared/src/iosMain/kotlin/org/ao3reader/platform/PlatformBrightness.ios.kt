@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIScreen

private class BrightnessSessionState {
    var savedSystemBrightness: Double? = null
}

@Composable
actual fun PlatformBrightnessEffect(level: Float?) {
    val state = remember { BrightnessSessionState() }

    DisposableEffect(level) {
        val screen = UIScreen.mainScreen
        val target = level?.coerceIn(0.05f, 1f)?.toDouble()
        if (target != null) {
            if (state.savedSystemBrightness == null) {
                state.savedSystemBrightness = screen.brightness
            }
            screen.brightness = target
        } else {
            state.savedSystemBrightness?.let { saved ->
                screen.brightness = saved
                state.savedSystemBrightness = null
            }
        }

        val center = NSNotificationCenter.defaultCenter
        val resignObserver = center.addObserverForName(
            name = UIApplicationWillResignActiveNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            state.savedSystemBrightness?.let { saved ->
                UIScreen.mainScreen.brightness = saved
            }
        }
        val activeObserver = center.addObserverForName(
            name = UIApplicationDidBecomeActiveNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            if (target != null) {
                state.savedSystemBrightness = UIScreen.mainScreen.brightness
                UIScreen.mainScreen.brightness = target
            }
        }

        onDispose {
            center.removeObserver(resignObserver)
            center.removeObserver(activeObserver)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            state.savedSystemBrightness?.let { saved ->
                UIScreen.mainScreen.brightness = saved
                state.savedSystemBrightness = null
            }
        }
    }
}
