package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.FollowedTagEntity
import org.ao3reader.core.data.db.OnlineCacheEntity
import org.ao3reader.core.data.db.RecommendBehaviorRow
import org.ao3reader.core.data.db.RecommendEventEntity
import org.ao3reader.core.data.db.RecommendGroupEntity
import org.ao3reader.core.data.db.RecommendMigrationEntity
import org.ao3reader.core.data.db.RecommendPreferencesEntity
import org.ao3reader.core.data.db.TasteLibraryFingerprint
import org.ao3reader.core.data.db.TasteSearchFingerprint

private const val TASTE_ROWS = """
    FROM (
        SELECT w.id, w.language, w.author, w.fandomsJson, w.relationshipsJson,
               w.charactersJson, w.additionalTagsJson,
               COALESCE(b.shelved, 0) = 0 AS includeLibrary,
               w.kudosGiven AND COALESCE(b.kudos, 0) = 0 AS kudosGiven,
               w.markedForLater AND COALESCE(b.later, 0) = 0 AS markedForLater,
               CASE WHEN b.readAt IS NULL OR w.lastReadAt > b.readAt THEN w.lastReadAt END AS lastReadAt,
               CASE WHEN b.finishedAt IS NULL OR w.finishedAt > b.finishedAt THEN w.finishedAt END AS finishedAt
        FROM works w LEFT JOIN recommend_baseline b ON b.workId = w.id
        WHERE w.sourceType = 'ONLINE' AND w.remoteId IS NOT NULL AND w.shelfState = 1
    ) AS signals
    WHERE includeLibrary OR kudosGiven OR markedForLater OR lastReadAt IS NOT NULL OR finishedAt IS NOT NULL
"""

@Dao
abstract class RecommendationDao {
    @Query("SELECT * FROM ao3_followed_tags ORDER BY tagType, addedAt")
    abstract fun observeFollowedTags(): Flow<List<FollowedTagEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addFollowedTag(tag: FollowedTagEntity)

    @Query("DELETE FROM ao3_followed_tags WHERE tagType = :type AND tagName = :name")
    abstract suspend fun removeFollowedTag(type: String, name: String)

    @Query("SELECT COUNT(*) FROM ao3_followed_tags")
    abstract suspend fun followedTagCount(): Int

    @Query("UPDATE ao3_followed_tags SET pinned = 0")
    abstract suspend fun clearPinnedTag()

    @Query("UPDATE ao3_followed_tags SET pinned = 1 WHERE tagType = :type AND tagName = :name")
    abstract suspend fun pinTag(type: String, name: String)

    @Query("SELECT * FROM recommend_groups ORDER BY pinned DESC, createdAt ASC")
    abstract fun observeRecommendGroups(): Flow<List<RecommendGroupEntity>>

    @Query("SELECT * FROM recommend_groups ORDER BY pinned DESC, createdAt ASC")
    abstract suspend fun recommendGroups(): List<RecommendGroupEntity>

    @Query("SELECT COUNT(*) FROM recommend_groups")
    abstract suspend fun recommendGroupCount(): Int

    @Insert
    abstract suspend fun insertRecommendGroup(group: RecommendGroupEntity): Long

    @Update
    abstract suspend fun updateRecommendGroup(group: RecommendGroupEntity)

    @Query("DELETE FROM recommend_groups WHERE id = :id")
    abstract suspend fun deleteRecommendGroup(id: Long)

    @Query("DELETE FROM recommend_groups WHERE id IN (:ids)")
    abstract suspend fun deleteRecommendGroups(ids: List<Long>)

    @Query("UPDATE recommend_groups SET pinned = 0")
    abstract suspend fun clearPinnedGroup()

    @Query("UPDATE recommend_groups SET pinned = 1 WHERE id = :id")
    abstract suspend fun pinRecommendGroup(id: Long)

    @Query("UPDATE recommend_groups SET pinned = 0 WHERE id = :id")
    abstract suspend fun unpinRecommendGroup(id: Long)

    /** 旧版关注标签：只在迁移成条件组时读取。 */
    @Query("SELECT * FROM ao3_followed_tags ORDER BY pinned DESC, addedAt ASC")
    abstract suspend fun followedTagsForMigration(): List<FollowedTagEntity>

    @Query("SELECT * FROM online_cache WHERE cacheKey = :key")
    abstract suspend fun onlineCache(key: String): OnlineCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveOnlineCache(entry: OnlineCacheEntity)

    /** 先完成网络请求，再在一次事务中提交推荐状态。 */
    @Transaction
    open suspend fun saveOnlineCaches(entries: List<OnlineCacheEntity>) {
        entries.forEach { saveOnlineCache(it) }
    }

    @Query("DELETE FROM online_cache WHERE cacheKey = :key")
    abstract suspend fun clearOnlineCache(key: String)

