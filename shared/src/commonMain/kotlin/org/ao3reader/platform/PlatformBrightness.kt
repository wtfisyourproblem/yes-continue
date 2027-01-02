package org.ao3reader.platform

import androidx.compose.runtime.Composable

/**
 * Applies reader brightness override (`level` in `0f..1f`, or `null` to follow system brightness).
 * On iOS, drives `UIScreen.mainScreen.brightness` and automatically saves/restores the user's
 * previous system brightness when leaving the reader or resigning active.
 */
@Composable
expect fun PlatformBrightnessEffect(level: Float?)
