package org.ao3reader.core.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.dao.DownloadDao
import org.ao3reader.core.data.db.dao.TranslationDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.CacheStatus
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.image.ImageStore

data class CacheUsage(
    /** 在线作品正文（body + notes + endNotes）的字节数。 */
    val chapterBytes: Long = 0,
    val chapterWorks: Int = 0,
    /** 翻译缓存表的字节数。 */
    val translationBytes: Long = 0,
    val unshelvedCount: Int = 0,
) {
    val totalBytes: Long get() = chapterBytes + translationBytes

    val isEmpty: Boolean get() = totalBytes <= 0L
}

data class UnshelvedWork(
    val id: Long,
    val title: String,
    val chapterCount: Int,
    val hasKudos: Boolean,
    val hasNotes: Boolean,
    val hasCache: Boolean,
) {
    val canPurge: Boolean get() = !hasNotes

    val selectedByDefault: Boolean get() = !hasKudos && !hasCache && !hasNotes
}

data class CacheClearResult(
    val releasedBytes: Long = 0L,
    val retainedWorks: Int = 0,
)

internal fun clearableWorkIds(
    onlineWorkIds: Collection<Long>,
    cachedWorkIds: Set<Long>,
): List<Long> = onlineWorkIds.distinct().filterNot { it in cachedWorkIds }.sorted()

data class DownloadedWork(
    val id: Long,
    val title: String,
    /** `EPUB` / `HTML`；文件丢失时为 null。 */
    val format: String?,
    val chapterCount: Int,
    val totalChapters: Int = 0,
    val translatedChapters: Int = 0,
    /** 整本下载文件最后写入时间；文件缺失时为 null。 */
    val cachedAt: Long? = null,
)

data class WorkCacheProgress(
    val publishedChapters: Int,
    val bodyChapters: Int,
    val translatedChapters: Int,
) {
    companion object {
        val Empty = WorkCacheProgress(0, 0, 0)
    }
}

class CacheRepository(
    private val workDao: WorkDao,
    private val translationDao: TranslationDao,
    private val downloadDao: DownloadDao,
    private val cacheStore: CachedWorkStore,
    private val imageStore: ImageStore? = null,
    private val settings: SettingsRepository,
) {

    suspend fun usage(): CacheUsage = withContext(Dispatchers.IO) { measure() }

    suspend fun clearAll(): CacheClearResult = withContext(Dispatchers.IO) {
        val before = measure()
        val onlineWorkIds = workDao.onlineWorkIds()
        val retained = onlineWorkIds.filter { cacheStore.isCached(it) }.toSet()
        val clearIds = clearableWorkIds(onlineWorkIds, retained)
        clearIds.forEach { workId ->
            workDao.clearOnlineChapterBodies(workId)
            workDao.deleteImages(workId)
            imageStore?.clearWork(workId)
        }
        if (retained.isEmpty()) {
            translationDao.clearAllTranslationCache()
        } else {
            translationDao.clearTranslationCacheExcept(retained)
        }
        val after = measure()
        CacheClearResult(
            releasedBytes = (before.totalBytes - after.totalBytes).coerceAtLeast(0L),
            retainedWorks = retained.size,
        )
    }

    suspend fun unshelvedWorks(): List<UnshelvedWork> = withContext(Dispatchers.IO) {
        workDao.unshelvedWorkRows().map { row ->
            UnshelvedWork(
                id = row.id,
                title = row.title,
                chapterCount = row.chapterCount,
                hasKudos = row.hasKudos,
                hasNotes = row.noteCount > 0,
                hasCache = cacheStore.isCached(row.id),
            )
        }
    }

    suspend fun purgeUnshelved(ids: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var removed = 0
        ids.distinct().forEach { id ->
            if (workDao.deleteUnshelvedWork(id) > 0) {
                removed += 1
                workDao.clearTranslationCache(id)
                workDao.deleteImages(id)
                imageStore?.clearWork(id)
                cacheStore.delete(id)
            }
        }
        removed
    }

    suspend fun downloadedWorks(): List<DownloadedWork> = withContext(Dispatchers.IO) {
        val rows = workDao.cachedWorkRows()
        val progress = workProgress(rows.map { it.id })
        rows.map { row ->
            val format = cacheStore.cachedFormat(row.id)
            val stats = progress[row.id]
            DownloadedWork(
                id = row.id,
                title = row.title,
                format = format?.label,
                chapterCount = stats?.bodyChapters ?: row.cacheChapters,
                totalChapters = stats?.publishedChapters ?: row.totalChapters,
                translatedChapters = stats?.translatedChapters ?: 0,
                cachedAt = cacheStore.cachedAt(row.id),
            )
        }
    }

    suspend fun workProgress(workId: Long): WorkCacheProgress = withContext(Dispatchers.IO) {
        workProgress(listOf(workId))[workId] ?: WorkCacheProgress.Empty
    }

    suspend fun workProgress(workIds: Collection<Long>): Map<Long, WorkCacheProgress> =
        withContext(Dispatchers.IO) {
            val ids = workIds.distinct().filter { it > 0L }
            if (ids.isEmpty()) return@withContext emptyMap()
            val config = settings.translationSettings.first()
            runCatching { workDao.workProgressRows(ids, translationProfileKey(config)) }
                .getOrDefault(emptyList())
                .associate { row ->
                    row.workId to WorkCacheProgress(
                        publishedChapters = row.publishedChapters,
                        bodyChapters = row.bodyChapters,
                        translatedChapters = row.translatedChapters,
                    )
                }
        }

    suspend fun deleteDownloaded(ids: Collection<Long>): Int = withContext(Dispatchers.IO + NonCancellable) {
        var removed = 0
        ids.distinct().forEach { id ->
            if (cacheStore.isCached(id)) removed++
            val activeImagePaths = workDao.allImages(id)
                .filter { it.chapterOrder < org.ao3reader.core.model.DETACHED_CHAPTER_BASE }
                .mapNotNull { it.localPath }
            workDao.deleteDownloadedContentTransaction(id)
            downloadDao.deleteDownloadTask(id)
            cacheStore.delete(id)
            activeImagePaths.forEach { imageStore?.deletePath(it) }
        }
        removed
    }

    private suspend fun measure(): CacheUsage = CacheUsage(
        chapterBytes = workDao.onlineChapterCacheBytes(),
        chapterWorks = workDao.onlineChapterCacheWorks(),
        translationBytes = translationDao.translationCacheBytes(),
        unshelvedCount = workDao.unshelvedWorkCount(),
    )
}
