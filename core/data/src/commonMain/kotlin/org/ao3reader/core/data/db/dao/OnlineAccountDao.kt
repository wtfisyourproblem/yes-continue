package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import org.ao3reader.core.data.db.SavedWorkEntity

private const val SAVED_WORKS_LIVE = """
    SELECT
        s.remoteId AS remoteId,
        s.collection AS collection,
        s.title AS title,
        s.author AS author,
        s.summary AS summary,
        s.updated AS updated,
        s.wordCount AS wordCount,
        COALESCE(w.kudos, s.kudos) AS kudos,
        COALESCE(w.hits, s.hits) AS hits,
        s.chapters AS chapters,
        s.language AS language,
        s.rating AS rating,
        s.category AS category,
        s.warningsJson AS warningsJson,
        s.fandomsJson AS fandomsJson,
        s.relationshipsJson AS relationshipsJson,
        s.charactersJson AS charactersJson,
        s.additionalTagsJson AS additionalTagsJson,
        s.url AS url,
        s.newChapters AS newChapters,
        s.lastSeenWords AS lastSeenWords,
        s.syncedAt AS syncedAt,
        s.verifiedUpdated AS verifiedUpdated,
        s.pendingCheck AS pendingCheck,
        s.accountKey AS accountKey
    FROM ao3_saved_works s
    LEFT JOIN works w ON w.remoteId = s.remoteId AND w.sourceType = 'ONLINE'
    WHERE s.collection = :collection AND s.accountKey = :accountKey
    ORDER BY s.updated DESC, s.title COLLATE NOCASE
"""

@Dao
abstract class OnlineAccountDao {
    @Query("SELECT EXISTS(SELECT 1 FROM ao3_saved_works WHERE accountKey = :accountKey AND collection = 'MARKED_FOR_LATER' AND remoteId = :remoteId)")
    abstract suspend fun isMarkedForLater(remoteId: String, accountKey: String = ""): Boolean

    @Query(
        "UPDATE works SET markedForLater = CASE WHEN remoteId IN " +
            "(SELECT remoteId FROM ao3_saved_works WHERE accountKey = :accountKey AND collection = 'MARKED_FOR_LATER') THEN 1 ELSE 0 END " +
            "WHERE remoteId IS NOT NULL",
    )
    protected abstract suspend fun syncLaterFlags(accountKey: String = "")

    @Query("UPDATE recommend_baseline SET later = 0 WHERE later = 1 AND workId IN (SELECT id FROM works WHERE markedForLater = 0)")
    protected abstract suspend fun releaseRemovedLaterFlags()

    @Transaction
    open suspend fun reconcileMarkedForLater(accountKey: String = "") {
        syncLaterFlags(accountKey)
        releaseRemovedLaterFlags()
    }

    @Query("UPDATE works SET markedForLater = :marked WHERE id = :id")
    protected abstract suspend fun writeLaterFlag(id: Long, marked: Boolean)

    @Query("UPDATE recommend_baseline SET later = 0 WHERE workId = :id")
    protected abstract suspend fun releaseLaterFlag(id: Long)

    @Transaction
    open suspend fun setMarkedForLater(id: Long, marked: Boolean) {
        writeLaterFlag(id, marked)
        if (!marked) releaseLaterFlag(id)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM ao3_saved_works WHERE accountKey = :accountKey AND collection = 'SUBSCRIPTIONS' AND remoteId = :remoteId)")
    abstract suspend fun isSubscribed(remoteId: String, accountKey: String = ""): Boolean

    @Query(
        "UPDATE works SET subscribed = CASE WHEN remoteId IN " +
            "(SELECT remoteId FROM ao3_saved_works WHERE accountKey = :accountKey AND collection = 'SUBSCRIPTIONS') THEN 1 ELSE 0 END " +
            "WHERE remoteId IS NOT NULL",
    )
    abstract suspend fun reconcileSubscribed(accountKey: String = "")

    @Query("DELETE FROM ao3_saved_works WHERE collection = 'SUBSCRIPTIONS' AND accountKey = :accountKey")
    abstract suspend fun clearSavedSubscriptions(accountKey: String = "")

    /** 手动兜底：清空订阅快照并把 `works.subscribed` 一起对齐，避免两步之间留下脏标记。 */
    @Transaction
    open suspend fun clearSubscriptionsAndReconcile(accountKey: String = "") {
        clearSavedSubscriptions(accountKey)
        reconcileSubscribed(accountKey)
    }

