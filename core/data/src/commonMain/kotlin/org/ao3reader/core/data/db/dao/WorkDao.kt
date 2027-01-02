package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.CachedWorkRow
import org.ao3reader.core.data.db.ChapterAnchorUpdate
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.ChapterImageEntity
import org.ao3reader.core.data.db.ChapterOrderMove
import org.ao3reader.core.data.db.DetachedChapterEntity
import org.ao3reader.core.data.db.DetachedChapterSeed
import org.ao3reader.core.data.db.DetachedChapterTitleRow
import org.ao3reader.core.data.db.NoteChapterMove
import org.ao3reader.core.data.db.NoteRelocationUpdate
import org.ao3reader.core.data.db.OutlineNotePolicy
import org.ao3reader.core.data.db.ProgressEntity
import org.ao3reader.core.data.db.RemoteProgressRow
import org.ao3reader.core.data.db.ShadowSnapshotWrite
import org.ao3reader.core.data.db.UnshelvedWorkRow
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.data.db.WorkContentStateEntity
import org.ao3reader.core.data.db.WorkUpdateDiffEntity
import org.ao3reader.core.data.repository.identityKey
import org.ao3reader.core.model.chapterBodyHash
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.data.db.WorkProgressRow
import org.ao3reader.core.data.db.WorkRemoteStats
import org.ao3reader.core.data.db.WorkWithProgress
import org.ao3reader.core.model.DETACHED_CHAPTER_BASE

private const val TRANSLATION_TEMP_BASE = -1_000_000

internal fun staleChapterMarkPositions(
    oldChapters: List<ChapterEntity>,
    newChapters: List<ChapterEntity>,
    translationMoves: List<ChapterOrderMove>,
    removedChapters: List<Int>,
    detachedOldIndices: List<Int>,
): List<Int> {
    val moveTargets = translationMoves.mapTo(HashSet()) { it.to }
    val moveSources = translationMoves.mapTo(HashSet()) { it.from }
    val oldByOrder = oldChapters.associateBy { it.orderIndex }
    val changed = newChapters.mapNotNull { row ->
        if (row.orderIndex in moveTargets || row.orderIndex in moveSources) return@mapNotNull null
        val previous = oldByOrder[row.orderIndex] ?: return@mapNotNull null
        if (previous.remoteChapterId == row.remoteChapterId) null else row.orderIndex
    }
    val handled = (removedChapters + detachedOldIndices + translationMoves.map { it.from }).toSet()
    val newOrders = newChapters.mapTo(HashSet()) { it.orderIndex }
    val truncated = oldByOrder.keys.filter { it !in newOrders && it !in handled }
    return (changed + truncated).distinct()
}

/** 作品行、章节行、正文图片与「已删除章」的读写，以及它们必须与别表同一次提交的写入。 */
@Dao
abstract class WorkDao {
    @Query(
        """
        SELECT w.*, p.chapterIndex AS progressChapter,
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id) AS progressTotal,
               $CURRENT_VERSION_READ AS currentVersionRead
        FROM works w
        LEFT JOIN reading_progress p ON p.workId = w.id
        WHERE w.shelfState = 1
        ORDER BY w.createdAt DESC
        """,
    )
    abstract fun observeWorksWithProgress(): Flow<List<WorkWithProgress>>

    @Query(
        """
        SELECT w.*, p.chapterIndex AS progressChapter,
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id) AS progressTotal,
               $CURRENT_VERSION_READ AS currentVersionRead
        FROM works w
        INNER JOIN reading_progress p ON w.id = p.workId
        WHERE w.shelfState = 1
        ORDER BY p.updatedAt DESC LIMIT 12
        """,
    )
    abstract fun observeRecentlyReadWithProgress(): Flow<List<WorkWithProgress>>

    @Query(
        """
        SELECT w.remoteId AS remoteId, p.chapterIndex AS chapterIndex,
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id) AS total,
               $CURRENT_VERSION_READ AS currentVersionRead
        FROM works w
        INNER JOIN reading_progress p ON p.workId = w.id
        WHERE w.sourceType = 'ONLINE' AND w.remoteId IS NOT NULL AND w.shelfState = 1
        """,
    )
    abstract fun observeProgressByRemoteId(): Flow<List<RemoteProgressRow>>

    @Query("SELECT * FROM works WHERE id = :id")
    abstract suspend fun work(id: Long): WorkEntity?

    @Query("UPDATE works SET kudosGiven = 1 WHERE id = :id")
    abstract suspend fun markKudosGiven(id: Long)

    @Query("UPDATE works SET kudos = kudos + 1, kudosGiven = 1 WHERE id = :id")
    abstract suspend fun markKudosGivenAndIncrement(id: Long)

    @Query("SELECT * FROM works WHERE id = :id")
    abstract fun observeWork(id: Long): Flow<WorkEntity?>

    @Query("SELECT * FROM works WHERE remoteId = :remoteId AND sourceType = 'ONLINE' LIMIT 1")
    abstract suspend fun workByRemoteId(remoteId: String): WorkEntity?

