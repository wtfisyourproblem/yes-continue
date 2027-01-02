package org.ao3reader.core.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.toDomain
import org.ao3reader.core.model.ChapterNotes
import org.ao3reader.core.model.NoteBookSummary
import org.ao3reader.core.model.NoteMarkdown
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.toChapterNotes
import org.ao3reader.core.model.toLines

class NoteCenterRepository(
    private val workDao: WorkDao,
    private val notesDao: NotesDao,
    private val library: LibraryRepository,
) {
    suspend fun retainedChapter(workId: Long, detachedIndex: Int): org.ao3reader.core.model.RetainedChapter? {
        if (library.isRemoteInaccessible(workId)) return null
        val chapter = library.retainedChapter(workId, detachedIndex) ?: return null
        return chapter.takeIf { it.readable }
    }

    val books: Flow<List<NoteBookSummary>> = notesDao.observeNoteBookSummaries().map { rows ->
        rows.map {
            NoteBookSummary(
                workId = it.workId,
                title = it.title,
                author = it.author,
                noteCount = it.noteCount,
                chapterCount = it.chapterCount,
                lastEditedAt = it.lastEditedAt,
            )
        }
    }

    fun chapterNotes(workId: Long): Flow<ChapterNotes> = flow {
        emitAll(
            library.notes(workId).map { notes ->
                val titles = chapterTitles(workId)
                notes.toChapterNotes { index -> titles[index] ?: "第 ${index + 1} 章" }
            },
        )
    }

    suspend fun exportBooks(workIds: List<Long>): List<NoteMarkdown.Book> = withContext(Dispatchers.IO) {
        if (workIds.isEmpty()) return@withContext emptyList()
        val byWork = workIds.chunked(SQL_BIND_LIMIT)
            .flatMap { notesDao.notesWithThoughtsForWorks(it) }
            .groupBy { it.note.workId }

        workIds.mapNotNull { workId ->
            val rows = byWork[workId] ?: return@mapNotNull null
            val work = library.work(workId) ?: return@mapNotNull null
            val titles = chapterTitles(workId)
            NoteMarkdown.Book(
                title = work.title,
                author = work.author,
                link = work.remoteId
                    ?.takeIf { it.isNotBlank() }
                    ?.let { org.ao3reader.core.data.online.SiteEndpoint.url("/works/$it") },
                notes = rows.flatMap { row -> row.toDomain().exportLines() }
                    .toChapterNotes { index -> titles[index] ?: "第 ${index + 1} 章" },
            )
        }
    }

    private fun ReaderNote.exportLines(): List<ReaderNote> {
        val base = this
        return base.toLines().map { line ->
            val thought = line.thought
            if (thought == null) base.copy(id = -base.id) else base.copy(id = thought.id, text = thought.text)
        }
    }

    suspend fun deleteNotes(ids: List<Long>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        var removed = 0
        ids.chunked(SQL_BIND_LIMIT).forEach { removed += notesDao.deleteNotes(it) }
        removed
    }

    suspend fun deleteThoughts(ids: List<Long>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        var removed = 0
        ids.chunked(SQL_BIND_LIMIT).forEach { removed += notesDao.deleteThoughts(it) }
        removed
    }

    suspend fun deleteBooks(workIds: List<Long>): Int = withContext(Dispatchers.IO) {
        if (workIds.isEmpty()) return@withContext 0
        var removed = 0
        workIds.chunked(SQL_BIND_LIMIT).forEach { removed += workDao.deleteNotesForWorks(it) }
        removed
    }

    private suspend fun chapterTitles(workId: Long): Map<Int, String> {
        val active = library.chapterListLite(workId).mapIndexed { position, chapter ->
            position to chapter.title.ifBlank { "第 ${position + 1} 章" }
        }
        return active.toMap() + library.detachedChapterTitles(workId)
    }

    private companion object {
        const val SQL_BIND_LIMIT = 500
    }
}
