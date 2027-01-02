package org.ao3reader.core.parsing

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.InlineFormat
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ParsedBook
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import kotlin.math.abs
import kotlin.math.hypot

private val NON_HTTP_SCHEME = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")

actual object PdfBookParser : BookParser {
    private const val LIMIT = 128L * 1024 * 1024
    actual override fun supports(fileName: String) = fileName.endsWith(".pdf", true)

    @Synchronized
    fun importStream(context: Context, name: String, input: InputStream, checkActive: () -> Unit): ParsedBook {
        PDFBoxResourceLoader.init(context.applicationContext)
        val temp = File.createTempFile("local-book-", ".pdf", context.cacheDir)
        try {
            temp.outputStream().use { sink ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= LIMIT) { "文件超过 128 MB。" }
                    sink.write(buffer, 0, count)
                }
            }
            require(temp.length() > 0L) { "文件为空，无法导入。" }
            require(temp.inputStream().use { it.hasPdfSignature() }) { "不是有效的 PDF 文件。" }
            val memory = MemoryUsageSetting.setupMixed(12L shl 20, LIMIT * 2).setTempDir(context.cacheDir)
            return PDDocument.load(temp, memory).use { extract(name, it, checkActive) }
        } finally {
            temp.delete()
        }
    }

    private fun InputStream.hasPdfSignature() = "%PDF-".all { read() == it.code }

    actual override fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }
        require(bytes.size <= LIMIT) { "文件超过 128 MB。" }
        require(bytes.inputStream().hasPdfSignature()) { "不是有效的 PDF 文件。" }
        return PDDocument.load(bytes).use { extract(fileName, it) {} }
    }

    actual fun parseFile(fileName: String, filePath: String, checkActive: () -> Unit): ParsedBook {
        val file = File(filePath)
        require(file.isFile && file.length() > 0L) { "文件为空，无法导入。" }
        require(file.length() <= LIMIT) { "文件超过 128 MB。" }
        require(file.inputStream().use { it.hasPdfSignature() }) { "不是有效的 PDF 文件。" }
        val tempDir = file.parentFile
        val memory = MemoryUsageSetting.setupMixed(12L shl 20, LIMIT * 2).apply {
            if (tempDir != null) setTempDir(tempDir)
        }
        return PDDocument.load(file, memory).use { extract(fileName, it, checkActive) }
    }

    private fun extract(name: String, doc: PDDocument, checkActive: () -> Unit): ParsedBook {
        require(doc.currentAccessPermission.canExtractContent() && doc.numberOfPages in 1..5000) {
            "该 PDF 不允许提取文字或页数超出 1–5000 页限制。"
        }
        val extractor = PositionReader(checkActive)
        extractor.getText(doc)
        val outlines = mutableSetOf<String>()
        val seen = mutableSetOf<Any>()
        fun visit(node: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode, depth: Int) {
            if (depth > 8) return
            for (child in node.children()) {
                if (seen.size >= 5000 || !seen.add(child.cosObject)) break
                child.title?.trim()?.let(outlines::add)
                visit(child, depth + 1)
            }
        }
        doc.documentCatalog.documentOutline?.let { visit(it, 0) }
        checkActive()
        val language = doc.documentCatalog.cosObject.getString(COSName.getPDFName("Lang"))
        return PdfStructure.parse(name, extractor.lines, outlines, doc.documentInformation.title, language)
    }
}

// Keep coordinates in thousandths of a page width. Group by baseline before sorting on x.
private class PositionReader(val checkActive: () -> Unit) : PDFTextStripper() {
    val lines = mutableListOf<PdfLine>()
    private val glyphs = ArrayList<TextPosition>()
    private val images = mutableListOf<PdfLine>()
    private var count = 0

