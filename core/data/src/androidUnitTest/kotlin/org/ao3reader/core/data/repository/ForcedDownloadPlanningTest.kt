package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.model.*
import org.junit.Assert.*
import org.junit.Test

class ForcedDownloadPlanningTest {
    private val work = WorkEntity(id = 1, remoteId = "42", title = "Book", author = "Author", sourceType = "ONLINE")
    private fun old(vararg names: String) = names.mapIndexed { i, name ->
        ChapterEntity(1, i, name, "body $name", remoteChapterId = name)
    }
    private fun observed(vararg names: String) = RemoteWorkSnapshot("42", "Book", "Author",
        publishedChapters = names.size, chapters = names.map { RemoteChapterRef(it, it) })
    private fun book(vararg names: String) = ParsedBook("Book", sourceName = "work.epub", wordCount = 40,
        publishedChapters = names.size, chapters = names.mapIndexed { i, name -> ParsedChapter(i, name, listOf("body $name")) })
    private fun rows(result: ForcedDownloadPlan, old: List<ChapterEntity>): List<ChapterEntity> =
        (result.plan.chapters ?: old).mapIndexed { i, row -> row.copy(body = result.chapters[i].body) }

    @Test fun additionUsesAllDownloadedChaptersEvenWhenObservedOutlineIsShorter() {
        val before = old("Alpha", "Beta")
        val result = planForcedDownload(work, before, observed("Alpha", "Beta"), book("Alpha", "Beta", "Gamma"))
        assertEquals(3, rows(result, before).size)
        assertEquals("body Gamma", rows(result, before).last().body)
        assertNull(result.chapters.last().remoteChapterId)
        assertEquals(3, result.target.publishedChapters)
        assertNotEquals(snapshotContentKey(observed("Alpha", "Beta")), snapshotContentKey(result.target))
    }

    @Test fun deletionAndReorderingReuseIdentityMovesAndKeepNotes() {
        val before = old("Alpha", "Beta", "Gamma")
        val result = planForcedDownload(work, before, observed("Alpha", "Beta", "Gamma"), book("Gamma", "Alpha"))
        assertEquals(listOf("Gamma", "Alpha"), result.chapters.map { it.remoteChapterId })
        assertEquals(listOf(1), result.plan.removedChapters)
        assertTrue(result.plan.noteMoves.contains(ChapterIndexMove(2, 0)))
        val notes = before.mapIndexed { i, _ -> NoteEntity(id = i + 1L, workId = 1, chapterIndex = i, text = "thought $i") }
        val relocated = planNoteRelocations(before, rows(result, before), notes, result.diff,
            result.plan.noteMoves.associate { it.from to it.to }, 7)
        assertEquals(3, relocated.size)
        assertEquals(listOf(1, null, 0), relocated.map { it.chapterIndex })
        assertEquals(NOTE_JUMP_STATE_CHAPTER_REMOVED, relocated[1].anchorState)
        assertEquals(7L, relocated[1].originVersion)
        assertEquals(listOf("thought 0", "thought 1", "thought 2"), notes.map { it.text })
    }

    @Test fun uncertainIdentityPreservesTextAndRelocatesOnlyUniqueQuotes() {
        val before = old("Alpha", "Beta")
        val incoming = book("Unknown").copy(chapters = listOf(ParsedChapter(0, "Unknown", listOf("a unique quote survives"))))
        val result = planForcedDownload(work, before, observed("Alpha", "Beta"), incoming)
        assertTrue(result.diff.identityUncertain)
        assertNull(result.chapters.single().remoteChapterId)
        val notes = listOf(
            NoteEntity(id = 1, workId = 1, chapterIndex = 0, text = "my thought"),
            NoteEntity(id = 2, workId = 1, chapterIndex = 1, text = "", kind = "HIGHLIGHT",
                paragraphIndex = 0, startOffset = 0, quote = "unique quote"),
        )
        val relocated = planNoteRelocations(before, rows(result, before), notes, result.diff, emptyMap(), 9)
        assertEquals(listOf(1L, 2L), relocated.map { it.noteId })
        assertNull(relocated[0].chapterIndex)
        assertEquals(0, relocated[1].chapterIndex)
        assertEquals(2, relocated[1].startOffset)
    }

    @Test fun repeatedTitlesDoNotBorrowIdsByPosition() {
        val incoming = book("Extra", "Extra")
        val result = planForcedDownload(work, old("Alpha"), observed("Extra", "Extra"), incoming)
        assertTrue(result.chapters.all { it.remoteChapterId == null })
    }

    @Test fun additionsWithKnownIdentityUseNormalSyncPlan() {
        val result = planForcedDownload(work, old("Alpha"), observed("Alpha", "Beta"), book("Alpha", "Beta"))
        assertFalse(result.diff.identityUncertain)
        assertEquals(listOf("Beta"), result.diff.addedChapters.map { it.remoteChapterId })
        assertEquals(2, result.plan.chapters!!.size)
    }

    @Test fun genericChapterNumbersDoNotEstablishIdentity() {
        val result = planForcedDownload(work, old("Alpha", "Beta"), observed("Chapter 1", "Chapter 2"), book("Chapter 1"))
        assertNull(result.chapters.single().remoteChapterId)
        assertTrue(result.diff.identityUncertain)
    }

    @Test fun invalidFilesCannotBeInterpretedAsAuthorDeletions() {
        val invalid = listOf(
            book("Alpha").copy(publishedChapters = 2),
            book("Alpha").copy(sourceUrl = "https://archiveofourown.org/works/99"),
            book("Alpha").copy(chapters = emptyList()),
            book("Alpha").copy(chapters = listOf(ParsedChapter(0, "Alpha", emptyList()))),
        )
        invalid.forEach { input ->
            val error = assertThrows(CachedWorkService.CommitRejectedException::class.java) {
                planForcedDownload(work, old("Alpha", "Beta"), observed("Alpha", "Beta"), input)
            }
            assertFalse(error.allowForceUpdate)
        }
    }
}
