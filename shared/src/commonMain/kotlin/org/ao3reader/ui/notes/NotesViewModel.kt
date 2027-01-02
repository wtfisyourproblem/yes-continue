package org.ao3reader.ui.notes

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.platform.ExportOutcome
import org.ao3reader.platform.shareOrExportTextFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.repository.NoteCenterRepository
import org.ao3reader.core.model.ChapterNotes
import org.ao3reader.core.model.NoteBookSummary
import org.ao3reader.core.model.NoteFilter
import org.ao3reader.core.model.NoteMarkdown
import org.ao3reader.core.model.buildNoteExport
import org.ao3reader.core.model.onlyIds

data class PendingExport(val fileName: String, val content: String)

data class DeleteRequest(
    val workIds: List<Long>,
    val noteIds: List<Long>,
    val noteCount: Int,
    val bookCount: Int,
)

data class NotesUiState(
    val selectionMode: Boolean = false,
    val selectedBooks: Set<Long> = emptySet(),
    val selectedNotes: Set<Long> = emptySet(),
    val filter: NoteFilter = NoteFilter.All,
    /** null = 停在第一级（书籍列表）。 */
    val openBookId: Long? = null,
    val deleteRequest: DeleteRequest? = null,
    val exporting: Boolean = false,
    val message: String? = null,
)

class NotesViewModel(private val notes: NoteCenterRepository) : ViewModel() {

    val books: StateFlow<List<NoteBookSummary>> = notes.books
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(NotesUiState())
    val state: StateFlow<NotesUiState> = _state

    @OptIn(ExperimentalCoroutinesApi::class)
    val chapterNotes: StateFlow<ChapterNotes> = _state
        .map { it.openBookId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(EMPTY_NOTES) else notes.chapterNotes(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EMPTY_NOTES)

    private val _pendingExport = MutableStateFlow<PendingExport?>(null)
    val pendingExport: StateFlow<PendingExport?> = _pendingExport

    private val _retainedPreview = MutableStateFlow<org.ao3reader.core.model.RetainedChapter?>(null)
    val retainedPreview: StateFlow<org.ao3reader.core.model.RetainedChapter?> = _retainedPreview

    fun openRetainedChapter(workId: Long, detachedIndex: Int) {
        viewModelScope.launch {
            val chapter = runCatching { notes.retainedChapter(workId, detachedIndex) }.getOrNull()
            if (chapter != null && chapter.readable) {
                _retainedPreview.value = chapter
            } else {
                _state.update { it.copy(message = "本地保留章正文未保留或已删除，无法跳转。") }
            }
        }
    }

    fun closeRetainedPreview() {
        _retainedPreview.value = null
    }

    fun openBook(workId: Long) {
        _state.update {
            it.copy(
                openBookId = workId,
                selectionMode = false,
                selectedNotes = emptySet(),
                filter = NoteFilter.All,
            )
        }
    }

    fun closeBook() {
        _state.update {
            it.copy(openBookId = null, selectionMode = false, selectedNotes = emptySet())
        }
    }

    fun setFilter(filter: NoteFilter) = _state.update { it.copy(filter = filter) }

    fun enterSelection(seedBook: Long? = null) {
        _state.update {
            it.copy(
                selectionMode = true,
                selectedBooks = seedBook?.let { id -> setOf(id) } ?: emptySet(),
            )
        }
    }

    fun exitSelection() {
        _state.update {
            it.copy(selectionMode = false, selectedBooks = emptySet(), selectedNotes = emptySet())
        }
    }

    fun toggleBook(workId: Long) {
        _state.update {
            val next = if (workId in it.selectedBooks) {
                it.selectedBooks - workId
            } else {
                it.selectedBooks + workId
            }
            it.copy(selectedBooks = next)
        }
    }

    fun toggleNote(noteId: Long) {
        _state.update {
            val next = if (noteId in it.selectedNotes) {
                it.selectedNotes - noteId
            } else {
                it.selectedNotes + noteId
            }
            it.copy(selectedNotes = next)
        }
    }

    fun toggleChapter(noteIds: List<Long>) {
        if (noteIds.isEmpty()) return
        _state.update {
            val ids = noteIds.toSet()
            val allSelected = ids.all { id -> id in it.selectedNotes }
            it.copy(selectedNotes = if (allSelected) it.selectedNotes - ids else it.selectedNotes + ids)
        }
    }

    fun selectAllBooks(allIds: List<Long>) {
        _state.update {
            val allSelected = allIds.isNotEmpty() && it.selectedBooks.size == allIds.size
            it.copy(selectedBooks = if (allSelected) emptySet() else allIds.toSet())
        }
    }

    fun selectAllNotes(visibleIds: List<Long>) {
        _state.update {
            val ids = visibleIds.toSet()
            val allSelected = ids.isNotEmpty() && ids.all { id -> id in it.selectedNotes }
            it.copy(selectedNotes = if (allSelected) it.selectedNotes - ids else it.selectedNotes + ids)
        }
    }

    fun requestDeleteBooks() {
        val selected = _state.value.selectedBooks
        if (selected.isEmpty()) return
        val count = books.value.filter { it.workId in selected }.sumOf { it.noteCount }
        _state.update {
            it.copy(
                deleteRequest = DeleteRequest(
                    workIds = selected.toList(),
                    noteIds = emptyList(),
                    noteCount = count,
                    bookCount = selected.size,
                ),
            )
        }
    }

    fun requestDeleteNotes() {
        val selected = _state.value.selectedNotes
        if (selected.isEmpty()) return
        _state.update {
            it.copy(
                deleteRequest = DeleteRequest(
                    workIds = emptyList(),
                    noteIds = selected.toList(),
                    noteCount = selected.size,
                    bookCount = 0,
                ),
            )
        }
    }

    fun cancelDelete() = _state.update { it.copy(deleteRequest = null) }

    fun deleteOne(lineId: Long) {
        viewModelScope.launch {
            val removed = runCatching {
                if (lineId < 0) notes.deleteNotes(listOf(-lineId)) else notes.deleteThoughts(listOf(lineId))
            }.getOrDefault(0)
            _state.update {
                it.copy(message = if (removed > 0) "已删除 1 条" else "删除失败")
            }
        }
    }

    fun confirmDelete() {
        val request = _state.value.deleteRequest ?: return
        _state.update { it.copy(deleteRequest = null, exporting = true) }
        viewModelScope.launch {
            val removed = runCatching {
                if (request.workIds.isNotEmpty()) {
                    notes.deleteBooks(request.workIds)
                } else {
                    // 行 id 混着两种：负数 = 裸划线，正数 = 感想。各走各的批量删除。
                    val noteIds = request.noteIds.filter { it < 0 }.map { -it }
                    val thoughtIds = request.noteIds.filter { it >= 0 }
                    notes.deleteNotes(noteIds) + notes.deleteThoughts(thoughtIds)
                }
            }.getOrDefault(0)
            _state.update {
                it.copy(
                    exporting = false,
                    selectionMode = false,
                    selectedBooks = emptySet(),
                    selectedNotes = emptySet(),
                    message = if (removed > 0) "已删除 $removed 条笔记" else "没有删掉任何笔记",
                )
            }
        }
    }

    fun exportBooks(workIds: List<Long>) {
        if (workIds.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(exporting = true) }
            val books = runCatching { notes.exportBooks(workIds) }.getOrDefault(emptyList())
            publish(books)
            _state.update { it.copy(exporting = false) }
        }
    }

