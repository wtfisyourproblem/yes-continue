package org.ao3reader.core.model

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSRecursiveLock
import platform.Foundation.timeIntervalSince1970

actual fun currentIsoDate(): String {
    val formatter = NSDateFormatter().apply {
        dateFormat = "yyyy-MM-dd"
        locale = NSLocale("en_US_POSIX")
    }
    return formatter.stringFromDate(NSDate())
}

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual class ModelLock {
    @PublishedApi
    internal val nativeLock = NSRecursiveLock()
}

actual inline fun <T> withModelLock(lock: ModelLock, block: () -> T): T {
    lock.nativeLock.lock()
    return try {
        block()
    } finally {
        lock.nativeLock.unlock()
    }
}
