package org.ao3reader.core.parsing

import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ReaderBlockAlign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RichSectionParsingTest {

    @Test
    fun ao3HtmlParserPreservesRichFormattingSoftBreaksAndLinksInNonBodySections() {
        val html = """
            <html><body>
              <h1>Test Work</h1>
              <div class="byline"><a>Author</a></div>
              <div id="chapters">
                <div class="meta">
                  <h2 class="heading">Chapter 1</h2>
                  <p>Chapter Summary</p>
                  <blockquote class="userstuff">
                    <p style="text-align:center"><em>Summary line</em><br/>second line</p>
                  </blockquote>
                  <p>Chapter Notes</p>
                  <div class="userstuff">
                    <p>Check <strong>this</strong> <a href="https://example.com/note">ref</a></p>
                  </div>
                </div>
                <div class="userstuff">
                  <p>Main story paragraph.</p>
                </div>
                <div id="endnotes1">
                  <blockquote>
                    <p><em>End</em> note with <a href="https://example.com/end">link</a></p>
                  </blockquote>
                </div>
              </div>
              <div id="afterword">
                <blockquote class="userstuff">
                  <p style="text-align:right"><strong>Thanks</strong> for reading</p>
                </blockquote>
              </div>
            </body></html>
        """.trimIndent()

        val book = Ao3HtmlWorkParser.parse(html, "test.html")
        val chapter = book.chapters.single()

        assertEquals("Summary line\nsecond line", chapter.chapterSummary)
        assertEquals(1, chapter.summaryFormatting.size)
        assertEquals(ReaderBlockAlign.CENTER, chapter.summaryFormatting[0].alignment)
        assertTrue(chapter.summaryFormatting[0].runs.any { it.italic })
        assertEquals(listOf(12), chapter.summaryFormatting[0].softBreaks)

        // Notes without <blockquote> still preserve bold + links
        assertEquals("Check this ref", chapter.notes)
        assertEquals(1, chapter.noteFormatting.size)
        assertTrue(chapter.noteFormatting[0].runs.any { it.bold })
        assertEquals(1, chapter.noteFormatting[0].links.size)
        assertEquals("https://example.com/note", chapter.noteFormatting[0].links[0].target)
        assertEquals(chapter.noteFormatting.map { it.links }, chapter.noteLinks)

        assertEquals(1, chapter.endNoteFormatting.size)
        assertTrue(chapter.endNoteFormatting[0].runs.any { it.italic })
        assertEquals("https://example.com/end", chapter.endNoteFormatting[0].links.single().target)

        assertEquals(1, chapter.afterwordFormatting.size)
        assertEquals(ReaderBlockAlign.RIGHT, chapter.afterwordFormatting[0].alignment)
        assertTrue(chapter.afterwordFormatting[0].runs.any { it.bold })
    }

    @Test
    fun epubParserPreservesRichNoteFormattingAndInBookLinks() {
        val opf = """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Book</dc:title>
                <dc:creator>Author</dc:creator>
              </metadata>
              <manifest>
                <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                <item id="aw" href="afterword.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="c1"/>
                <itemref idref="c2"/>
                <itemref idref="aw"/>
              </spine>
            </package>
        """.trimIndent()
        val ch1 = """
            <html><body>
              <div id="chapters">
                <div class="chapter">
                  <h2 class="heading">Chapter 1</h2>
                  <div class="notes">
                    <p>Notes: <em>Jump</em> to <a href="ch2.xhtml#top">chapter two</a></p>
                  </div>
                  <div class="userstuff"><p>Body one.</p></div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val ch2 = """
            <html><body>
              <div id="chapters">
                <div class="chapter">
                  <h2 class="heading">Chapter 2</h2>
                  <div class="userstuff"><p>Body two.</p></div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val afterword = """
            <html><body>
              <div id="afterword">
                <p><strong>Back</strong> to <a href="ch1.xhtml">start</a></p>
              </div>
            </body></html>
        """.trimIndent()
        val epubBytes = buildEpub(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                """.trimIndent(),
                "OEBPS/content.opf" to opf,
                "OEBPS/ch1.xhtml" to ch1,
                "OEBPS/ch2.xhtml" to ch2,
                "OEBPS/afterword.xhtml" to afterword,
            ),
        )

        val book = EpubBookParser().parse("sample.epub", epubBytes)
        assertEquals(2, book.chapters.size)

        val first = book.chapters[0]
        assertEquals("Jump to chapter two", first.notes)
        assertEquals(1, first.noteFormatting.size)
        val italicRun = first.noteFormatting[0].runs.first { it.italic }
        assertEquals("Jump", first.notes.substring(italicRun.start, italicRun.end))
        val noteLink = first.noteFormatting[0].links.single()
        assertEquals(LinkKind.BOOK, noteLink.kind)
        assertEquals("chapter two", first.notes.substring(noteLink.start, noteLink.end))
        val noteTarget = LinkTargets.parseBook(noteLink.target)
        assertEquals(1, noteTarget?.chapterIndex)
        assertEquals("top", noteTarget?.fragment)

        val second = book.chapters[1]
        assertEquals("Back to start", second.afterword)
        assertEquals(1, second.afterwordFormatting.size)
        assertTrue(second.afterwordFormatting[0].runs.any { it.bold })
        val afterLink = second.afterwordFormatting[0].links.single()
        assertEquals(LinkKind.BOOK, afterLink.kind)
        assertEquals(0, LinkTargets.parseBook(afterLink.target)?.chapterIndex)
    }

    private fun buildEpub(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
