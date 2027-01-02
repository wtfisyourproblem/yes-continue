package org.ao3reader.core.parsing

import org.ao3reader.core.model.HrefTarget
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.clipNoteLinks
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.model.withOrd
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser

private val absoluteHref: (String) -> HrefTarget? = { raw ->
    val href = raw.trim()
    if (href.isEmpty() || href.startsWith("#")) {
        null
    } else {
        val absolute = when {
            href.startsWith("http://", true) || href.startsWith("https://", true) -> href
            href.startsWith("//") -> "https:$href"
            else -> null
        }
        absolute?.let(LinkTargets::external)
            ?.let { HrefTarget(it, LinkKind.EXTERNAL) }
    }
}

class EpubBookParser : BookParser {
    override fun supports(fileName: String) = fileName.endsWith(".epub", ignoreCase = true)

    override fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        val entries = readEntries(bytes)
        val containerBytes = entries["META-INF/container.xml"]
            ?: error("EPUB 缺少 META-INF/container.xml。")
        val container = parseXml(containerBytes)
        val opfPath = container.getElementsByTag("rootfile").firstOrNull()?.attr("full-path")
            ?.takeIf(String::isNotBlank)
            ?: error("EPUB 未声明 OPF 包文件。")
        val opfBytes = entries[normalizePath("", opfPath)] ?: error("EPUB 的 OPF 文件不存在。")
        val opf = parseXml(opfBytes)
        val opfBase = opfPath.substringBeforeLast('/', "")

        val manifest = localElements(opf, "item").mapNotNull { item ->
            val id = item.attr("id")
            val href = item.attr("href")
            if (id.isBlank() || href.isBlank()) null else ManifestItem(
                id = id,
                href = href,
                mediaType = item.attr("media-type"),
                properties = item.attr("properties"),
            )
        }.associateBy { it.id }

        val spine = localElements(opf, "itemref").mapNotNull { ref ->
            val id = ref.attr("idref")
            val item = manifest[id] ?: return@mapNotNull null
            val path = normalizePath(opfBase, item.href.substringBefore('#').substringBefore('?'))
            entries[path]?.let { content ->
                val doc = parseHtml(content)
                doc.select("link[href]").filter { it.attr("rel").equals("stylesheet", true) }.forEach { link ->
                    val cssPath = normalizePath(path.substringBeforeLast('/', ""), link.attr("href").substringBefore('?'))
                    entries[cssPath]?.takeIf { it.size <= 524_288 }?.let { css ->
                        doc.head().appendElement("style").appendChild(com.fleeksoft.ksoup.nodes.DataNode(css.decodeToString()))
                    }
                }
                SpineDocument(path, doc)
            }
        }

        val tocTitles = readTocTitles(opf, manifest, entries, opfBase)
        val prefaceRoots = spine.mapNotNull { it.document.selectFirst("#preface") }
        val metadata = Metadata.from(opf, prefaceRoots, spine, fileName)

        // 图片字节按归一后的 zip 内路径索引，解析 <img> 时直接查表，零额外 IO。
        val imageEntries = entries.filterKeys { path ->
            val lower = path.lowercase()
            IMAGE_EXTENSIONS.any { lower.endsWith(".$it") }
        }

        val chapterDocuments = spine.filter { isChapterDocument(it.document) }
        val chapterPaths = mutableListOf<MutableList<String>>()
        val chapters = if (chapterDocuments.isNotEmpty()) {
            // EPUB 与 HTML 都将 afterword 并入末章，保持章数一致。
            val bodyChapters = parseAo3Chapters(chapterDocuments, tocTitles, imageEntries, chapterPaths)
            val afterword = parseAfterword(spine)
            if (afterword != null && bodyChapters.isNotEmpty()) {
                val last = bodyChapters.last()
                bodyChapters.dropLast(1) + last.copy(
                    afterword = afterword.text,
                    afterwordLinks = afterword.groups,
                    afterwordFormatting = afterword.formats,
                    // 后记图片排在视觉流最后，ord 在整章列表末尾续编。
                    images = last.images + resolveImages(afterword.images, imageEntries)
                        .map { it.withOrd(last.images.size + it.ord) },
                    audios = last.audios + afterword.audios.mapIndexed { i, audio ->
                        audio.copy(paragraphIndex = AFTERWORD_AUDIO_PARAGRAPH_BASE - i)
                    },
                )
            } else {
                bodyChapters
            }
        } else {
            parseBodyChapters(spine, tocTitles, metadata, imageEntries, chapterPaths)
        }
        require(chapters.isNotEmpty()) { "EPUB 中没有找到可阅读的章节。" }

        val stats = ChapterStatsParser.parse(metadata.stats)
        val words = Regex("(?i)Words?:\\s*([\\d,]+)").find(metadata.stats)
            ?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            ?: chapters.sumOf { WordCounter.count(it.paragraphs.joinToString(" ")) }
        val published = stats.published ?: chapters.size
        val total = stats.total ?: if (stats.published == null) chapters.size else null

