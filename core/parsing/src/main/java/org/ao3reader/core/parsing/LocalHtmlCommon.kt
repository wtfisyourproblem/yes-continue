package org.ao3reader.core.parsing

import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.ParsedAudio
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.isImageParagraph
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.Locale

internal object ChapterHeading {
    private val numerals = """[0-9零〇一二两三四五六七八九十百千万]+"""
    private val part = Regex(
        """^(?:第\s*${numerals}\s*[部卷篇集](?:$|\s+.*|[:：、，,\-—·].*)|part\s*(?:[0-9]+|[ivxlcdm]+)(?:$|\s*[:：.\-—·].*|\s+.*))$""",
        RegexOption.IGNORE_CASE,
    )
    private val chapter = Regex(
        """^(?:chapter\s*(?:[0-9]+|[ivxlcdm]+)(?:$|\s*[:：.\-—·].*)|第\s*${numerals}\s*[章节回](?:$|\s*[:：、.\-—·].*|\s+.*)|(?:序章|序言|序|楔子|引子|序幕|尾声|终章|后记|番外(?:篇)?(?:\s*[0-9一二三四五六七八九十]+)?)(?:$|\s*[:：、.\-—·].*|\s+.*)|(?:prologue|epilogue|interlude|afterword|extra|bonus|side\s*story)(?:\s*(?:[0-9]+|[ivxlcdm]+))?(?:$|\s*[:：.\-—·].*|\s+.*))$""",
        RegexOption.IGNORE_CASE,
    )

    fun isPart(raw: String): Boolean {
        val text = clean(raw)
        if (!plausible(text)) return false
        return part.matches(text)
    }

    fun isChapter(raw: String): Boolean {
        val text = clean(raw)
        if (!plausible(text)) return false
        return chapter.matches(text)
    }

    fun clean(raw: String): String = raw
        .replace('\u00A0', ' ')
        .replace('\u3000', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun plausible(text: String): Boolean {
        if (text.isEmpty() || text.length > 120 || text.contains('\n')) return false
        if (text.endsWith("。") || text.endsWith(".")) return false
        return true
    }

    fun chapterOrdinal(title: String): Int? {
        val text = clean(title)
        Regex("""(?i)^chapter\s*(\d+)""").find(text)?.let { return it.groupValues[1].toIntOrNull() }
        Regex("""^第\s*(\d+)\s*[章节回]""").find(text)?.let { return it.groupValues[1].toIntOrNull() }
        Regex("""^第\s*([零〇一二两三四五六七八九十百]+)\s*[章节回]""").find(text)?.let {
            return chineseNumber(it.groupValues[1])
        }
        return null
    }

    private fun chineseNumber(raw: String): Int? {
        val digits = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        var total = 0
        var current = 0
        for (c in raw) {
            when (c) {
                '十' -> { total += (if (current == 0) 1 else current) * 10; current = 0 }
                '百' -> { total += (if (current == 0) 1 else current) * 100; current = 0 }
                else -> {
                    val value = digits[c] ?: return null
                    current = current * 10 + value
                }
            }
        }
        return total + current
    }
}

internal fun normalizeTextNodes(root: Element, preserveNbsp: Boolean = false) {
    val stack = ArrayDeque<Node>()
    stack.addLast(root)
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        if (node is TextNode) {
            val raw = node.wholeText
            if (raw.indexOf('\u00A0') >= 0 || raw.indexOf('\uFEFF') >= 0) {
                val clean = raw.replace("\uFEFF", "")
                node.text(if (preserveNbsp) clean else clean.replace('\u00A0', ' '))
            }
        } else {
            for (child in node.childNodes()) stack.addLast(child)
        }
    }
}

internal fun stripBoilerplate(root: Element) {
    val removeTags = setOf(
        "script", "style", "noscript", "template", "link", "meta", "iframe", "frame", "object", "embed",
        "form", "button", "input", "select", "textarea", "svg", "canvas", "footer",
    )
    val doomed = mutableListOf<Element>()
    val stack = ArrayDeque<Element>()
    stack.addLast(root)
    while (stack.isNotEmpty()) {
        val element = stack.removeLast()
        val tag = element.normalName()
        if (tag in removeTags) {
            doomed += element
            continue
        }
        if (tag.contains('-') && tag.length > 3) {
            doomed += element
            continue
        }
        for (child in element.children()) stack.addLast(child)
    }
    doomed.forEach { it.remove() }

    val footerPattern = Regex("""(?i)(powered\s+by|欢迎光临|返回顶部|返回列表)""")
    val footerCandidates = root.select("table, div, address").filter { el ->
        val text = el.text().trim()
        text.length in 1..200 && footerPattern.containsMatchIn(text) &&
            el.select("table, article, form, p").isEmpty()
    }
    footerCandidates.forEach { it.remove() }

    root.select("ignore_js_op, .tip, .tip_4, .aimg_tip, .attach_noperm, .attach_popup").remove()
}

