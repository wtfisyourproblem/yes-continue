package org.ao3reader.ui.reader

import org.ao3reader.platform.isIosPlatform

/** E-ink device detection; iOS devices are never e-ink. */
object EinkDeviceRegistry {
    val isEinkDevice: Boolean get() = !isIosPlatform && false
}
