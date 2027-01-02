package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.data.db.DetachedChapterEntity
import org.ao3reader.core.data.db.WorkContentStateEntity
import org.ao3reader.core.data.db.WorkObservationEntity
import org.ao3reader.core.data.db.WorkUpdateDiffEntity

@Dao
abstract class WorkUpdateDao {
    @Query("SELECT * FROM work_observations WHERE workId = :workId")
    abstract suspend fun observation(workId: Long): WorkObservationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertObservation(entity: WorkObservationEntity)

    @Query("SELECT * FROM work_content_state WHERE workId = :workId")
    abstract suspend fun contentState(workId: Long): WorkContentStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertContentState(entity: WorkContentStateEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun initializeContentState(entity: WorkContentStateEntity)

    @Query("UPDATE work_content_state SET remoteAccessible = 0, updatedAt = :now WHERE workId = :workId")
    abstract suspend fun markInaccessible(workId: Long, now: Long)

    @Query("DELETE FROM work_update_diffs WHERE workId = :workId")
    abstract suspend fun deleteDiff(workId: Long)

    @Query("SELECT * FROM work_update_diffs WHERE workId = :workId")
    abstract suspend fun diff(workId: Long): WorkUpdateDiffEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertDiff(entity: WorkUpdateDiffEntity)

    @Query("UPDATE work_update_diffs SET status = :status, updatedAt = :now WHERE workId = :workId")
    abstract suspend fun setDiffStatus(workId: Long, status: String, now: Long = org.ao3reader.core.model.currentTimeMillis())

    @Query("SELECT * FROM chapter_read_versions WHERE workId = :workId")
    abstract suspend fun readVersions(workId: Long): List<ChapterReadVersionEntity>

    @Query("SELECT * FROM chapter_read_versions WHERE workId = :workId AND chapterIdentity = :identity")
    abstract suspend fun readVersion(workId: Long, identity: String): ChapterReadVersionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertReadVersion(entity: ChapterReadVersionEntity)

    @Query("SELECT COUNT(*) FROM chapter_read_versions WHERE workId = :workId AND completed = 1")
    abstract suspend fun completedCount(workId: Long): Int

    @Query("DELETE FROM chapter_read_versions WHERE workId = :workId")
    abstract suspend fun deleteReadVersions(workId: Long)

    @Query("SELECT * FROM detached_chapters WHERE workId = :workId ORDER BY detachedIndex")
    abstract suspend fun detachedChapters(workId: Long): List<DetachedChapterEntity>

    @Query("SELECT * FROM detached_chapters WHERE workId = :workId AND detachedIndex = :index LIMIT 1")
    abstract suspend fun detachedChapter(workId: Long, index: Int): DetachedChapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertDetachedChapter(chapter: DetachedChapterEntity)

    @Update
    abstract suspend fun updateDetachedChapter(chapter: DetachedChapterEntity)

    @Query(
        "UPDATE detached_chapters SET body = '', notes = '', endNotes = '', afterword = '', " +
            "formattingData = '', audioData = '', jumpDisabled = 1 WHERE workId = :workId AND detachedIndex = :index",
    )
    abstract suspend fun clearRetainedChapterContent(workId: Long, index: Int)

    @Query(
        "UPDATE detached_chapters SET jumpDisabled = :disabled WHERE workId = :workId AND detachedIndex = :index",
    )
    abstract suspend fun setRetainedJumpDisabled(workId: Long, index: Int, disabled: Boolean)

    @Query("DELETE FROM detached_chapters WHERE workId = :workId")
    abstract suspend fun deleteDetachedChapters(workId: Long)
}
