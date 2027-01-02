package org.ao3reader.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun PlatformBrightnessEffect(level: Float?) {
    val context = LocalContext.current
    DisposableEffect(context, level) {
        val window = context.findActivity()?.window
        val previous = window?.attributes?.screenBrightness
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = level?.coerceIn(0.05f, 1f) ?: -1f
            window.attributes = lp
        }
        onDispose {
            if (window != null && previous != null) {
                val lp = window.attributes
                lp.screenBrightness = previous
                window.attributes = lp
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
