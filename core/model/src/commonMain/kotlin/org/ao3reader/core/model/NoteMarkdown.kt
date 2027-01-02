package org.ao3reader.core.model

object NoteMarkdown {

    data class Book(
        val title: String,
        val author: String,
        val link: String?,
        val notes: ChapterNotes,
    )

    fun renderBook(book: Book): String = buildString {
        appendLine("# ${escapeInline(book.title)}")
        appendLine()
        val meta = buildList {
            if (book.author.isNotBlank()) add("作者：${escapeInline(book.author)}")
            add("AO3")
        }
        appendLine(meta.joinToString(" · "))
        book.link?.takeIf { it.isNotBlank() }?.let { appendLine("<$it>") }

        appendChapterBody(book.notes)
    }

    fun renderBundle(books: List<Book>, dateLabel: String): String = buildString {
        val total = books.sumOf { it.notes.total }
        appendLine("# AO3 笔记")
        appendLine()
        appendLine("$dateLabel · ${books.size} 本 · $total 条")
        appendLine()
        appendLine("**目录**")
        appendLine()
        books.forEachIndexed { index, book ->
            appendLine("${index + 1}. 《${escapeInline(book.title)}》 ${book.notes.total} 条")
        }
        books.forEach { book ->
            appendLine()
            appendLine("---")
            appendLine()
            appendLine("# ${escapeInline(book.title)}")
            appendLine()
            val meta = buildList {
                if (book.author.isNotBlank()) add("作者：${escapeInline(book.author)}")
                add("AO3")
            }
            appendLine(meta.joinToString(" · "))
            book.link?.takeIf { it.isNotBlank() }?.let { appendLine("<$it>") }
            appendChapterBody(book.notes)
        }
    }

    private fun StringBuilder.appendChapterBody(notes: ChapterNotes) {
        notes.groups.forEach { group ->
            appendLine()
            appendLine("## ${escapeInline(group.title)}")
            group.notes.forEach { note ->
                appendLine()
                appendNote(note)
            }
        }
        if (notes.bookNotes.isNotEmpty()) {
            appendLine()
            appendLine("---")
            appendLine()
            appendLine("**全书感想**")
            notes.bookNotes.forEach { note ->
                appendLine()
                note.originChapterLabel?.let { label ->
                    appendLine("原章节：${escapeInline(label)}")
                    appendLine()
                }
                appendNote(note)
            }
        }
        appendLine()
    }

    private fun StringBuilder.appendNote(note: ReaderNote) {
        val quote = note.displayQuote
        if (quote.isNullOrBlank()) {
            appendLine(escapeBlock(note.text))
            return
        }
        quote.trim().lines().forEach { line ->
            appendLine(if (line.isBlank()) ">" else "> ${escapeLineStart(line)}")
        }
        if (note.text.isNotBlank()) {
            appendLine()
            appendLine(escapeBlock(note.text))
        }
    }

    fun escapeBlock(text: String): String = text.trim().lines().joinToString("\n") { escapeLineStart(it) }

    fun escapeLineStart(line: String): String {
        val indent = line.length - line.trimStart().length
        val body = line.substring(indent)
        if (body.isEmpty()) return line
        val first = body[0]
        if (first == '#' || first == '>' || first == '-' || first == '+' ||
            first == '*' || first == '|' || first == '='
        ) {
            return line.take(indent) + "\\" + body
        }
        val digits = body.takeWhile { it.isDigit() }
        if (digits.isEmpty() || digits.length >= body.length) return line
        val next = body[digits.length]
        if (next != '.' && next != ')') return line
        return line.take(indent) + digits + "\\" + body.substring(digits.length)
    }

    fun escapeInline(text: String): String {
        val out = StringBuilder(text.length + 8)
        text.forEach { ch ->
            if (ch == '\\' || ch == '`' || ch == '*' || ch == '_' || ch == '[' || ch == ']' || ch == '<' || ch == '>') {
                out.append('\\')
            }
            out.append(ch)
        }
        return out.toString()
    }

    fun fileName(title: String, suffix: String = "笔记"): String {
        val cleaned = title
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .trim()
            .trimEnd('.', ' ')
            .take(60)
            .ifBlank { suffix }
        return "$cleaned.md"
    }

    fun bundleFileName(dateLabel: String): String = "AO3笔记-$dateLabel.md"
}
