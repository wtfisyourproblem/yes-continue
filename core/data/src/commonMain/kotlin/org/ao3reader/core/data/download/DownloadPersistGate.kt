package org.ao3reader.core.data.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

/** 同一作品下载状态落库的串行闸门。 */
class DownloadPersistGate {
    private val mapLock = PlatformLock()
    private val locks = HashMap<Long, Mutex>()
    private val latestKeys = HashMap<Long, String>()

    fun publish(workId: Long, key: String): String? = mapLock.withSync { latestKeys.put(workId, key) }

    fun latestKey(workId: Long): String? = mapLock.withSync { latestKeys[workId] }

    fun forget(workId: Long) {
        mapLock.withSync { latestKeys.remove(workId) }
    }

    /** 在 workId 的串行锁内执行写入。 */
    suspend fun <T> write(
        workId: Long,
        guard: () -> Boolean,
        block: suspend () -> T,
    ): T? = lock(workId).withLock {
        if (!guard()) null else block()
    }

    /** 按作品 ID 升序获取锁，避免交叉等待。 */
    suspend fun <T> withLocks(workIds: Collection<Long>, block: suspend () -> T): T {
        val ordered = workIds.distinct().sorted()
        suspend fun run(index: Int): T =
            if (index >= ordered.size) block() else lock(ordered[index]).withLock { run(index + 1) }
        return run(0)
    }

    private fun lock(workId: Long): Mutex = mapLock.withSync {
        locks.getOrPut(workId) { Mutex() }
    }
}
