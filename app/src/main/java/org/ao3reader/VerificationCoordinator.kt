package org.ao3reader

class VerificationCoordinator {
    private val pending = LinkedHashMap<String, () -> Unit>()

    @Synchronized
    fun await(key: String, action: () -> Unit) {
        pending[key] = action
    }

    @Synchronized
    fun remove(key: String) {
        pending.remove(key)
    }

    @Synchronized
    fun retryAll() {
        val actions = pending.values.toList()
        pending.clear()
        actions.forEach { runCatching { it() } }
    }
}
