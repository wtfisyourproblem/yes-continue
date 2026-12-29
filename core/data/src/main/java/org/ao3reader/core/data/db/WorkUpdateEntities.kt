package org.ao3reader.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "work_observations",
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class WorkObservationEntity(
    @PrimaryKey val workId: Long,
    val remoteId: String,
    val observedAt: Long,
    val remoteUpdatedDate: String? = null,
    val updatedDateTrusted: Boolean = false,
    val publishedChapters: Int = 0,
    val totalChapters: Int? = null,
    val wordCount: Int = 0,
    val snapshotKey: String,
    val snapshotJson: String,
)

@Entity(
    tableName = "work_content_state",
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class WorkContentStateEntity(
    @PrimaryKey val workId: Long,
    val contentVersion: Long = 0,
    val detailsKey: String = "",
    /** 最近一次成功整本下载对应的快照指纹；未知为 null。 */
    val downloadedBaselineKey: String? = null,
    val downloadedAt: Long? = null,
    val activeCacheFile: String? = null,
    val activeImageVersion: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "1") val remoteAccessible: Boolean = true,
    val updatedAt: Long = 0,
    // 只在正文新增、改稿时推进。撤回未确认的变更后可恢复到已确认版本。
    @androidx.room.ColumnInfo(defaultValue = "0") val readingRevision: Long = 0,
    @androidx.room.ColumnInfo(defaultValue = "-1") val acknowledgedRevision: Long = -1,
    @androidx.room.ColumnInfo(defaultValue = "'{}'") val chapterChanges: String = "{}",
)

@Entity(
    tableName = "work_update_diffs",
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class WorkUpdateDiffEntity(
    @PrimaryKey val workId: Long,
    val localVersion: Long,
    val targetKey: String,
    val confirmKey: String,
    val diffKey: String,
    val diffJson: String,
    val status: String = "PENDING",
    val createdAt: Long,
    val updatedAt: Long,
    @androidx.room.ColumnInfo(defaultValue = "1") val blocksCatchUp: Boolean = true,
)

@Entity(
    tableName = "chapter_read_versions",
    primaryKeys = ["workId", "chapterIdentity"],
    foreignKeys = [
        ForeignKey(
            entity = WorkEntity::class,
            parentColumns = ["id"],
            childColumns = ["workId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ChapterReadVersionEntity(
    val workId: Long,
    val chapterIdentity: String,
    val contentHash: Int,
    val chapterOrder: Int,
    val completed: Boolean = false,
    val readAt: Long,
)