    @Transaction
    open suspend fun clearLaterAndReconcile(accountKey: String = "") {
        clearSavedWorks("MARKED_FOR_LATER", accountKey)
        reconcileMarkedForLater(accountKey)
    }

    @Transaction
    open suspend fun clearAllAccountSnapshots(accountKey: String = "") {
        clearSavedWorks("SUBSCRIPTIONS", accountKey)
        reconcileSubscribed(accountKey)
        clearSavedWorks("MARKED_FOR_LATER", accountKey)
        reconcileMarkedForLater(accountKey)
    }

    /** 站点切换时清理所有站点分区；普通退出只清理派生标记，不删除其它账号快照。 */
    @Query("DELETE FROM ao3_saved_works")
    abstract suspend fun clearAllSavedWorkRows()

    @Transaction
    open suspend fun clearAllAccountSnapshotsAcrossAccounts() {
        clearAllSavedWorkRows()
        clearDerivedAccountFlags()
    }

    @Query("UPDATE works SET subscribed = :value WHERE id = :id")
    abstract suspend fun setSubscribed(id: Long, value: Boolean)

    @Query("UPDATE works SET markedForLater = 0, subscribed = 0 WHERE remoteId IS NOT NULL")
    abstract suspend fun clearDerivedAccountFlags()

    @Query(SAVED_WORKS_LIVE)
    abstract suspend fun savedWorksLive(collection: String, accountKey: String = ""): List<SavedWorkEntity>

    @Query("SELECT * FROM ao3_saved_works WHERE collection = :collection AND accountKey = :accountKey ORDER BY updated DESC, title COLLATE NOCASE")
    abstract suspend fun savedWorks(collection: String, accountKey: String = ""): List<SavedWorkEntity>

    @Query("SELECT * FROM ao3_saved_works WHERE remoteId = :remoteId AND collection = :collection AND accountKey = :accountKey")
    abstract suspend fun savedWork(remoteId: String, collection: String, accountKey: String = ""): SavedWorkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertSavedWorks(works: List<SavedWorkEntity>)

    @Query("DELETE FROM ao3_saved_works WHERE collection = :collection AND accountKey = :accountKey")
    abstract suspend fun clearSavedWorks(collection: String, accountKey: String = "")

    @Query("DELETE FROM ao3_saved_works WHERE remoteId = :remoteId AND collection = :collection AND accountKey = :accountKey")
    abstract suspend fun deleteSavedWork(remoteId: String, collection: String, accountKey: String = "")

    @Query(
        "UPDATE ao3_saved_works SET newChapters = :newChapters, pendingCheck = :pendingCheck, " +
            "verifiedUpdated = :verifiedUpdated " +
            "WHERE remoteId = :remoteId AND collection = 'SUBSCRIPTIONS' AND accountKey = :accountKey",
    )
    abstract suspend fun updateSubscriptionEvidence(
        remoteId: String,
        newChapters: Boolean,
        pendingCheck: Boolean,
        verifiedUpdated: String,
        accountKey: String = "",
    )

    @Query(
        "UPDATE ao3_saved_works SET pendingCheck = :pendingCheck " +
            "WHERE remoteId = :remoteId AND collection = 'SUBSCRIPTIONS' AND accountKey = :accountKey",
    )
    abstract suspend fun setSubscriptionPendingCheck(remoteId: String, pendingCheck: Boolean, accountKey: String = "")

    @Transaction
    open suspend fun replaceSubscriptions(
        previous: Map<String, SavedWorkEntity>,
        rows: List<SavedWorkEntity>,
        accountKey: String = "",
    ) {
        val latest = savedWorks("SUBSCRIPTIONS", accountKey).associateBy { it.remoteId }
        val merged = rows.map { row ->
            val current = latest[row.remoteId] ?: return@map row
            val before = previous[row.remoteId]
            if (before == current) row else row.copy(
                newChapters = current.newChapters,
                pendingCheck = current.pendingCheck,
                lastSeenWords = current.lastSeenWords,
                verifiedUpdated = current.verifiedUpdated,
            )
        }
        replaceSavedWorks("SUBSCRIPTIONS", merged, accountKey)
    }

    @Transaction
    open suspend fun replaceSavedWorks(collection: String, works: List<SavedWorkEntity>, accountKey: String = "") {
        clearSavedWorks(collection, accountKey)
        upsertSavedWorks(works.map { it.copy(accountKey = accountKey) })
    }
}
