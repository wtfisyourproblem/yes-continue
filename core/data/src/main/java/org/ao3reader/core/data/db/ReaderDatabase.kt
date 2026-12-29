package org.ao3reader.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import org.ao3reader.core.data.db.dao.ChapterSliceDao
import org.ao3reader.core.data.db.dao.DownloadDao
import org.ao3reader.core.data.db.dao.LibraryGroupDao
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.db.dao.ReadingCompletionDao
import org.ao3reader.core.data.db.dao.ReadingStatsDao
import org.ao3reader.core.data.db.dao.RecommendationDao
import org.ao3reader.core.data.db.dao.TranslationDao
import org.ao3reader.core.data.db.dao.WorkDao

internal const val READER_DATABASE_VERSION = 1

@Database(
    entities = [
        WorkEntity::class,
        ChapterEntity::class,
        ChapterSliceEntity::class,
        ProgressEntity::class,
        ReaderBookmark::class,
        ReadingSessionEntity::class,
        GroupEntity::class,
        WorkGroupEntity::class,
        SavedWorkEntity::class,
        FollowedTagEntity::class,
        RecommendGroupEntity::class,
        NoteEntity::class,
        ThoughtEntity::class,
        HighlightSegmentEntity::class,
        DetachedChapterEntity::class,
        TranslationCacheEntity::class,
        TranslationJobEntity::class,
        OnlineCacheEntity::class,
        ChapterImageEntity::class,
        RecommendEventEntity::class,
        RecommendBaselineEntity::class,
        RecommendPreferencesEntity::class,
        RecommendMigrationEntity::class,
        DownloadTaskEntity::class,
        DownloadBatchEntity::class,
        WorkObservationEntity::class,
        WorkContentStateEntity::class,
        WorkUpdateDiffEntity::class,
        ChapterReadVersionEntity::class,
    ],
    version = READER_DATABASE_VERSION,
    exportSchema = true,
)
abstract class ReaderDatabase : RoomDatabase() {
    abstract fun readerBookmarks(): ReaderBookmarkDao

    abstract fun workDao(): WorkDao

    abstract fun chapterSliceDao(): ChapterSliceDao

    abstract fun readingCompletionDao(): ReadingCompletionDao

    abstract fun notesDao(): NotesDao

    abstract fun translationDao(): TranslationDao

    abstract fun downloadDao(): DownloadDao

    abstract fun recommendationDao(): RecommendationDao

    abstract fun readingStatsDao(): ReadingStatsDao

    abstract fun onlineAccountDao(): OnlineAccountDao

    abstract fun libraryGroupDao(): LibraryGroupDao

    abstract fun workUpdateDao(): org.ao3reader.core.data.db.dao.WorkUpdateDao

    companion object {
        fun build(context: Context, cache: org.ao3reader.core.data.epub.CachedWorkStore? = null): ReaderDatabase = Room.databaseBuilder(
            context.applicationContext,
            ReaderDatabase::class.java,
            "ao3-reader.db",
        )
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    if (cache == null) return
                    db.query("SELECT s.workId, s.activeCacheFile FROM work_content_state s JOIN works w ON w.id=s.workId WHERE w.cacheStatus='CACHED' AND s.activeCacheFile IS NOT NULL").use {
                        while (it.moveToNext()) cache.restoreCommitted(it.getLong(0), it.getString(1))
                    }
                }
            })
            .build()
    }
}
