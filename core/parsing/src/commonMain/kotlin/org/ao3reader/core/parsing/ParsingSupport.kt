package org.ao3reader.core.parsing

import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.WorkCompletion
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode
import com.fleeksoft.ksoup.parser.Parser

object TagList {
    /** 仅按引号和括号外的英文逗号拆分标签。 */
    fun split(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var round = 0
        var square = 0
        var curly = 0
        value.forEach { char ->
            when {
                quote != null -> {
                    current.append(char)
                    if (char == quote) quote = null
                }
                char == '"' || char == '\'' -> {
                    quote = char
                    current.append(char)
                }
                char == '(' -> { round++; current.append(char) }
                char == ')' -> { if (round > 0) round--; current.append(char) }
                char == '[' -> { square++; current.append(char) }
                char == ']' -> { if (square > 0) square--; current.append(char) }
                char == '{' -> { curly++; current.append(char) }
                char == '}' -> { if (curly > 0) curly--; current.append(char) }
                char == ',' && round == 0 && square == 0 && curly == 0 -> {
                    current.toString().trim().removeSurrounding("\"").takeIf(String::isNotBlank)?.let(result::add)
                    current.clear()
                }
                else -> current.append(char)
            }
        }
        current.toString().trim().removeSurrounding("\"").takeIf(String::isNotBlank)?.let(result::add)
        return result
    }
}

object TagSanitizer {
    private val leadingLabel = Regex("(?i)^\\s*(?:archive\\s+)?warnings?\\s*(?:[:：]|[/·|,，、])\\s*")
    private val labelOnly = Regex("(?i)^\\s*(?:archive\\s+)?warnings?\\s*[:：]?\\s*$")

    fun cleanWarnings(values: List<String>): List<String> = values
        .map { it.trim().removeSurrounding("\"").removeSurrounding("“", "”").trim() }
        .map { it.replace(leadingLabel, "").trim() }
        .filter { it.isNotBlank() && !labelOnly.matches(it) }
        .distinct()
}

data class ChapterStats(
    val published: Int?,
    val total: Int?,
    val completion: WorkCompletion,
)

object ChapterStatsParser {
    fun parse(value: String?): ChapterStats {
        val match = Regex("(\\d+)\\s*/\\s*(\\d+|\\?)").find(value.orEmpty())
            ?: return ChapterStats(null, null, WorkCompletion.UNKNOWN)
        val published = match.groupValues[1].toIntOrNull()
        val totalText = match.groupValues[2]
        val total = totalText.toIntOrNull()
        val completion = when {
            total == null -> WorkCompletion.IN_PROGRESS
            published != null && published >= total -> WorkCompletion.COMPLETE
            else -> WorkCompletion.IN_PROGRESS
        }
        return ChapterStats(published, total, completion)
    }
}

object WordCounter {
    // Kotlin/Native (iOS) 正则引擎不支持 \p{IsHan} 等脚本属性名（初始化时会抛 No such character class），改用码点区间。
    private const val CJK_CLASS = "\\u3040-\\u309F\\u30A0-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7A3\\uF900-\\uFAFF"
    private val cjk = Regex("[$CJK_CLASS]")
    private val word = Regex("[^\\s$CJK_CLASS]+")

    fun count(text: String): Int {
        val clean = if (text.indexOf(IMAGE_PLACEHOLDER) >= 0) text.replace(IMAGE_PLACEHOLDER.toString(), "") else text
        return cjk.findAll(clean).count() + word.findAll(clean).count()
    }
}

object HtmlText {
    private val blockTags = setOf(
        "p", "div", "section", "article", "blockquote", "li", "ul", "ol",
        "h1", "h2", "h3", "h4", "h5", "h6", "pre", "table", "tr", "td", "th", "hr",
    )

    data class ImageRef(val src: String, val alt: String)