    override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
        if (operator.name == "Do") {
            val key = operands.firstOrNull() as? COSName
            if (key != null && resources?.isImageXObject(key) == true) {
                val matrix = graphicsState.currentTransformationMatrix
                val rect = currentPage.cropBox
                val width = hypot(matrix.scaleX.toDouble(), matrix.shearY.toDouble()).toFloat()
                val height = hypot(matrix.shearX.toDouble(), matrix.scaleY.toDouble()).toFloat()
                if (width <= 1f || height <= 1f) return
                val extracted = runCatching {
                    val obj = resources.getXObject(key) as? PDImageXObject ?: return@runCatching null
                    obj.extractBytesAndExt()
                }.getOrNull()
                if (extracted != null) {
                    val scale = 1000f / rect.width
                    val x = (matrix.translateX - rect.lowerLeftX) * scale
                    val y = (rect.upperRightY - matrix.translateY - height) * scale
                    images += PdfLine(currentPageNo, x, y, x + width * scale,
                        0f, IMAGE_PLACEHOLDER.toString(), jpeg = extracted.first, imageExt = extracted.second)
                }
                return
            }
        }
        super.processOperator(operator, operands)
    }

    private fun PDImageXObject.extractBytesAndExt(): Pair<ByteArray, String>? {
        val stream = cosObject
        val hasMask = runCatching { softMask != null || mask != null }.getOrDefault(false)
        if (!hasMask && stream.getDictionaryObject(COSName.FILTER) == COSName.DCT_DECODE) {
            val raw = runCatching { stream.createRawInputStream().use { input -> input.readBytes() } }.getOrNull()
            if (raw != null && raw.size >= 4 && (raw[0].toInt() and 0xFF) == 0xFF && (raw[1].toInt() and 0xFF) == 0xD8) {
                return raw to "jpg"
            }
        }
        val bitmap = image ?: return null
        val hasAlpha = hasMask || bitmap.hasAlpha()
        val out = ByteArrayOutputStream()
        if (hasAlpha) bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        else bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return out.toByteArray() to (if (hasAlpha) "png" else "jpg")
    }

    private data class LinkRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val target: String)

    private fun linkTargetOf(ann: PDAnnotationLink): String? {
        val action = runCatching { ann.action }.getOrNull()
        val raw = ((action as? PDActionURI)?.uri
            ?: runCatching { action?.cosObject?.getDictionaryObject(COSName.URI) as? COSString }.getOrNull()?.string)
            ?.trim().orEmpty()
        if (raw.isEmpty() || raw.startsWith("#")) return null
        val absolute = when {
            raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
            raw.startsWith("//") -> "https:$raw"
            NON_HTTP_SCHEME.containsMatchIn(raw) -> return null
            else -> runCatching { URI("https://archiveofourown.org/").resolve(raw).toString() }.getOrNull()
        }
        return absolute?.let(LinkTargets::external)
    }
    private var missing = 0
    private val mappings = mutableMapOf<COSStream, Map<Int, Char>>()

    // Type 3 字体的 ToUnicode 区间跨字节进位时，PDFBox 2.0 可能回退到拉丁字形，仅采用显式区间。
    private fun decode(g: TextPosition): String {
        if (g.font !is PDType3Font || g.characterCodes.size != 1) return g.unicode
        val cmap = g.font.cosObject.getDictionaryObject(COSName.TO_UNICODE) as? COSStream ?: return g.unicode
        val table = mappings.getOrPut(cmap) {
            val bytes = ByteArray(65536)
            val n = cmap.createInputStream().use { it.readFullyUpTo(bytes) }
            type3Ranges(String(bytes, 0, n, Charsets.US_ASCII))
        }
        return table[g.characterCodes[0]]?.toString() ?: g.unicode
    }

    private fun InputStream.readFullyUpTo(bytes: ByteArray): Int {
        var offset = 0
        while (offset < bytes.size) {
            val n = read(bytes, offset, bytes.size - offset)
            if (n <= 0) break
            offset += n
        }
        return offset
    }

    override fun processTextPosition(text: TextPosition) {
        if (++count % 4096 == 0) checkActive()
        require(count <= 5_000_000 && glyphs.size < 60_000) { "PDF 文字数量超出限制。" }
        if (text.unicode.isNullOrEmpty() || text.unicode == "�") missing++
        else glyphs.add(text)
    }

    override fun endPage(page: PDPage) {
        checkActive()
        require(missing <= 10 + count / 50) { "PDF 含过多无法识别的字符（可能为扫描件）。" }
        val pageStart = lines.size
        val width = page.cropBox.width
        val height = page.cropBox.height
        require(width in 1f..20000f && height in 1f..20000f) { "PDF 页面尺寸异常。" }
        val scale = 1000f / width
        val linkRects = runCatching {
            page.annotations.filterIsInstance<PDAnnotationLink>().mapNotNull { ann ->
                val target = linkTargetOf(ann) ?: return@mapNotNull null
                val box = ann.rectangle ?: return@mapNotNull null
                val x0 = (box.lowerLeftX - page.cropBox.lowerLeftX) * scale
                val x1 = (box.upperRightX - page.cropBox.lowerLeftX) * scale
                val y0 = (page.cropBox.upperRightY - box.upperRightY) * scale
                val y1 = (page.cropBox.upperRightY - box.lowerLeftY) * scale
                LinkRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), target)
            }
        }.getOrDefault(emptyList())
        val rows = glyphs.sortedBy { it.yDirAdj }
        var start = 0
        while (start < rows.size) {
            val first = rows[start]
            var end = start + 1
            while (end < rows.size && rows[end].yDirAdj - first.yDirAdj < first.yScale.coerceAtLeast(1f) * .32f) end++
            val row = rows.subList(start, end).sortedBy { it.xDirAdj }
            val value = StringBuilder()
            val runs = mutableListOf<InlineFormat>()
            val charLinks = ArrayList<String?>()
            var left = row.first().xDirAdj
            var right = left
            var size = 0f
            fun finish() {
                val text = value.toString().trimEnd()
                if (text.isNotBlank()) {
                    val links = mutableListOf<LinkFormat>()
                    var i = 0
                    while (i < text.length) {
                        val target = charLinks.getOrNull(i)
                        if (target == null) {
                            i++
                            continue
                        }
                        var j = i + 1
                        while (j < text.length && charLinks.getOrNull(j) == target) j++
                        links += LinkFormat(i, j, target, LinkKind.EXTERNAL)
                        i = j
                    }
                    lines.add(PdfLine(currentPageNo, left * scale, first.yDirAdj * scale,
                        right * scale, size * scale, text, runs.toList(), links = links))
                }
                value.clear()
                runs.clear()
                charLinks.clear()
                size = 0f
            }
            var previous: TextPosition? = null
            for (g in row) {
                val ch = decode(g).replace('\u00a0', ' ').replace('\u0001', ' ').replace(IMAGE_PLACEHOLDER, ' ')
                val em = g.yScale.coerceAtLeast(1f)
                val gap = g.xDirAdj - right
                if (previous?.unicode == ch && abs(previous.xDirAdj - g.xDirAdj) < em * .05f) continue
                previous = g
                if (ch.isBlank()) continue
                if (gap > em * 2.9f) finish()
                val linkTarget = if (linkRects.isEmpty()) null else {
                    val gx = (g.xDirAdj + g.widthDirAdj / 2f) * scale
                    val gy = (g.yDirAdj - em * .4f) * scale
                    linkRects.firstOrNull { gx >= it.x0 && gx <= it.x1 && gy >= it.y0 && gy <= it.y1 }?.target
                }
                if (value.isEmpty()) left = g.xDirAdj
                else if (gap > em * .16f && !(value.last().code > 0x2fff && ch.first().code > 0x2fff)) {
                    value.append(' ')
                    charLinks.add(charLinks.lastOrNull() ?: linkTarget)
                }
                val font = g.font.name.orEmpty()
                val bold = font.contains("bold", true)
                val italic = font.contains("italic", true) || font.contains("oblique", true)
                if (bold || italic) {
                    val last = runs.lastOrNull()
                    val from = if (last != null && last.bold == bold && last.italic == italic &&
                        value.length - last.end <= 1 && value.substring(last.end).isBlank()) runs.removeAt(runs.lastIndex).start else value.length
                    runs.add(InlineFormat(from, value.length + ch.length, bold, italic))
                }
                value.append(ch)
                repeat(ch.length) { charLinks.add(linkTarget) }
                right = g.xDirAdj + g.widthDirAdj
                size = maxOf(size, em)
            }
            finish()
            start = end
        }
        if (images.isNotEmpty()) {
            lines.addAll(images)
            lines.subList(pageStart, lines.size).sortBy { it.y }
            images.clear()
        }
        glyphs.clear()
    }
}

internal fun type3Ranges(cmap: String): Map<Int, Char> {
    val result = mutableMapOf<Int, Char>()
    val range = Regex("""<([0-9a-fA-F]{2})>\s*<([0-9a-fA-F]{2})>\s*<([0-9a-fA-F]{4})>""")
    for (block in cmap.split("beginbfrange").drop(1)) {
        for (match in range.findAll(block.substringBefore("endbfrange"))) {
            val (first, last, unicode) = match.groupValues.drop(1).map { it.toInt(16) }
            for (code in first..last) {
                val value = unicode + code - first
                if (value in 32..0xd7ff || value in 0xe000..0xfffd) result[code] = value.toChar()
            }
        }
    }
    return result
}
