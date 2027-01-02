package org.ao3reader.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SectionFormattingCodecTest {

    @Test
    fun codecV8RoundTripsRichSectionFormatting() {
        val noteFmt = listOf(
            ParagraphFormat(
                alignment = ReaderBlockAlign.CENTER,
                softBreaks = listOf(5),
                runs = listOf(InlineFormat(0, 5, bold = true, italic = true)),
                links = listOf(LinkFormat(6, 10, "https://example.com/a", LinkKind.EXTERNAL)),
                languageTag = "en",
            ),
        )
        val endNoteFmt = listOf(
            ParagraphFormat(
                runs = listOf(InlineFormat(0, 4, italic = true)),
                links = listOf(LinkFormat(0, 4, LinkTargets.book(1, "sec"), LinkKind.BOOK)),
            ),
        )
        val summaryFmt = listOf(
            ParagraphFormat(alignment = ReaderBlockAlign.RIGHT),
        )
        val afterwordFmt = listOf(
            ParagraphFormat(preformatted = true, runs = listOf(InlineFormat(0, 3, bold = true))),
        )

        val encoded = ChapterFormatCodec.encode(
            formats = listOf(ParagraphFormat(runs = listOf(InlineFormat(0, 4, bold = true)))),
            titleAlignment = ReaderBlockAlign.CENTER,
            noteLinks = noteFmt.map { it.links },
            endNoteLinks = endNoteFmt.map { it.links },
            summaryLinks = summaryFmt.map { it.links },
            afterwordLinks = afterwordFmt.map { it.links },
            titleLanguageTag = "en",
            noteFormatting = noteFmt,
            endNoteFormatting = endNoteFmt,
            summaryFormatting = summaryFmt,
            afterwordFormatting = afterwordFmt,
        )
        assertTrue(encoded.isNotEmpty())

        val decoded = ChapterFormatCodec.decodePresentation(encoded)
        assertEquals(ReaderBlockAlign.CENTER, decoded.titleAlignment)
        assertEquals("en", decoded.titleLanguageTag)
        assertEquals(noteFmt, decoded.noteFormatting)
        assertEquals(endNoteFmt, decoded.endNoteFormatting)
        assertEquals(summaryFmt, decoded.summaryFormatting)
        assertEquals(afterwordFmt, decoded.afterwordFormatting)
        assertEquals(noteFmt.map { it.links }, decoded.noteLinks)
        assertEquals(endNoteFmt.map { it.links }, decoded.endNoteLinks)
    }

    @Test
    fun codecWithoutRichNoteFormattingStaysCompatibleWithV7Payload() {
        val legacyLink = LinkFormat(0, 4, "https://example.com/note", LinkKind.EXTERNAL)
        val encoded = ChapterFormatCodec.encode(
            formats = listOf(ParagraphFormat()),
            noteLinks = listOf(listOf(legacyLink)),
        )
        val decoded = ChapterFormatCodec.decodePresentation(encoded)
        assertTrue(decoded.noteFormatting.isEmpty())
        assertEquals(listOf(listOf(legacyLink)), decoded.noteLinks)
    }

    @Test
    fun chapterSplitsSectionsByVersionToPreserveLegacyLinksAndRichSoftBreaks() {
        val rawNotes = "Line one\nLine two\n\nSecond para"

        val legacyChapter = Chapter(
            workId = 1,
            index = 0,
            title = "Ch1",
            body = "Body",
            notes = rawNotes,
            noteFormatting = emptyList(),
        )
        assertEquals(listOf("Line one", "Line two", "Second para"), legacyChapter.notesParagraphs)

        val richChapter = Chapter(
            workId = 1,
            index = 0,
            title = "Ch1",
            body = "Body",
            notes = rawNotes,
            noteFormatting = listOf(
                ParagraphFormat(softBreaks = listOf(8)),
                ParagraphFormat(),
            ),
        )
        assertEquals(listOf("Line one\nLine two", "Second para"), richChapter.notesParagraphs)

        val mismatchedChapter = Chapter(
            workId = 1,
            index = 0,
            title = "Ch1",
            body = "Body",
            notes = rawNotes,
            noteFormatting = listOf(ParagraphFormat()), // count mismatch falls back safely
        )
        assertEquals(listOf("Line one", "Line two", "Second para"), mismatchedChapter.notesParagraphs)
    }
}
