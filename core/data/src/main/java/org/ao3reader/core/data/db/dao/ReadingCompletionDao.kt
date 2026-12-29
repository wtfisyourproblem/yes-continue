package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.FinishedSummaryRow
import org.ao3reader.core.data.db.FinishedWorkRow

internal const val SERIAL_PENDING = """
    CASE WHEN EXISTS (SELECT 1 FROM work_update_diffs d WHERE d.workId = w.id AND d.blocksCatchUp = 1) THEN 2
         WHEN EXISTS (SELECT 1 FROM ao3_saved_works a WHERE a.remoteId = w.remoteId
            AND a.collection = 'SUBSCRIPTIONS' AND a.pendingCheck = 1) THEN 1
         ELSE 0 END
"""
internal const val CURRENT_VERSION_READ = """
    CASE WHEN w.sourceType = 'ONLINE' AND w.completion = 'IN_PROGRESS' THEN (
        ($SERIAL_PENDING) = 0 AND COALESCE(
            (SELECT s.acknowledgedRevision = s.readingRevision FROM work_content_state s WHERE s.workId = w.id),
            w.finishedTotal = (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id)
        )
    ) WHEN w.sourceType = 'ONLINE' AND EXISTS (
        SELECT 1 FROM work_content_state s WHERE s.workId = w.id AND s.contentVersion > 0
    ) THEN (
        (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id) >= MAX(1, COALESCE(w.publishedChapters, 0))
        AND NOT EXISTS (
            SELECT 1 FROM chapters c WHERE c.workId = w.id AND (
                c.body = '' OR NOT EXISTS (
                    SELECT 1 FROM chapter_read_versions r WHERE r.workId = c.workId
                    AND r.chapterIdentity = COALESCE(NULLIF(c.remoteChapterId, ''), '#' || c.chapter_order)
                    AND r.completed = 1
                )
            )
        )
    ) END
"""

/** 阅读完成度：读完、追平，以及追更卡片的已读字数基线。 */
@Dao
abstract class ReadingCompletionDao {
    @Query(
        "UPDATE works SET finishedAt = :time, finishedTotal = :total, " +
            "finishedCompleted = :completed WHERE id = :id",
    )
    abstract suspend fun markWorkFinished(id: Long, time: Long, total: Int, completed: Boolean)

    @Query(
        "SELECT COUNT(*) FROM works WHERE shelfState = 1 AND finishedAt IS NOT NULL " +
            "AND COALESCE(finishedCompleted, completion != 'IN_PROGRESS')",
    )
    abstract suspend fun countFinished(): Int

    @Query(
        """
        SELECT COUNT(*) AS total,
               COALESCE(SUM(CASE WHEN finishedAt >= :yearStart THEN 1 ELSE 0 END), 0) AS thisYear,
               COALESCE(SUM(CASE WHEN finishedAt >= :monthStart THEN 1 ELSE 0 END), 0) AS thisMonth,
               COALESCE(SUM(wordCount), 0) AS totalWords
        FROM works
        WHERE shelfState = 1 AND finishedAt IS NOT NULL
          AND COALESCE(finishedCompleted, completion != 'IN_PROGRESS')
        """,
    )
    abstract fun observeFinishedSummary(
        yearStart: Long,
        monthStart: Long,
    ): Flow<FinishedSummaryRow>

    @Query(
        "SELECT COUNT(*) FROM works w WHERE w.shelfState = 1 AND w.finishedAt IS NOT NULL " +
            "AND NOT COALESCE(w.finishedCompleted, w.completion != 'IN_PROGRESS') " +
            "AND COALESCE(($CURRENT_VERSION_READ), 1)",
    )
    abstract fun observeCaughtUpCount(): Flow<Int>

    @Query(
        "SELECT id, title, author, finishedAt, wordCount FROM works " +
            "WHERE shelfState = 1 AND finishedAt IS NOT NULL " +
            "AND COALESCE(finishedCompleted, completion != 'IN_PROGRESS') " +
            "ORDER BY finishedAt DESC LIMIT :limit",
    )
    abstract fun observeRecentFinished(limit: Int): Flow<List<FinishedWorkRow>>

    @Query(
        "SELECT remoteId FROM works w WHERE sourceType = 'ONLINE' AND remoteId IS NOT NULL " +
            "AND shelfState = 1 AND finishedAt IS NOT NULL " +
            "AND (w.completion != 'IN_PROGRESS' OR COALESCE(($CURRENT_VERSION_READ), 1))",
    )
    abstract fun observeFinishedRemoteIds(): Flow<List<String>>

    @Query("SELECT ($SERIAL_PENDING) FROM works w WHERE w.id = :id")
    abstract suspend fun serialPending(id: Long): Int

    @Query("UPDATE work_content_state SET acknowledgedRevision = readingRevision WHERE workId = :id AND contentVersion = :version")
    abstract suspend fun acknowledgeRevision(id: Long, version: Long): Int

    @Query("UPDATE work_update_diffs SET diffJson = :json WHERE workId = :id")
    abstract suspend fun updatePriorUnread(id: Long, json: String)

    @Query(
        "UPDATE ao3_saved_works SET newChapters = 0, lastSeenWords = :words " +
            "WHERE remoteId = :remoteId AND collection = 'SUBSCRIPTIONS' AND newChapters = 1",
    )
    abstract suspend fun clearAcknowledgedContent(remoteId: String, words: Int)

    /** 同一作品锁内调用。撤回远端候选时也必须恢复到用户刚确认过的本地状态。 */
    @Transaction
    open suspend fun acknowledgeSerial(
        id: Long, version: Long, remoteId: String?, words: Int, total: Int, time: Long, acknowledgedDiff: String?,
    ): Int {
        if (acknowledgeRevision(id, version) != 1) return -1
        val pending = serialPending(id)
        markWorkFinished(id, time, total, false)
        if (acknowledgedDiff != null) updatePriorUnread(id, acknowledgedDiff)
        if (pending != 2 && remoteId != null) clearAcknowledgedContent(remoteId, words)
        return pending
    }

    @Query(
        "UPDATE ao3_saved_works SET newChapters = 0, lastSeenWords = :words " +
            "WHERE remoteId = :remoteId AND collection = 'SUBSCRIPTIONS' AND pendingCheck = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM work_update_diffs WHERE workId = :workId)",
    )
    abstract suspend fun markCoveredSubscription(workId: Long, remoteId: String, words: Int): Int
}