    data class LinkedText(val text: String, val links: List<org.ao3reader.core.model.LinkFormat>) {
        /** 去掉行首标签（如 `Chapter Notes:`）并整体 trim，链接偏移同步平移。 */
        fun stripLeading(patterns: List<Regex>): LinkedText {
            var current = text
            var cut = 0
            patterns.forEach { pattern ->
                val replaced = pattern.replace(current, "")
                cut += current.length - replaced.length
                current = replaced
            }
            cut += current.length - current.trimStart().length
            val trimmed = current.trim()
            if (links.isEmpty()) return LinkedText(trimmed, emptyList())
            val shifted = links.mapNotNull { link ->
                val from = maxOf(0, link.start - cut)
                val to = minOf(trimmed.length, link.end - cut)
                if (to <= from) null else org.ao3reader.core.model.LinkFormat(
                    from, to, link.target, link.kind,
                )
            }
            return LinkedText(trimmed, shifted)
        }

        fun externalOnly(): LinkedText = LinkedText(
            text,
            links.filter { link ->
                org.ao3reader.core.model.LinkTargets.external(link.target) != null
            },
        )
    }

    /** 归一化后的文本与「原文下标 → 结果下标」的映射（归一化会改长度，偏移必须跟着走）。 */
    private class Normalized(val text: String, private val map: IntArray) {
        fun offset(raw: Int): Int = map[raw.coerceIn(0, map.size - 1)]
    }

    /** [ImageRef] 顺序与图片占位段落一致。resolveSrc 返回 EPUB 内部路径或在线绝对地址。 */
    fun withBreaks(
        element: Element,
        images: MutableList<ImageRef>? = null,
        resolveSrc: ((String) -> String)? = null,
    ): String = normalize(buildRaw(element, images, resolveSrc, null, null)).text

    fun withBreaksAndLinks(
        element: Element,
        images: MutableList<ImageRef>? = null,
        resolveSrc: ((String) -> String)? = null,
        resolveHref: ((String) -> org.ao3reader.core.model.HrefTarget?)? = null,
    ): LinkedText {
        val anchors = mutableListOf<Anchor>()
        val raw = buildRaw(element, images, resolveSrc, resolveHref, anchors)
        val normalized = normalize(raw)
        val links = anchors.mapNotNull { anchor ->
            val from = normalized.offset(anchor.start)
            val to = normalized.offset(anchor.end)
            if (to > from) {
                org.ao3reader.core.model.LinkFormat(
                    from,
                    to,
                    anchor.target.target,
                    anchor.target.kind,
                )
            } else {
                null
            }
        }
        return LinkedText(normalized.text, links)
    }

    private class Anchor(
        val start: Int,
        val end: Int,
        val target: org.ao3reader.core.model.HrefTarget,
    )

    private fun buildRaw(
        element: Element,
        images: MutableList<ImageRef>?,
        resolveSrc: ((String) -> String)?,
        resolveHref: ((String) -> org.ao3reader.core.model.HrefTarget?)?,
        anchors: MutableList<Anchor>?,
    ): String {
        val builder = StringBuilder()

        fun take(raw: String, alt: String) {
            if (raw.isBlank()) return
            val src = resolveSrc?.invoke(raw) ?: raw
            if (src.isBlank()) return
            val collector = images ?: return
            collector.add(ImageRef(src = src, alt = alt))
            if (builder.isNotEmpty() && builder.last() != '\n') builder.append('\n')
            builder.append('\n').append(IMAGE_PLACEHOLDER).append('\n')
            if (builder.isNotEmpty()) builder.append('\n')
        }

        fun walk(node: Node) {
            when (node) {
                is TextNode -> builder.append(HtmlText.decodeResidualEntities(node.wholeText))
                is Element -> when (node.normalName()) {
                    "br" -> builder.append('\n')
                    "script", "style", "nav" -> Unit
                    "svg" -> node.select("image").forEach { image ->
                        take(
                            image.attr("xlink:href").ifBlank { image.attr("href") },
                            image.attr("aria-label"),
                        )
                    }
                    "img" -> take(
                        node.attr("src")
                            .ifBlank { node.attr("data-src") }
                            .ifBlank { node.attr("data-original") }
                            .ifBlank { largestFromSrcset(node.attr("srcset")) },
                        node.attr("alt").ifBlank { node.attr("title") },
                    )
                    "a" -> {
                        val start = builder.length
                        node.childNodes().forEach(::walk)
                        val target = resolveHref?.invoke(node.attr("href"))
                        if (anchors != null && target != null) {
                            anchors += Anchor(start, builder.length, target)
                        }
                    }
                    else -> {
                        val block = node.normalName() in blockTags
                        if (block && builder.isNotEmpty() && builder.last() != '\n') builder.append('\n')
                        node.childNodes().forEach(::walk)
                        if (block && builder.isNotEmpty() && builder.last() != '\n') builder.append('\n')
                    }
                }
            }
        }
        walk(element)
        return builder.toString()
    }

