package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.RemoteWorkSnapshot
import org.ao3reader.core.model.UpdateCheck
import org.ao3reader.core.model.WorkUpdateDiff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTitleReviewTest {
    private fun outline(vararg titles: String) = titles.mapIndexed { i, title ->
        ChapterEntity(1, i, title, "old", remoteChapterId = "id$i")
    }

    private fun file(vararg titles: String) = titles.mapIndexed { i, title ->
        ParsedChapter(i, title, listOf("text$i"))
    }

    @Test
    fun equivalentNumbersAndFormattingMatchByPosition() {
        val rows = outline("第一章", "Chapter 2", "3. Dr. Watson", "回家", "5")
        val parsed = file("Chapter 1", "第 2 章", "Chapter 3: dr. watson", "第四章 — 回 家", "Chapter 5")
        assertTrue(checkDownloadedChapters(parsed, rows, 5, "").isEmpty())
    }

    @Test
    fun numberedChapterNamesMatchWithoutDroppingTheirNameTwice() {
        val rows = outline("一", "二", "三", "四", "五", "6.chapter6", "七")
        val parsed = file("一", "二", "三", "四", "五", "chapter6", "七")
        assertTrue(checkDownloadedChapters(parsed, rows, 7, "").isEmpty())
        assertTrue(checkDownloadedChapters(parsed.mapIndexed { i, chapter ->
            if (i == 5) chapter.copy(title = "6：Chapter 6") else chapter
        }, rows.mapIndexed { i, row ->
            if (i == 5) row.copy(title = "chapter6") else row
        }, 7, "").isEmpty())
        assertNotNull(alignEpubChapters(parsed.take(6), rows.take(6).map { it.title }))
        val wrongLastTitle = parsed.take(6).mapIndexed { i, chapter ->
            if (i == 5) chapter.copy(title = "Chapter 7") else chapter
        }
        assertNull(alignEpubChapters(wrongLastTitle, rows.take(6).map { it.title }))
    }

    @Test
    fun wrongNumbersAndDecimalsAreNotDiscarded() {
        val rows = outline("初遇", "14", "Chapter 3")
        val issues = checkDownloadedChapters(file("Chapter 2: 初遇", "2.14", "Chapter 1"), rows, 3, "")
        assertEquals(listOf(0, 1, 2), issues.map { it.index })
        assertFalse(issues.any { it.duplicate })
    }

    @Test
    fun repeatedTitlesNeedReviewOnlyWithoutMatchingIds() {
        val rows = outline("番外", "番外")
        val parsed = file("Chapter 1: 番外", "第二章 番外")
        val issues = checkDownloadedChapters(parsed, rows, 2, "")
        assertEquals(listOf(true, true), issues.map { it.duplicate })
        val identified = parsed.mapIndexed { i, chapter -> chapter.copy(remoteChapterId = "id$i") }
        assertTrue(checkDownloadedChapters(identified, rows, 2, "").isEmpty())
    }

    @Test
    fun approvalCoversOnlyTheReviewedTitlesAndBodiesAndSurvivesStorage() {
        val rows = outline("目录章名")
        fun diff(title: String, body: String): WorkUpdateDiff {
            val parsed = listOf(ParsedChapter(0, title, listOf(body)))
            return WorkUpdateDiff(downloadTitleIssues = checkDownloadedChapters(parsed, rows, 1, ""))
        }
        val original = diff("文件章名", "正文")
        val stored = original.toJson().toWorkUpdateDiff()!!
        val check = UpdateCheck(1, target = RemoteWorkSnapshot("42", "书", "作者"), diff = stored)
        assertEquals(original, stored)
        assertNotNull(check.confirmKey)
        assertTrue(stored.coversUpdate(original))
        assertFalse(WorkUpdateDiff(detailsChanged = true).coversUpdate(original.copy(detailsChanged = true)))
        for (changed in listOf(diff("新标题", "正文"), diff("文件章名", "新正文"))) {
            assertNotEquals(check.confirmKey, check.copy(diff = changed).confirmKey)
            assertFalse(stored.coversUpdate(changed))
        }
        assertTrue("{}".toWorkUpdateDiff()!!.downloadTitleIssues.isEmpty())
    }

    @Test
    fun oneApprovalCoversBothTitleAndBodyChangesButNotAnotherRevision() {
        val rows = outline("初遇", "离别")
        val parsed = file("初遇（修订）", "离别").mapIndexed { i, item -> item.copy(remoteChapterId = "id$i") }
        val issues = checkDownloadedChapters(parsed, rows, 2, "")
        val before = WorkUpdateDiff(wordCountBefore = 10, wordCountAfter = 12)
        val actual = before.copy(downloadTitleIssues = issues).withBodyEvidence(rows, parsed)
        assertFalse(before.coversUpdate(actual))
        val approved = actual.toJson().toWorkUpdateDiff()!!
        assertEquals(1, approved.downloadTitleIssues.size)
        assertEquals(2, approved.bodyRevisions.size)
        assertTrue(approved.coversUpdate(actual))
        assertNull(exceedsApprovedScope(rows, parsed, approved))
        val changed = parsed.take(1) + parsed.last().copy(paragraphs = listOf("又一次修订"))
        assertNotNull(exceedsApprovedScope(rows, changed, approved))
    }

    @Test
    fun rejectionTakesPriorityOverReview() {
        val rows = outline("甲", "乙")
        val parsed = file("改名", "乙")
        fun reject(chapters: List<ParsedChapter>, count: Int = 2) {
            assertThrows(CachedWorkService.CommitRejectedException::class.java) {
                checkDownloadedChapters(chapters, rows, count, "简介")
            }
        }
        reject(parsed.take(1))
        reject(parsed, 3)
        reject(parsed.take(1) + parsed.last().copy(remoteChapterId = "id0"))
        reject(parsed.take(1) + parsed.last().copy(paragraphs = emptyList()))
        reject(parsed.take(1) + parsed.last().copy(paragraphs = listOf("简介")))
    }
}
