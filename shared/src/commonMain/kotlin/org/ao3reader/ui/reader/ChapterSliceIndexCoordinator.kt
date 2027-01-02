package org.ao3reader.ui.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.ao3reader.core.data.db.ChapterSliceEntity
import org.ao3reader.core.data.db.dao.ChapterSliceDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.toDomain

class ChapterSliceIndexCoordinator(
    private val workDao: WorkDao,
    private val sliceDao: ChapterSliceDao,
    private val scope: CoroutineScope,
) {
    private val requests = Channel<Long>(Channel.BUFFERED)
    private var worker: Job? = null

    init {
        scope.launch {
            sliceDao.observeWorksWithChapters().collect { ids ->
                ids.forEach { requests.trySend(it) }
            }
        }
        worker = scope.launch {
            val inFlight = HashSet<Long>()
            for (workId in requests) {
                if (!inFlight.add(workId)) continue
                try {
                    ensureWork(workId)
                } catch (_: Throwable) {
                    // 单本书索引失败时继续处理队列中的其他作品。
                } finally {
                    inFlight.remove(workId)
                }
            }
        }
    }

    fun schedule(workId: Long) {
        requests.trySend(workId)
    }

    /** 目录只读轻量索引：片数与每片入口的原文章节坐标。 */
    fun observeIndex(workId: Long): Flow<Map<Int, ChapterSliceEntry>> =
        sliceDao.observeRows(workId).map { rows ->
            rows.filter { it.ruleVersion == CHAPTER_SLICE_RULE_VERSION }
                .associateBy({ it.orderIndex }, { row -> ChapterSliceEntry(row.sliceCount, decodeStarts(row.sliceStarts)) })
        }

    suspend fun ensureWork(workId: Long) = withContext(Dispatchers.IO) {
        val existing = sliceDao.rows(workId).associateBy { it.orderIndex }
        val outlines = workDao.chapterListLite(workId)
        val pending = ArrayList<ChapterSliceEntity>(outlines.size)
        outlines.forEachIndexed { position, outline ->
            yield()
            val row = existing[outline.orderIndex]
            val entity = workDao.chapter(workId, outline.orderIndex) ?: return@forEachIndexed
            if (entity.body.isEmpty()) return@forEachIndexed
            val chapter = entity.toDomain().copy(index = position)
            val version = chapter.hashCode()
            if (row != null && row.ruleVersion == CHAPTER_SLICE_RULE_VERSION &&
                row.contentVersion == version && row.sliceCount > 0
            ) {
                return@forEachIndexed
            }
            val index = ChapterSlicer.index(chapter)
            pending += ChapterSliceEntity(
                workId = workId,
                orderIndex = outline.orderIndex,
                sliceCount = index.sliceCount,
                ruleVersion = CHAPTER_SLICE_RULE_VERSION,
                contentVersion = version,
                sliceStarts = encodeStarts(index),
            )
        }
        if (pending.isNotEmpty()) sliceDao.write(pending)
        sliceDao.prune(workId)
    }

    /** 阅读页当前章正文更新后只重建这一章；[position] 是目录顺序（归一化后的章节号）。 */
    suspend fun ensureChapter(workId: Long, position: Int) = withContext(Dispatchers.IO) {
        val order = workDao.chapterListLite(workId).getOrNull(position)?.orderIndex ?: return@withContext
        val entity = workDao.chapter(workId, order) ?: return@withContext
        if (entity.body.isEmpty()) return@withContext
        val chapter = entity.toDomain().copy(index = position)
        val version = chapter.hashCode()
        val row = sliceDao.rows(workId).firstOrNull { it.orderIndex == order }
        if (row != null && row.ruleVersion == CHAPTER_SLICE_RULE_VERSION &&
            row.contentVersion == version && row.sliceCount > 0
        ) {
            return@withContext
        }
        val index = ChapterSlicer.index(chapter)
        sliceDao.write(
            listOf(
                ChapterSliceEntity(
                    workId = workId,
                    orderIndex = order,
                    sliceCount = index.sliceCount,
                    ruleVersion = CHAPTER_SLICE_RULE_VERSION,
                    contentVersion = version,
                    sliceStarts = encodeStarts(index),
                ),
            ),
        )
    }

    fun close() {
        worker?.cancel()
        worker = null
        requests.close()
    }
}

data class ChapterSliceEntry(
    val sliceCount: Int,
    val starts: List<Pair<Int, Int>>,
)

private fun encodeStarts(index: ChapterSliceIndex): String =
    index.slices.joinToString(";") { slice ->
        val (paragraph, offset) = index.sliceStartPosition(slice.index)
        "$paragraph:$offset"
    }

private fun decodeStarts(value: String): List<Pair<Int, Int>> =
    value.split(';').mapNotNull { part ->
        val cut = part.indexOf(':')
        if (cut <= 0) return@mapNotNull null
        val paragraph = part.substring(0, cut).toIntOrNull() ?: return@mapNotNull null
        val offset = part.substring(cut + 1).toIntOrNull() ?: return@mapNotNull null
        paragraph to offset
    }