    private fun normalize(raw: String): Normalized {
        val out = StringBuilder(raw.length)
        val map = IntArray(raw.length + 1)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            val space = c == '\n' || c == ' ' || c == '\t' || c == '\u00A0'
            if (space) {
                var j = i
                var newlines = 0
                while (j < raw.length) {
                    val d = raw[j]
                    if (d != '\n' && d != ' ' && d != '\t' && d != '\u00A0') break
                    if (d == '\n') newlines++
                    j++
                }
                for (k in i until j) map[k] = out.length
                if (newlines == 0) out.append(' ') else repeat(minOf(newlines, 2)) { out.append('\n') }
                i = j
            } else {
                map[i] = out.length
                out.append(c)
                i++
            }
        }
        map[raw.length] = out.length
        val text = out.toString()
        val first = text.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return Normalized("", IntArray(raw.length + 1))
        val last = text.indexOfLast { !it.isWhitespace() } + 1
        val trimmed = text.substring(first, last)
        val shifted = IntArray(map.size) { (map[it] - first).coerceIn(0, trimmed.length) }
        return Normalized(trimmed, shifted)
    }

    internal fun largestFromSrcset(value: String): String {
        if (value.isBlank()) return ""
        return value.split(',')
            .mapNotNull { candidate ->
                val parts = candidate.trim().split(Regex("\\s+"))
                val url = parts.firstOrNull().orEmpty()
                if (url.isBlank()) return@mapNotNull null
                val weight = parts.getOrNull(1)
                    ?.let { it.removeSuffix("w").removeSuffix("x").toFloatOrNull() }
                    ?: 0f
                weight to url
            }
            .maxByOrNull { it.first }
            ?.second
            .orEmpty()
    }

    /** 只提取叶级文本块，避免父容器重复输出段落。 */
    fun alignmentContext(root: Element): HtmlAlignmentContext = HtmlAlignmentContext(root)

    fun paragraphs(
        root: Element,
        images: MutableList<ImageRef>? = null,
        formats: MutableList<org.ao3reader.core.model.ParagraphFormat>? = null,
        resolveHref: ((String) -> org.ao3reader.core.model.HrefTarget?)? = null,
        audios: MutableList<org.ao3reader.core.model.ParsedAudio>? = null,
        resolveSrc: ((String) -> String)? = null,
    ): List<String> = FormattedHtml.paragraphs(root, images, formats, resolveHref, resolveSrc, audios = audios)

    fun cleanHeading(text: String): String = text
        .replace(Regex("\\s+"), " ")
        .trim()
        .removeSuffix(":")
        .trim()

    fun decodeResidualEntities(text: String): String {
        if (!encodedEntity.containsMatchIn(text)) return text
        return Parser.unescapeEntities(text, false)
    }

    /** 标题入口：与 [decodeResidualEntities] 同一规则，保留旧名称供调用方与文档引用。 */
    fun decodeTitleEntities(title: String): String = decodeResidualEntities(title)

    /** 解码一层后仍留存的实体 = 文件里多转义了一层。 */
    private val encodedEntity = Regex("&(?:amp|lt|gt|quot|apos|nbsp|#\\d+);", RegexOption.IGNORE_CASE)
}
