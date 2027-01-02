package org.ao3reader.core.parsing

import org.ao3reader.core.model.isImageParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MobiImageParsingTest {

    @Test
    fun bodyImagesAreExtractedByRecindexWithMatchingOrdinals() {
        val jpeg = fakeJpeg(11)
        val png = fakePng(22)
        val html = """
            <html><body>
            <p>Chapter 1</p>
            <p>第一段</p>
            <img src="stale-name.png" recindex="3"/>
            <p>第二段</p>
            <img recindex="4"/>
            <p>第三段</p>
            </body></html>
        """.trimIndent()

        val book = MobiBookParser().parse("a.mobi", buildMobi(html, listOf(jpeg, png)))
        assertEquals(1, book.chapters.size)
        val chapter = book.chapters.first()
        assertEquals(2, chapter.paragraphs.count { it.isImageParagraph() })
        assertEquals(2, chapter.images.size)
        assertEquals(listOf(0, 1), chapter.images.map { it.ord })
        assertEquals("jpg", chapter.images[0].ext)
        assertEquals("png", chapter.images[1].ext)
        assertTrue(jpeg.contentEquals(chapter.images[0].bytes))
        assertTrue(png.contentEquals(chapter.images[1].bytes))

        val firstPlaceholder = chapter.paragraphs.indexOfFirst { it.isImageParagraph() }
        assertTrue(chapter.paragraphs.indexOf("第一段") < firstPlaceholder)
        assertTrue(firstPlaceholder < chapter.paragraphs.indexOf("第二段"))
    }

    @Test
    fun middlePureImageChunkMergesIntoPreviousChapterWithoutShiftingIndices() {
        val html = """
            <html><body>
            <p>Chapter 1</p><p>第一章正文</p>
            <mbp:pagebreak/>
            <div><img recindex="3"/></div>
            <mbp:pagebreak/>
            <p>Chapter 2</p><p>第二章正文</p>
            </body></html>
        """.trimIndent()

        val book = MobiBookParser().parse("b.mobi", buildMobi(html, listOf(fakeJpeg(33))))
        assertEquals(2, book.chapters.size)
        assertEquals(listOf(0, 1), book.chapters.map { it.index })
        assertEquals(1, book.chapters[0].images.size)
        assertEquals(1, book.chapters[0].paragraphs.count { it.isImageParagraph() })
        assertTrue(book.chapters[1].images.isEmpty())
        assertTrue(book.chapters[1].paragraphs.any { it.contains("第二章正文") })
    }

    @Test
    fun leadingPureImageChunkMergesIntoFirstChapter() {
        val html = """
            <html><body>
            <div><img recindex="3"/></div>
            <mbp:pagebreak/>
            <p>Chapter 1</p><p>第一章正文</p>
            </body></html>
        """.trimIndent()

        val book = MobiBookParser().parse("c.mobi", buildMobi(html, listOf(fakeJpeg(44))))
        assertEquals(1, book.chapters.size)
        val chapter = book.chapters.first()
        assertEquals(0, chapter.index)
        assertEquals(1, chapter.images.size)
        assertTrue(chapter.paragraphs.first().isImageParagraph())
        assertTrue(chapter.paragraphs.any { it.contains("第一章正文") })
    }

    @Test
    fun invalidOrNonImageRecindexNeverCrashesOrLeavesOrphanPlaceholders() {
        val nonImageRecord = ByteArray(256) { 'F'.code.toByte() }
        val html = """
            <html><body>
            <p>Chapter 1</p>
            <p>正文段落</p>
            <img recindex="0"/>
            <img recindex="999999"/>
            <img recindex="-7"/>
            <img recindex="5"/>
            <img src="images/local-relative.png"/>
            <img recindex="3"/>
            </body></html>
        """.trimIndent()

        // 记录布局：0=头，1=文本，2=JPEG（recindex=3），3=非图像（recindex=4），4=PNG（recindex=5）
        val book = MobiBookParser().parse(
            "d.mobi",
            buildMobi(html, listOf(fakeJpeg(55), nonImageRecord, fakePng(66))),
        )
        assertEquals(1, book.chapters.size)
        val chapter = book.chapters.first()
        // recindex 5 指向记录 4 的 PNG 也有效；加上 recindex 3 共两张有效图，其余全部丢弃。
        assertEquals(2, chapter.images.size)
        assertEquals(2, chapter.paragraphs.count { it.isImageParagraph() })
        assertTrue(chapter.images.all { it.bytes != null })
    }

    @Test
    fun externalHttpsImageWithoutRecindexStillMapsOneToOne() {
        val html = """
            <html><body>
            <p>Chapter 1</p><p>正文</p><img src="https://example.com/pic.png"/>
            </body></html>
        """.trimIndent()
        val book = MobiBookParser().parse("e.mobi", buildMobi(html, emptyList()))
        val chapter = book.chapters.first()
        assertEquals(chapter.paragraphs.count { it.isImageParagraph() }, chapter.images.size)
        assertEquals("https://example.com/pic.png", chapter.images.first().sourceUrl)
    }

    @Test
    fun wholeDocumentFallbackWithoutPagebreakAlsoCollectsImages() {
        val html = """
            <html><body>
            <p>Rating: T</p><p>Fandom: Test</p>
            <p>正文内容在这里</p><img recindex="3"/>
            </body></html>
        """.trimIndent()
        val book = MobiBookParser().parse("f.mobi", buildMobi(html, listOf(fakePng(77))))
        assertEquals(1, book.chapters.size)
        val chapter = book.chapters.first()
        assertEquals(1, chapter.images.size)
        assertEquals(1, chapter.paragraphs.count { it.isImageParagraph() })
        assertEquals("png", chapter.images.first().ext)
    }

    private fun fakeJpeg(tag: Int): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), tag.toByte()) + ByteArray(115) { tag.toByte() }

    private fun fakePng(tag: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, tag.toByte()) + ByteArray(111) { tag.toByte() }

    /** 构造最小未压缩（compression=1）的 PalmDB/MOBI7 文件：0=MOBI头，1=文本记录，其后为附加记录。 */
    private fun buildMobi(html: String, extraRecords: List<ByteArray>): ByteArray {
        val textBytes = html.toByteArray(Charsets.UTF_8)
        require(textBytes.size < 4096)
        val headerRecord = ByteArray(4096)
        writeU16(headerRecord, 0, 1) // compression = none
        writeU32(headerRecord, 4, textBytes.size.toLong()) // textLength
        writeU16(headerRecord, 8, 1) // textRecords
        writeU16(headerRecord, 10, 4096) // recordSize
        writeU16(headerRecord, 12, 0) // encryption = 0
        writeAscii(headerRecord, 16, "MOBI")
        writeU32(headerRecord, 20, 232) // mobiHeaderLength（EXTH 位置全 0，readExth 返回空）
        writeU32(headerRecord, 28, 65001) // UTF-8

        val textRecord = ByteArray(4096)
        textBytes.copyInto(textRecord)

        val records = listOf(headerRecord, textRecord) + extraRecords
        val recordCount = records.size
        val dataStart = 78 + recordCount * 8
        val out = ByteArrayOutputStream()
        out.write(ByteArray(dataStart))
        records.forEach { out.write(it) }
        val all = out.toByteArray()

        var offset = dataStart
        records.forEachIndexed { index, record ->
            writeU32(all, 78 + index * 8, offset.toLong())
            offset += record.size
        }
        writeU16(all, 76, recordCount)
        return all
    }

    private fun writeAscii(target: ByteArray, offset: Int, value: String) {
        value.forEachIndexed { i, c -> target[offset + i] = c.code.toByte() }
    }

    private fun writeU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeU32(target: ByteArray, offset: Int, value: Long) {
        target[offset] = ((value ushr 24) and 0xFF).toByte()
        target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }
}
