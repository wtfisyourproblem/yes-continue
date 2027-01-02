package org.ao3reader.core.data.repository

import kotlinx.coroutines.sync.Mutex
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

/** 目录同步会重排章号，定位和写入章节须共用作品锁。先取 chapterLock，再取 [forWork]，网络请求放在作品写锁外。 */
internal object WorkLocks {

    private val guard = PlatformLock()
    private val locks = mutableMapOf<Long, Mutex>()
    private val syncs = mutableMapOf<Long, Mutex>()

    fun forWork(workId: Long): Mutex =
        guard.withSync { locks.getOrPut(workId) { Mutex() } }

    /** 按 forSync → forWork 的顺序加锁，串行执行同一作品的抓取和提交，避免旧快照覆盖新目录。 */
    fun forSync(workId: Long): Mutex =
        guard.withSync { syncs.getOrPut(workId) { Mutex() } }
}
