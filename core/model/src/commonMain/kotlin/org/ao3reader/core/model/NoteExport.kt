package org.ao3reader.core.model

data class NoteExport(val fileName: String, val content: String)

fun buildNoteExport(books: List<NoteMarkdown.Book>): NoteExport? {
    val withContent = books.filter { !it.notes.isEmpty }
    if (withContent.isEmpty()) return null
    val today = currentIsoDate()
    val content = if (withContent.size == 1) {
        NoteMarkdown.renderBook(withContent.first())
    } else {
        NoteMarkdown.renderBundle(withContent, today)
    }
    val name = if (withContent.size == 1) {
        NoteMarkdown.fileName(withContent.first().title)
    } else {
        NoteMarkdown.bundleFileName(today)
    }
    return NoteExport(name, content)
}
