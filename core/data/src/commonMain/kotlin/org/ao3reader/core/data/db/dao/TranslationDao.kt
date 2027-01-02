package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.ao3reader.core.data.db.TranslationCacheEntity
import org.ao3reader.core.data.db.TranslationJobEntity

@Dao
abstract class TranslationDao {
    @Query(
        """
        SELECT * FROM translation_cache
        WHERE workId = :workId AND chapterIndex = :chapterIndex AND paragraphIndex = :paragraphIndex
          AND fieldType = :fieldType AND provider = :provider
          AND sourceLang = :sourceLang AND targetLang = :targetLang AND sourceHash = :sourceHash
        LIMIT 1
        """,
    )
    abstract suspend fun translationCache(
        workId: Long,
        chapterIndex: Int,
        paragraphIndex: Int,
        fieldType: String,
        provider: String,
        sourceLang: String,
        targetLang: String,
        sourceHash: String,
    ): TranslationCacheEntity?

    @Query("""
        SELECT * FROM translation_cache
        WHERE workId = :workId AND chapterIndex = :chapterIndex AND fieldType = :fieldType
          AND provider = :provider AND sourceLang = :sourceLang AND targetLang = :targetLang
    """)
    abstract suspend fun chapterTranslationCache(
        workId: Long, chapterIndex: Int, fieldType: String,
        provider: String, sourceLang: String, targetLang: String,
    ): List<TranslationCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveTranslationCache(entry: TranslationCacheEntity)

    @Query("SELECT * FROM translation_jobs")
    abstract suspend fun translationJobs(): List<TranslationJobEntity>

    @Query("SELECT * FROM translation_jobs WHERE workId = :workId")
    abstract suspend fun translationJob(workId: Long): TranslationJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertTranslationJob(job: TranslationJobEntity)

    @Query("DELETE FROM translation_jobs WHERE workId = :workId")
    abstract suspend fun deleteTranslationJob(workId: Long)

    @Query("DELETE FROM translation_jobs")
    abstract suspend fun clearTranslationJobs()

    @Query(
        "UPDATE translation_jobs SET status = 'INTERRUPTED', " +
            "lastError = COALESCE(lastError, '应用已重启'), updatedAt = :now " +
            "WHERE status IN ('QUEUED', 'RUNNING')",
    )
    abstract suspend fun interruptRunningTranslationJobs(now: Long = org.ao3reader.core.model.currentTimeMillis())

    @Query(
        """
        SELECT DISTINCT chapterIndex FROM translation_cache
        WHERE workId = :workId AND fieldType = 'chapter_done' AND sourceHash = :profileKey
          AND chapterIndex >= 0 AND chapterIndex < :limit
        ORDER BY chapterIndex
        """,
    )
    abstract suspend fun completedChapterIndices(
        workId: Long,
        profileKey: String,
        limit: Int,
    ): List<Int>

    @Query("DELETE FROM translation_cache WHERE workId = :workId AND fieldType = 'chapter_done'")
    abstract suspend fun deleteAllChapterMarks(workId: Long): Int

    @Query(
        """
        DELETE FROM translation_cache
        WHERE workId = :workId AND fieldType = 'chapter_done' AND sourceHash = :profileKey
        """,
    )
    abstract suspend fun deleteChapterMarks(workId: Long, profileKey: String): Int

    @Query(
        """
        SELECT MAX(createdAt) FROM translation_cache
        WHERE workId = :workId AND fieldType = 'paragraph' AND chapterIndex >= 0
          AND chapterIndex < 100000
          AND provider = :provider AND sourceLang = :sourceLang AND targetLang = :targetLang
          AND LENGTH(translatedText) > 0
        """,
    )
    abstract suspend fun lastTranslationCacheAt(
        workId: Long,
        provider: String,
        sourceLang: String,
        targetLang: String,
    ): Long?

    @Query(
        "SELECT CAST(COALESCE(SUM(LENGTH(CAST(translatedText AS BLOB))), 0) AS INTEGER) " +
            "FROM translation_cache",
    )
    abstract suspend fun translationCacheBytes(): Long

    @Query("DELETE FROM translation_cache WHERE workId = :workId AND chapterIndex = :chapterIndex")
    abstract suspend fun deleteChapterTranslations(workId: Long, chapterIndex: Int): Int

    @Query("DELETE FROM translation_cache")
    abstract suspend fun clearAllTranslationCache(): Int

    @Query("DELETE FROM translation_cache WHERE workId NOT IN (:keepWorkIds)")
    abstract suspend fun clearTranslationCacheExcept(keepWorkIds: Collection<Long>): Int
}
