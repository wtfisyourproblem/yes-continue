package org.ao3reader.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "reader_bookmarks",
    primaryKeys = ["workId", "chapterKey", "paragraph", "offset"],
    foreignKeys = [ForeignKey(
        entity = WorkEntity::class, parentColumns = ["id"], childColumns = ["workId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class ReaderBookmark(
    val workId: Long,
    val chapterKey: String,
    val chapterTitle: String,
    val paragraph: Int,
    val offset: Int,
    val excerpt: String,
    val createdAt: Long,
)

@Dao
interface ReaderBookmarkDao {
    @Query("SELECT * FROM reader_bookmarks WHERE workId = :workId ORDER BY paragraph, `offset`")
    fun observe(workId: Long): Flow<List<ReaderBookmark>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(bookmark: ReaderBookmark): Long

    @Delete
    suspend fun remove(bookmark: ReaderBookmark): Int
}