    /** 一次清掉推荐相关的多份缓存，避免逐条删除中途留下半旧状态。 */
    @Transaction
    open suspend fun clearOnlineCaches(keys: List<String>) {
        keys.forEach { clearOnlineCache(it) }
    }

    @Query("SELECT * FROM recommend_preferences WHERE id = 1")
    abstract fun observeRecommendPreferences(): Flow<RecommendPreferencesEntity?>

    @Query("SELECT * FROM recommend_preferences WHERE id = 1")
    abstract suspend fun recommendPreferences(): RecommendPreferencesEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveRecommendPreferences(entry: RecommendPreferencesEntity)

    @Insert
    abstract suspend fun insertRecommendEvent(event: RecommendEventEntity): Long

    @Query(
        "SELECT * FROM recommend_events WHERE kind = 'EXPOSURE' AND createdAt >= :since " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit",
    )
    abstract suspend fun recentExposures(limit: Int, since: Long): List<RecommendEventEntity>

    @Query(
        "DELETE FROM recommend_events WHERE kind = 'EXPOSURE' AND id NOT IN (" +
            "SELECT id FROM recommend_events WHERE kind = 'EXPOSURE' " +
            "ORDER BY createdAt DESC, id DESC LIMIT :keep)",
    )
    abstract suspend fun trimExposures(keep: Int): Int

    @Query(
        "SELECT * FROM recommend_events WHERE kind = 'SEARCH' " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit",
    )
    abstract suspend fun recentSearches(limit: Int): List<RecommendEventEntity>

    @Query("DELETE FROM recommend_events")
    abstract suspend fun clearRecommendEvents(): Int

    @Query("SELECT COUNT(*) FROM recommend_events")
    abstract suspend fun recommendEventCount(): Int

    @Insert
    abstract suspend fun insertRecommendMigration(entry: RecommendMigrationEntity): Long

    @Query("SELECT * FROM recommend_migration_log ORDER BY createdAt DESC, id DESC LIMIT 1")
    abstract suspend fun latestRecommendMigration(): RecommendMigrationEntity?

    @Query("DELETE FROM recommend_baseline")
    protected abstract suspend fun deleteBaseline()

    @Query(
        """INSERT INTO recommend_baseline(workId, shelved, kudos, later, readAt, finishedAt)
           SELECT id, shelfState = 1, kudosGiven, markedForLater, lastReadAt, finishedAt
           FROM works WHERE sourceType = 'ONLINE' AND remoteId IS NOT NULL""",
    )
    protected abstract suspend fun snapshotBaseline()

    @Transaction
    open suspend fun resetProfile(cacheKeys: List<String>) {
        deleteBaseline()
        snapshotBaseline()
        clearRecommendEvents()
        clearOnlineCaches(cacheKeys)
    }

    @Query(
        "SELECT includeLibrary, language, author, fandomsJson, relationshipsJson, charactersJson, " +
            "additionalTagsJson, kudosGiven, markedForLater, lastReadAt, finishedAt " + TASTE_ROWS,
    )
    abstract suspend fun recommendBehaviorRows(): List<RecommendBehaviorRow>

    @Query(
        "SELECT COUNT(*) AS workCount, " +
            "COALESCE(SUM(id), 0) AS idSum, " +
            "COALESCE(SUM(CASE WHEN kudosGiven THEN id ELSE 0 END), 0) AS kudosIdSum, " +
            "COALESCE(SUM(CASE WHEN markedForLater THEN id ELSE 0 END), 0) AS laterIdSum, " +
            "COALESCE(SUM(CASE WHEN lastReadAt IS NOT NULL THEN id ELSE 0 END), 0) AS readIdSum, " +
            "COALESCE(SUM(CASE WHEN finishedAt IS NOT NULL THEN id ELSE 0 END), 0) AS finishedIdSum " +
            TASTE_ROWS,
    )
    abstract suspend fun tasteLibraryFingerprint(): TasteLibraryFingerprint

    @Query(
        "SELECT COUNT(*) AS searchCount, COALESCE(MAX(id), 0) AS searchMaxId " +
            "FROM recommend_events WHERE kind = 'SEARCH'",
    )
    abstract suspend fun tasteSearchFingerprint(): TasteSearchFingerprint

    @Query(
        "SELECT DISTINCT author FROM works " +
            "LEFT JOIN recommend_baseline b ON b.workId = works.id " +
            "WHERE sourceType = 'ONLINE' AND author IS NOT NULL AND author != '' " +
            "AND (b.readAt IS NULL OR lastReadAt > b.readAt) " +
            "AND shelfState = 1 AND lastReadAt IS NOT NULL " +
            "GROUP BY author ORDER BY MAX(lastReadAt) DESC LIMIT :limit",
    )
    abstract suspend fun recentlyReadAuthors(limit: Int): List<String>
}
