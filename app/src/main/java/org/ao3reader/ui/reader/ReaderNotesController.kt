package org.ao3reader.ui.reader

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.NoteCenterRepository
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.NoteExport
import org.ao3reader.core.model.buildNoteExport
import org.ao3reader.core.model.onlyIds
import org.ao3reader.core.model.sameSelection

internal class ReaderNotesController(
    private val workId: Long,
    private val library: LibraryRepository,
    private val notes: NoteCenterRepository,
    private val coroutineScope: CoroutineScope,
    private val state: () -> ReaderUiState,
) {
    private fun ReaderUiState.noteSource(): LibraryRepository.NoteSource? {
        val version = readingVersion ?: return null
        val chapter = chapters.getOrNull(currentChapter) ?: return null
        return LibraryRepository.NoteSource(version, chapter)
    }

    fun addNote(text: String) {
        if (text.isBlank()) return
        val snapshot = state()
        coroutineScope.launch(Dispatchers.IO) {
            library.saveNote(workId, snapshot.currentChapter, text, snapshot.noteSource())
        }
    }

    fun saveHighlight(selection: ReaderSelection, note: String? = null) {
        saveSelection(selection, note) {}
    }

    private fun storedHighlight(selection: ReaderSelection, snapshot: ReaderUiState): StoredHighlight? {
        val chapter = snapshot.chapters.getOrNull(snapshot.currentChapter) ?: return null
        if (selection.segments.any { segment ->
                val key = segment.translationKey
                key.isNotEmpty() && (key.substringBefore(':').toIntOrNull() != chapter.index ||
                    contentKeyParagraph(key) != segment.paragraphIndex)
            }
        ) return null
        return toStoredHighlight(selection, chapter.paragraphs)
    }

    private suspend fun persist(snapshot: ReaderUiState, stored: StoredHighlight, note: String?) =
        library.saveHighlight(
            workId, snapshot.currentChapter, stored.paragraphIndex, stored.startOffset, stored.endOffset,
            stored.quote, note, stored.endParagraphIndex, snapshot.noteSource(), stored.anchorLayer.stored,
            stored.translationProfile, stored.translationQuote, stored.translationStartOffset,
            stored.translationEndOffset, stored.translationKey, stored.pieces,
        )

    fun saveHighlight(
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        quote: String,
        note: String? = null,
        endParagraphIndex: Int? = null,
        anchorLayer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        translationProfile: String = "",
        translationQuote: String? = null,
        translationStartOffset: Int? = null,
        translationEndOffset: Int? = null,
        translationKey: String = "",
    ) {
        val multiParagraph = endParagraphIndex != null && endParagraphIndex > paragraphIndex
        if (quote.isBlank() || endOffset <= 0) return
        if (!multiParagraph && endOffset <= startOffset) return
        val snapshot = state()
        val chapter = snapshot.currentChapter
        coroutineScope.launch(Dispatchers.IO) {
            library.saveHighlight(
                workId = workId,
                chapterIndex = chapter,
                source = snapshot.noteSource(),
                paragraphIndex = paragraphIndex,
                startOffset = startOffset,
                endOffset = endOffset,
                quote = quote,
                note = note,
                endParagraphIndex = endParagraphIndex,
                anchorLayer = anchorLayer.stored,
                translationProfile = translationProfile,
                translationQuote = translationQuote,
                translationStartOffset = translationStartOffset,
                translationEndOffset = translationEndOffset,
                translationKey = translationKey,
            )
        }
    }

    fun ensureHighlight(selection: ReaderSelection, onReady: (Long) -> Unit) {
        val snapshot = state()
        val stored = storedHighlight(selection, snapshot) ?: return
        coroutineScope.launch(Dispatchers.IO) {
            val id = persist(snapshot, stored, null)
            withContext(Dispatchers.Main) { onReady(id) }
        }
    }

    fun addThought(noteId: Long, text: String) {
        coroutineScope.launch(Dispatchers.IO) { library.addThought(noteId, text) }
    }

    fun updateThought(thoughtId: Long, text: String) {
        coroutineScope.launch(Dispatchers.IO) { library.updateThought(thoughtId, text) }
    }

    fun deleteThought(thoughtId: Long) {
        coroutineScope.launch(Dispatchers.IO) { library.deleteThought(thoughtId) }
    }

    fun updateNoteText(noteId: Long, text: String) {
        coroutineScope.launch(Dispatchers.IO) { library.updateNoteText(noteId, text) }
    }

    fun exportSelected(ids: Set<Long>, onReady: (NoteExport?) -> Unit) {
        if (ids.isEmpty()) {
            onReady(null)
            return
        }
        coroutineScope.launch {
            val export = runCatching {
                notes.exportBooks(listOf(workId))
                    .map { it.copy(notes = it.notes.onlyIds(ids)) }
                    .filter { !it.notes.isEmpty }
                    .let(::buildNoteExport)
            }.getOrNull()
            withContext(Dispatchers.Main) { onReady(export) }
        }
    }

    fun writeExport(context: Context, uri: Uri, export: NoteExport, onDone: (Boolean) -> Unit) {
        coroutineScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.buffered()?.use { stream ->
                        stream.write(export.content.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开目标文件")
                }.onFailure {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }.isSuccess
            }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun existingHighlightFor(selection: ReaderSelection): Long? {
        val snapshot = state()
        val pieces = selection.pieces()
        return snapshot.notes.firstOrNull { note ->
            note.chapterIndex == snapshot.currentChapter && note.isHighlight && !note.jumpDisabled &&
                note.paragraphIndex == selection.startParagraph && note.pieces.sameSelection(pieces)
        }?.id
    }

    /** Snapshot the selection before IO; only close its UI once the write succeeds. */
    fun saveSelection(selection: ReaderSelection, note: String? = null, complete: (Result<Unit>) -> Unit) {
        val snapshot = state()
        coroutineScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val stored = checkNotNull(storedHighlight(selection, snapshot)) { "选区所属正文已变化" }
                    persist(snapshot, stored, note)
                }
                Unit
            }
            result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
            complete(result)
        }
    }

    fun deleteSelectionHighlight(id: Long, complete: (Result<Unit>) -> Unit) {
        coroutineScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { library.deleteNote(id) }; Unit }
            result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
            complete(result)
        }
    }

    fun deleteNote(noteId: Long) {
        coroutineScope.launch(Dispatchers.IO) { library.deleteNote(noteId) }
    }

    fun deleteSelected(lineIds: Set<Long>) {
        if (lineIds.isEmpty()) return
        coroutineScope.launch(Dispatchers.IO) {
            val noteIds = lineIds.filter { it < 0 }.map { -it }
            val thoughtIds = lineIds.filter { it >= 0 }
            library.deleteNotes(noteIds)
            library.deleteThoughts(thoughtIds)
        }
    }
}