/** 图片落盘扩展名清洗：支持 `data:image/...` 与普通 URL，避免把 base64 或查询串当扩展名。 */
internal fun cleanImageExt(src: String): String {
    if (src.startsWith("data:", ignoreCase = true)) {
        val comma = src.indexOf(',').let { if (it < 0) src.length else it }
        val sub = src.substring(5, comma).substringBefore(';').substringAfter('/', "").lowercase()
            .replace("jpeg", "jpg")
        return if (sub.isNotEmpty() && sub.all { it.isLetterOrDigit() }) sub.take(5) else "png"
    }
    return src.substringBefore('?').substringBefore('#').substringAfterLast('.', "")
        .lowercase().filter { it.isLetterOrDigit() }.take(5)
}

internal data class ParsedContent(
    val paragraphs: List<String>,
    val formats: List<ParagraphFormat>,
    val images: List<HtmlText.ImageRef>,
    val audios: List<ParsedAudio>,
)

internal fun parseContentElement(
    root: Element,
    flattenFirstLineHeadings: Boolean = true,
    preserveNbsp: Boolean = false,
    baseUrl: String? = null,
): ParsedContent {
    normalizeTextNodes(root, preserveNbsp)
    ensureFlatHeadingBoundaries(root)
    val formats = mutableListOf<ParagraphFormat>()
    val images = mutableListOf<HtmlText.ImageRef>()
    val audios = mutableListOf<ParsedAudio>()
    val paragraphs = HtmlText.paragraphs(
        root,
        images = images,
        formats = formats,
        resolveHref = Ao3HtmlWorkParser.absoluteHrefResolver(baseUrl),
        audios = audios,
        resolveSrc = Ao3HtmlWorkParser.absoluteSrcResolver(baseUrl),
    )
    val aligned = paragraphs.indices.map { index -> formats.getOrElse(index) { ParagraphFormat() } }
    val content = ParsedContent(paragraphs, aligned, images, audios)
    return if (flattenFirstLineHeadings) isolateLeadingHeadingLines(content) else content
}

private fun isolateLeadingHeadingLines(content: ParsedContent): ParsedContent {
    var changed = false
    val outParagraphs = mutableListOf<String>()
    val outFormats = mutableListOf<ParagraphFormat>()
    val outAudios = content.audios.toMutableList()
    val mapping = mutableMapOf<Int, Int>()

    for (i in content.paragraphs.indices) {
        val raw = content.paragraphs[i]
        val format = content.formats.getOrElse(i) { ParagraphFormat() }
        mapping[i] = outParagraphs.size
        if (format.preformatted || !raw.contains('\n')) {
            outParagraphs += raw
            outFormats += format
            continue
        }
        // 反复拆首行，兼容同一段里先「第一部」再「Chapter 1」的排版。
        var remainingRaw = raw
        var remainingFormat = format
        val pieces = mutableListOf<Pair<String, ParagraphFormat>>()
        while (true) {
            val newline = remainingRaw.indexOf('\n')
            if (newline <= 0) break
            val firstLine = remainingRaw.substring(0, newline).trim()
            if (!ChapterHeading.isChapter(firstLine) && !ChapterHeading.isPart(firstLine)) break
            val restRaw = remainingRaw.substring(newline + 1)
            val restTrimmed = restRaw.trimStart()
            val leading = restRaw.length - restTrimmed.length
            if (restTrimmed.isBlank()) break
            pieces += firstLine to sliceFormat(remainingFormat, 0, firstLine.length)
            val shift = newline + 1 + leading
            remainingFormat = sliceFormat(remainingFormat, shift, remainingRaw.length)
            remainingRaw = restTrimmed
            changed = true
            if (!remainingRaw.contains('\n')) break
        }
        if (pieces.isEmpty()) {
            outParagraphs += raw
            outFormats += format
        } else {
            pieces.forEach { (text, fmt) ->
                outParagraphs += text
                outFormats += fmt
            }
            outParagraphs += remainingRaw
            outFormats += remainingFormat
        }
    }
    if (!changed) return content
    val remappedAudios = content.audios.map { audio ->
        val mapped = mapping[audio.paragraphIndex] ?: audio.paragraphIndex
        audio.copy(paragraphIndex = mapped)
    }
    outAudios.clear()
    outAudios += remappedAudios
    return ParsedContent(outParagraphs, outFormats, content.images, outAudios)
}

