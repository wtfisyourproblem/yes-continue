package org.ao3reader.core.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual fun currentIsoDate(): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual class ModelLock

actual inline fun <T> withModelLock(lock: ModelLock, block: () -> T): T = synchronized(lock, block)
