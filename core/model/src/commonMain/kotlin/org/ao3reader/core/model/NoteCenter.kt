package org.ao3reader.core.model

data class NoteBookSummary(
    val workId: Long,
    val title: String,
    val author: String,
    val noteCount: Int,
    val chapterCount: Int,
    val lastEditedAt: Long,
)

const val DETACHED_CHAPTER_BASE = 100_000

data class NoteChapterGroup(
    val chapterIndex: Int,
    val title: String,
    val notes: List<ReaderNote>,
    val detached: Boolean = false,
)

data class ChapterNotes(
    val bookNotes: List<ReaderNote>,
    val groups: List<NoteChapterGroup>,
) {
    val total: Int get() = bookNotes.size + groups.sumOf { it.notes.size }

    val lineCount: Int get() = flatten().sumOf { it.thoughtCount.coerceAtLeast(1) }

    val highlightCount: Int get() = count { it.isHighlight }

    val thoughtCount: Int get() = flatten().sumOf { note ->
        when {
            note.thoughts.isNotEmpty() -> note.thoughts.size
            note.hasThought -> 1
            else -> 0
        }
    }
    val isEmpty: Boolean get() = bookNotes.isEmpty() && groups.isEmpty()

    fun count(predicate: (ReaderNote) -> Boolean): Int =
        bookNotes.count(predicate) + groups.sumOf { group -> group.notes.count(predicate) }

    fun flatten(): List<ReaderNote> = bookNotes + groups.flatMap { it.notes }

    fun visibleIds(filter: NoteFilter): List<Long> = filterBy(filter).flatten().map { it.id }
}

enum class NoteFilter { All, Highlights, Thoughts }

data class NoteLine(
    val note: ReaderNote,
    val thought: NoteThought?,
    val indexInNote: Int = 0,
) {
    val id: Long get() = thought?.id ?: -note.id
    val key: String get() = "${note.id}-${thought?.id ?: 0}"
    val text: String get() = thought?.text ?: note.text
    val updatedAt: Long get() = thought?.updatedAt ?: note.updatedAt
    val canJump: Boolean get() = note.hasAnchor

    val isFirstOfNote: Boolean get() = indexInNote == 0
}

fun ReaderNote.toLines(): List<NoteLine> =
    if (thoughts.isEmpty()) listOf(NoteLine(this, null, 0))
    else thoughts.mapIndexed { index, thought -> NoteLine(this, thought, index) }

fun List<ReaderNote>.toLines(): List<NoteLine> = flatMap { it.toLines() }

fun List<ReaderNote>.filterBy(filter: NoteFilter): List<ReaderNote> = when (filter) {
    NoteFilter.All -> this
    NoteFilter.Highlights -> filter { it.isHighlight }
    NoteFilter.Thoughts -> filter { !it.isHighlight || it.hasThought }
}

fun ChapterNotes.filterBy(filter: NoteFilter): ChapterNotes = ChapterNotes(
    bookNotes = bookNotes.filterBy(filter),
    groups = groups.map { it.copy(notes = it.notes.filterBy(filter)) }
        .filter { it.notes.isNotEmpty() },
)

fun ChapterNotes.onlyIds(ids: Set<Long>): ChapterNotes = ChapterNotes(
    bookNotes = bookNotes.filter { it.id in ids },
    groups = groups.map { group -> group.copy(notes = group.notes.filter { it.id in ids }) }
        .filter { it.notes.isNotEmpty() },
)

fun List<ReaderNote>.toChapterNotes(titleOf: (Int) -> String): ChapterNotes {
    val bookLevel = filter { it.chapterIndex == null }.sortedBy { it.createdAt }
    val groups = filter { it.chapterIndex != null }
        .groupBy { it.chapterIndex!! }
        .entries
        .sortedBy { it.key }
        .map { (index, notes) ->
            NoteChapterGroup(
                chapterIndex = index,
                title = titleOf(index),
                notes = sortInChapter(notes),
                detached = index >= DETACHED_CHAPTER_BASE,
            )
        }
    return ChapterNotes(bookNotes = bookLevel, groups = groups)
}

val ReaderNote.originChapterLabel: String?
    get() {
        if (chapterIndex != null) return null
        val title = originChapterTitle.trim()
        if (title.isNotEmpty()) return title
        return originChapterIndex?.let { "第 ${it + 1} 章" }
    }

/** 章内顺序。与 `ReaderNotesSheet` 里那份保持一致，两处的「第几句在前」必须相同。 */
fun sortInChapter(notes: List<ReaderNote>): List<ReaderNote> = notes.sortedWith(
    compareBy<ReaderNote> { it.paragraphIndex ?: Int.MAX_VALUE }
        .thenBy { it.startOffset ?: 0 }
        .thenByDescending { it.updatedAt },
)
