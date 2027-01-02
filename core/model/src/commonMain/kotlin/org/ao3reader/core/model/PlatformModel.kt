package org.ao3reader.core.model

expect fun currentIsoDate(): String

expect fun currentTimeMillis(): Long

expect class ModelLock()

expect inline fun <T> withModelLock(lock: ModelLock, block: () -> T): T
