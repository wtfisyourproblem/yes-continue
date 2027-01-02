package org.ao3reader.core.parsing

import org.ao3reader.core.model.HrefTarget
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.model.withOrd
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element

class MobiBookParser : BookParser {
    override fun supports(fileName: String): Boolean = fileName.endsWith(".mobi", ignoreCase = true)

    override fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        require(bytes.size > 86) { "MOBI 文件过短，无法读取文件头。" }
        val recordCount = u16(bytes, 76)
        require(recordCount > 0 && 78 + recordCount * 8 <= bytes.size) { "MOBI 的 PalmDB 记录表无效。" }
        val offsets = (0 until recordCount).map { u32(bytes, 78 + it * 8).toInt() }
        require(offsets.all { it in 0 until bytes.size }) { "MOBI 记录偏移无效。" }
        fun record(index: Int): ByteArray {
            val start = offsets[index]
            val end = offsets.getOrNull(index + 1) ?: bytes.size
            require(start <= end && end <= bytes.size) { "MOBI 记录范围无效。" }
            return bytes.copyOfRange(start, end)
        }

        val first = record(0)
        if (first.size < 24 || asciiString(first, 16, 4) != "MOBI") {
            val all = asciiString(bytes)
            if (all.contains("BOUNDARY") || all.contains("KF8")) {
                throw IllegalArgumentException("这是 KF8/AZW3 格式，当前版本仅支持 MOBI7 与 EPUB。请先用 Calibre 转换为 EPUB。")
            }
            throw IllegalArgumentException("不是受支持的 MOBI 电子书。")
        }

        val compression = u16(first, 0)
        val textLength = u32(first, 4)
        val textRecords = u16(first, 8)
        val encryption = u16(first, 12)
        require(encryption == 0) { "受 DRM 保护的 MOBI 无法导入。" }
        require(textRecords in 1..(recordCount - 1)) { "MOBI 文本记录数量无效。" }
        val mobiHeaderLength = u32(first, 20)
        val encoding = u32(first, 28)
        val charsetName = if (encoding == 65001L) "UTF-8" else "windows-1252"
        val exth = readExth(first, 16 + mobiHeaderLength, charsetName)

        // 每条文本记录解压后 = recordSize 字节正文 + 尾部若干字节的「附加数据项」。
        val recordSize = u16(first, 10).takeIf { it in 512..8192 } ?: 4096
        val textBytesOut = ByteBufferOut()
        var written = 0
        for (index in 1..textRecords) {
            if (written >= textLength) break
            val raw = record(index)
            val decoded = when (compression) {
                1 -> raw
                2 -> decompressPalmDoc(raw, maxOutput = recordSize + trailingDataLimit)
                17480 -> throw IllegalArgumentException("暂不支持 HUFF/CDIC 压缩的 MOBI，请转换为 EPUB。")
                else -> throw IllegalArgumentException("不支持的 MOBI 压缩方式：$compression")
            }
            val remaining = (textLength - written).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            val expected = minOf(recordSize, remaining)
            val take = minOf(decoded.size, expected)
            textBytesOut.write(decoded, 0, take)
            written += take
        }
        val textBytes = textBytesOut.toByteArray()
        val html = (decodeBytesWithCharset(textBytes, 0, textBytes.size, charsetName, strict = false)
            ?: textBytes.decodeToString()).replace("\u0000", "")
        require(html.isNotBlank()) { "MOBI 中没有可阅读的文本。" }

        // recindex 是 1-based 的 PDB 记录号；缓存按 0-based 记录索引保存字节（null 表示非图像/越界，避免重复切分）。
        val recordByteCache = HashMap<Int, ByteArray?>()
        val imageRecordBytes: (Int) -> ByteArray? = { recindex ->
            val zeroBased = recindex - 1
            if (recindex <= 0) {
                null
            } else if (recordByteCache.containsKey(zeroBased)) {
                recordByteCache[zeroBased]
            } else {
                val loaded = loadImageRecord(zeroBased, offsets, bytes)
                recordByteCache[zeroBased] = loaded
                loaded
            }
        }
        val bytesForSyntheticSrc: (String) -> ByteArray? = { src ->
            val recindex = src.takeIf { it.startsWith(MOBI_IMAGE_SRC_PREFIX) }
                ?.removePrefix(MOBI_IMAGE_SRC_PREFIX)?.toIntOrNull()
            recindex?.let(imageRecordBytes)
        }

