package org.ao3reader.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.ao3reader.core.data.db.HighlightSegmentEntity
import org.ao3reader.core.model.HighlightPiece
import org.ao3reader.core.model.sameSelection
import org.ao3reader.core.data.db.NoteBookSummaryRow
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.NoteWithThoughts
import org.ao3reader.core.data.db.ThoughtEntity

@Dao
abstract class NotesDao {
    @Query("SELECT * FROM reader_notes WHERE workId = :workId ORDER BY updatedAt DESC")
    abstract fun observeNotes(workId: Long): Flow<List<NoteEntity>>

    @Query("SELECT NOT EXISTS (SELECT 1 FROM work_content_state WHERE workId = :workId AND remoteAccessible = 0)")
    abstract fun observeAccessible(workId: Long): Flow<Boolean>

    /** 阅读页用：划线连同各自的全部感想一次取回，避免每条再查一次。 */
    @Transaction
    @Query("SELECT * FROM reader_notes WHERE workId = :workId ORDER BY updatedAt DESC")
    abstract fun observeNotesWithThoughts(workId: Long): Flow<List<NoteWithThoughts>>

    @Query("SELECT * FROM note_thoughts WHERE noteId = :noteId ORDER BY createdAt ASC, id ASC")
    abstract suspend fun thoughtsOf(noteId: Long): List<ThoughtEntity>

    @Insert
    abstract suspend fun insertThought(thought: ThoughtEntity): Long

    @Query("UPDATE note_thoughts SET text = :text, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun updateThought(
        id: Long,
        text: String,
        updatedAt: Long = org.ao3reader.core.model.currentTimeMillis(),
    )

    @Query("DELETE FROM note_thoughts WHERE id = :id")
    abstract suspend fun deleteThought(id: Long)

    @Query(
        "SELECT * FROM reader_notes WHERE workId = :workId AND chapterIndex IS :chapterIndex " +
            "AND paragraphIndex = :paragraphIndex AND startOffset = :startOffset " +
            "AND endOffset = :endOffset AND quote = :quote AND anchorState = :anchorState " +
            "AND anchorLayer = :anchorLayer AND translationProfile = :translationProfile " +
            "AND IFNULL(translationQuote, '') = IFNULL(:translationQuote, '') " +
            "AND IFNULL(endParagraphIndex, -1) = IFNULL(:endParagraphIndex, -1) " +
            "AND NOT EXISTS (SELECT 1 FROM reader_highlight_segments s WHERE s.noteId = reader_notes.id) LIMIT 1",
    )
    abstract suspend fun findHighlight(
        workId: Long,
        chapterIndex: Int?,
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        endParagraphIndex: Int?,
        quote: String,
        anchorState: String,
        anchorLayer: String = "ORIGINAL",
        translationProfile: String = "",
        translationQuote: String? = null,
    ): NoteEntity?

    @Insert
    abstract suspend fun insertSegments(rows: List<HighlightSegmentEntity>)

    @Transaction
    @Query(
        "SELECT * FROM reader_notes WHERE workId = :workId AND chapterIndex IS :chapterIndex " +
            "AND paragraphIndex = :paragraph AND anchorState = :state AND kind = :kind",
    )
    abstract suspend fun highlightCandidates(
        workId: Long, chapterIndex: Int?, paragraph: Int, state: String, kind: String,
    ): List<NoteWithThoughts>

    /** 按顺序比较完整片段，多个选区可能具有相同的原文起止位置。 */
    @Transaction
    open suspend fun savePieces(note: NoteEntity, pieces: List<HighlightPiece>, thought: String?): Long {
        require(pieces.isNotEmpty())
        val candidates = highlightCandidates(
            note.workId, note.chapterIndex, requireNotNull(note.paragraphIndex), note.anchorState, note.kind,
        )
        val existing = candidates.firstOrNull { row ->
            row.note.startOffset != -1 && row.segments.sortedBy { it.sequence }.map { it.piece }.sameSelection(pieces)
        }
        val id = existing?.note?.id ?: saveNote(note).also { newId ->
            insertSegments(pieces.mapIndexed { i, piece -> HighlightSegmentEntity(newId, i, piece) })
        }
        if (!thought.isNullOrBlank()) insertThought(ThoughtEntity(noteId = id, text = thought.trim()))
        return id
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveNote(note: NoteEntity): Long

    @Query("DELETE FROM reader_notes WHERE id = :id")
    abstract suspend fun deleteNote(id: Long)

    @Query("UPDATE reader_notes SET text = :text, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun updateNoteText(id: Long, text: String, updatedAt: Long = org.ao3reader.core.model.currentTimeMillis())

    @Query("SELECT * FROM reader_notes WHERE workId = :workId AND chapterIndex = :chapterIndex")
    abstract suspend fun notesForChapter(workId: Long, chapterIndex: Int): List<NoteEntity>

    /** 章节序号迁移：一次取出整本书的锚点，事务里按 id 改挂，避免链式 UPDATE 互相覆盖。 */
    @Query("SELECT * FROM reader_notes WHERE workId = :workId")
    abstract suspend fun notesForWork(workId: Long): List<NoteEntity>

    @Query(
        """
        SELECT COUNT(*) FROM reader_notes n
        LEFT JOIN note_thoughts t ON t.noteId = n.id
        WHERE n.workId = :workId AND n.chapterIndex IN (:indexes)
        """,
    )
    abstract suspend fun countChapterNotes(workId: Long, indexes: List<Int>): Int

    @Query(
        """
        SELECT n.workId AS workId, w.title AS title, w.author AS author,
               SUM(CASE WHEN t.cnt IS NULL OR t.cnt = 0 THEN 1 ELSE t.cnt END) AS noteCount,
               COUNT(DISTINCT n.chapterIndex) AS chapterCount,
               MAX(COALESCE(t.maxUpdated, n.updatedAt)) AS lastEditedAt
        FROM reader_notes n
        INNER JOIN works w ON w.id = n.workId
        LEFT JOIN (
            SELECT noteId, COUNT(*) AS cnt, MAX(updatedAt) AS maxUpdated
            FROM note_thoughts
            GROUP BY noteId
        ) t ON t.noteId = n.id
        GROUP BY n.workId
        ORDER BY lastEditedAt DESC
        """,
    )
    abstract fun observeNoteBookSummaries(): Flow<List<NoteBookSummaryRow>>

    /** 为兼容 SQLite 的 999 个绑定变量上限，调用方按每批 500 个 workIds 查询。 */
    @Query(
        "SELECT * FROM reader_notes WHERE workId IN (:workIds) " +
            "ORDER BY workId, chapterIndex, paragraphIndex, startOffset",
    )
    abstract suspend fun notesForWorks(workIds: List<Long>): List<NoteEntity>

    @Transaction
    @Query(
        "SELECT * FROM reader_notes WHERE workId IN (:workIds) " +
            "ORDER BY workId, chapterIndex, paragraphIndex, startOffset",
    )
    abstract suspend fun notesWithThoughtsForWorks(workIds: List<Long>): List<NoteWithThoughts>

    /** 按 SQLite 的绑定变量上限分批删除。 */
    @Query("DELETE FROM reader_notes WHERE id IN (:ids)")
    abstract suspend fun deleteNotes(ids: List<Long>): Int

    @Query("DELETE FROM note_thoughts WHERE id IN (:ids)")
    abstract suspend fun deleteThoughts(ids: List<Long>): Int
}
