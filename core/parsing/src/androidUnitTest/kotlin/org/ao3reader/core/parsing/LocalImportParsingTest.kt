package org.ao3reader.core.parsing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalImportParsingTest {

    @Test
    fun registrySupportsAllDeclaredFormatsAndReportsThemOnUnsupported() {
        assertTrue(BookParserRegistry.isSupported("story.epub"))
        assertTrue(BookParserRegistry.isSupported("story.MOBI"))
        assertTrue(BookParserRegistry.isSupported("story.pdf"))
        assertTrue(BookParserRegistry.isSupported("story.html"))
        assertTrue(BookParserRegistry.isSupported("story.htm"))
        assertFalse(BookParserRegistry.isSupported("story.txt"))
        assertFalse(BookParserRegistry.isSupported("story.prc"))

        val error = runCatching {
            BookParserRegistry.parse("story.txt", "hello".toByteArray())
        }.exceptionOrNull()
        assertTrue(error is UnsupportedBookFormat)
        val msg = error?.message.orEmpty()
        assertTrue(msg.contains("EPUB"))
        assertTrue(msg.contains("MOBI"))
        assertTrue(msg.contains("PDF"))
        assertTrue(msg.contains("HTML"))
    }

    @Test
    fun pdfStructureMergesWrappedLinesWhenFontSizeUsesScaledCoordinates() {
        val pageWidth = 595f
        val scale = 1000f / pageWidth
        val em = 11f * scale // ~18.5 in 1000-unit width coordinates
        val lines = listOf(
            PdfLine(
                page = 1,
                x = 120f,
                y = 100f,
                right = 880f,
                size = em,
                text = "This is the first wrapped line of a normal paragraph in an A4 PDF document",
            ),
            PdfLine(
                page = 1,
                x = 120f,
                y = 100f + em * 1.45f,
                right = 620f,
                size = em,
                text = "and this is the continuation of that same paragraph.",
            ),
        )
        val book = PdfStructure.parse("sample.pdf", lines, emptySet(), null)
        assertEquals(1, book.chapters.size)
        assertEquals(1, book.chapters.first().paragraphs.size)
        assertTrue(book.chapters.first().paragraphs.first().contains("document and this is the continuation"))
    }

    @Test
    fun pdfParserReportsClearChineseErrorsForEmptyAndInvalidInputs() {
        val emptyErr = runCatching { PdfBookParser.parse("empty.pdf", ByteArray(0)) }.exceptionOrNull()
        assertEquals("文件为空，无法导入。", emptyErr?.message)

        val invalidErr = runCatching {
            PdfBookParser.parse("fake.pdf", "not a pdf".toByteArray())
        }.exceptionOrNull()
        assertEquals("不是有效的 PDF 文件。", invalidErr?.message)
    }

    @Test
    fun pdfStructureEmptyInputReportsChineseMessage() {
        val err = runCatching {
            PdfStructure.parse("empty.pdf", emptyList(), emptySet(), null)
        }.exceptionOrNull()
        assertEquals("PDF 中没有可提取的正文。", err?.message)
    }

    @Test
    fun readZipEntriesSupportsUtf8AndGb18030EntryNames() {
        val utf8Zip = buildZip("章节.xhtml", "hello utf8".toByteArray(), Charsets.UTF_8)
        val utf8Found = mutableMapOf<String, String>()
        readZipEntries(
            bytes = utf8Zip,
            maxEntryBytes = { 1024 * 1024 },
            onEntry = { name, data -> utf8Found[name] = data.decodeToString() },
        )
        assertEquals("hello utf8", utf8Found["章节.xhtml"])

        val gbZip = buildZip("章节.xhtml", "hello gb".toByteArray(), Charset.forName("GB18030"))
        val gbFound = mutableMapOf<String, String>()
        readZipEntries(
            bytes = gbZip,
            maxEntryBytes = { 1024 * 1024 },
            onEntry = { name, data -> gbFound[name] = data.decodeToString() },
        )
        assertEquals("hello gb", gbFound["章节.xhtml"])
    }

    private fun buildZip(entryName: String, content: ByteArray, charset: Charset): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, charset).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(content)
            zip.closeEntry()
        }
        return out.toByteArray()
    }
}
