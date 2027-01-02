package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.ChapterSliceEntity

@Dao
interface ChapterSliceDao {
    @Query("SELECT DISTINCT workId FROM chapters ORDER BY workId")
    fun observeWorksWithChapters(): Flow<List<Long>>

    @Query("SELECT * FROM chapter_slices WHERE workId = :workId ORDER BY chapter_order")
    suspend fun rows(workId: Long): List<ChapterSliceEntity>

    @Query("SELECT * FROM chapter_slices WHERE workId = :workId ORDER BY chapter_order")
    fun observeRows(workId: Long): Flow<List<ChapterSliceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun write(rows: List<ChapterSliceEntity>)

    @Query("DELETE FROM chapter_slices WHERE workId = :workId")
    suspend fun clear(workId: Long)

    @Query(
        "DELETE FROM chapter_slices WHERE workId = :workId AND chapter_order NOT IN " +
            "(SELECT chapter_order FROM chapters WHERE workId = :workId)",
    )
    suspend fun prune(workId: Long)
}