        return ParsedBook(
            title = HtmlText.decodeTitleEntities(metadata.title.ifBlank { fileName.substringBeforeLast('.') }),
            author = metadata.author.ifBlank { "Unknown creator" },
            rating = metadata.rating,
            warnings = metadata.warnings,
            category = metadata.category,
            fandoms = metadata.fandoms,
            relationships = metadata.relationships,
            characters = metadata.characters,
            additionalTags = metadata.additionalTags,
            language = metadata.language,
            wordCount = words,
            publishedChapters = published,
            chapterCount = total,
            completion = stats.completion,
            summary = metadata.summary,
            summaryLinks = metadata.summaryLinks,
            sourceName = fileName,
            sourceUrl = metadata.sourceUrl,
            publishedAt = metadata.publishedAt.ifBlank { null },
            updatedAt = metadata.updatedAt.ifBlank { null },
            chapters = resolveChapterLinks(chapters, chapterPaths),
        )
    }

    private fun readEntries(bytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        var textTotal = 0L
        var imageTotal = 0L
        readZipEntries(
            bytes = bytes,
            maxEntryBytes = { name ->
                val lower = name.lowercase()
                when {
                    IMAGE_EXTENSIONS.any { lower.endsWith(".$it") } -> 12 * 1024 * 1024
                    lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm") ||
                        lower.endsWith(".xml") || lower.endsWith(".opf") || lower.endsWith(".ncx") ||
                        lower.endsWith(".css") -> 64 * 1024 * 1024
                    else -> null
                }
            },
            onEntry = { name, data ->
                val lower = name.lowercase()
                if (IMAGE_EXTENSIONS.any { lower.endsWith(".$it") }) {
                    imageTotal += data.size
                    require(imageTotal <= 200L * 1024 * 1024) { "EPUB 中的图片总量过大。" }
                } else {
                    textTotal += data.size
                    require(textTotal <= 256L * 1024 * 1024) { "EPUB 解压后内容过大。" }
                }
                result[normalizePath("", name)] = data
            },
        )
        return result
    }

    private fun isChapterDocument(document: Document): Boolean {
        if (document.selectFirst("#chapters") != null || document.selectFirst(".chapter") != null) return true
        if (document.selectFirst("#preface") != null || document.selectFirst("#afterword") != null) return false
        if (document.select("img").isNotEmpty() || document.select("svg image").isNotEmpty()) return true
        return document.selectFirst("#workskin") != null
    }

    private fun parseBodyChapters(
        spine: List<SpineDocument>,
        tocTitles: Map<String, String>,
        metadata: Metadata,
        imageEntries: Map<String, ByteArray>,
        pathsOut: MutableList<MutableList<String>>,
    ): List<ParsedChapter> {
        val chapters = mutableListOf<ParsedChapter>()
        for (spineDoc in spine) {
            val document = spineDoc.document
            val alignmentContext = HtmlText.alignmentContext(document)
            document.select("script, nav").remove()
            val body = document.body()
            val heading = body.selectFirst("h1, h2, h3")?.takeIf { it.text().isNotBlank() }
            val headingTitle = heading?.let { HtmlText.cleanHeading(it.text()) }.orEmpty()
            if (headingTitle.lowercase() in tocHeadingNames) continue
            val tocTitle = tocTitles[spineDoc.path]?.trim().orEmpty()
            val title = tocTitle.ifBlank { headingTitle }
            val atBodyStart = heading != null && heading.parent() === body &&
                body.children().take(heading.elementSiblingIndex()).all { it.text().isBlank() }
            val titleAlignment = if (atBodyStart && headingTitle.isNotBlank() && (tocTitle.isBlank() || tocTitle == headingTitle)) alignmentContext.alignmentOf(heading) else org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
            val titleLanguageTag = if (atBodyStart && headingTitle.isNotBlank() && (tocTitle.isBlank() || tocTitle == headingTitle)) alignmentContext.languageOf(heading) else null
            if (heading != null && atBodyStart) {
                heading.remove()
            }
            val imageRefs = mutableListOf<HtmlText.ImageRef>()
            val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
            val audioRefs = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
            val baseDir = spineDoc.path.substringBeforeLast('/', "")
            val paragraphs = alignmentContext.paragraphs(body, imageRefs, formats, resolveSrc = { raw ->
                if (raw.startsWith("https://", true)) raw else normalizePath(baseDir, raw.substringBefore('#').substringBefore('?'))
            }, resolveHref = epubHrefResolver(spineDoc.path), audios = audioRefs)
            if (paragraphs.isEmpty()) continue
            if (chapters.isEmpty() && spineDoc === spine.first() && paragraphs.all { it.isImageParagraph() }) {
                continue
            }
            if (imageRefs.isEmpty() && paragraphs.size == 1 && (
                    paragraphs[0].equals(metadata.title, ignoreCase = true) ||
                        paragraphs[0].equals(metadata.author, ignoreCase = true)
                    )
            ) {
                continue
            }
            chapters += ParsedChapter(
                index = chapters.size,
                title = HtmlText.decodeTitleEntities(
                    title.ifBlank { metadata.title.trim() }
                        .ifBlank { "第 ${chapters.size + 1} 节" },
                ),
                paragraphs = paragraphs,
                images = resolveImages(imageRefs, imageEntries),
                audios = audioRefs,
                formatting = formats,
                titleAlignment = titleAlignment,
                titleLanguageTag = titleLanguageTag,
            )
            pathsOut += mutableListOf(spineDoc.path)
        }
        return chapters
    }

    private fun parseAo3Chapters(
        documents: List<SpineDocument>,
        tocTitles: Map<String, String>,
        imageEntries: Map<String, ByteArray>,
        pathsOut: MutableList<MutableList<String>>,
    ): List<ParsedChapter> {
        data class Slot(val chapter: ParsedChapter, val hasBody: Boolean, val paths: MutableList<String>)

        val slots = mutableListOf<Slot>()
        documents.forEachIndexed { position, spineDoc ->
            val parsed = parseChapter(spineDoc, position, tocTitles[spineDoc.path], imageEntries)
                ?: return@forEachIndexed
            val hasBody = hasBodyContainer(spineDoc.document)
            val previous = slots.lastOrNull()
            if (previous == null || previous.hasBody || spineDoc.path in tocTitles) {
                slots += Slot(parsed, hasBody, mutableListOf(spineDoc.path))
                return@forEachIndexed
            }
            val head = previous.chapter
            slots[slots.lastIndex] = if (hasBody) {
                val mergedNotesFormats = head.noteFormatting + head.formatting
                val mergedNotesLinks = if (mergedNotesFormats.isNotEmpty()) {
                    mergedNotesFormats.map { it.links }
                } else {
                    head.noteLinks + head.formatting.map { it.links }
                }
                val useParsedEnd = parsed.endNotes.isNotBlank()
                val useHeadSummary = head.chapterSummary.isNotBlank()
                Slot(
                    head.copy(
                        paragraphs = parsed.paragraphs,
                        notes = joinNotes(head.notes, head.paragraphs.joinToString("\n\n")),
                        noteLinks = mergedNotesLinks,
                        noteFormatting = mergedNotesFormats,
                        endNotes = if (useParsedEnd) parsed.endNotes else head.endNotes,
                        endNoteLinks = if (useParsedEnd) parsed.endNoteLinks else head.endNoteLinks,
                        endNoteFormatting = if (useParsedEnd) parsed.endNoteFormatting else head.endNoteFormatting,
                        // head 的注释延续段并入 notes，其占位图（含正文段里的）排在 parsed 之前，ord 重编保持连续。
                        images = reordImages(head.images + parsed.images),
                        formatting = parsed.formatting,
                        chapterSummary = if (useHeadSummary) head.chapterSummary else parsed.chapterSummary,
                        summaryLinks = if (useHeadSummary) head.summaryLinks else parsed.summaryLinks,
                        summaryFormatting = if (useHeadSummary) head.summaryFormatting else parsed.summaryFormatting,
                    ),
                    hasBody = true,
                    paths = (previous.paths + spineDoc.path).toMutableList(),
                )
            } else {
                val mergedNotesFormats = head.noteFormatting + parsed.formatting
                val mergedNotesLinks = if (mergedNotesFormats.isNotEmpty()) {
                    mergedNotesFormats.map { it.links }
                } else {
                    head.noteLinks + parsed.formatting.map { it.links }
                }
                val mergedEndFormats = head.endNoteFormatting + parsed.endNoteFormatting
                val mergedEndLinks = if (mergedEndFormats.isNotEmpty()) {
                    mergedEndFormats.map { it.links }
                } else {
                    head.endNoteLinks + parsed.endNoteLinks
                }
                val useHeadSummary = head.chapterSummary.isNotBlank()
                Slot(
                    head.copy(
                        notes = joinNotes(head.notes, parsed.paragraphs.joinToString("\n\n")),
                        noteLinks = mergedNotesLinks,
                        noteFormatting = mergedNotesFormats,
                        endNotes = joinNotes(head.endNotes, parsed.endNotes),
                        endNoteLinks = mergedEndLinks,
                        endNoteFormatting = mergedEndFormats,
                        chapterSummary = if (useHeadSummary) head.chapterSummary else parsed.chapterSummary,
                        summaryLinks = if (useHeadSummary) head.summaryLinks else parsed.summaryLinks,
                        summaryFormatting = if (useHeadSummary) head.summaryFormatting else parsed.summaryFormatting,
                        // parsed 的注释延续段并入 head.notes，其图片排在 head 之后，ord 重编保持连续。
                        images = reordImages(head.images + parsed.images),
                    ),
                    hasBody = false,
                    paths = (previous.paths + spineDoc.path).toMutableList(),
                )
            }
        }
        slots.forEach { pathsOut += it.paths }
        return slots.mapIndexed { index, slot -> slot.chapter.copy(index = index) }
    }

    private fun hasBodyContainer(document: Document): Boolean =
        document.selectFirst(".userstuff2") != null || document.selectFirst("div.userstuff") != null

    private fun joinNotes(first: String, second: String): String =
        listOf(first, second).filter { it.isNotBlank() }.joinToString("\n\n")

    /** 从 0 起重编图片 ord，保持列表顺序（合并多文档时避免落盘文件名互相覆盖）。 */
    private fun reordImages(images: List<ParsedImage>): List<ParsedImage> =
        images.mapIndexed { index, image -> image.withOrd(index) }

    private val tocHeadingNames = setOf("目录", "目錄", "contents", "table of contents")

    /** 会被读进内存的图片扩展名。判断只看扩展名，具体格式在落盘时按字节复核。 */
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg")

    /** 把 [HtmlText.ImageRef] 配上字节。 */
    private fun resolveImages(
        refs: List<HtmlText.ImageRef>,
        imageEntries: Map<String, ByteArray>,
    ): List<ParsedImage> = refs.mapIndexed { ord, ref ->
        val bytes = imageEntries[ref.src]
        ParsedImage(
            ord = ord,
            sourceUrl = ref.src,
            alt = ref.alt,
            bytes = bytes,
            ext = if (bytes != null) {
                sniffImageExtension(bytes)
            } else {
                ref.src.substringAfterLast('.', "").lowercase()
            },
        )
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

    private class RichNoteBlock(
        val paragraphs: List<String>,
        val formats: List<ParagraphFormat>,
        /** 本块内按出现顺序收集的图片；与块内 `\uFFFC` 占位段一一对应。 */
        val images: List<HtmlText.ImageRef> = emptyList(),
        /** 本块内收集的音频；`paragraphIndex` 是块内段序，组装章节时统一负数化。 */
        val audios: List<org.ao3reader.core.model.ParsedAudio> = emptyList(),
    ) {
        val text: String get() = paragraphs.joinToString("\n\n")
        val groups: List<List<LinkFormat>> get() = formats.map { it.links }
    }

    private fun parseAfterword(spine: List<SpineDocument>): RichNoteBlock? {
        val paragraphs = mutableListOf<String>()
        val formatsOut = mutableListOf<ParagraphFormat>()
        val imagesOut = mutableListOf<HtmlText.ImageRef>()
        val audiosOut = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        spine.forEach { spineDoc ->
            val root = spineDoc.document.selectFirst("#afterword") ?: return@forEach
            val alignmentContext = HtmlText.alignmentContext(spineDoc.document)
            val clone = alignmentContext.cloneWithAlignment(root)
            clone.select("script, nav, .message").remove()
            // 文档里的 h1–h4 摘掉，避免与章标题争夺层级；「后记 / Afterword」由阅读页生成。
            clone.select("h1, h2, h3, h4").remove()
            val formats = mutableListOf<ParagraphFormat>()
            val raw = alignmentContext.paragraphs(
                clone,
                images = imagesOut,
                formats = formats,
                resolveHref = epubHrefResolver(spineDoc.path),
                resolveSrc = epubSrcResolver(spineDoc.path),
                audios = audiosOut,
            )
            raw.indices.forEach { index ->
                val text = raw[index]
                if (text.isBlank() || text.isImageParagraph()) return@forEach
                if (text.contains(afterwordBoilerplate, ignoreCase = true)) return@forEach
                paragraphs += text
                formatsOut += formats.getOrNull(index) ?: ParagraphFormat()
            }
        }
        if (paragraphs.isEmpty() && imagesOut.isEmpty()) return null
        return RichNoteBlock(paragraphs, formatsOut, imagesOut, audiosOut)
    }

    private val afterwordBoilerplate = "drop by the Archive and comment"

    private val xmlEncoding = Regex("""(?i)<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")
    private val metaCharset = Regex("""(?i)<meta[^>]*?charset\s*=\s*["']?([A-Za-z0-9._-]+)""")

    private val gb18030 = "GB18030"
    private val windows1252 = "windows-1252"

    private fun parseChapter(
        spineDoc: SpineDocument,
        index: Int,
        tocTitle: String?,
        imageEntries: Map<String, ByteArray>,
    ): ParsedChapter? {
        val document = spineDoc.document
        val alignmentContext = HtmlText.alignmentContext(document)
        val root = document.selectFirst("#chapters")
            ?: document.selectFirst(".chapter")
            ?: document.selectFirst("#workskin")
            ?: document.body()

        val heading = root.selectFirst(".chapter.preface h3.title")
            ?: root.selectFirst("h3.title")
            ?: root.selectFirst("h2.heading")
            ?: root.selectFirst("h2.title")
            ?: root.selectFirst("h1")
            ?: document.selectFirst("h1")
        val title = HtmlText.decodeTitleEntities(
            HtmlText.cleanHeading(heading?.text().orEmpty())
                .ifBlank { tocTitle.orEmpty() }
                .ifBlank { "Chapter ${index + 1}" },
        )

        // 正文容器要在剥离注释之前确定：注释的兜底扫描以它为边界。
        val bodyRoot = root.select(".userstuff2")
            .maxByOrNull { it.text().length }
            ?: root.select("div.userstuff")
                .maxByOrNull { it.text().length }
            ?: root

        // 先收纳、再剥离：remove() 的范围必须严格等于"已写进 notes 的节点"。
        val collected = mutableListOf<Element>()
        val docHref = epubHrefResolver(spineDoc.path)
        val docSrc = epubSrcResolver(spineDoc.path)

        val summaryRoot = findChapterSummaryRoot(root)
        val summaryImages = mutableListOf<HtmlText.ImageRef>()
        val summaryAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val summaryBlock = summaryRoot?.let { node ->
            collected.add(node)
            notesBlock(node, alignmentContext, docHref, docSrc, summaryImages, summaryAudios)
        }

        val endNotesRoot = findEndNotesRoot(root)
        val endNotesImages = mutableListOf<HtmlText.ImageRef>()
        val endNotesAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val endNotesBlock = endNotesRoot?.let { node ->
            collected.add(node)
            notesBlock(node, alignmentContext, docHref, docSrc, endNotesImages, endNotesAudios)
        }

        val startCandidates = root.select(".notes.module, .notes, div.notes").filter { candidate ->
            candidate !== endNotesRoot &&
                !candidate.id().startsWith("endnotes", ignoreCase = true) &&
                !candidate.hasClass("end")
        }
        startCandidates.forEach { collected.add(it) }
        val startImages = mutableListOf<HtmlText.ImageRef>()
        val startAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val startBlocks = startCandidates
            .map { notesBlock(it, alignmentContext, docHref, docSrc, startImages, startAudios) }
            .filter { block -> block.text.isNotBlank() && !block.text.contains(seeEndPlaceholder, true) }
        var startParagraphs = startBlocks.flatMap { it.paragraphs }
        var startFormats = startBlocks.flatMap { it.formats }

        if (startParagraphs.isEmpty() && bodyRoot !== root) {
            val label = findNotesLabel(root, bodyRoot)
            if (label != null) {
                val scan = collectNotesFrom(label, bodyRoot, alignmentContext, docHref)
                collected.add(label)
                collected.addAll(scan.nodes)
                startParagraphs = scan.paragraphs
                startFormats = scan.formats
            }
        }

        val titleAlignment = if (heading != null && heading.text().isNotBlank() && (heading.parent() === bodyRoot || !heading.parents().contains(bodyRoot))) alignmentContext.alignmentOf(heading) else org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
        val titleLanguageTag = if (heading != null && heading.text().isNotBlank() && (heading.parent() === bodyRoot || !heading.parents().contains(bodyRoot))) alignmentContext.languageOf(heading) else null
        collected.forEach { it.remove() }
        root.select(".endnote-link, div[id^=endnotes], .end.notes, .notes.module.end").remove()
        heading?.takeIf { it.parent() === bodyRoot }?.remove()

        val imageRefs = mutableListOf<HtmlText.ImageRef>()
        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val audioRefs = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        var paragraphs = alignmentContext.paragraphs(bodyRoot, imageRefs, formats, resolveSrc = docSrc, resolveHref = docHref, audios = audioRefs)
        if (paragraphs.size <= 1 && bodyRoot.text().isBlank() && imageRefs.isEmpty()) paragraphs = emptyList()
        if (paragraphs.isEmpty()) return null
        val startBlock = RichNoteBlock(startParagraphs, startFormats, startImages, startAudios)
        return ParsedChapter(
            index = index,
            title = title,
            paragraphs = paragraphs,
            notes = startBlock.text,
            endNotes = endNotesBlock?.text.orEmpty(),
            chapterSummary = summaryBlock?.text.orEmpty(),
            // 视觉流顺序（summary → notes → 正文 → endNotes）与渲染端占位段扫描一致。
            images = resolveImages(summaryImages + startImages + imageRefs + endNotesImages, imageEntries),
            // section 音频负数段号：避开 -1（正文翻译上下文会命中「首段-1」）；播放匹配按 URL。
            audios = audioRefs + (summaryAudios + startAudios + endNotesAudios).mapIndexed { i, audio ->
                audio.copy(paragraphIndex = SECTION_AUDIO_PARAGRAPH_BASE - i)
            },
            formatting = formats,
            titleAlignment = titleAlignment,
            titleLanguageTag = titleLanguageTag,
            noteLinks = startBlock.groups,
            endNoteLinks = endNotesBlock?.groups.orEmpty(),
            summaryLinks = summaryBlock?.groups.orEmpty(),
            noteFormatting = startBlock.formats,
            endNoteFormatting = endNotesBlock?.formats.orEmpty(),
            summaryFormatting = summaryBlock?.formats.orEmpty(),
        )
    }

    private fun findChapterSummaryRoot(root: Element): Element? {
        val chapterRoot = root.selectFirst(".chapter") ?: root
        return chapterRoot.selectFirst(".summary.module, .summary, div.summary")
    }

    /** EPUB 内部相对路径按 spine 文档目录归一化；外链原样保留。 */
    private fun epubSrcResolver(path: String): (String) -> String {
        val baseDir = path.substringBeforeLast('/', "")
        return { raw ->
            if (raw.startsWith("https://", true)) raw
            else normalizePath(baseDir, raw.substringBefore('#').substringBefore('?'))
        }
    }

    private fun notesBlock(
        root: Element,
        alignment: HtmlAlignmentContext,
        resolveHref: (String) -> HrefTarget?,
        resolveSrc: ((String) -> String)? = null,
        images: MutableList<HtmlText.ImageRef>? = null,
        audios: MutableList<org.ao3reader.core.model.ParsedAudio>? = null,
    ): RichNoteBlock {
        val container = alignment.cloneWithAlignment(root)
        container.select("h1, h2, h3, h4, h5, h6, .landmark").remove()
        val formats = mutableListOf<ParagraphFormat>()
        val paragraphs = alignment.paragraphs(
            container,
            images = images,
            formats = formats,
            resolveHref = resolveHref,
            resolveSrc = resolveSrc,
            audios = audios,
        )
        return stripLeadingNoteLabels(paragraphs, formats, NOTE_LABELS, images, audios)
            .let { result ->
                // 收集列表是 section 专属的，快照即本块内容（含标签摘除后的修正）。
                RichNoteBlock(result.paragraphs, result.formats, images.orEmpty().toList(), audios.orEmpty().toList())
            }
    }

    private fun stripLeadingNoteLabels(
        paragraphs: List<String>,
        formats: List<ParagraphFormat>,
        patterns: List<Regex>,
        collectedImages: MutableList<HtmlText.ImageRef>? = null,
        collectedAudios: MutableList<org.ao3reader.core.model.ParsedAudio>? = null,
    ): RichNoteBlock {
        if (paragraphs.isEmpty()) return RichNoteBlock(emptyList(), emptyList())
        val outTexts = ArrayList<String>(paragraphs.size)
        val outFormats = ArrayList<ParagraphFormat>(paragraphs.size)
        paragraphs.forEachIndexed { idx, raw ->
            val fmt = formats.getOrNull(idx) ?: ParagraphFormat()
            if (idx > 0) {
                if (raw.isNotBlank()) {
                    outTexts += raw
                    outFormats += fmt
                }
                return@forEachIndexed
            }
            var current = raw
            var cut = 0
            patterns.forEach { pattern ->
                val replaced = pattern.replace(current, "")
                cut += current.length - replaced.length
                current = replaced
            }
            cut += current.length - current.trimStart().length
            val trimmed = current.trim()
            if (trimmed.isEmpty()) {
                // 首段被整段摘除：若它是图片占位段则同步移除对应图片；音频段号整体前移一位。
                if (raw.isImageParagraph() && !collectedImages.isNullOrEmpty()) collectedImages.removeAt(0)
                if (collectedAudios != null) {
                    for (i in collectedAudios.indices) {
                        collectedAudios[i] = collectedAudios[i].copy(paragraphIndex = collectedAudios[i].paragraphIndex - 1)
                    }
                    collectedAudios.removeAll { it.paragraphIndex < 0 }
                }
                return@forEachIndexed
            }
            val shifted = if (cut == 0 && trimmed.length == raw.length) {
                fmt
            } else {
                val limit = trimmed.length
                fmt.copy(
                    softBreaks = fmt.softBreaks.mapNotNull { pos ->
                        val p = pos - cut
                        if (p in 0 until limit) p else null
                    },
                    runs = fmt.runs.mapNotNull { r ->
                        val s = maxOf(0, r.start - cut)
                        val e = minOf(limit, r.end - cut)
                        if (e > s) r.copy(start = s, end = e) else null
                    },
                    links = fmt.links.mapNotNull { l ->
                        val s = maxOf(0, l.start - cut)
                        val e = minOf(limit, l.end - cut)
                        if (e > s) l.copy(start = s, end = e) else null
                    },
                )
            }
            outTexts += trimmed
            outFormats += shifted
        }
        return RichNoteBlock(outTexts, outFormats)
    }

    /** 注释开头可能带的标签，存库前统一摘掉（样式与链接偏移同步平移）。 */
    private val NOTE_LABELS = listOf(
        Regex("(?i)^\\s*(Chapter\\s+)?End\\s+Notes\\s*:?\\s*"),
        Regex("(?i)^\\s*(Chapter\\s+)?Notes\\s*:?\\s*"),
    )

    /** section 音频的负数段号基线；刻意远离 `-1`（正文翻译上下文会计算「首段-1」）。 */
    private val SECTION_AUDIO_PARAGRAPH_BASE = -1_000_000
    private val AFTERWORD_AUDIO_PARAGRAPH_BASE = -2_000_000

    private fun findEndNotesRoot(root: Element): Element? =
        root.select("div[id^=endnotes], div.end.notes, .end.notes, .notes.module.end, [role=doc-endnotes]")
            .firstOrNull()
            ?: root.allElements.firstOrNull { element ->
                hasEpubType(element, "endnotes") || hasEpubType(element, "rearnotes")
            }

    private fun hasEpubType(element: Element, value: String): Boolean =
        element.attributes().any { attr ->
            attr.key.contains("epub", ignoreCase = true) &&
                attr.key.endsWith("type", ignoreCase = true) &&
                attr.value.split(' ', '\t').any { it.equals(value, ignoreCase = true) }
        }

    private fun findNotesLabel(root: Element, bodyRoot: Element): Element? =
        root.select("p, div, h1, h2, h3, h4, h5, h6").firstOrNull { element ->
            !isInside(element, bodyRoot) && notesLabel.matches(element.text().trim())
        }

    private fun collectNotesFrom(
        label: Element,
        bodyRoot: Element,
        alignment: HtmlAlignmentContext,
        resolveHref: (String) -> HrefTarget?,
    ): NotesScan {
        val nodes = mutableListOf<Element>()
        val blocks = mutableListOf<RichNoteBlock>()
        var length = 0
        var blanks = 0
        var node = label.nextElementSibling()
        while (node != null && nodes.size < maxNotesBlocks) {
            if (node.normalName() in notesHeadingTags) break
            if (node === bodyRoot || isInside(node, bodyRoot)) break
            val block = notesBlock(node, alignment, resolveHref)
            val text = block.text
            if (text.isBlank()) {
                blanks++
                nodes.add(node)
                if (blanks >= maxNotesBlankRun && blocks.isNotEmpty()) break
                node = node.nextElementSibling()
                continue
            }
            blanks = 0
            if (text.contains(seeEndPlaceholder, true)) {
                nodes.add(node)
                node = node.nextElementSibling()
                continue
            }
            if (length + text.length > maxNotesChars) break
            length += text.length
            nodes.add(node)
            blocks += block
            node = node.nextElementSibling()
        }
        return NotesScan(
            nodes = nodes,
            paragraphs = blocks.flatMap { it.paragraphs },
            formats = blocks.flatMap { it.formats },
        )
    }

    private fun isInside(child: Element, parent: Element): Boolean =
        child.parents().any { it === parent }

    private class NotesScan(
        val nodes: List<Element>,
        val paragraphs: List<String>,
        val formats: List<ParagraphFormat> = emptyList(),
    )

    private val notesHeadingTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private val seeEndPlaceholder = "see the end of the chapter"

    private val notesLabel = Regex(
        "(?i)^(chapter\\s+)?(end\\s+)?notes?\\s*:?$|^(章前|本章|作者)?注释$|^尾注$",
    )

    private val maxNotesBlocks = 50

    /** 连续这么多空块才认定注释结束，避免空段落把注释提前截断。 */
    private val maxNotesBlankRun = 4

    private val maxNotesChars = 8000

    private fun readTocTitles(
        opf: Document,
        manifest: Map<String, ManifestItem>,
        entries: Map<String, ByteArray>,
        opfBase: String,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val ncxPath = manifest.values.firstOrNull { it.mediaType.contains("dtbncx") }?.href
            ?.let { normalizePath(opfBase, it) }
        if (ncxPath != null && entries[ncxPath] != null) {
            val ncx = parseXml(entries.getValue(ncxPath))
            ncx.getElementsByTag("navPoint").forEach { point ->
                val title = point.getElementsByTag("text").firstOrNull()?.text()?.trim().orEmpty()
                val src = point.getElementsByTag("content").firstOrNull()?.attr("src").orEmpty()
                val path = normalizePath(ncxPath.substringBeforeLast('/', ""), src.substringBefore('#'))
                if (title.isNotBlank() && path.isNotBlank() && path !in result) result[path] = title
            }
        }
        // EPUB 3 navigation document.
        manifest.values.filter { it.properties.split(' ').contains("nav") }.forEach { item ->
            val path = normalizePath(opfBase, item.href)
            val bytes = entries[path] ?: return@forEach
            val doc = parseHtml(bytes)
            doc.select("nav").filter { nav ->
                nav.attr("epub:type").equals("toc", true) || nav.attr("type").equals("toc", true)
            }.forEach { nav ->
                nav.select("a[href]").forEach { anchor ->
                    val title = anchor.text().trim()
                    val target = normalizePath(path.substringBeforeLast('/', ""), anchor.attr("href").substringBefore('#'))
                    if (title.isNotBlank() && target.isNotBlank() && target !in result) result[target] = title
                }
            }
        }
        return result
    }

    private fun normalizePath(base: String, href: String): String {
        val decoded = runCatching { urlDecodePercent(href.replace("+", "%2B")) }.getOrDefault(href)
        val stack = mutableListOf<String>()
        val combined = if (base.isBlank() || decoded.startsWith("/")) decoded.removePrefix("/") else "$base/$decoded"
        combined.replace('\\', '/').split('/').forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack.add(part)
            }
        }
        return stack.joinToString("/")
    }

    private fun provisionalBookTarget(path: String, fragment: String?): String =
        LinkTargets.book(-1, path + "\u0001" + fragment.orEmpty())

    private fun epubHrefResolver(docPath: String): (String) -> HrefTarget? = { raw ->
        val href = raw.trim()
        if (href.isEmpty()) null
        else {
            val scheme = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:").find(href)?.value?.lowercase()
            when {
                scheme == "http:" || scheme == "https:" ->
                    LinkTargets.external(href)?.let { HrefTarget(it, LinkKind.EXTERNAL) }
                scheme != null -> null
                else -> {
                    val pathPart = href.substringBefore('#').substringBefore('?')
                    val fragment = href.substringAfter('#', "").takeIf { it.isNotEmpty() }
                    val path = if (pathPart.isEmpty()) docPath
                    else normalizePath(docPath.substringBeforeLast('/', ""), pathPart)
                    path.takeIf { it.isNotBlank() }
                        ?.let { HrefTarget(provisionalBookTarget(it, fragment), LinkKind.BOOK) }
                }
            }
        }
    }

    private fun resolveChapterLinks(
        chapters: List<ParsedChapter>,
        paths: List<List<String>>,
    ): List<ParsedChapter> {
        fun List<ParagraphFormat>.hasLinks(): Boolean = any { it.links.isNotEmpty() }
        val anyLinks = chapters.any { chapter ->
            chapter.formatting.hasLinks() ||
                chapter.noteFormatting.hasLinks() ||
                chapter.endNoteFormatting.hasLinks() ||
                chapter.summaryFormatting.hasLinks() ||
                chapter.afterwordFormatting.hasLinks()
        }
        if (!anyLinks) return chapters
        val pathIndex = HashMap<String, Int>(chapters.size * 2)
        paths.forEachIndexed { index, list -> list.forEach { if (it !in pathIndex) pathIndex[it] = index } }
        fun resolveList(list: List<ParagraphFormat>): Pair<List<ParagraphFormat>, Boolean> {
            if (!list.hasLinks()) return list to false
            var changed = false
            val resolved = list.map { paragraph ->
                if (paragraph.links.isEmpty()) paragraph else {
                    val links = paragraph.links.map { link ->
                        if (link.kind != LinkKind.BOOK) return@map link
                        val book = LinkTargets.parseBook(link.target) ?: return@map link
                        if (book.chapterIndex >= 0) return@map link
                        val raw = book.fragment.orEmpty()
                        val path = raw.substringBefore('\u0001')
                        val fragment = raw.substringAfter('\u0001', "").takeIf { it.isNotEmpty() }
                        link.copy(target = LinkTargets.book(pathIndex[path] ?: -1, fragment))
                    }
                    if (links != paragraph.links) changed = true
                    paragraph.copy(links = links)
                }
            }
            return resolved to changed
        }
        return chapters.map { chapter ->
            val (formatting, c1) = resolveList(chapter.formatting)
            val (noteFmt, c2) = resolveList(chapter.noteFormatting)
            val (endFmt, c3) = resolveList(chapter.endNoteFormatting)
            val (sumFmt, c4) = resolveList(chapter.summaryFormatting)
            val (aftFmt, c5) = resolveList(chapter.afterwordFormatting)
            if (c1 || c2 || c3 || c4 || c5) {
                chapter.copy(
                    formatting = formatting,
                    noteFormatting = noteFmt,
                    endNoteFormatting = endFmt,
                    summaryFormatting = sumFmt,
                    afterwordFormatting = aftFmt,
                    noteLinks = if (c2) noteFmt.map { it.links } else chapter.noteLinks,
                    endNoteLinks = if (c3) endFmt.map { it.links } else chapter.endNoteLinks,
                    summaryLinks = if (c4) sumFmt.map { it.links } else chapter.summaryLinks,
                    afterwordLinks = if (c5) aftFmt.map { it.links } else chapter.afterwordLinks,
                )
            } else {
                chapter
            }
        }
    }

    private fun parseXml(bytes: ByteArray): Document =
        Ksoup.parse(decodeText(bytes), Parser.xmlParser(), "")

    private fun parseHtml(bytes: ByteArray): Document =
        Ksoup.parse(decodeText(bytes), Parser.htmlParser(), "")

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return decodeBytesWithCharset(bytes, 3, bytes.size - 3, "UTF-8", strict = false) ?: bytes.decodeToString(3)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return decodeBytesWithCharset(bytes, 2, bytes.size - 2, "UTF-16LE", strict = false) ?: ""
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return decodeBytesWithCharset(bytes, 2, bytes.size - 2, "UTF-16BE", strict = false) ?: ""
        }
        // 无 BOM 的 UTF-16：按 XML 规范嗅探 `<?` 的两种字节序。
        if (bytes.size >= 4 && bytes[0] == 0x3C.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x3F.toByte() && bytes[3] == 0x00.toByte()
        ) {
            return decodeBytesWithCharset(bytes, 0, bytes.size, "UTF-16LE", strict = false) ?: ""
        }
        if (bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x3C.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x3F.toByte()
        ) {
            return decodeBytesWithCharset(bytes, 0, bytes.size, "UTF-16BE", strict = false) ?: ""
        }

        decodeStrict(bytes, "UTF-8")?.let { return it }
        declaredCharset(bytes)?.let { charset -> decodeStrict(bytes, charset)?.let { return it } }
        decodeStrict(bytes, gb18030)?.let { return it }
        decodeStrict(bytes, windows1252)?.let { return it }
        return asciiString(bytes)
    }

    private fun decodeStrict(bytes: ByteArray, charset: String): String? =
        decodeBytesWithCharset(bytes, 0, bytes.size, charset, strict = true)

    private fun declaredCharset(bytes: ByteArray): String? {
        val head = asciiString(bytes, 0, minOf(bytes.size, 2048))
        val name = xmlEncoding.find(head)?.groupValues?.get(1)
            ?: metaCharset.find(head)?.groupValues?.get(1)
            ?: return null
        return canonicalCharset(name)
    }

    private fun canonicalCharset(name: String): String? = when (val key = name.trim().lowercase()) {
        "", "utf-8", "utf8" -> "UTF-8"
        "gb2312", "gbk", "gb18030", "cp936", "ms936", "x-gbk" -> gb18030
        "big5", "big-5", "cp950" -> "Big5"
        "shift_jis", "shift-jis", "sjis", "cp932", "ms_kanji" -> "Shift_JIS"
        "iso-8859-1", "iso8859-1", "latin1", "latin-1", "windows-1252", "cp1252" -> windows1252
        else -> key
    }

    private fun localElements(root: Element, localName: String): List<Element> =
        root.allElements.filter { it.tagName().substringAfterLast(':').equals(localName, true) }

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String,
    )

    private data class SpineDocument(
        val path: String,
        val document: Document,
    )


    private data class Metadata(
        val title: String,
        val author: String,
        val rating: String,
        val warnings: List<String>,
        val category: String,
        val fandoms: List<String>,
        val relationships: List<String>,
        val characters: List<String>,
        val additionalTags: List<String>,
        val language: String,
        val stats: String,
        val summary: String,
        /** 简介链接，坐标与 [summary] 对齐；OPF description 兜底时恒为空。 */
        val summaryLinks: List<org.ao3reader.core.model.LinkFormat> = emptyList(),
        val sourceUrl: String?,
        val opfSubjects: List<String>,
        val publishedAt: String = "",
        val updatedAt: String = "",
    ) {
        companion object {
            private val ratings = setOf(
                "Not Rated", "General Audiences", "Teen And Up Audiences", "Mature", "Explicit",
            )
            private val warnings = setOf(
                "Creator Chose Not To Use Archive Warnings",
                "Graphic Depictions Of Violence",
                "Major Character Death",
                "No Archive Warnings Apply",
                "Rape/Non-Con",
                "Underage",
            )
            private val categories = setOf("F/F", "F/M", "Gen", "M/M", "Multi", "Other")

            fun from(
                opf: Document,
                prefaceRoots: List<Element>,
                spine: List<SpineDocument>,
                fileName: String,
            ): Metadata {
                val tagMap = linkedMapOf<String, MutableList<String>>()
                prefaceRoots.mapNotNull { it.selectFirst("dl.tags") ?: it.selectFirst("dl") }
                    .firstOrNull()
                    ?.select("dt")
                    ?.forEach { dt ->
                        val key = dt.text().trim().removeSuffix(":").trim().lowercase()
                        if (key.isBlank()) return@forEach
                        val dd = dt.nextElementSibling() ?: return@forEach
                        val links = dd.select("a").map { it.text().trim() }.filter(String::isNotBlank)
                        val values = links.ifEmpty {
                            listOf(dd.text().trim()).filter(String::isNotBlank)
                        }
                        tagMap.getOrPut(key) { mutableListOf() }.addAll(values)
                    }

                fun tags(vararg keys: String): List<String> =
                    keys.firstNotNullOfOrNull { key -> tagMap[key]?.takeIf { it.isNotEmpty() } }
                        ?: emptyList()

                fun blockAfter(label: String): HtmlText.LinkedText {
                    for (root in prefaceRoots) {
                        val labelElement = root.select("p, h1, h2, h3, h4, strong, b, div")
                            .firstOrNull {
                                it.ownText().trim().removeSuffix(":").equals(label, ignoreCase = true)
                            } ?: continue
                        val candidate = labelElement.nextElementSibling()
                            ?.takeIf { it.normalName() == "blockquote" }
                            ?: labelElement.parent()?.selectFirst("blockquote")
                        if (candidate != null) {
                            return HtmlText.withBreaksAndLinks(candidate, resolveHref = absoluteHref)
                                .externalOnly()
                        }
                    }
                    return HtmlText.LinkedText("", emptyList())
                }


                val subjects = opf.allElements
                    .filter { it.tagName().substringAfterLast(':').equals("subject", true) }
                    .map { it.text().trim() }
                    .filter(String::isNotBlank)

                val opfTitle = opf.allElements
                    .firstOrNull { it.tagName().substringAfterLast(':').equals("title", true) }
                    ?.text()?.trim().orEmpty()
                val prefaceTitle = prefaceRoots.firstNotNullOfOrNull {
                    it.selectFirst("h1")?.text()?.trim()?.takeIf(String::isNotBlank)
                        ?: it.selectFirst("b")?.text()?.trim()?.takeIf(String::isNotBlank)
                }.orEmpty()
                val opfAuthor = opf.allElements
                    .firstOrNull { it.tagName().substringAfterLast(':').equals("creator", true) }
                    ?.text()?.trim().orEmpty()
                val prefaceAuthor = prefaceRoots.firstNotNullOfOrNull {
                    it.selectFirst(".byline a, .byline")?.text()?.trim()
                        ?.removePrefix("by ")?.trim()?.takeIf(String::isNotBlank)
                }.orEmpty()
                val opfLanguage = opf.allElements
                    .firstOrNull { it.tagName().substringAfterLast(':').equals("language", true) }
                    ?.text()?.trim().orEmpty()
                val opfDescription = opf.allElements
                    .firstOrNull { it.tagName().substringAfterLast(':').equals("description", true) }
                    ?.text().orEmpty()
                val sourceUrl = prefaceRoots.asSequence()
                    .flatMap { it.select("a[href*=/works/]").asSequence() }
                    .map { it.attr("href") }
                    .firstOrNull { it.contains("archiveofourown.org/works/") }

                val rating = tags("rating").firstOrNull()
                    ?: subjects.firstOrNull { it in ratings }.orEmpty()
                val warningValues = tags("archive warning", "warnings", "archive warnings")
                    .ifEmpty { subjects.filter { it in warnings } }
                val categoryValues = tags("category", "categories")
                    .ifEmpty { subjects.filter { it in categories } }
                val fandomValues = tags("fandom", "fandoms")
                    .ifEmpty {
                        subjects.filter { it.endsWith("(Fandom)", true) }
                            .map { it.removeSuffix(" (Fandom)").trim() }
                    }
                val known = ratings + warnings + categories + fandomValues
                val additionalValues = tags("additional tags", "additional tag", "freeform")
                    .ifEmpty { subjects.filter { it !in known && !it.equals("Fanworks", true) } }

                val stats = tagMap["stats"]?.joinToString(" ").orEmpty()
                fun statDate(label: String): String = Regex("(?i)\\b$label\\s*:\\s*([0-9]{4}-[0-9]{2}-[0-9]{2})")
                    .find(stats)?.groupValues?.get(1).orEmpty()
                val linkedSummary = blockAfter("Summary")
                val summary = linkedSummary.text.ifBlank {
                    Ksoup.parseBodyFragment(opfDescription).text().trim()
                }
                val summaryLinks = if (linkedSummary.text.isBlank()) emptyList() else linkedSummary.links
                return Metadata(
                    title = opfTitle.ifBlank { prefaceTitle },
                    author = opfAuthor.ifBlank { prefaceAuthor },
                    rating = rating,
                    warnings = TagSanitizer.cleanWarnings(warningValues),
                    category = categoryValues.distinct().joinToString(", "),
                    fandoms = fandomValues.distinct(),
                    relationships = tags("relationship", "relationships").distinct(),
                    characters = tags("characters", "character").distinct(),
                    additionalTags = additionalValues.distinct(),
                    language = tags("language").firstOrNull().orEmpty().ifBlank { opfLanguage },
                    stats = stats,
                    summary = summary,
                    summaryLinks = summaryLinks,
                    sourceUrl = sourceUrl,
                    opfSubjects = subjects,
                    publishedAt = statDate("Published"),
                    updatedAt = statDate("Updated"),
                )
            }
        }
    }
}

