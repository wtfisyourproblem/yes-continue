package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.GroupEntity
import org.ao3reader.core.data.db.GroupOrder
import org.ao3reader.core.data.db.WorkGroupEntity

@Dao
abstract class LibraryGroupDao {
    @Query("SELECT * FROM library_groups ORDER BY pinned DESC, sortOrder ASC, name COLLATE NOCASE, id ASC")
    abstract fun observeGroups(): Flow<List<GroupEntity>>

    /** 一次性读取：拖动落库前判断「置顶块边界」用。 */
    @Query("SELECT * FROM library_groups")
    abstract suspend fun groupsOnce(): List<GroupEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun createGroup(group: GroupEntity): Long

    @Query("UPDATE library_groups SET pinned = :pinned WHERE id = :groupId")
    abstract suspend fun setGroupPinned(groupId: Long, pinned: Boolean)

    @Query("SELECT COALESCE(MIN(sortOrder), 0) FROM library_groups WHERE pinned = 1")
    abstract suspend fun minPinnedGroupOrder(): Int

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM library_groups WHERE pinned = 0")
    abstract suspend fun maxNormalGroupOrder(): Int

    @Query("UPDATE library_groups SET sortOrder = :order WHERE id = :groupId")
    abstract suspend fun setGroupSortOrder(groupId: Long, order: Int)

    /** 拖动排序落库：一次事务内写完所有 `sortOrder`，被拖过分组块边界的那一行顺带改 `pinned`。 */
    @Transaction
    open suspend fun applyGroupOrder(entries: List<GroupOrder>) {
        entries.forEach { setGroupSortOrder(it.id, it.order) }
        entries.filter { it.pinnedChanged }.forEach { setGroupPinned(it.id, it.pinned) }
    }

    @Query("UPDATE library_groups SET name = :name WHERE id = :groupId")
    abstract suspend fun renameGroup(groupId: Long, name: String)

    @Query("DELETE FROM library_groups WHERE id = :groupId")
    abstract suspend fun deleteGroup(groupId: Long)

    @Query("DELETE FROM library_groups WHERE id IN (:groupIds)")
    abstract suspend fun deleteGroups(groupIds: List<Long>)

    @Query("SELECT workId FROM work_groups WHERE groupId = :groupId")
    abstract fun observeWorkIdsInGroup(groupId: Long): Flow<List<Long>>

    @Query("SELECT groupId FROM work_groups WHERE workId = :workId")
    abstract suspend fun groupsForWork(workId: Long): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addWorkToGroup(ref: WorkGroupEntity)

    @Query("DELETE FROM work_groups WHERE workId = :workId AND groupId = :groupId")
    abstract suspend fun removeWorkFromGroup(workId: Long, groupId: Long)
}
