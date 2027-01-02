package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.ReadingBucketRow
import org.ao3reader.core.data.db.ReadingDayRow
import org.ao3reader.core.data.db.ReadingSessionEntity
import org.ao3reader.core.data.db.ReadingWorkTagsRow
import org.ao3reader.core.data.db.TopReadWorkRow
import org.ao3reader.core.data.db.WorkSnapshotRow

@Dao
abstract class ReadingStatsDao {
    @Query(
        "UPDATE reading_sessions SET seconds = seconds + :seconds, updatedAt = :now " +
            "WHERE workId = :workId AND day = :day",
    )
    abstract suspend fun addReadingSeconds(workId: Long, day: String, seconds: Int, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertReadingSession(row: ReadingSessionEntity): Long

    @Query("SELECT title, author FROM works WHERE id = :workId")
    abstract suspend fun workSnapshot(workId: Long): WorkSnapshotRow?

    @Transaction
    open suspend fun recordReading(workId: Long, day: String, seconds: Int) {
        if (seconds <= 0) return
        val now = org.ao3reader.core.model.currentTimeMillis()
        if (addReadingSeconds(workId, day, seconds, now) > 0) return
        val snapshot = workSnapshot(workId)
        insertReadingSession(
            ReadingSessionEntity(
                workId = workId,
                day = day,
                seconds = seconds,
                updatedAt = now,
                titleSnapshot = snapshot?.title.orEmpty(),
                authorSnapshot = snapshot?.author.orEmpty(),
            ),
        )
    }

    @Query("SELECT day, SUM(seconds) AS seconds FROM reading_sessions GROUP BY day")
    abstract fun observeAllReadingDays(): Flow<List<ReadingDayRow>>

    /** 详情页的周 / 月 / 年柱状图：只取当前区间，避免把多年数据读进内存。 */
    @Query(
        "SELECT day, SUM(seconds) AS seconds FROM reading_sessions " +
            "WHERE day >= :startDay AND day <= :endDay GROUP BY day",
    )
    abstract fun observeReadingDays(startDay: String, endDay: String): Flow<List<ReadingDayRow>>

    @Query(
        """
        SELECT day AS bucket, SUM(seconds) AS seconds, COUNT(DISTINCT workId) AS works
        FROM reading_sessions
        WHERE day >= :startDay AND day <= :endDay
        GROUP BY day
        """,
    )
    abstract fun observeDayBuckets(startDay: String, endDay: String): Flow<List<ReadingBucketRow>>

    @Query(
        """
        SELECT substr(day, 1, 7) AS bucket, SUM(seconds) AS seconds,
               COUNT(DISTINCT workId) AS works
        FROM reading_sessions
        WHERE day >= :startDay AND day <= :endDay
        GROUP BY bucket
        """,
    )
    abstract fun observeMonthBuckets(startDay: String, endDay: String): Flow<List<ReadingBucketRow>>

    @Query(
        """
        SELECT substr(day, 1, 4) AS bucket, SUM(seconds) AS seconds,
               COUNT(DISTINCT workId) AS works
        FROM reading_sessions
        GROUP BY bucket
        """,
    )
    abstract fun observeYearBuckets(): Flow<List<ReadingBucketRow>>

    @Query(
        """
        SELECT s.workId AS workId,
               COALESCE(NULLIF(w.title, ''), s.titleSnapshot) AS title,
               COALESCE(NULLIF(w.author, ''), s.authorSnapshot) AS author,
               SUM(s.seconds) AS seconds,
               (w.id IS NOT NULL AND w.shelfState = 1) AS workExists
        FROM reading_sessions s
        LEFT JOIN works w ON w.id = s.workId
        WHERE s.day >= :startDay AND s.day <= :endDay
        GROUP BY s.workId
        HAVING SUM(s.seconds) >= 60
        ORDER BY seconds DESC
        LIMIT :limit
        """,
    )
    abstract fun observeTopReadWorks(
        startDay: String,
        endDay: String,
        limit: Int,
    ): Flow<List<TopReadWorkRow>>

    @Query(
        """
        SELECT s.workId AS workId, SUM(s.seconds) AS seconds,
               w.author AS author, w.language AS language,
               w.fandomsJson AS fandomsJson, w.relationshipsJson AS relationshipsJson,
               w.additionalTagsJson AS additionalTagsJson, w.uncategorizedTagsJson AS uncategorizedTagsJson
        FROM reading_sessions s
        INNER JOIN works w ON w.id = s.workId AND w.shelfState = 1
        WHERE s.day >= :startDay AND s.day <= :endDay
        GROUP BY s.workId
        HAVING SUM(s.seconds) >= 60
        """,
    )
    abstract fun observeReadingWorkTags(
        startDay: String,
        endDay: String,
    ): Flow<List<ReadingWorkTagsRow>>

    @Query("DELETE FROM reading_sessions")
    abstract suspend fun clearReadingSessions()
}
