package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.data.online.Ao3Parser
import org.ao3reader.core.data.online.Ao3WorkOutline
import org.ao3reader.core.model.OnlineWork
import com.fleeksoft.ksoup.Ksoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterIndexTest {
    private val summary = OnlineWork("42", "Work", "Author", chapters = "2/2", wordsKnown = true)
    private val work = WorkEntity(
        title = summary.title, author = summary.author, sourceUrl = summary.url,
        completion = summary.completion.name, publishedChapters = 2, chapterCount = 2,
    )

    private fun parse(html: String) = Ao3Parser.parseChapterIndex(Ksoup.parse(html), summary.remoteId)

    @Test
    fun navigateAndWorkPageAgree() {
        val navigate = parse("""
            <ol class="chapter index">
                <li><a href="/works/42/chapters/10">1.chapter1</a></li>
                <li><a href="/works/42/chapters/20">2. Dr. Watson</a></li>
            </ol>
        """)
        val page = parse("""
            <select id="selected_id">
                <option value="10">1. chapter1</option>
                <option value="20">2.Dr. Watson</option>
            </select>
        """)
        assertEquals(listOf("chapter1", "Dr. Watson"), page.map { it.title })
        assertEquals(page, navigate)
    }

    @Test
    fun preservesTitlePunctuationAndOnlyRemovesOneMatchingPrefix() {
        val chapters = parse("""
            <select name="selected_id">
                <option value="">Choose</option>
                <option value="10">Dr. Watson</option>
                <option value="20">1984. A Story</option>
                <option value="30">3.14</option>
                <option value="40">4. 4. A Story</option>
            </select>
        """)
        assertEquals(listOf("Dr. Watson", "1984. A Story", "3.14", "4. A Story"), chapters.map { it.title })
    }

    @Test
    fun numericPrefixFormatsUseTheSameChapterPositionRule() {
        val chapters = parse("""
            <select name="selected_id">
                <option value="10">1：chapter1</option>
                <option value="20">2) chapter2</option>
                <option value="30">3.14</option>
                <option value="40">5.chapter4</option>
            </select>
        """)
        assertEquals(listOf("chapter1", "chapter2", "3.14", "5.chapter4"), chapters.map { it.title })
    }

    private val local = listOf(
        ChapterEntity(1, 0, "1.chapter1", "first", remoteChapterId = "10"),
        ChapterEntity(1, 1, "2. chapter2", "second", remoteChapterId = "20"),
    )
    private val outline = Ao3WorkOutline(
        summary,
        parse("""<select id="selected_id"><option value="10">1. chapter1</option>
            <option value="20">2. chapter2</option></select>"""),
        publishedChapters = 2, totalChapters = 2,
    )

    @Test
    fun oldLibraryNumberingAloneNeedsNoReviewOrRewrite() {
        assertFalse(computeWorkUpdateDiff(work, local, outline.toRemoteSnapshot()).requiresReview)
        val plan = planSync(work, local, outline)
        assertFalse(plan.structureChanged)
        assertNull(plan.chapters)
    }

    @Test
    fun fallbackLinksUseFinalOrderAfterDeduplication() {
        val links = parse("""
            <a href="/works/42/chapters/20">2.chapter2</a>
            <a href="/works/42/chapters/20">Next</a>
            <a href="/works/42/chapters/10">1.chapter1</a>
        """)
        assertEquals(outline.chapters, links)
    }

    @Test
    fun singleChapterWithoutIdAlsoIgnoresLegacyNumbering() {
        val single = outline.copy(
            summary = summary.copy(chapters = "1/1"),
            chapters = listOf(outline.chapters.first().copy(remoteChapterId = null)),
            publishedChapters = 1, totalChapters = 1,
        )
        val stored = listOf(local.first().copy(remoteChapterId = null))
        val singleWork = work.copy(publishedChapters = 1, chapterCount = 1)
        assertFalse(computeWorkUpdateDiff(singleWork, stored, single.toRemoteSnapshot()).requiresReview)
        assertFalse(planSync(singleWork, stored, single).structureChanged)
    }

    @Test
    fun authorNumberAfterIndexIsPartOfTheTitle() {
        val numbered = parse("""<select id="selected_id"><option value="10">1. 1. chapter1</option></select>""")
        val changed = outline.copy(chapters = numbered + outline.chapters.last())
        val legacy = local.first().copy(title = "1. 1. chapter1")
        assertFalse(outlineStructureDiffers(listOf(legacy, local.last()), changed))
        val previous = listOf(local.first().copy(title = "chapter1"), local.last())
        val diff = computeWorkUpdateDiff(work, previous, changed.toRemoteSnapshot())
        assertEquals("1. chapter1", diff.renamedChapters.single().newTitle)
        assertTrue(outlineStructureDiffers(previous, changed))
    }

    @Test
    fun realRenameAndReorderRemainVisible() {
        val changed = outline.copy(chapters = listOf(
            outline.chapters[1].copy(index = 0, title = "chapter2 revised"),
            outline.chapters[0].copy(index = 1),
        ))
        val diff = computeWorkUpdateDiff(work, local, changed.toRemoteSnapshot())
        assertTrue(diff.reordered)
        assertEquals(listOf("20"), diff.renamedChapters.map { it.remoteChapterId })
        assertTrue(planSync(work, local, changed).structureChanged)
    }
}
