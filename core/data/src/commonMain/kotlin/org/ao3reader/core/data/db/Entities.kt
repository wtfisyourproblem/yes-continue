package org.ao3reader.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "works",
    // remoteId 唯一：影子行（未上架但已落库）让「同一作品同时插入两行」从理论问题变成 真会发生的竞态（快速重复进详情页 / 搜索层与推荐页同时打开）。
    indices = [Index(value = ["remoteId"], unique = true)],
)
data class WorkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val remoteId: String? = null,
    val sourceType: String = "LOCAL",
    val title: String,
    val author: String,
    val rating: String = "",
    val warningsJson: String = "[]",
    val category: String = "",
    val fandomsJson: String = "[]",
    val relationshipsJson: String = "[]",
    val charactersJson: String = "[]",
    val additionalTagsJson: String = "[]",
    @ColumnInfo(defaultValue = "'[]'") val uncategorizedTagsJson: String = "[]",
    val language: String = "",
    val wordCount: Int = 0,
    val publishedChapters: Int? = null,
    val chapterCount: Int? = null,
    val completion: String = "UNKNOWN",
    val summary: String = "",
    @ColumnInfo(defaultValue = "''") val summaryLinksData: String = "",
    val sourceName: String = "",
    val sourceUrl: String? = null,
    val publishedAt: String? = null,
    val remoteUpdatedAt: String? = null,
    val kudos: Int? = null,
    val hits: Int? = null,
    @ColumnInfo(defaultValue = "0") val kudosGiven: Boolean = false,
    @ColumnInfo(defaultValue = "0") val markedForLater: Boolean = false,
    @ColumnInfo(defaultValue = "0") val subscribed: Boolean = false,
    val cachedAt: Long? = null,
    val cacheStatus: String = "NONE",
    @ColumnInfo(defaultValue = "0") val cacheChapters: Int = 0,
    @ColumnInfo(defaultValue = "0") val cacheWords: Int = 0,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val lastReadAt: Long? = null,
    /** 读到末尾并被确认的时间；null = 未读完。 */
    val finishedAt: Long? = null,
    val finishedTotal: Int? = null,
    val finishedCompleted: Boolean? = null,
    /** 上架状态：1 = 在书库；0 = 已落库但未上架。 */
    @ColumnInfo(defaultValue = "1") val shelfState: Int = 1,
)

@Entity(
    tableName = "chapters",
    primaryKeys = ["workId", "chapter_order"],
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workId")],
)
data class ChapterEntity(
    val workId: Long,
    @ColumnInfo(name = "chapter_order") val orderIndex: Int,
    val title: String,
    val body: String,
    val notes: String = "",
    val endNotes: String = "",
    @ColumnInfo(defaultValue = "''") val afterword: String = "",
    val remoteChapterId: String? = null,
    @ColumnInfo(defaultValue = "''") val formattingData: String = "",
    @ColumnInfo(defaultValue = "''") val audioData: String = "",
    @ColumnInfo(defaultValue = "''") val remoteVersion: String = "",
    val chapterSummary: String? = null,
)

