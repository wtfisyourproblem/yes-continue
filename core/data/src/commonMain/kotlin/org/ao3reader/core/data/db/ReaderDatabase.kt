package org.ao3reader.core.data.db

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.SQLiteConnection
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
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.createReaderDatabaseBuilder

internal const val READER_DATABASE_VERSION = 1

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object ReaderDatabaseConstructor : RoomDatabaseConstructor<ReaderDatabase> {
    override fun initialize(): ReaderDatabase
}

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
@ConstructedBy(ReaderDatabaseConstructor::class)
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
        fun build(
            context: PlatformContext,
            cache: org.ao3reader.core.data.epub.CachedWorkStore? = null,
        ): ReaderDatabase = createReaderDatabaseBuilder(context)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(connection: SQLiteConnection) {
                    if (cache == null) return
                    val stmt = connection.prepare(
                        "SELECT s.workId, s.activeCacheFile FROM work_content_state s JOIN works w ON w.id=s.workId WHERE w.cacheStatus='CACHED' AND s.activeCacheFile IS NOT NULL",
                    )
                    try {
                        while (stmt.step()) {
                            cache.restoreCommitted(stmt.getLong(0), stmt.getText(1))
                        }
                    } finally {
                        stmt.close()
                    }
                }
            })
            .build()
    }
}
