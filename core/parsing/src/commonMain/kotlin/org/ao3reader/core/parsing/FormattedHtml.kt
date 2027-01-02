package org.ao3reader.core.parsing

import org.ao3reader.core.model.ReaderBlockAlign
import org.ao3reader.core.model.HrefTarget
import org.ao3reader.core.model.InlineFormat
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.ParsedAudio
import org.ao3reader.core.model.AudioSource
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.LinkFormat
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode

/** A hyperlink range being collected in composed-text coordinates (before paragraph clipping). */
private data class PendingLink(val start: Int, val end: Int, val target: HrefTarget)

/** 样式解析保留原文偏移。 */
internal object FormattedHtml {
    private val blocks = HtmlCssRules.blocks
    private data class Style(val bold: Boolean = false, val italic: Boolean = false,
        val scale: Float = 1f, val color: Int? = null)

    /** resolveHref 返回 null 时只保留链接文字。 */
    fun paragraphs(root: Element, images: MutableList<HtmlText.ImageRef>?,
        formats: MutableList<ParagraphFormat>?,
        resolveHref: ((String) -> HrefTarget?)? = null,
        resolveSrc: ((String) -> String)? = null,
        context: HtmlAlignmentContext = HtmlAlignmentContext(root), audios: MutableList<ParsedAudio>? = null): List<String> {
        val rules = context.rules
        val cache = HashMap<IdentityBox<Element>, Style>()
        fun styleFor(el: Element): Style {
            val box = IdentityBox(el)
            cache[box]?.let { return it }
            val parentElement: Element? = el.parent()
            val parent = if (parentElement != null) styleFor(parentElement) else Style()
            var style = when (el.normalName()) {
                "b", "strong" -> parent.copy(bold = true)
                "i", "em", "cite" -> parent.copy(italic = true)
                "big" -> parent.copy(scale = (parent.scale * 1.2f).coerceIn(.5f, 3f))
                "small" -> parent.copy(scale = (parent.scale * .83f).coerceIn(.5f, 3f))
                else -> parent
            }
            // Keep cascade winners per property. !important outranks inline non-important.
            val wins = mutableMapOf<String, Pair<Long, String>>()
            fun apply(items: List<Pair<String, String>>, specificity: Int, order: Int) {
                items.forEach { (key, raw) ->
                    val important = raw.contains(Regex("!\\s*important", RegexOption.IGNORE_CASE))
                    val value = raw.replace(Regex("!\\s*important", RegexOption.IGNORE_CASE), "").trim()
                    val rank = (if (important) 1_000_000_000_000L else 0L) + specificity * 100_000L + order
                    if (rank >= (wins[key]?.first ?: -1L)) wins[key] = rank to value
                }
            }
            if (el.hasAttr("color")) apply(listOf("color" to el.attr("color")), 0, -1)
            if (el.normalName() == "font" && el.hasAttr("size")) {
                val rawSize = el.attr("size")
                val number = rawSize.toIntOrNull()
                val legacySize = if (rawSize.startsWith("+") || rawSize.startsWith("-")) number?.plus(3) else number
                val scale = when (legacySize) { 1 -> .6f; 2 -> .8f; 4 -> 1.2f; 5 -> 1.5f; 6 -> 2f; 7 -> 2.5f; else -> 1f }
                style = style.copy(scale = scale)
            }
            rules.forEachIndexed { i, rule ->
                if (runCatching { el.`is`(rule.selector) }.getOrDefault(false)) apply(rule.declarations, rule.specificity, i)
            }
            apply(declarations(el.attr("style")), 10_000, rules.size)
            wins.forEach { (key, entry) ->
                val v = entry.second.lowercase()
                if (v == "inherit" || v == "unset") {
                    style = when (key) {
                        "font-weight" -> style.copy(bold = parent.bold)
                        "font-style" -> style.copy(italic = parent.italic)
                        "font-size" -> style.copy(scale = parent.scale)
                        "color" -> style.copy(color = parent.color)
                        else -> style
                    }
                    return@forEach
                }
                style = when (key) {
                    "font-weight" -> style.copy(bold = v == "bold" || v == "bolder" || (v.toIntOrNull() ?: 0) >= 600)
                    "font-style" -> style.copy(italic = v == "italic" || v.startsWith("oblique"))
                    "font-size" -> style.copy(scale = size(v, parent.scale) ?: style.scale)
                    "color" -> style.copy(color = color(v) ?: style.color)
                    else -> style
                }
            }
            cache[box] = style
            return style
        }
        val result = mutableListOf<String>()
        val text = StringBuilder()
        val runs = mutableListOf<InlineFormat>()
        val breaks = mutableListOf<Int>()
        val links = mutableListOf<PendingLink>()
        var paragraphAlignment = ReaderBlockAlign.DEFAULT
        /** 本段第一个文字节点所在的 DOM 语言（已按继承解析）；与对齐一样只取首节点。 */
        var paragraphLanguage: String? = null
        var heading = 0
        var pre = false
        fun append(value: String, style: Style, alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
            link: HrefTarget? = null, language: String? = null) {
            if (value.isEmpty()) return
            if (text.isEmpty()) { paragraphAlignment = alignment; paragraphLanguage = language }
            val start = text.length
            text.append(value)
            if (link != null) {
                // 同一链接里连续的文本节点（`<a>foo <em>bar</em> baz</a>`）合成一条区间， 否则每个节点各占一条，命中/绘制时会出现碎成几段的假象。
                val last = links.lastOrNull()
                if (last != null && last.end == start && last.target == link) {
                    links[links.lastIndex] = last.copy(end = text.length)
                } else links += PendingLink(start, text.length, link)
            }
            val next = InlineFormat(start, text.length, style.bold, style.italic, style.scale, style.color)
            val last = runs.lastOrNull()
            if (last != null && last.end == start && last.copy(start = start, end = text.length) == next) {
                runs[runs.lastIndex] = last.copy(end = text.length)
            } else runs += next
        }
        fun flush() {
            if (text.isEmpty()) return
            val raw = text.toString()
            // Consecutive explicit breaks remain paragraph boundaries, consistent with Chapter.paragraphs.
            var start = 0
            val boundaries = Regex("\n\\s*\n").findAll(raw).map { it.range.first to it.range.last + 1 }.toList() + (raw.length to raw.length)
            for ((end, next) in boundaries) {
                var a = start; var b = end
                while (a < b && raw[a].isWhitespace()) a++
                while (b > a && raw[b - 1].isWhitespace()) b--
                if (a < b) {
                    result += raw.substring(a, b)
                    formats?.add(ParagraphFormat(heading, pre,
                        breaks.filter { it in a until b }.map { it - a },
                        runs.mapNotNull { r ->
                            val x = maxOf(a, r.start); val y = minOf(b, r.end)
                            if (x < y) r.copy(start = x - a, end = y - a) else null
                        }, alignment = paragraphAlignment,
                        links = clipLinks(links, raw, a, b),
                        languageTag = paragraphLanguage))
                }
                start = next
            }
            text.clear(); runs.clear(); breaks.clear(); links.clear()
            heading = 0; pre = false; paragraphAlignment = ReaderBlockAlign.DEFAULT; paragraphLanguage = null
        }
        fun image(raw: String, alt: String) {
            val collector = images ?: return
            if (raw.isBlank()) return
            val src = resolveSrc?.invoke(raw) ?: raw
            if (src.isBlank()) return
            flush(); collector += HtmlText.ImageRef(src, alt)
            append(IMAGE_PLACEHOLDER.toString(), Style()); flush()
        }
        fun walk(node: Node, inlineContext: Element, level: Int, code: Boolean, alignment: ReaderBlockAlign,
                 link: HrefTarget? = null) {
            when (node) {
                is TextNode -> {
                    val raw = HtmlText.decodeResidualEntities(node.wholeText)
                    val normalized = if (code) raw else raw.replace(Regex("[\\t\\r\\n ]+"), " ")
                    val value = if (!code && (text.isEmpty() || text.last().isWhitespace())) normalized.trimStart(' ') else normalized
                    if (value.isNotEmpty()) { heading = level; pre = pre || code; append(value, styleFor(inlineContext), alignment, link, context.languageOf(inlineContext)) }
                }
                is Element -> {
                    val tag = node.normalName()
                    if (tag in setOf("script", "style", "nav")) return
                    if (tag == "br") {
                        while (text.isNotEmpty() && text.last() == ' ') { text.setLength(text.length - 1); if (runs.isNotEmpty()) { val last = runs.removeAt(runs.lastIndex); if (last.start < text.length) runs += last.copy(end = text.length) } }
                        breaks += text.length; append("\n", styleFor(inlineContext), alignment, link, context.languageOf(inlineContext)); return
                    }
                    if (tag == "img") {
                        val src = node.attr("src").ifBlank { node.attr("data-src") }.ifBlank { node.attr("data-original") }
                            .ifBlank { HtmlText.largestFromSrcset(node.attr("srcset")) }
                        image(src, node.attr("alt").ifBlank { node.attr("title") }); return
                    }
                    if (tag == "audio") {
                        flush()
                        val sources = buildList {
                            node.attr("src").takeIf { it.isNotBlank() }?.let { add(AudioSource(resolveSrc?.invoke(it) ?: it, "")) }
                            node.select("source[src]").forEach { el -> add(AudioSource(resolveSrc?.invoke(el.attr("src")) ?: el.attr("src"), el.attr("type"))) }
                        }.mapNotNull { source ->
                            LinkTargets.external(source.url)?.takeIf { it.startsWith("https://", true) }
                                ?.let { source.copy(url = it) }
                        }
                        val title = node.attr("aria-label").ifBlank { node.attr("title") }
                            .replace(Regex("\\s+"), " ").trim().take(200)
                        val pos = result.size
                        val label = "♫ " + title.ifBlank { "播放音频" }
                        result += label
                        formats?.add(ParagraphFormat(links = sources.firstOrNull()?.let { listOf(LinkFormat(0, label.length, it.url, LinkKind.EXTERNAL)) }.orEmpty()))
                        audios?.add(ParsedAudio(pos, sources, title, node.hasAttr("loop")))
                        return
                    }
                    if (tag == "svg") { node.select("image").forEach { image(it.attr("xlink:href").ifBlank { it.attr("href") }, it.attr("aria-label")) }; return }
                    val ownLink = if (tag == "a") {
                        node.attr("href").trim().takeIf { it.isNotEmpty() }?.let { resolveHref?.invoke(it) }
                    } else link
                    val block = tag in blocks
                    if (block) flush()
                    val ownLevel = if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else level
                    val ownCode = code || tag == "pre" || tag == "code"
                    val ownAlignment = if (block || node === root) context.alignmentOf(node) else alignment
                    node.childNodes().forEach { walk(it, node, ownLevel, ownCode, ownAlignment, ownLink) }
                    if (block) flush()
                }
            }
        }
        walk(root, root, 0, false, context.alignmentOf(root)); flush()
        return result
    }