        val recordTitle = readFullName(first, charsetName)
        val title = sequenceOf(
            exth[503]?.firstOrNull(),
            exth[99]?.firstOrNull(),
            recordTitle,
            metaContent(html, "title"),
            fileName.substringBeforeLast('.'),
        ).firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
        val author = sequenceOf(
            exth[100]?.firstOrNull(),
            metaContent(html, "author"),
        ).firstOrNull { !it.isNullOrBlank() }?.trim() ?: "Unknown creator"
        val language = exth[524]?.firstOrNull()?.trim().orEmpty()
        val description = exth[103]?.firstOrNull()?.let { raw ->
            runCatching { HtmlText.withBreaks(Ksoup.parse(raw).body()) }.getOrNull()
        }.orEmpty()
        val subjects = exth[105].orEmpty()
        val keywords = metaContent(html, "keywords").orEmpty()
            .takeIf(String::isNotBlank)
            ?.let(::listOf)
            .orEmpty()
        val classified = MobiMetadataClassifier.classify(subjects + keywords)
        val sourceUrl = exth[112]?.firstOrNull()?.trim()?.takeIf(String::isNotBlank)

        val content = parseContent(html, imageRecordBytes, bytesForSyntheticSrc)
        val chapters = content.chapters
        require(chapters.isNotEmpty()) { "MOBI 中没有找到正文。" }
        val front = content.frontMatter
        val computedWordCount = chapters.sumOf { WordCounter.count(it.paragraphs.joinToString(" ")) }
        return ParsedBook(
            title = HtmlText.decodeTitleEntities(title.ifBlank { fileName.substringBeforeLast('.') }),
            author = author,
            rating = front.rating.ifBlank { classified.rating },
            warnings = TagSanitizer.cleanWarnings(front.warnings.ifEmpty { classified.warnings }),
            category = front.category.ifBlank { classified.category },
            fandoms = front.fandoms.ifEmpty { classified.fandoms },
            relationships = front.relationships.ifEmpty { classified.relationships },
            characters = front.characters.ifEmpty { classified.characters },
            additionalTags = front.additionalTags.ifEmpty { classified.additionalTags },
            language = front.language.ifBlank { language.ifBlank { classified.language } },
            wordCount = front.wordCount ?: computedWordCount,
            publishedChapters = front.publishedChapters ?: chapters.size,
            chapterCount = front.chapterCount ?: chapters.size,
            completion = front.completion ?: WorkCompletion.UNKNOWN,
            summary = front.summary.ifBlank { content.summary }.ifBlank { description },
            sourceName = fileName,
            sourceUrl = front.sourceUrl.ifBlank { sourceUrl },
            publishedAt = front.publishedAt.ifBlank { null },
            updatedAt = front.updatedAt.ifBlank { null },
            chapters = chapters,
        )
    }

    private data class MobiContent(
        val frontMatter: MobiFrontMatter,
        val summary: String,
        val chapters: List<ParsedChapter>,
    )

    private fun parseContent(
        html: String,
        imageRecordBytes: (Int) -> ByteArray?,
        bytesForSyntheticSrc: (String) -> ByteArray?,
    ): MobiContent {
        val sharedCss = Regex("(?is)<style\\b[^>]*>(.*?)</style>").findAll(html)
            .map { it.groupValues[1] }.joinToString("\n").take(524_288)
        val chunks = html.replace("\uFEFF", "")
            .split(Regex("(?i)<mbp:pagebreak\\s*/?>"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        var front = MobiFrontMatter()
        var summary = ""
        var afterword = ""
        val chapters = mutableListOf<ParsedChapter>()
        val pendingLeadingImages = mutableListOf<ParsedChapter>()
        chunks.forEach { chunk ->
            val document = Ksoup.parse(chunk)
            if (sharedCss.isNotBlank()) document.head().appendElement("style")
                .appendChild(com.fleeksoft.ksoup.nodes.DataNode(sharedCss))
            document.select("script,nav,svg").remove()
            if (MobiFrontMatterParser.isTableOfContents(document)) {
                return@forEach
            }
            extractAfterword(document)?.let { afterword = it }
            if (MobiFrontMatterParser.isEndPage(document)) {
                return@forEach
            }
            if (MobiFrontMatterParser.isFrontMatter(document)) {
                front = mergeFrontMatter(front, MobiFrontMatterParser.parse(document))
                return@forEach
            }
            if (MobiFrontMatterParser.isSummaryPage(document)) {
                val text = MobiFrontMatterParser.summaryText(document)
                if (text.isNotBlank()) summary = text
                return@forEach
            }
            rewriteMobiImages(document, imageRecordBytes)
            parseChapter(document, chapters.size, bytesForSyntheticSrc)?.let { parsed ->
                if (hasReadableBodyText(parsed)) {
                    val merged = if (pendingLeadingImages.isEmpty()) parsed else {
                        pendingLeadingImages.asReversed().fold(parsed) { acc, extra ->
                            mergeImageOnlyChapter(acc, extra, prepend = true)
                        }.also { pendingLeadingImages.clear() }
                    }
                    chapters += merged
                } else if (parsed.images.isNotEmpty()) {
                    // 纯插图页不自立成章，避免改变章数与后续章节下标：优先并入前章，书首插图暂存给首章。
                    if (chapters.isNotEmpty()) {
                        val lastIndex = chapters.lastIndex
                        chapters[lastIndex] = mergeImageOnlyChapter(chapters[lastIndex], parsed, prepend = false)
                    } else {
                        pendingLeadingImages += parsed
                    }
                }
            }
        }
        if (chapters.isEmpty()) {
            val document = Ksoup.parse(html)
            document.select("script,nav,svg").remove()
            if (MobiFrontMatterParser.isFrontMatter(document)) {
                front = mergeFrontMatter(front, MobiFrontMatterParser.parse(document))
            }
            if (summary.isBlank() && MobiFrontMatterParser.isSummaryPage(document)) {
                summary = MobiFrontMatterParser.summaryText(document)
            }
            rewriteMobiImages(document, imageRecordBytes)
            val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
            val audios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
            val imageRefs = mutableListOf<HtmlText.ImageRef>()
            val rawParagraphs = HtmlText.paragraphs(
                document.body(),
                images = imageRefs,
                formats = formats,
                resolveHref = ::mobiHrefResolver,
                audios = audios,
            )
            if (rawParagraphs.isNotEmpty()) {
                val images = bodyImages(rawParagraphs, rawParagraphs.indices.toList(), imageRefs, bytesForSyntheticSrc)
                chapters += ParsedChapter(0, "正文", rawParagraphs, formatting = formats, audios = audios, images = images)
            }
        }
        if (afterword.isNotBlank() && chapters.isNotEmpty()) {
            val last = chapters.lastIndex
            chapters[last] = chapters[last].copy(afterword = afterword)
        }
        return MobiContent(front, summary, chapters)
    }

    private fun extractAfterword(document: com.fleeksoft.ksoup.nodes.Document): String? {
        val root = document.selectFirst("#afterword")
            ?: document.selectFirst("div.afterword")
            ?: document.selectFirst("#work_endnotes")
            ?: return null
        val notesRoot = root.selectFirst("#work_endnotes") ?: root
        notesRoot.select("h1,h2,h3,h4,h5,h6,.message,.series,.inspired_by,#work_series").remove()
        notesRoot.select("p").filter { element ->
            val text = element.text().trim()
            text.length <= 220 && (
                text.startsWith("Please drop by the Archive", ignoreCase = true) ||
                    text.contains("let the creator know if you enjoyed their work", ignoreCase = true)
                )
        }.forEach { it.remove() }
        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val text = HtmlText.paragraphs(notesRoot, formats = formats, resolveHref = ::mobiHrefResolver)
            .joinToString("\n\n")
            .trim()
        root.remove()
        return text.ifBlank { null }
    }


    private fun parseChapter(
        document: com.fleeksoft.ksoup.nodes.Document,
        index: Int,
        bytesForSyntheticSrc: (String) -> ByteArray?,
    ): ParsedChapter? {
        val alignmentContext = HtmlText.alignmentContext(document)
        val elements = document.select("p,h1,h2,h3,h4,h5,h6,div")
        val titleElement = elements.firstOrNull { MobiFrontMatterParser.isChapterTitle(it.text()) }
        val headingTitle = titleElement?.let { HtmlText.cleanHeading(it.text()) }
            ?.ifBlank { "Chapter ${index + 1}" }
            ?: "Chapter ${index + 1}"
        // 先提取尾注再移除标题，缺少分页符时下一章标题是尾注的结束边界。
        val endLabel = document.select("p, h1, h2, h3, h4, h5, h6")
            .firstOrNull { isEndNotesLabel(it.text()) }
        var endNotes = ""
        if (endLabel != null) {
            val scan = collectNotesRegion(endLabel, notesOnly = false)
            endNotes = scan.text
            scan.nodes.forEach { it.remove() }
            endLabel.remove()
        }
        val titleAlignment = alignmentContext.alignmentOf(titleElement)
        val titleLanguageTag = alignmentContext.languageOf(titleElement)
        titleElement?.remove()
        elements.take(4)
            .filter { it.normalName() !in setOf("h1", "h2", "h3", "h4", "h5", "h6") && HtmlText.cleanHeading(it.text()) == headingTitle }
            .forEach { it.remove() }

        var chapterSummary = ""
        document.select("p,h2,h3,h4,h5,h6")
            .firstOrNull { labelText(it.text()).startsWith("Chapter Summary", ignoreCase = true) }
            ?.let { label ->
                val next = label.nextElementSibling()
                if (next != null && (next.normalName() == "blockquote" || next.hasClass("userstuff"))) {
                    chapterSummary = HtmlText.withBreaks(next).trim()
                    next.remove()
                }
                label.remove()
            }

        var startNotes = ""
        document.select("p,h2,h3,h4,h5,h6")
            .firstOrNull { isStartNotesLabel(it.text()) }
            ?.let { label ->
                val scan = collectNotesRegion(label, notesOnly = true)
                startNotes = scan.text
                scan.nodes.forEach { it.remove() }
                label.remove()
            }

        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val rawAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val imageRefs = mutableListOf<HtmlText.ImageRef>()
        val rawParagraphs = alignmentContext.paragraphs(
            document.body(),
            images = imageRefs,
            formats = formats,
            resolveHref = ::mobiHrefResolver,
            audios = rawAudios,
        )
        val keep = rawParagraphs.indices.filterNot { rawParagraphs[it].contains(seeEndOfChapterPlaceholder, ignoreCase = true) }
        val paragraphs = keep.map { rawParagraphs[it] }.toMutableList()
        val keptFormats = keep.map { formats[it] }.toMutableList()
        val retained = keep.toMutableList()
        while (keptFormats.firstOrNull()?.headingLevel == 0 && paragraphs.firstOrNull()?.let { HtmlText.cleanHeading(it) == headingTitle } == true) {
            paragraphs.removeAt(0)
            keptFormats.removeAt(0)
            retained.removeAt(0)
        }
        if (paragraphs.isEmpty()) return null
        val audios = rawAudios.mapNotNull { audio ->
            retained.indexOf(audio.paragraphIndex).takeIf { it >= 0 }?.let { audio.copy(paragraphIndex = it) }
        }
        val images = bodyImages(rawParagraphs, retained, imageRefs, bytesForSyntheticSrc)
        return ParsedChapter(
            index = index,
            title = HtmlText.decodeTitleEntities(headingTitle),
            paragraphs = paragraphs,
            audios = audios,
            images = images,
            notes = startNotes.trim(),
            endNotes = endNotes.trim(),
            chapterSummary = chapterSummary.trim(),
            formatting = keptFormats,
            titleAlignment = titleAlignment,
            titleLanguageTag = titleLanguageTag,
        )
    }

    private fun mergeFrontMatter(first: MobiFrontMatter, second: MobiFrontMatter): MobiFrontMatter =
        MobiFrontMatter(
            rating = first.rating.ifBlank { second.rating },
            warnings = first.warnings.ifEmpty { second.warnings },
            category = first.category.ifBlank { second.category },
            fandoms = first.fandoms.ifEmpty { second.fandoms },
            relationships = first.relationships.ifEmpty { second.relationships },
            characters = first.characters.ifEmpty { second.characters },
            additionalTags = first.additionalTags.ifEmpty { second.additionalTags },
            language = first.language.ifBlank { second.language },
            summary = first.summary.ifBlank { second.summary },
            sourceUrl = first.sourceUrl.ifBlank { second.sourceUrl },
            publishedAt = first.publishedAt.ifBlank { second.publishedAt },
            updatedAt = first.updatedAt.ifBlank { second.updatedAt },
            wordCount = first.wordCount ?: second.wordCount,
            publishedChapters = first.publishedChapters ?: second.publishedChapters,
            chapterCount = first.chapterCount ?: second.chapterCount,
            completion = first.completion ?: second.completion,
        )

    private fun isStartNotesLabel(text: String): Boolean =
        startNotesLabel.matches(labelText(text))

    private fun isEndNotesLabel(text: String): Boolean =
        endNotesLabel.matches(labelText(text))

    private val startNotesLabel = Regex("(?i)^(chapter\\s+)?notes?\\s*:?$|^(章前|本章|作者)?注释$")

    private val endNotesLabel = Regex(
        "(?i)^(chapter\\s+)?end\\s+notes?\\s*:?$|^尾注$|^(章末|文末|末尾)(章)?注释$",
    )

    private fun labelText(value: String): String = value.replace(labelNoise, "").trim()

    private val labelNoise = Regex("[\\u0000-\\u001F\\u007F\\uFFFD]")

    private fun collectNotesRegion(label: Element, notesOnly: Boolean): NotesScan {
        val nodes = mutableListOf<Element>()
        val builder = StringBuilder()
        var node = label.nextElementSibling()
        var blanks = 0
        while (node != null && nodes.size < maxNotesBlocks) {
            if (node.normalName() in headingTags) break
            if (MobiFrontMatterParser.isChapterTitle(node.text())) break
            val noteLike = node.normalName() == "blockquote" || node.hasClass("userstuff")
            if (notesOnly && !noteLike) break
            val text = HtmlText.withBreaks(node)
            if (text.isBlank()) {
                blanks++
                nodes.add(node)
                node = node.nextElementSibling()
                if (blanks >= maxNotesBlankRun && builder.isNotEmpty()) break
                continue
            }
            if (text.contains(seeEndOfChapterPlaceholder, ignoreCase = true)) {
                blanks = 0
                nodes.add(node)
                node = node.nextElementSibling()
                continue
            }
            if (builder.length + text.length > maxNotesChars) break
            blanks = 0
            nodes.add(node)
            if (builder.isEmpty()) builder.append(text) else builder.append("\n\n").append(text)
            node = node.nextElementSibling()
        }
        return NotesScan(nodes, builder.toString().trim())
    }

    private class NotesScan(val nodes: List<Element>, val text: String)

    private val headingTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private val maxNotesBlocks = 50

    /** 连续这么多空块才认定注释结束，避免空段落把注释提前截断。 */
    private val maxNotesBlankRun = 4

    private val maxNotesChars = 8000

    private val trailingDataLimit = 64

    private val seeEndOfChapterPlaceholder = "See the end of the chapter for"

    private fun metaContent(html: String, name: String): String? {
        val regex = Regex(
            "(?is)<meta\\s+[^>]*(?:name|property)\\s*=\\s*[\"']${Regex.escape(name)}[\"'][^>]*content\\s*=\\s*[\"']([^\"']*)[\"']",
        )
        return regex.find(html)?.groupValues?.get(1)
    }

    private fun readFullName(first: ByteArray, charsetName: String): String {
        if (first.size < 108) return ""
        val offset = u32(first, 100).toInt()
        val length = u32(first, 104).toInt()
        if (offset <= 0 || length <= 0 || offset + length > first.size) return ""
        return (decodeBytesWithCharset(first, offset, length, charsetName, strict = false) ?: "")
            .trim('\u0000', ' ')
    }

    private fun readExth(first: ByteArray, start: Long, charsetName: String): Map<Int, List<String>> {
        val offset = start.toInt()
        if (offset <= 0 || offset + 12 > first.size || asciiString(first, offset, 4) != "EXTH") {
            return emptyMap()
        }
        val headerLength = u32(first, offset + 4).coerceAtMost((first.size - offset).toLong()).toInt()
        val count = u32(first, offset + 8).coerceAtMost(10_000).toInt()
        val end = minOf(first.size, offset + headerLength)
        val result = linkedMapOf<Int, MutableList<String>>()
        var cursor = offset + 12
        repeat(count) {
            if (cursor + 8 > end) return@repeat
            val type = u32(first, cursor).toInt()
            val length = u32(first, cursor + 4).toInt()
            if (length < 8 || cursor + length > end) return@repeat
            val value = (decodeBytesWithCharset(first, cursor + 8, length - 8, charsetName, strict = false) ?: "")
                .trim('\u0000', ' ')
            if (value.isNotBlank()) {
                result.getOrPut(type) { mutableListOf() }.add(value)
            }
            cursor += length
        }
        return result.mapValues { it.value.toList() }
    }


    private fun decompressPalmDoc(input: ByteArray, maxOutput: Int): ByteArray {
        val cap = maxOutput.coerceIn(64, 64 * 1024 * 1024)
        var output = ByteArray(maxOf(256, cap + 16))
        var size = 0
        fun emit(value: Int) {
            if (size >= cap) return
            if (size == output.size) output = output.copyOf(minOf(cap, output.size * 2 + 16))
            output[size++] = value.toByte()
        }
        var index = 0
        while (index < input.size && size < cap) {
            val value = input[index++].toInt() and 0xFF
            when {
                value == 0 -> emit(0)
                value in 1..8 -> repeat(value) {
                    if (index < input.size && size < cap) emit(input[index++].toInt())
                }
                value in 9..0x7F -> emit(value)
                value in 0x80..0xBF -> {
                    if (index >= input.size) break
                    val next = input[index++].toInt() and 0xFF
                    val pair = (value shl 8) or next
                    val distance = (pair ushr 3) and 0x7FF
                    val length = (pair and 7) + 3
                    var from = size - distance
                    if (from >= 0) repeat(length) {
                        if (from < size && size < cap) emit(output[from++].toInt())
                    }
                }
                else -> {
                    emit(' '.code)
                    emit(value xor 0x80)
                }
            }
        }
        return output.copyOf(size)
    }

    private fun u16(bytes: ByteArray, index: Int): Int {
        if (index < 0 || index + 2 > bytes.size) return 0
        return ((bytes[index].toInt() and 0xFF) shl 8) or (bytes[index + 1].toInt() and 0xFF)
    }

    private fun u32(bytes: ByteArray, index: Int): Long {
        if (index < 0 || index + 4 > bytes.size) return 0
        return ((bytes[index].toLong() and 0xFF) shl 24) or
            ((bytes[index + 1].toLong() and 0xFF) shl 16) or
            ((bytes[index + 2].toLong() and 0xFF) shl 8) or
            (bytes[index + 3].toLong() and 0xFF)
    }

    private fun mobiHrefResolver(raw: String): HrefTarget? =
        LinkTargets.external(raw)?.let { HrefTarget(it, LinkKind.EXTERNAL) }

    /**
     * 把带有效 recindex 的 <img> 改写为合成 src，方便复用正文 [HtmlText.paragraphs] 的图片占位流程。
     * 取不到内嵌字节且 src 非 http(s) 外链的图片清掉 src，避免出现无字节、无法下载的孤儿占位段。
     */
    private fun rewriteMobiImages(
        document: com.fleeksoft.ksoup.nodes.Document,
        imageRecordBytes: (Int) -> ByteArray?,
    ) {
        for (img in document.select("img")) {
            val recindex = img.attr("recindex").trim().toIntOrNull()
            if (recindex != null && recindex > 0 && imageRecordBytes(recindex) != null) {
                img.removeAttr("data-src")
                img.removeAttr("data-original")
                img.removeAttr("srcset")
                img.attr("src", MOBI_IMAGE_SRC_PREFIX + recindex)
            } else {
                val currentSrc = img.attr("src").trim()
                if (!currentSrc.startsWith("https://", true) && !currentSrc.startsWith("http://", true)) {
                    img.removeAttr("src")
                    img.removeAttr("data-src")
                    img.removeAttr("data-original")
                    img.removeAttr("srcset")
                }
            }
        }
    }

    private fun loadImageRecord(zeroBased: Int, offsets: List<Int>, fileBytes: ByteArray): ByteArray? {
        if (zeroBased !in offsets.indices) return null
        val start = offsets[zeroBased]
        val end = offsets.getOrNull(zeroBased + 1) ?: fileBytes.size
        val size = end - start
        if (start < 0 || size !in 4..MAX_MOBI_IMAGE_BYTES || end > fileBytes.size) return null
        val slice = fileBytes.copyOfRange(start, end)
        return slice.takeIf { sniffImageExtension(it) != "bin" }
    }

    private fun sniffImageExtension(bytes: ByteArray): String {
        fun at(i: Int): Int = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "jpg"
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> "png"
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 -> "gif"
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 -> "webp"
            at(0) == 0x42 && at(1) == 0x4D -> "bmp"
            else -> "bin"
        }
    }

    /** 按存活下来的图片占位段顺序配对 [refs]，保证正文占位段数量与 images 一一对应、ord 连续。 */
    private fun bodyImages(
        rawParagraphs: List<String>,
        retainedRawIndices: List<Int>,
        refs: List<HtmlText.ImageRef>,
        bytesForSyntheticSrc: (String) -> ByteArray?,
    ): List<ParsedImage> {
        val ordByRaw = IntArray(rawParagraphs.size) { -1 }
        var counter = 0
        rawParagraphs.forEachIndexed { i, para ->
            if (para.isImageParagraph()) ordByRaw[i] = counter++
        }
        val keptRefs = retainedRawIndices.mapNotNull { rawIndex ->
            val ord = ordByRaw.getOrElse(rawIndex) { -1 }
            if (ord >= 0) refs.getOrNull(ord) else null
        }
        return keptRefs.mapIndexed { ord, ref ->
            val bytes = bytesForSyntheticSrc(ref.src)
            ParsedImage(
                ord = ord,
                sourceUrl = ref.src,
                alt = ref.alt,
                bytes = bytes,
                ext = bytes?.let(::sniffImageExtension).orEmpty(),
            )
        }
    }

    private fun hasReadableBodyText(chapter: ParsedChapter): Boolean =
        chapter.paragraphs.any { it.isNotBlank() && !it.isImageParagraph() }

    /** 纯插图页并入相邻章节正文末尾（或前置到相邻章节开头），不额外产生章节。 */
    private fun mergeImageOnlyChapter(
        target: ParsedChapter,
        extra: ParsedChapter,
        prepend: Boolean,
    ): ParsedChapter {
        val mergedParagraphs = if (prepend) extra.paragraphs + target.paragraphs else target.paragraphs + extra.paragraphs
        val mergedFormats = if (prepend) extra.formatting + target.formatting else target.formatting + extra.formatting
        val mergedImages = if (prepend) extra.images + target.images else target.images + extra.images
        return target.copy(
            paragraphs = mergedParagraphs,
            formatting = mergedFormats,
            images = mergedImages.mapIndexed { index, image -> image.withOrd(index) },
        )
    }

    private companion object {
        const val MOBI_IMAGE_SRC_PREFIX = "mobi-rec-img://"
        const val MAX_MOBI_IMAGE_BYTES = 8L * 1024 * 1024
    }
}