    @Query("SELECT * FROM works WHERE sourceName = :sourceName AND sourceType = 'LOCAL' LIMIT 1")
    abstract suspend fun localWorkBySourceName(sourceName: String): WorkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertWork(work: WorkEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertWorkIgnore(work: WorkEntity): Long

    @Update
    abstract suspend fun updateWork(work: WorkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertChapters(chapters: List<ChapterEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertChaptersIgnore(chapters: List<ChapterEntity>)

    @Update
    protected abstract suspend fun updateChapterRow(chapter: ChapterEntity)

    @Transaction
    open suspend fun updateChapter(chapter: ChapterEntity) {
        val old = chapter(chapter.workId, chapter.orderIndex)
        updateChapterRow(chapter)
        invalidateChangedRead(chapter.workId, chapter.identityKey(), chapterBodyHash(chapter.body))
        // 注释类内容（摘要/章前注/章末注/后记）变化会使译文按段下标错位（含新增的图片/音频占位段），
        // 与 replaceChapterList 对齐：整章译文一并失效，随后由缓存任务自动重译。
        if (old != null && sectionSensitiveText(old) != sectionSensitiveText(chapter)) {
            deleteTranslationsForChapter(chapter.workId, chapter.orderIndex)
        }
    }

    /** 注释类 section 的原文拼接；任一变化都要求该章译文整体失效。 */
    private fun sectionSensitiveText(row: ChapterEntity): String =
        row.notes + "\u0000" + row.endNotes + "\u0000" + (row.chapterSummary ?: "") + "\u0000" + row.afterword

    @Query("DELETE FROM chapters WHERE workId = :workId")
    abstract suspend fun deleteChapters(workId: Long)

    @Query("UPDATE works SET publishedChapters = :published, chapterCount = :total WHERE id = :workId")
    abstract suspend fun updateChapterCounts(workId: Long, published: Int, total: Int?)

    @Transaction
    open suspend fun replaceChapterList(
        workId: Long,
        chapters: List<ChapterEntity>,
        removedChapters: List<Int> = emptyList(),
        detachedChapters: List<DetachedChapterSeed> = emptyList(),
        translationMoves: List<ChapterOrderMove> = emptyList(),
    ) {
        // 删除章节前读取旧索引，用于核对译文完成标记的归属。
        val oldRows = chapterListLite(workId)
        detachChapters(workId, detachedChapters)
        removedChapters.forEach { chapter ->
            deleteChapterImages(workId, chapter)
            deleteNotesForChapter(workId, chapter)
            deleteTranslationsForChapter(workId, chapter)
        }
        moveTranslationsTwoPhase(workId, translationMoves)
        deleteChapters(workId)
        insertChapters(chapters)
        val staleMarks = staleChapterMarkPositions(
            oldChapters = oldRows,
            newChapters = chapters,
            translationMoves = translationMoves,
            removedChapters = removedChapters,
            detachedOldIndices = detachedChapters.map { it.oldIndex },
        )
        if (staleMarks.isNotEmpty()) {
            staleMarks.forEach { deleteChapterMarksForChapter(workId, it) }
        }
        val progress = progress(workId)
        if (progress != null && progress.chapterIndex >= chapters.size) {
            saveProgress(
                progress.copy(
                    chapterIndex = (chapters.size - 1).coerceAtLeast(0),
                    paragraphIndex = 0,
                    scrollOffset = 0,
                ),
            )
        }
    }

    @Query("SELECT EXISTS(SELECT 1 FROM reader_bookmarks WHERE workId = :workId)")
    abstract suspend fun hasReaderBookmarks(workId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM chapters WHERE workId = :workId AND body != '')")
    abstract suspend fun shadowHasBody(workId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM reading_progress WHERE workId = :workId)")
    abstract suspend fun shadowHasProgress(workId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM reader_notes WHERE workId = :workId)")
    abstract suspend fun shadowHasNotes(workId: Long): Boolean

    /** 事务化写入未上架作品的「影子行」快照。 */
    @Transaction
    open suspend fun writeShadowSnapshot(
        remoteId: String,
        base: WorkEntity,
        chapters: List<ChapterEntity>,
    ): ShadowSnapshotWrite {
        val existing = workByRemoteId(remoteId)
        if (existing != null && existing.shelfState == 1) {
            return ShadowSnapshotWrite(workId = existing.id, inShelf = true)
        }
        val dirty = existing != null && hasUserContent(existing)
        if (dirty) return ShadowSnapshotWrite(workId = existing.id, needsMerge = true)

        val entity = base.copy(
            id = existing?.id ?: 0L,
            shelfState = existing?.shelfState ?: 0,
            kudosGiven = existing?.kudosGiven ?: base.kudosGiven,
            createdAt = existing?.createdAt ?: base.createdAt,
            lastReadAt = existing?.lastReadAt,
            finishedAt = existing?.finishedAt,
            finishedTotal = existing?.finishedTotal,
            finishedCompleted = existing?.finishedCompleted,
            cachedAt = existing?.cachedAt,
            cacheStatus = existing?.cacheStatus ?: base.cacheStatus,
            cacheChapters = existing?.cacheChapters ?: base.cacheChapters,
            cacheWords = existing?.cacheWords ?: base.cacheWords,
        )
        val id = if (existing == null) {
            val inserted = insertWorkIgnore(entity)
            // 竞态：另一个入口刚插入同一 remoteId。REPLACE 会级联删掉章节，所以读回来复用。
            if (inserted > 0L) inserted else workByRemoteId(remoteId)?.id ?: 0L
        } else {
            updateWork(entity)
            existing.id
        }
        if (id <= 0L) return ShadowSnapshotWrite()
        // 竞态兜底：并发入库可能刚把同一 remoteId 上架。
        val raced = workByRemoteId(remoteId)
        if (raced != null && raced.shelfState == 1) {
            return ShadowSnapshotWrite(workId = raced.id, inShelf = true)
        }
        deleteChapters(id)
        insertChapters(chapters.map { it.copy(workId = id) })
        return ShadowSnapshotWrite(workId = id)
    }

    @Query("SELECT * FROM chapters WHERE workId = :workId ORDER BY chapter_order")
    abstract suspend fun chapters(workId: Long): List<ChapterEntity>

    @Query(
        "SELECT workId, chapter_order, title, remoteChapterId, remoteVersion, chapterSummary, " +
            "'' AS body, '' AS notes, '' AS endNotes, '' AS afterword, '' AS formattingData, '' AS audioData " +
            "FROM chapters WHERE workId = :workId ORDER BY chapter_order",
    )
    abstract suspend fun chapterListLite(workId: Long): List<ChapterEntity>

    @Query("SELECT body FROM chapters WHERE workId = :workId AND chapter_order = :order AND remoteChapterId IS :remoteId")
    abstract suspend fun cachedChapterText(workId: Long, order: Int, remoteId: String?): String?

    @Query(
        "SELECT workId, chapter_order, title, remoteChapterId, remoteVersion, chapterSummary, " +
            "'' AS body, '' AS notes, '' AS endNotes, '' AS afterword, '' AS formattingData, '' AS audioData " +
            "FROM chapters LEFT JOIN work_content_state USING(workId) WHERE workId = :workId ORDER BY chapter_order",
    )
    abstract fun observeChapterListLite(workId: Long): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE workId = :workId AND chapter_order = :order LIMIT 1")
    abstract suspend fun chapter(workId: Long, order: Int): ChapterEntity?

    @Query("SELECT * FROM chapters WHERE workId = :workId AND remoteChapterId = :remoteId LIMIT 1")
    abstract suspend fun chapterByRemoteId(workId: Long, remoteId: String): ChapterEntity?

    @Query("SELECT COUNT(*) FROM chapters WHERE workId = :workId")
    abstract suspend fun chapterCount(workId: Long): Int

    @Query("SELECT COUNT(*) FROM chapters WHERE workId = :workId AND (body = '' OR body = :summary)")
    abstract suspend fun missingBodyCount(workId: Long, summary: String): Int

    @Query("SELECT LENGTH(body) FROM chapters WHERE workId = :workId ORDER BY chapter_order")
    abstract suspend fun chapterCharCounts(workId: Long): List<Int>

    @Query("SELECT * FROM chapters WHERE workId = :workId ORDER BY chapter_order")
    abstract fun observeChapters(workId: Long): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapter_images WHERE workId = :workId AND chapter_order = :order ORDER BY ord")
    abstract suspend fun chapterImages(workId: Long, order: Int): List<ChapterImageEntity>

    @Query("SELECT * FROM chapter_images WHERE workId = :workId ORDER BY chapter_order, ord")
    abstract suspend fun allImages(workId: Long): List<ChapterImageEntity>

    @Query("SELECT localPath FROM chapter_images WHERE localPath IS NOT NULL AND localPath != ''")
    abstract suspend fun allImagePaths(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertImages(images: List<ChapterImageEntity>)

    @Query("DELETE FROM chapter_images WHERE workId = :workId AND chapter_order = :order")
    abstract suspend fun deleteChapterImages(workId: Long, order: Int)

    @Query("DELETE FROM chapter_images WHERE workId = :workId")
    abstract suspend fun deleteImages(workId: Long)

    open suspend fun hasUserContent(work: WorkEntity): Boolean =
        work.cacheChapters > 0 || work.cacheStatus == "CACHED" || shadowHasBody(work.id) ||
            shadowHasProgress(work.id) || shadowHasNotes(work.id) || hasReaderBookmarks(work.id) || maxDetachedIndex(work.id) > 0

    /**
     * 重新入库时真正不能被远端目录覆盖的本地内容。
     * 书签使用稳定的章节身份保存，不属于阻止重新入库的内容。
     */
    open suspend fun hasReattachBlockingContent(work: WorkEntity): Boolean =
        work.cacheChapters > 0 || work.cacheStatus == "CACHED" || shadowHasBody(work.id) ||
            shadowHasProgress(work.id) || shadowHasNotes(work.id) || maxDetachedIndex(work.id) > 0 ||
            updateDiffRow(work.id) != null

    @Query("SELECT DISTINCT sourceCacheFile FROM detached_chapters WHERE workId = :workId " +
        "AND sourceCacheFile IS NOT NULL AND jumpDisabled = 0")
    abstract suspend fun retainedCacheFiles(workId: Long): List<String>

    @Query("SELECT COALESCE(MAX(detachedIndex), 0) FROM detached_chapters WHERE workId = :workId")
    abstract suspend fun maxDetachedIndex(workId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertDetachedChapter(chapter: DetachedChapterEntity)

    @Query("SELECT detachedIndex, title FROM detached_chapters WHERE workId = :workId")
    abstract suspend fun detachedChapterTitles(workId: Long): List<DetachedChapterTitleRow>

    @Query("UPDATE reader_notes SET chapterIndex = :to WHERE workId = :workId AND chapterIndex = :from")
    abstract suspend fun moveNotesToChapter(workId: Long, from: Int, to: Int): Int

    @Query("UPDATE chapter_images SET chapter_order = :to WHERE workId = :workId AND chapter_order = :from")
    abstract suspend fun moveImagesToChapter(workId: Long, from: Int, to: Int): Int

    @Query("UPDATE translation_cache SET chapterIndex = :to WHERE workId = :workId AND chapterIndex = :from")
    abstract suspend fun moveTranslationsToChapter(workId: Long, from: Int, to: Int): Int

    private suspend fun moveTranslationsTwoPhase(workId: Long, moves: List<ChapterOrderMove>) {
        if (moves.isEmpty()) return
        moves.forEach { move ->
            moveTranslationsToChapter(workId, move.from, TRANSLATION_TEMP_BASE - move.from)
        }
        moves.forEach { move ->
            moveTranslationsToChapter(workId, TRANSLATION_TEMP_BASE - move.from, move.to)
        }
    }

    /** 在同一事务内先迁移已删除章节的关联数据，再清理旧章节。 */
    open suspend fun detachChapters(
        workId: Long,
        seeds: List<DetachedChapterSeed>,
    ): Map<Int, Int> {
        if (seeds.isEmpty()) return emptyMap()
        var next = maxDetachedIndex(workId).let {
            if (it < DETACHED_CHAPTER_BASE) DETACHED_CHAPTER_BASE else it
        }
        val moved = LinkedHashMap<Int, Int>(seeds.size)
        seeds.forEach { seed ->
            if (seed.oldIndex >= DETACHED_CHAPTER_BASE) return@forEach
            next += 1
            val readable = seed.body.isNotBlank()
            insertDetachedChapter(
                DetachedChapterEntity(
                    workId = workId,
                    detachedIndex = next,
                    title = seed.title.ifBlank { "第 ${seed.oldIndex + 1} 章" },
                    remoteChapterId = seed.remoteChapterId,
                    originalOrder = seed.oldIndex,
                    body = seed.body,
                    notes = seed.notes,
                    endNotes = seed.endNotes,
                    afterword = seed.afterword,
                    formattingData = seed.formattingData,
                    audioData = seed.audioData,
                    chapterSummary = seed.chapterSummary,
                    jumpDisabled = !readable,
                    retainedAt = if (readable) org.ao3reader.core.model.currentTimeMillis() else 0L,
                    contentHash = seed.contentHash,
                    sourceCacheFile = seed.sourceCacheFile,
                ),
            )
            moveNotesToChapter(workId, seed.oldIndex, next)
            moveImagesToChapter(workId, seed.oldIndex, next)
            moveTranslationsToChapter(workId, seed.oldIndex, next)
            setChapterNoteAnchorState(
                workId,
                next,
                if (readable) "" else org.ao3reader.core.model.NOTE_JUMP_STATE_CHAPTER_REMOVED,
            )
            moved[seed.oldIndex] = next
        }
        return moved
    }

    @Query("UPDATE chapter_images SET localPath = :path, width = :width, height = :height, status = :status WHERE workId = :workId AND chapter_order = :order AND ord = :ord")
    abstract suspend fun updateImage(
        workId: Long,
        order: Int,
        ord: Int,
        path: String?,
        width: Int,
        height: Int,
        status: String,
    )

    @Query("DELETE FROM works WHERE id = :id")
    abstract suspend fun deleteWork(id: Long)

    @Query("UPDATE works SET cacheStatus = :status WHERE id = :workId")
    abstract suspend fun setCacheStatus(workId: Long, status: String)

    @Query("UPDATE works SET lastReadAt = :time WHERE id = :workId")
    abstract suspend fun touchWork(workId: Long, time: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveProgress(progress: ProgressEntity)

    /** 只在作品仍在书库时保存进度。 */
    @Transaction
    open suspend fun saveProgressIfActive(progress: ProgressEntity): Boolean {
        val work = work(progress.workId) ?: return false
        if (work.sourceType == "ONLINE" && work.shelfState != 1) return false
        saveProgress(progress)
        touchWork(progress.workId, org.ao3reader.core.model.currentTimeMillis())
        return true
    }

    @Query("SELECT * FROM reading_progress WHERE workId = :workId")
    abstract suspend fun progress(workId: Long): ProgressEntity?

    @Query(
        "SELECT remoteId, remoteUpdatedAt, wordCount, kudos, hits, summary FROM works " +
            "WHERE sourceType = 'ONLINE' AND remoteId IN (:remoteIds)",
    )
    abstract suspend fun onlineWorkRemoteStats(remoteIds: List<String>): List<WorkRemoteStats>

    @Query("SELECT remoteId FROM works WHERE sourceType = 'ONLINE' AND remoteId IS NOT NULL AND shelfState = 1")
    abstract suspend fun onlineRemoteIds(): List<String>

    @Query("SELECT remoteId FROM works WHERE sourceType = 'ONLINE' AND remoteId IS NOT NULL AND shelfState = 1")
    abstract fun observeOnlineRemoteIds(): Flow<List<String>>

    @Query(
        "UPDATE reader_notes SET startOffset = -1, endOffset = -1, " +
            "anchorState = CASE WHEN anchorState = '' THEN 'QUOTE_CHANGED' ELSE anchorState END WHERE id = :id",
    )
    abstract suspend fun markNoteAnchorLost(id: Long)

    @Query("UPDATE reader_notes SET anchorState = :state WHERE id = :id")
    abstract suspend fun setNoteAnchorState(id: Long, state: String)

    @Query("UPDATE reader_notes SET anchorState = :state WHERE workId = :workId AND chapterIndex = :chapterIndex")
    abstract suspend fun setChapterNoteAnchorState(workId: Long, chapterIndex: Int, state: String)

    @Query("DELETE FROM reader_notes WHERE workId = :workId AND chapterIndex = :chapterIndex")
    abstract suspend fun deleteNotesForChapter(workId: Long, chapterIndex: Int): Int

    /** 更新提交事务内重定位一条笔记：归属、锚点、失效原因与来源记录一次写齐。 */
    @Query(
        "UPDATE reader_notes SET chapterIndex = :chapterIndex, paragraphIndex = :paragraphIndex, " +
            "startOffset = :startOffset, endParagraphIndex = :endParagraphIndex, endOffset = :endOffset, " +
            "anchorState = :anchorState, originChapterIndex = :originChapterIndex, " +
            "originChapterTitle = :originChapterTitle, originChapterId = :originChapterId, " +
            "originVersion = :originVersion WHERE id = :id",
    )
    abstract suspend fun relocateNote(
        id: Long,
        chapterIndex: Int?,
        paragraphIndex: Int?,
        startOffset: Int?,
        endParagraphIndex: Int?,
        endOffset: Int?,
        anchorState: String,
        originChapterIndex: Int?,
        originChapterTitle: String,
        originChapterId: String,
        originVersion: Long,
    )

    @Query(
        "UPDATE reader_notes SET chapterIndex = NULL, paragraphIndex = NULL, startOffset = NULL, " +
            "endParagraphIndex = NULL, endOffset = NULL, " +
            "anchorState = CASE WHEN anchorState = '' THEN 'CHAPTER_REMOVED' ELSE anchorState END, " +
            "originChapterIndex = COALESCE(originChapterIndex, :chapterIndex) " +
            "WHERE workId = :workId AND chapterIndex = :chapterIndex",
    )
    abstract suspend fun unlocateChapterNotes(workId: Long, chapterIndex: Int): Int

    @Query("UPDATE reader_notes SET chapterIndex = :chapterIndex WHERE id = :id")
    abstract suspend fun updateNoteChapter(id: Long, chapterIndex: Int)

    @Query(
        "UPDATE reader_notes SET paragraphIndex = :paragraphIndex, startOffset = :startOffset, " +
            "endParagraphIndex = :endParagraphIndex, endOffset = :endOffset WHERE id = :id",
    )
    abstract suspend fun updateNoteAnchor(
        id: Long,
        paragraphIndex: Int,
        startOffset: Int,
        endParagraphIndex: Int?,
        endOffset: Int,
    )

    @Query(
        """
        UPDATE works SET title = :title, author = :author, rating = :rating,
            warningsJson = :warningsJson, category = :category, fandomsJson = :fandomsJson,
            relationshipsJson = :relationshipsJson, charactersJson = :charactersJson,
            additionalTagsJson = :additionalTagsJson, language = :language, wordCount = :wordCount,
            publishedChapters = :publishedChapters, chapterCount = :chapterCount,
            completion = :completion, summary = :summary, summaryLinksData = :summaryLinksData,
            sourceUrl = :sourceUrl,
            publishedAt = :publishedAt, remoteUpdatedAt = :remoteUpdatedAt,
            kudos = :kudos, hits = :hits
        WHERE id = :workId
        """,
    )
    abstract suspend fun updateWorkDetails(
        workId: Long,
        title: String,
        author: String,
        rating: String,
        warningsJson: String,
        category: String,
        fandomsJson: String,
        relationshipsJson: String,
        charactersJson: String,
        additionalTagsJson: String,
        language: String,
        wordCount: Int,
        publishedChapters: Int?,
        chapterCount: Int?,
        completion: String,
        summary: String,
        /** 简介链接（[org.ao3reader.core.model.SummaryLinksCodec] 编码）；与 [summary] 必须同一次写入。 */
        summaryLinksData: String,
        sourceUrl: String?,
        publishedAt: String?,
        remoteUpdatedAt: String?,
        kudos: Int?,
        hits: Int?,
    )

    @Query(
        """
        UPDATE works SET
            title = :title,
            author = :author,
            rating = :rating,
            warningsJson = :warningsJson,
            category = :category,
            fandomsJson = :fandomsJson,
            relationshipsJson = :relationshipsJson,
            charactersJson = :charactersJson,
            additionalTagsJson = :additionalTagsJson,
            language = :language,
            wordCount = :wordCount,
            summary = COALESCE(NULLIF(:summary, ''), summary),
            summaryLinksData =
                CASE WHEN :summary = '' OR summary = :summary THEN summaryLinksData ELSE '' END,
            remoteUpdatedAt = COALESCE(NULLIF(:remoteUpdatedAt, ''), remoteUpdatedAt),
            kudos = COALESCE(:kudos, kudos),
            hits = COALESCE(:hits, hits)
        WHERE remoteId = :remoteId AND sourceType = 'ONLINE'
        """,
    )
    abstract suspend fun projectWorkDetails(
        remoteId: String,
        title: String,
        author: String,
        rating: String,
        warningsJson: String,
        category: String,
        fandomsJson: String,
        relationshipsJson: String,
        charactersJson: String,
        additionalTagsJson: String,
        language: String,
        wordCount: Int,
        summary: String,
        remoteUpdatedAt: String?,
        kudos: Int?,
        hits: Int?,
    ): Int

    /** 列表页 blurb 的安全投影：只写所有列表都保证给全的列。 */
    @Query(
        """
        UPDATE works SET
            title = :title,
            author = :author,
            wordCount = :wordCount,
            summary = COALESCE(NULLIF(:summary, ''), summary),
            summaryLinksData =
                CASE WHEN :summary = '' OR summary = :summary THEN summaryLinksData ELSE '' END,
            remoteUpdatedAt = COALESCE(NULLIF(:remoteUpdatedAt, ''), remoteUpdatedAt),
            kudos = COALESCE(:kudos, kudos),
            hits = COALESCE(:hits, hits)
        WHERE remoteId = :remoteId AND sourceType = 'ONLINE'
        """,
    )
    abstract suspend fun projectWorkStats(
        remoteId: String,
        title: String,
        author: String,
        wordCount: Int,
        summary: String,
        remoteUpdatedAt: String?,
        kudos: Int?,
        hits: Int?,
    ): Int

    @Query("UPDATE works SET cacheChapters = :chapters, cacheWords = :words WHERE id = :workId")
    abstract suspend fun setCacheVersion(workId: Long, chapters: Int, words: Int)

    @Transaction
    open suspend fun applyOutlineUpdate(
        work: WorkEntity,
        chapters: List<ChapterEntity>?,
        noteMoves: List<NoteChapterMove>,
        imageMoves: List<ChapterOrderMove>,
        droppedChapters: List<Int>,
        removedChapters: List<Int>,
        lostNoteIds: List<Long>,
        progress: ProgressEntity?,
        progressResetParagraph: Boolean,
        detachedChapters: List<DetachedChapterSeed> = emptyList(),
        translationMoves: List<ChapterOrderMove> = emptyList(),
        /** 同一事务中原子切换的本地内容版本状态。 */
        contentState: WorkContentStateEntity? = null,
        readVersions: List<ChapterReadVersionEntity>? = null,
        clearPendingDiff: Boolean = false,
        /** 整本下载提交：正文改稿后重定位/失效的划线锚点。 */
        anchors: List<ChapterAnchorUpdate>? = null,
        changedChapterIndexes: List<Int>? = null,
        replaceImageChapters: List<Int>? = null,
        replacementImages: List<ChapterImageEntity>? = null,
        /** 确认更新时传入 [OutlineNotePolicy.RETAIN]，由 [noteRelocations] 指定笔记归属。 */
        notePolicy: OutlineNotePolicy = OutlineNotePolicy.CLEAR_REMOVED,
        /** 保留策略下：事务内最新笔记的归属 / 锚点 / 来源更新（基于最新用户数据计算）。 */
        noteRelocations: List<NoteRelocationUpdate> = emptyList(),
        /** 整本替换时清除活动正文对应的全部译文和正在运行的翻译任务。 */
        fullReplacement: Boolean = false,
        /** 本地整本替换后从头阅读，不沿用旧正文的完成状态。 */
        preserveReadingCompletion: Boolean = true,
    ) {
        // 网络准备期间仍可正常阅读。保留事务开始时最新的本地阅读、收藏及订阅状态。
        val latest = this.work(work.id)
        val storedWork = if (latest == null) {
            work
        } else {
            work.copy(
                lastReadAt = latest.lastReadAt,
                finishedAt = if (preserveReadingCompletion) latest.finishedAt else null,
                finishedCompleted = if (preserveReadingCompletion) latest.finishedCompleted else null,
                finishedTotal = if (preserveReadingCompletion) latest.finishedTotal else null,
                markedForLater = latest.markedForLater,
                subscribed = latest.subscribed,
                kudosGiven = latest.kudosGiven,
            )
        }
        updateWork(storedWork)
        // 远端已删的章节：章号随后会被新章节复用，必须先把旧章的全部关联数据清掉。
        detachChapters(work.id, detachedChapters)
        removedChapters.forEach { chapter ->
            deleteChapterImages(work.id, chapter)
            if (notePolicy == OutlineNotePolicy.CLEAR_REMOVED) {
                deleteNotesForChapter(work.id, chapter)
            }
            deleteTranslationsForChapter(work.id, chapter)
        }
        // 被丢弃的旧行（历史脏数据修复）连同译文一起清掉，避免残留到复用后的章号上。
        droppedChapters.forEach { deleteTranslationsForChapter(work.id, it) }
        if (fullReplacement) {
            // 整本正文已经换成另一份内容，不能按章号复用旧译文；保留 detached
            // 章节的译文，但清除所有活动章节的缓存和当前翻译任务。
            clearActiveTranslationCache(work.id)
            deleteTranslationJob(work.id)
        }
        moveTranslationsTwoPhase(work.id, translationMoves)
        changedChapterIndexes?.forEach { deleteChapterMarksForChapter(work.id, it) }
        if (chapters != null) {
            deleteChapters(work.id)
            insertChapters(chapters)
        }
        droppedChapters.forEach { deleteChapterImages(work.id, it) }
        if (imageMoves.isNotEmpty()) {
            val byOrder = imageMoves.associate { it.from to it.to }
            val images = allImages(work.id)
            if (images.isNotEmpty()) {
                deleteImages(work.id)
                insertImages(
                    images.map { row ->
                        byOrder[row.chapterOrder]?.let { row.copy(chapterOrder = it) } ?: row
                    },
                )
            }
        }
        if (!replaceImageChapters.isNullOrEmpty()) {
            replaceImageChapters.forEach { deleteChapterImages(work.id, it) }
        }
        if (!replacementImages.isNullOrEmpty()) insertImages(replacementImages)
        if (notePolicy == OutlineNotePolicy.RETAIN) {
            removedChapters.forEach { unlocateChapterNotes(work.id, it) }
        }
        lostNoteIds.forEach { markNoteAnchorLost(it) }
        // 保留策略：依次写入事务内最新笔记的新归属 / 锚点 / 来源。
        noteRelocations.forEach { move ->
            relocateNote(
                id = move.noteId,
                chapterIndex = move.chapterIndex,
                paragraphIndex = move.paragraphIndex,
                startOffset = move.startOffset,
                endParagraphIndex = move.endParagraphIndex,
                endOffset = move.endOffset,
                anchorState = move.anchorState,
                originChapterIndex = move.originChapterIndex,
                originChapterTitle = move.originChapterTitle,
                originChapterId = move.originChapterId,
                originVersion = move.originVersion,
            )
        }
        noteMoves.forEach { move -> updateNoteChapter(move.noteId, move.chapterIndex) }
        anchors?.forEach { anchor ->
            updateNoteAnchor(
                id = anchor.noteId,
                paragraphIndex = anchor.paragraphIndex,
                startOffset = anchor.startOffset,
                endParagraphIndex = anchor.endParagraphIndex,
                endOffset = anchor.endOffset,
            )
        }
        if (progress != null) {
            saveProgress(
                if (progressResetParagraph) {
                    progress.copy(paragraphIndex = 0, scrollOffset = 0)
                } else {
                    progress
                },
            )
        }
        if (contentState != null) {
            if (removedChapters.isNotEmpty() && work.completion == "IN_PROGRESS" &&
                contentState.readingRevision <= contentState.acknowledgedRevision.coerceAtLeast(0L)
            ) {
                // 仅当最后一项未确认的正文变化也随删章一同消失，才撤销对应的 NEW。
                val old = contentStateRow(work.id)
                if (old != null && old.readingRevision > old.acknowledgedRevision.coerceAtLeast(0L)) {
                    work.remoteId?.let { clearRemovedChanges(it, work.wordCount) }
                }
            }
            upsertContentStateInternal(contentState)
        }
        if (readVersions != null) {
            clearReadVersionsInternal(work.id)
            insertReadVersionsInternal(readVersions)
        }
        if (clearPendingDiff) clearUpdateDiffInternal(work.id)
    }

    @Query("UPDATE ao3_saved_works SET newChapters = 0, lastSeenWords = :words " +
        "WHERE remoteId = :remoteId AND collection = 'SUBSCRIPTIONS'")
    abstract suspend fun clearRemovedChanges(remoteId: String, words: Int)

    /** 详情更新 + 内容版本 + 清理待确认差异：同一事务，避免元数据与版本号错位。 */
    @Transaction
    open suspend fun applyDetailsUpdateWithState(
        updated: WorkEntity,
        contentState: WorkContentStateEntity?,
        clearPendingDiff: Boolean,
    ) {
        updateWorkDetails(
            workId = updated.id,
            title = updated.title,
            author = updated.author,
            rating = updated.rating,
            warningsJson = updated.warningsJson,
            category = updated.category,
            fandomsJson = updated.fandomsJson,
            relationshipsJson = updated.relationshipsJson,
            charactersJson = updated.charactersJson,
            additionalTagsJson = updated.additionalTagsJson,
            language = updated.language,
            wordCount = updated.wordCount,
            publishedChapters = updated.publishedChapters,
            chapterCount = updated.chapterCount,
            completion = updated.completion,
            summary = updated.summary,
            summaryLinksData = updated.summaryLinksData,
            sourceUrl = updated.sourceUrl,
            publishedAt = updated.publishedAt,
            remoteUpdatedAt = updated.remoteUpdatedAt,
            kudos = updated.kudos,
            hits = updated.hits,
        )
        if (contentState != null) upsertContentStateInternal(contentState)
        if (clearPendingDiff) clearUpdateDiffInternal(updated.id)
    }

    @Query("SELECT * FROM work_content_state WHERE workId = :workId")
    abstract suspend fun contentStateRow(workId: Long): WorkContentStateEntity?

    @Query("SELECT * FROM work_content_state WHERE workId = :workId AND contentVersion = :version")
    abstract fun observeContentState(workId: Long, version: Long): Flow<WorkContentStateEntity?>

    @Query("SELECT chapterIdentity FROM chapter_read_versions WHERE workId = :workId AND completed = 1")
    abstract fun observeReadIdentities(workId: Long): Flow<List<String>>

    @Query("SELECT * FROM detached_chapters WHERE workId = :workId ORDER BY detachedIndex")
    abstract suspend fun detachedChapters(workId: Long): List<org.ao3reader.core.data.db.DetachedChapterEntity>

    @Query("SELECT * FROM detached_chapters WHERE workId = :workId AND detachedIndex = :index LIMIT 1")
    abstract suspend fun detachedChapter(workId: Long, index: Int): org.ao3reader.core.data.db.DetachedChapterEntity?

    @Query(
        "SELECT workId, detachedIndex, title, remoteChapterId, originalOrder, detachedAt, retainedAt, " +
            "jumpDisabled, (length(body) > 0) AS hasBody " +
            "FROM detached_chapters WHERE workId = :workId ORDER BY detachedIndex",
    )
    abstract fun observeDetachedChapterToc(workId: Long): Flow<List<org.ao3reader.core.data.db.DetachedChapterTocRow>>

    @Query(
        "UPDATE detached_chapters SET body = '', notes = '', endNotes = '', afterword = '', " +
            "formattingData = '', audioData = '', jumpDisabled = 1 " +
            "WHERE workId = :workId AND detachedIndex = :index",
    )
    abstract suspend fun clearRetainedChapterContent(workId: Long, index: Int)

    @Query(
        "UPDATE detached_chapters SET jumpDisabled = :disabled WHERE workId = :workId AND detachedIndex = :index",
    )
    abstract suspend fun setRetainedJumpDisabled(workId: Long, index: Int, disabled: Boolean)

    @Transaction
    open suspend fun saveProgressChecked(
        workId: Long,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int,
        remoteChapterId: String?,
        contentHash: Int,
        workVersion: Long,
    ): Boolean {
        val work = work(workId) ?: return false
        if (work.shelfState != 1) return false
        val row = if (!remoteChapterId.isNullOrBlank()) {
            chapterByRemoteId(workId, remoteChapterId)
        } else {
            chapter(workId, chapterIndex)
        } ?: return false
        val online = work.sourceType == SourceType.ONLINE.name
        if (online && contentHash != 0 && row.body.isNotBlank() &&
            org.ao3reader.core.model.chapterBodyHash(row.body) != contentHash
        ) {
            return false
        }
        val currentVersion = contentStateRow(workId)?.contentVersion ?: workVersion
        val stored = ProgressEntity(
            workId = workId,
            chapterIndex = row.orderIndex,
            paragraphIndex = paragraphIndex,
            scrollOffset = scrollOffset,
            updatedAt = org.ao3reader.core.model.currentTimeMillis(),
            remoteChapterId = row.remoteChapterId,
            contentHash = if (row.body.isBlank()) contentHash else org.ao3reader.core.model.chapterBodyHash(row.body),
            workVersion = currentVersion,
        )
        return saveProgressIfActive(stored)
    }

    @Query("SELECT * FROM work_update_diffs WHERE workId = :workId")
    abstract suspend fun updateDiffRow(workId: Long): WorkUpdateDiffEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertContentStateInternal(state: WorkContentStateEntity)

    @Query("DELETE FROM work_update_diffs WHERE workId = :workId")
    abstract suspend fun clearUpdateDiffInternal(workId: Long)

    @Query("DELETE FROM chapter_read_versions WHERE workId = :workId")
    abstract suspend fun clearReadVersionsInternal(workId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertReadVersionsInternal(rows: List<ChapterReadVersionEntity>)

    @Query("SELECT * FROM chapter_read_versions WHERE workId = :workId")
    abstract suspend fun readVersionsInternal(workId: Long): List<ChapterReadVersionEntity>

    @Query(
        "UPDATE chapter_read_versions SET completed = 0 WHERE workId = :workId " +
            "AND chapterIdentity = :identity AND contentHash != :hash",
    )
    abstract suspend fun invalidateChangedRead(workId: Long, identity: String, hash: Int)

    @Transaction
    open suspend fun applyChapterRefresh(
        chapter: ChapterEntity,
        anchors: List<ChapterAnchorUpdate>,
        lostNoteIds: List<Long>,
        progress: ProgressEntity?,
        progressResetParagraph: Boolean,
    ) {
        updateChapter(chapter)
        anchors.forEach { anchor ->
            updateNoteAnchor(
                id = anchor.noteId,
                paragraphIndex = anchor.paragraphIndex,
                startOffset = anchor.startOffset,
                endParagraphIndex = anchor.endParagraphIndex,
                endOffset = anchor.endOffset,
            )
        }
        lostNoteIds.forEach { markNoteAnchorLost(it) }
        if (progress != null) {
            saveProgress(
                if (progressResetParagraph) {
                    progress.copy(paragraphIndex = 0, scrollOffset = 0)
                } else {
                    progress
                },
            )
        }
    }

    @Transaction
    open suspend fun applyCachedBookUpdate(
        chapters: List<ChapterEntity>,
        anchors: List<ChapterAnchorUpdate>,
        lostNoteIds: List<Long>,
        progress: ProgressEntity?,
        progressResetParagraph: Boolean,
        work: WorkEntity? = null,
        contentState: WorkContentStateEntity? = null,
        readVersions: List<ChapterReadVersionEntity>? = null,
        clearPendingDiff: Boolean = false,
    ) {
        if (work != null) updateWork(work)
        chapters.forEach { updateChapter(it) }
        anchors.forEach { anchor ->
            updateNoteAnchor(
                id = anchor.noteId,
                paragraphIndex = anchor.paragraphIndex,
                startOffset = anchor.startOffset,
                endParagraphIndex = anchor.endParagraphIndex,
                endOffset = anchor.endOffset,
            )
        }
        lostNoteIds.forEach { markNoteAnchorLost(it) }
        if (progress != null) {
            saveProgress(
                if (progressResetParagraph) {
                    progress.copy(paragraphIndex = 0, scrollOffset = 0)
                } else {
                    progress
                },
            )
        }
        if (contentState != null) upsertContentStateInternal(contentState)
        if (readVersions != null) {
            clearReadVersionsInternal(chapters.firstOrNull()?.workId ?: -1L)
            insertReadVersionsInternal(readVersions)
        }
        if (clearPendingDiff) {
            chapters.firstOrNull()?.workId?.let { clearUpdateDiffInternal(it) }
        }
    }

    @Query("DELETE FROM reader_notes WHERE workId IN (:workIds)")
    abstract suspend fun deleteNotesForWorks(workIds: List<Long>): Int

    @Query("DELETE FROM translation_cache WHERE workId = :workId")
    abstract suspend fun clearTranslationCache(workId: Long)

    @Query("DELETE FROM translation_cache WHERE workId = :workId AND chapterIndex < 100000")
    abstract suspend fun clearActiveTranslationCache(workId: Long)

    @Query("DELETE FROM translation_cache WHERE workId = :workId AND chapterIndex < 100000 AND fieldType = 'chapter_done'")
    abstract suspend fun clearActiveChapterMarks(workId: Long)

    @Query("DELETE FROM chapter_images WHERE workId = :workId AND chapter_order < 100000")
    abstract suspend fun deleteActiveChapterImages(workId: Long)

    @Query("DELETE FROM translation_jobs WHERE workId = :workId")
    abstract suspend fun deleteTranslationJob(workId: Long)

    /** 当前已发布范围内已有正文的章节数。 只统计前 [limit] 章，避免历史遗留或尚未同步的多余本地章节掩盖新章的空缺。 */
    @Query(
        "SELECT COUNT(*) FROM chapters WHERE workId = :workId " +
            "AND chapter_order < :limit AND LENGTH(body) > 0",
    )
    abstract suspend fun cachedBodyChapterCountBefore(workId: Long, limit: Int): Int

    /** 已发布章节数：正文与译文共用的唯一分母；字段缺失时回退章节行数。 */
    @Query(
        """
        SELECT COALESCE(NULLIF(w.publishedChapters, 0),
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id))
        FROM works w WHERE w.id = :workId
        """,
    )
    abstract suspend fun publishedChapterCount(workId: Long): Int?

    @Query(
        """
        SELECT w.id AS workId,
          COALESCE(NULLIF(w.publishedChapters, 0),
                   (SELECT COUNT(*) FROM chapters c0 WHERE c0.workId = w.id)) AS publishedChapters,
          (SELECT COUNT(*) FROM chapters c
            WHERE c.workId = w.id
              AND c.chapter_order < COALESCE(NULLIF(w.publishedChapters, 0),
                   (SELECT COUNT(*) FROM chapters c1 WHERE c1.workId = w.id))
              AND LENGTH(c.body) > 0) AS bodyChapters,
          (SELECT COUNT(DISTINCT t.chapterIndex) FROM translation_cache t
            WHERE t.workId = w.id AND t.fieldType = 'chapter_done' AND t.sourceHash = :profileKey
              AND t.chapterIndex >= 0
              AND t.chapterIndex < COALESCE(NULLIF(w.publishedChapters, 0),
                   (SELECT COUNT(*) FROM chapters c2 WHERE c2.workId = w.id))) AS translatedChapters
        FROM works w
        WHERE w.id IN (:workIds)
        """,
    )
    abstract suspend fun workProgressRows(
        workIds: List<Long>,
        profileKey: String,
    ): List<WorkProgressRow>

    @Query(
        """
        DELETE FROM translation_cache
        WHERE workId = :workId AND chapterIndex = :chapterIndex AND fieldType = 'chapter_done'
        """,
    )
    abstract suspend fun deleteChapterMarksForChapter(workId: Long, chapterIndex: Int): Int

    @Query("DELETE FROM translation_cache WHERE workId = :workId AND chapterIndex = :chapterIndex")
    abstract suspend fun deleteTranslationsForChapter(workId: Long, chapterIndex: Int): Int

    /** 在线作品正文占用的字节数。 */
    @Query(
        """
        SELECT CAST(COALESCE(SUM(LENGTH(CAST(body AS BLOB))), 0) AS INTEGER) FROM chapters
        WHERE body <> '' AND workId IN (SELECT id FROM works WHERE sourceType = 'ONLINE')
        """,
    )
    abstract suspend fun onlineChapterCacheBytes(): Long

    @Query(
        """
        SELECT COUNT(DISTINCT workId) FROM chapters
        WHERE body <> '' AND workId IN (SELECT id FROM works WHERE sourceType = 'ONLINE')
        """,
    )
    abstract suspend fun onlineChapterCacheWorks(): Int

    /** 全部在线作品的 id：清理时据此判断哪些作品被主动缓存、必须保留。影子行也要清正文。 */
    @Query("SELECT id FROM works WHERE sourceType = 'ONLINE'")
    abstract suspend fun onlineWorkIds(): List<Long>

    @Query(
        "UPDATE works SET shelfState = 0, cacheStatus = 'NONE', cacheChapters = 0, " +
            "cacheWords = 0, cachedAt = NULL, lastReadAt = NULL, finishedAt = NULL, " +
            "finishedTotal = NULL, finishedCompleted = NULL " +
            "WHERE id = :id",
    )
    abstract suspend fun unshelveWork(id: Long)

    @Query("UPDATE recommend_baseline SET shelved = 0 WHERE workId = :id")
    protected abstract suspend fun releaseShelfFlag(id: Long)

    @Query("DELETE FROM reading_progress WHERE workId = :workId")
    abstract suspend fun clearProgress(workId: Long)

    @Query("DELETE FROM work_groups WHERE workId = :workId")
    abstract suspend fun deleteWorkGroupsForWork(workId: Long)

    @Transaction
    open suspend fun unshelveAndPurge(workId: Long) {
        unshelveWork(workId)
        releaseShelfFlag(workId)
        deleteChapters(workId)
        deleteNotesForWorks(listOf(workId))
        clearProgress(workId)
        deleteImages(workId)
        deleteWorkGroupsForWork(workId)
        clearTranslationCache(workId)
        deleteTranslationJob(workId)
    }

    @Query(
        """
        DELETE FROM works WHERE id = :id AND shelfState = 0
          AND NOT EXISTS (SELECT 1 FROM reading_progress p WHERE p.workId = works.id)
          AND NOT EXISTS (SELECT 1 FROM reader_notes n WHERE n.workId = works.id)
          AND NOT EXISTS (SELECT 1 FROM reader_bookmarks b WHERE b.workId = works.id)
        """,
    )
    abstract suspend fun deleteUnshelvedWork(id: Long): Int

    @Query(
        """
        SELECT w.id AS id, w.title AS title, w.kudosGiven AS kudosGiven,
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id) AS chapterCount,
               (SELECT COUNT(*) FROM reader_notes n WHERE n.workId = w.id) AS noteCount
        FROM works w
        WHERE w.sourceType = 'ONLINE' AND w.shelfState = 0
        ORDER BY w.createdAt DESC
        """,
    )
    abstract suspend fun unshelvedWorkRows(): List<UnshelvedWorkRow>

    @Query("SELECT COUNT(*) FROM works WHERE sourceType = 'ONLINE' AND shelfState = 0")
    abstract suspend fun unshelvedWorkCount(): Int

    @Query(
        """
        SELECT id, title, cacheChapters,
               (SELECT COUNT(*) FROM chapters c WHERE c.workId = works.id) AS totalChapters
        FROM works
        WHERE sourceType = 'ONLINE' AND cacheStatus = 'CACHED'
        ORDER BY cachedAt DESC, title
        """,
    )
    abstract suspend fun cachedWorkRows(): List<CachedWorkRow>

    /** 清空一本在线作品的正文，必须保留章节行。 */
    @Query(
        """
        UPDATE chapters SET body = '', notes = '', endNotes = ''
        WHERE workId = :workId
        """,
    )
    abstract suspend fun clearOnlineChapterBodies(workId: Long): Int

    @Transaction
    open suspend fun insertOnlineIfAbsent(work: WorkEntity, chapters: List<ChapterEntity>): Long {
        val id = insertWorkIgnore(work)
        if (id > 0) insertChapters(chapters.map { it.copy(workId = id) })
        return id
    }

    @Transaction
    open suspend fun insertBook(work: WorkEntity, chapters: List<ChapterEntity>): Long {
        val id = insertWork(work)
        insertChapters(chapters.map { it.copy(workId = id) })
        return id
    }

    @Transaction
    open suspend fun replaceBookContent(work: WorkEntity, chapters: List<ChapterEntity>) {
        val id = if (work.id > 0) work.id else insertWork(work)
        updateWork(work.copy(id = id))
        // 重新入库只允许覆盖没有本地正文/进度/笔记的作品，但历史图片、译文
        // 或阅读版本仍可能残留；在建立新目录前一并清掉活动派生数据。
        clearActiveTranslationCache(id)
        deleteTranslationJob(id)
        deleteActiveChapterImages(id)
        clearReadVersionsInternal(id)
        deleteChapters(id)
        insertChapters(chapters.map { it.copy(workId = id) })
    }

    /** 删除一本作品的全部下载内容，一个事务。 */
    @Transaction
    open suspend fun deleteDownloadedContentTransaction(workId: Long) {
        clearOnlineChapterBodies(workId)
        clearActiveTranslationCache(workId)
        clearActiveChapterMarks(workId)
        deleteActiveChapterImages(workId)
        setCacheStatus(workId, "NONE")
        setCacheVersion(workId, 0, 0)
        contentStateRow(workId)?.let { state ->
            upsertContentStateInternal(
                state.copy(
                    downloadedBaselineKey = null,
                    downloadedAt = null,
                    activeCacheFile = null,
                    activeImageVersion = null,
                    updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                ),
            )
        }
    }
}