private fun sliceFormat(format: ParagraphFormat, start: Int, end: Int): ParagraphFormat {
    val runs = format.runs.mapNotNull { run ->
        val from = maxOf(start, run.start)
        val to = minOf(end, run.end)
        if (to <= from) null else run.copy(start = from - start, end = to - start)
    }
    val links = format.links.mapNotNull { link ->
        val from = maxOf(start, link.start)
        val to = minOf(end, link.end)
        if (to <= from) null else link.copy(start = from - start, end = to - start)
    }
    val breaks = format.softBreaks.filter { it >= start && it < end }.map { it - start }
    return format.copy(runs = runs, links = links, softBreaks = breaks)
}

internal fun ensureFlatHeadingBoundaries(root: Element) {
    val blockTags = setOf("p", "div", "section", "article", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "table")
    if (root.children().any { it.normalName() in blockTags }) return
    val nodes = root.childNodes().toList()
    data class Line(val start: Int, val end: Int, val text: String)
    val brIndices = nodes.indices.filter { nodes[it] is Element && (nodes[it] as Element).normalName() == "br" }
    val separators = listOf(-1) + brIndices + listOf(nodes.size)
    val lines = mutableListOf<Line>()
    for (i in 0 until separators.size - 1) {
        val from = separators[i] + 1
        val to = separators[i + 1]
        if (from >= to) continue
        val text = buildString {
            for (index in from until to) {
                when (val node = nodes[index]) {
                    is TextNode -> append(node.wholeText)
                    is Element -> append(node.text())
                }
            }
        }
        if (text.isBlank()) continue
        lines += Line(from, to - 1, text)
    }
    fun isBreak(node: Node?): Boolean = node is Element && node.normalName() == "br"
    fun isBlankText(node: Node?): Boolean = node is TextNode && node.wholeText.all { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
    for (line in lines.asReversed()) {
        val text = ChapterHeading.clean(line.text)
        if (!ChapterHeading.isChapter(text) && !ChapterHeading.isPart(text)) continue
        var before = 0
        var index = line.start - 1
        while (index >= 0) {
            val node = nodes[index]
            if (isBreak(node)) { before++; index--; continue }
            if (isBlankText(node)) { index--; continue }
            break
        }
        var after = 0
        index = line.end + 1
        while (index < nodes.size) {
            val node = nodes[index]
            if (isBreak(node)) { after++; index++; continue }
            if (isBlankText(node)) { index++; continue }
            break
        }
        var firstNode: Node? = null
        for (i in line.start..line.end) {
            val node = nodes[i]
            if (!isBlankText(node)) { firstNode = node; break }
        }
        var lastNode: Node? = null
        for (i in line.end downTo line.start) {
            val node = nodes[i]
            if (!isBlankText(node)) { lastNode = node; break }
        }
        if (firstNode == null || lastNode == null) continue
        if (before == 1) firstNode.before(Element("br"))
        if (after == 1) lastNode.after(Element("br"))
    }
}

internal class ChapterBuilder(
    val rawTitle: String,
    val partName: String?,
) {
    val paragraphs = mutableListOf<String>()
    val formats = mutableListOf<ParagraphFormat>()
    val images = mutableListOf<ParsedImage>()
    val audios = mutableListOf<ParsedAudio>()
    val notes = mutableListOf<String>()
    val sourcePosts = mutableListOf<Int>()

    fun appendNotes(values: List<String>) {
        values.map { it.trim() }.filter { it.isNotBlank() }.forEach { notes += it }
    }

    fun append(
        content: ParsedContent,
        from: Int = 0,
        to: Int = content.paragraphs.size,
        sourcePost: Int? = null,
    ) {
        if (sourcePost != null && sourcePost !in sourcePosts) sourcePosts += sourcePost
        if (from >= to) return
        val end = minOf(to, content.paragraphs.size)
        val base = paragraphs.size
        val imagesBefore = (0 until from.coerceAtMost(content.paragraphs.size))
            .count { content.paragraphs[it].isImageParagraph() }
        val imagesInRange = (from.coerceAtMost(end) until end)
            .count { content.paragraphs[it].isImageParagraph() }
        for (i in from until end) {
            paragraphs += content.paragraphs[i]
            formats += content.formats.getOrElse(i) { ParagraphFormat() }
        }
        content.images.drop(imagesBefore).take(imagesInRange).forEach { ref ->
            images += ParsedImage(
                ord = images.size,
                sourceUrl = ref.src,
                alt = ref.alt,
                ext = cleanImageExt(ref.src),
            )
        }
        content.audios.forEach { audio ->
            if (audio.paragraphIndex in from until end) {
                audios += audio.copy(paragraphIndex = base + (audio.paragraphIndex - from))
            }
        }
    }

    fun isEmpty(): Boolean = paragraphs.isEmpty()

    fun toChapter(index: Int, title: String): ParsedChapter = ParsedChapter(
        index = index,
        title = title,
        paragraphs = paragraphs.toList(),
        notes = notes.joinToString("\n\n"),
        images = images.toList(),
        audios = audios.toList(),
        formatting = formats.toList(),
    )
}

internal data class TextStats(
    val chars: Int,
    val proseParagraphs: Int,
    val proseChars: Int,
    val metaHits: Int,
) {
    val metaDensity: Double get() = metaHits * 1000.0 / maxOf(chars, 1)
}

internal fun analyzeText(paragraphs: List<String>): TextStats {
    var chars = 0
    var proseParagraphs = 0
    var proseChars = 0
    var metaHits = 0
    for (paragraph in paragraphs) {
        val trimmed = paragraph.trim()
        if (trimmed.isEmpty()) continue
        val nonSpace = trimmed.count { !it.isWhitespace() }
        if (nonSpace == 0) continue
        chars += nonSpace
        val hasSentencePunctuation = trimmed.any { it in "。！？!?…" }
        if (nonSpace >= 16 && (hasSentencePunctuation || nonSpace >= 40)) {
            proseParagraphs++
            proseChars += nonSpace
        }
        metaHits += metaPattern.findAll(trimmed).count()
    }
    return TextStats(chars, proseParagraphs, proseChars, metaHits)
}

private val metaPattern = Regex(
    """(?:这章|这一章|本章|上一章|下一章|第[一二三四五六七八九十0-9]+章|翻译|译者|原作者|太太|大大|楼主|更新|催更|求更|抱走|收藏|码住|谢谢|感谢|笔芯|比心|辛苦|加油|好看|好棒|太棒|喜欢|爱了|呜呜|啊啊|awsl|2333|hhhh|笑死|期待|吐槽|感想|盘点|评论|留言|回复|打赏|点赞)""",
    RegexOption.IGNORE_CASE,
)

internal fun extractChapterSourceUrl(doc: Element?): String? {
    if (doc == null) return null
    val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")?.trim()?.takeIf { it.startsWith("http", true) }
    if (canonical != null) return canonical
    val ogUrl = doc.selectFirst("meta[property=og:url]")?.attr("content")?.trim()?.takeIf { it.startsWith("http", true) }
    if (ogUrl != null) return ogUrl
    return doc.select("a[href]").map { it.attr("href").trim() }.firstOrNull {
        it.startsWith("https://archiveofourown.org/works/", true) ||
            it.startsWith("http://archiveofourown.org/works/", true)
    }
}

internal fun documentLanguage(doc: Element?): String =
    doc?.selectFirst("html")?.attr("lang")?.trim().orEmpty()
        .ifBlank { doc?.selectFirst("html")?.attr("xml:lang")?.trim().orEmpty() }
        .ifBlank { doc?.selectFirst("meta[http-equiv=content-language]")?.attr("content")?.trim().orEmpty() }
        .ifBlank { doc?.selectFirst("meta[name=language], meta[name=dc.language]")?.attr("content")?.trim().orEmpty() }

internal fun cleanMetaAuthor(raw: String?): String {
    val value = raw.orEmpty().replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
    return value.removePrefix("by ").removePrefix("By ").removePrefix("作者：").removePrefix("作者:").trim()
}

internal fun countWords(paragraphs: List<String>): Int =
    WordCounter.count(paragraphs.filter { it.firstOrNull() != IMAGE_PLACEHOLDER }.joinToString(" "))

internal fun safeExtractionType(value: String): String = value.lowercase(Locale.ROOT)
