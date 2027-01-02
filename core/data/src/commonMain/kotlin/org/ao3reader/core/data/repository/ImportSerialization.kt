package org.ao3reader.core.data.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ImportSerialization {
    private val mutex = Mutex()

    val isBusy: Boolean get() = mutex.isLocked

    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}