    /** 把「整串坐标」的链接区间裁剪进一段 `[a, b)`。 */
    private fun clipLinks(pending: List<PendingLink>, raw: String, a: Int, b: Int): List<LinkFormat> {
        val clipped = ArrayList<LinkFormat>(pending.size)
        pending.forEach { p ->
            val x = maxOf(a, p.start); val y = minOf(b, p.end)
            if (x >= y) return@forEach
            val slice = raw.substring(x, y)
            if (slice.isBlank() || slice.all { it == IMAGE_PLACEHOLDER }) return@forEach
            clipped += LinkFormat(x - a, y - a, p.target.target, p.target.kind)
        }
        val merged = ArrayList<LinkFormat>(clipped.size)
        clipped.sortedWith(compareBy({ it.start }, { -it.end })).forEach { link ->
            val last = merged.lastOrNull()
            if (last != null && last.target == link.target && last.kind == link.kind && link.start <= last.end) {
                merged[merged.lastIndex] = last.copy(end = maxOf(last.end, link.end))
            } else merged += link
        }
        return merged
    }
    private fun declarations(css: String) = HtmlCssRules.declarations(css)
    private fun size(v: String, parent: Float): Float? {
        val amount = v.takeWhile { it.isDigit() || it == '.' }.toFloatOrNull()
        val scale = when {
            v.endsWith("rem") -> amount
            v.endsWith("em") -> amount?.times(parent)
            v.endsWith('%') -> amount?.times(parent / 100f)
            v.endsWith("px") -> amount?.div(16f)
            v.endsWith("pt") -> amount?.div(12f)
            v == "smaller" -> parent * .83f
            v == "larger" -> parent * 1.2f
            else -> when (v) { "xx-small" -> .6f; "x-small" -> .75f; "small" -> .89f; "medium" -> 1f; "large" -> 1.2f; "x-large" -> 1.5f; "xx-large" -> 2f; else -> null }
        }
        return scale?.takeIf { it.isFinite() }?.coerceIn(.5f, 3f)
    }
    private fun color(v: String): Int? = runCatching {
        val named = mapOf("black" to "000000", "white" to "ffffff", "red" to "ff0000", "green" to "008000",
            "blue" to "0000ff", "gray" to "808080", "grey" to "808080", "yellow" to "ffff00",
            "orange" to "ffa500", "purple" to "800080", "navy" to "000080", "teal" to "008080", "maroon" to "800000")
        var hex = named[v] ?: v.removePrefix("#").takeIf { v.startsWith('#') }
        if (hex != null) {
            if (hex.length == 3) hex = hex.map { "$it$it" }.joinToString("")
            require(hex.length == 6)
            return (0xff000000L or hex.toLong(16)).toInt()
        }
        if (v.startsWith("rgb(") && v.endsWith(')')) {
            val rgb = v.substring(4, v.length - 1).split(',').map { x ->
                val s = x.trim(); (if (s.endsWith('%')) s.dropLast(1).toFloat() * 2.55f else s.toFloat()).toInt().coerceIn(0, 255)
            }
            require(rgb.size == 3)
            return (0xff000000L or (rgb[0].toLong() shl 16) or (rgb[1].toLong() shl 8) or rgb[2].toLong()).toInt()
        }
        null
    }.getOrNull()
}
