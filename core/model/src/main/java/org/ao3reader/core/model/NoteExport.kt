package org.ao3reader.core.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NoteExport(val fileName: String, val content: String)

fun buildNoteExport(books: List<NoteMarkdown.Book>): NoteExport? {
    val withContent = books.filter { !it.notes.isEmpty }
    if (withContent.isEmpty()) return null
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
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