@Entity(
    tableName = "chapter_slices",
    primaryKeys = ["workId", "chapter_order"],
    foreignKeys = [
        ForeignKey(
            entity = ChapterEntity::class,
            parentColumns = ["workId", "chapter_order"],
            childColumns = ["workId", "chapter_order"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workId")],
)
data class ChapterSliceEntity(
    val workId: Long,
    @ColumnInfo(name = "chapter_order") val orderIndex: Int,
    val sliceCount: Int,
    val ruleVersion: Int,
    /** 章节领域对象的 hashCode，用于校验分片索引是否仍有效。 */
    val contentVersion: Int,
    /** 每片入口：`段落:偏移;段落:偏移;...`（原文坐标，UTF-16 偏移）。 */
    val sliceStarts: String,
)

@Entity(
    tableName = "chapter_images",
    primaryKeys = ["workId", "chapter_order", "ord"],
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workId")],
)
data class ChapterImageEntity(
    val workId: Long,
    @ColumnInfo(name = "chapter_order") val chapterOrder: Int,
    val ord: Int,
    val sourceUrl: String,
    val localPath: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val alt: String = "",
    val status: String = "OK",
)

@Entity(
    tableName = "reading_progress",
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ProgressEntity(
    @PrimaryKey val workId: Long,
    val chapterIndex: Int,
    val paragraphIndex: Int = 0,
    val scrollOffset: Int = 0,
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    /** 续读位置绑定的稳定章节身份（远端章节 id）；旧数据 / 本地书为 null。 */
    val remoteChapterId: String? = null,
    @ColumnInfo(defaultValue = "0") val contentHash: Int = 0,
    @ColumnInfo(defaultValue = "0") val workVersion: Long = 0,
)

/** 有效阅读时长：一行 = 一本书在某一天累计读了多少秒。 */
@Entity(
    tableName = "reading_sessions",
    indices = [Index(value = ["workId", "day"], unique = true)],
)
data class ReadingSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workId: Long,
    val day: String,
    val seconds: Int,
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val titleSnapshot: String,
    val authorSnapshot: String,
)

@Entity(tableName = "library_groups")
data class GroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val pinned: Boolean = false,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    /** 手工排序位置：同一个 `pinned` 块内升序（置顶块、普通块各自从 0 开始）。 */
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0,
)

@Entity(
    tableName = "work_groups",
    primaryKeys = ["workId", "groupId"],
    foreignKeys = [
        ForeignKey(entity = WorkEntity::class, parentColumns = ["id"], childColumns = ["workId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = GroupEntity::class, parentColumns = ["id"], childColumns = ["groupId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("groupId")],
)
data class WorkGroupEntity(val workId: Long, val groupId: Long)

@Entity(
    tableName = "ao3_saved_works",
    primaryKeys = ["remoteId", "collection", "accountKey"],
)
data class SavedWorkEntity(
    val remoteId: String,
    val collection: String,
    val title: String,
    val author: String,
    val summary: String = "",
    val updated: String = "",
    val wordCount: Int = 0,
    val kudos: Int? = null,
    val hits: Int? = null,
    val chapters: String = "",
    val language: String = "",
    val rating: String = "",
    val category: String = "",
    val warningsJson: String = "[]",
    val fandomsJson: String = "[]",
    val relationshipsJson: String = "[]",
    val charactersJson: String = "[]",
    val additionalTagsJson: String = "[]",
    val url: String = "",
    val newChapters: Boolean = false,
    val lastSeenWords: Int = 0,
    val syncedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val verifiedUpdated: String = "",
    @ColumnInfo(defaultValue = "0") val pendingCheck: Boolean = false,
    /** 站点 + 规范化用户名；空串仅用于未迁移的开发数据，不能展示给已登录账号。 */
    @ColumnInfo(defaultValue = "''") val accountKey: String = "",
)

@Entity(tableName = "ao3_followed_tags", primaryKeys = ["tagType", "tagName"])
data class FollowedTagEntity(
    val tagType: String,
    val tagName: String,
    val addedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val pinned: Boolean = false,
)

/** 推荐条件组：一行 = 一整份 SearchQuery（JSON），可带自定义名字。 */
@Entity(tableName = "recommend_groups")
data class RecommendGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val queryJson: String = "{}",
    val pinned: Boolean = false,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(
    tableName = "reader_notes",
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workId", "chapterIndex")],
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workId: Long,
    val chapterIndex: Int? = null,
    val text: String,
    @ColumnInfo(defaultValue = "'NOTE'") val kind: String = "NOTE",
    val paragraphIndex: Int? = null,
    /** 相对该段 `trim()` 后原文的起始偏移；-1 表示原文已变更、锚点失效。 */
    val startOffset: Int? = null,
    val endParagraphIndex: Int? = null,
    /** 相对结束段`trim()` 后原文的结束偏移（半开区间）。 */
    val endOffset: Int? = null,
    val quote: String? = null,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val anchorState: String = "",
    @ColumnInfo(defaultValue = "'ORIGINAL'") val anchorLayer: String = "ORIGINAL",
    @ColumnInfo(defaultValue = "''") val translationProfile: String = "",
    /** 译文引文快照；原文划线为 null。 */
    val translationQuote: String? = null,
    /** 译文主锚点起始偏移（相对该段译文 trim 后）。 */
    val translationStartOffset: Int? = null,
    /** 译文主锚点结束偏移（相对该段译文 trim 后，半开区间）。 */
    val translationEndOffset: Int? = null,
    @ColumnInfo(defaultValue = "''") val translationKey: String = "",
    val originChapterIndex: Int? = null,
    @ColumnInfo(defaultValue = "''") val originChapterTitle: String = "",
    @ColumnInfo(defaultValue = "''") val originChapterId: String = "",
    @ColumnInfo(defaultValue = "0") val originVersion: Long = 0,
)

@Entity(
    tableName = "note_thoughts",
    foreignKeys = [
        ForeignKey(
            entity = NoteEntity::class,
            parentColumns = ["id"],
            childColumns = ["noteId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("noteId")],
)
data class ThoughtEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: Long,
    val text: String,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(
    tableName = "reader_highlight_segments",
    primaryKeys = ["noteId", "sequence"],
    foreignKeys = [ForeignKey(
        entity = NoteEntity::class, parentColumns = ["id"], childColumns = ["noteId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class HighlightSegmentEntity(
    val noteId: Long,
    val sequence: Int,
    @Embedded val piece: org.ao3reader.core.model.HighlightPiece,
)

/** 读一条笔记时连同它的全部感想一起取回，避免每条再查一次。 */
data class NoteWithThoughts(
    @Embedded val note: NoteEntity,
    @Relation(parentColumn = "id", entityColumn = "noteId")
    val thoughts: List<ThoughtEntity>,
    @Relation(parentColumn = "id", entityColumn = "noteId")
    val segments: List<HighlightSegmentEntity> = emptyList(),
)

@Entity(
    tableName = "detached_chapters",
    primaryKeys = ["workId", "detachedIndex"],
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workId")],
)
data class DetachedChapterEntity(
    val workId: Long,
    val detachedIndex: Int,
    val title: String,
    val remoteChapterId: String? = null,
    val originalOrder: Int,
    val detachedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val body: String = "",
    @ColumnInfo(defaultValue = "''") val notes: String = "",
    @ColumnInfo(defaultValue = "''") val endNotes: String = "",
    @ColumnInfo(defaultValue = "''") val afterword: String = "",
    @ColumnInfo(defaultValue = "''") val formattingData: String = "",
    @ColumnInfo(defaultValue = "''") val audioData: String = "",
    val chapterSummary: String? = null,
    @ColumnInfo(defaultValue = "0") val jumpDisabled: Boolean = false,
    @ColumnInfo(defaultValue = "0") val retainedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val contentHash: Int = 0,
    val sourceCacheFile: String? = null,
)

data class DetachedChapterTitleRow(
    val detachedIndex: Int,
    val title: String,
)

@Entity(
    tableName = "translation_cache",
    primaryKeys = ["workId", "chapterIndex", "paragraphIndex", "fieldType", "provider", "sourceLang", "targetLang", "sourceHash"],
)
data class TranslationCacheEntity(
    val workId: Long,
    val chapterIndex: Int,
    val paragraphIndex: Int,
    val fieldType: String,
    val provider: String,
    val sourceLang: String,
    val targetLang: String,
    val sourceHash: String,
    val translatedText: String,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(tableName = "online_cache")
data class OnlineCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payload: String,
    val fetchedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(tableName = "translation_jobs")
data class TranslationJobEntity(
    @PrimaryKey val workId: Long,
    val title: String,
    val status: String,
    val provider: String,
    val sourceLang: String,
    val targetLang: String,
    val aiModel: String,
    val aiBaseUrl: String,
    val aiTemperature: Float,
    val totalChapters: Int,
    val completedChapters: String = "",
    val failedChapters: String = "",
    val lastError: String? = null,
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(
    tableName = "recommend_events",
    indices = [Index("kind", "createdAt"), Index("remoteId")],
)
data class RecommendEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val remoteId: String = "",
    val author: String = "",
    val language: String = "",
    val fandomsJson: String = "[]",
    val relationshipsJson: String = "[]",
    val charactersJson: String = "[]",
    val additionalTagsJson: String = "[]",
    /** 曝光时的推荐原因；搜索事件里是条件摘要。 */
    val note: String = "",
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(
    tableName = "recommend_baseline",
    foreignKeys = [ForeignKey(
        entity = WorkEntity::class, parentColumns = ["id"], childColumns = ["workId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class RecommendBaselineEntity(
    @PrimaryKey val workId: Long,
    val shelved: Boolean,
    val kudos: Boolean,
    val later: Boolean,
    val readAt: Long?,
    val finishedAt: Long?,
)

/** 推荐设置：单行表（id 恒为 1）。v2 起存严格作品信息与兴趣组 JSON。 */
@Entity(tableName = "recommend_preferences")
data class RecommendPreferencesEntity(
    @PrimaryKey val id: Int = 1,
    val includeJson: String = "[]",
    val excludeJson: String = "[]",
    /** 设置模型版本：1 = 旧扁平偏好，2 = 作品信息 + 兴趣组。 */
    val version: Int = 1,
    val workInfoJson: String = "{}",
    val groupsJson: String = "[]",
    val profileEnabled: Boolean = true,
    val updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)

@Entity(tableName = "recommend_migration_log")
data class RecommendMigrationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val legacyGroupsJson: String,
    val includeJson: String,
    val excludeJson: String,
    val notes: String = "",
    val createdAt: Long = org.ao3reader.core.model.currentTimeMillis(),
)