    fun exportNotes(workId: Long, ids: Set<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(exporting = true) }
            val books = runCatching { notes.exportBooks(listOf(workId)) }
                .getOrDefault(emptyList())
                .map { it.copy(notes = it.notes.onlyIds(ids)) }
                .filter { !it.notes.isEmpty }
            publish(books)
            _state.update { it.copy(exporting = false) }
        }
    }

    fun cancelExport() {
        _pendingExport.value = null
    }

    fun writeExport(context: PlatformContext) {
        val pending = _pendingExport.value ?: return
        _pendingExport.value = null
        runCatching {
            shareOrExportTextFile(
                context = context,
                fileName = pending.fileName,
                content = pending.content,
                mimeType = "text/markdown",
            ) { outcome ->
                when (outcome) {
                    ExportOutcome.COMPLETED -> _state.update {
                        it.copy(
                            message = "已导出 ${pending.fileName}",
                            selectionMode = false,
                            selectedBooks = emptySet(),
                            selectedNotes = emptySet(),
                        )
                    }
                    ExportOutcome.FAILED -> _state.update { it.copy(message = "导出失败，请重试") }
                    ExportOutcome.CANCELLED -> Unit
                }
            }
        }.onFailure {
            _state.update { it.copy(message = "导出失败，请重试") }
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun publish(books: List<NoteMarkdown.Book>) {
        val export = buildNoteExport(books)
        if (export == null) {
            _state.update { it.copy(message = "没有可导出的笔记") }
            return
        }
        _pendingExport.value = PendingExport(export.fileName, export.content)
    }

    private companion object {
        val EMPTY_NOTES = ChapterNotes(emptyList(), emptyList())
    }
}
