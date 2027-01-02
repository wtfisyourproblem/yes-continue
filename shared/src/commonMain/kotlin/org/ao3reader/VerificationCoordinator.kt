package org.ao3reader

import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

class VerificationCoordinator {
    private val lock = PlatformLock()
    private val pending = LinkedHashMap<String, () -> Unit>()

    fun await(key: String, action: () -> Unit) {
        lock.withSync { pending[key] = action }
    }

    fun remove(key: String) {
        lock.withSync { pending.remove(key) }
    }

    fun retryAll() {
        val actions = lock.withSync {
            val copy = pending.values.toList()
            pending.clear()
            copy
        }
        actions.forEach { runCatching { it() } }
    }
}
