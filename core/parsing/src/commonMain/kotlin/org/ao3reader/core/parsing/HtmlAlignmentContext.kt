package org.ao3reader.core.parsing

import org.ao3reader.core.model.HrefTarget
import org.ao3reader.core.model.LayoutLanguageRouter
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.ReaderBlockAlign
import com.fleeksoft.ksoup.nodes.Element

internal data class HtmlCssRule(val selector: String, val declarations: List<Pair<String, String>>, val specificity: Int)

/** Shared CSS subset: same limits, selectors and ordering as existing inline formatting. */
internal object HtmlCssRules {
    val blocks = setOf("p", "div", "section", "article", "blockquote", "li", "ul", "ol",
        "h1", "h2", "h3", "h4", "h5", "h6", "pre", "table", "tr", "td", "th", "hr")
    fun read(root: Element): List<HtmlCssRule> {
        val css = (root.ownerDocument()?.select("style") ?: root.select("style"))
            .joinToString("\n") { it.data() }.take(524_288)
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return Regex("([^{}]+)\\{([^{}]*)\\}").findAll(css).take(2048).flatMap { m ->
            val declarations = declarations(m.groupValues[2])
            m.groupValues[1].split(',').asSequence().filter { !it.contains('@') }.map {
                HtmlCssRule(it.trim(), declarations, specificity(it))
            }
        }.toList()
    }
    fun declarations(css: String): List<Pair<String, String>> = css.split(';').mapNotNull { part ->
        val at = part.indexOf(':'); if (at < 1) null else part.substring(0, at).trim().lowercase() to part.substring(at + 1).trim()
    }
    private fun specificity(s: String): Int =
        Regex("#[\\w-]+").findAll(s).count() * 100 + Regex("\\.[\\w-]+|\\[[^]]+]|:[\\w-]+").findAll(s).count() * 10 +
            Regex("(?:^|[ >+~])([a-zA-Z][\\w-]*)").findAll(s).count()
}

/** Snapshot author alignment before cleanup or cloning changes ancestry and selectors. */
class HtmlAlignmentContext(root: Element) {
    internal val rules = HtmlCssRules.read(root)
    // Fonts keep all original rules; alignment only matches rules declaring text-align.
    private val alignmentRules = rules.withIndex().filter { (_, rule) -> rule.declarations.any { it.first == "text-align" } }
    private val resolved = HashMap<IdentityBox<Element>, ReaderBlockAlign>()
    private val resolvedLanguage = HashMap<IdentityBox<Element>, String?>()
    init { root.allElements.forEach { alignmentOf(it) } }

    fun alignmentOf(element: Element?): ReaderBlockAlign {
        val el = element ?: return ReaderBlockAlign.DEFAULT
        val key = IdentityBox(el)
        resolved[key]?.let { return it }
        val parent = alignmentOf(el.parent())
        var winner: String? = null
        var winnerRank = Long.MIN_VALUE
        fun consider(raw: String, specificity: Int, order: Int) {
            val important = raw.contains(Regex("!\\s*important", RegexOption.IGNORE_CASE))
            val value = raw.replace(Regex("!\\s*important", RegexOption.IGNORE_CASE), "").trim().lowercase()
            if (value !in VALUES) return
            val rank = (if (important) 1_000_000_000_000L else 0L) + specificity * 100_000L + order
            if (rank >= winnerRank) { winnerRank = rank; winner = value }
        }
        if ((el.normalName() in HtmlCssRules.blocks || el.normalName() == "body") && el.hasAttr("align")) {
            // HTML align 按 CSS 表现提示处理。
            val legacy = el.attr("align").trim().lowercase()
            if (legacy in setOf("left", "right", "center", "justify")) consider(legacy, 0, -1)
        }
        alignmentRules.forEach { (i, rule) ->
            if (runCatching { el.`is`(rule.selector) }.getOrDefault(false))
                rule.declarations.filter { it.first == "text-align" }.forEach { consider(it.second, rule.specificity, i) }
        }
        HtmlCssRules.declarations(el.attr("style")).filter { it.first == "text-align" }
            .forEach { consider(it.second, 10_000, rules.size) }
        val result = when (winner) {
            "right", "end" -> ReaderBlockAlign.RIGHT
            "center" -> ReaderBlockAlign.CENTER
            "left", "start", "initial" -> ReaderBlockAlign.LEFT
            "justify", "justify-all" -> ReaderBlockAlign.JUSTIFY
            null, "inherit", "unset", "match-parent" -> parent
            // revert / revert-layer 回退到 UA 默认值，本阅读器无法稳定表达；交给阅读器默认策略。
            else -> ReaderBlockAlign.DEFAULT
        }
        resolved[key] = result
        return result
    }

    fun languageOf(element: Element?): String? {
        val el = element ?: return null
        val key = IdentityBox(el)
        if (resolvedLanguage.containsKey(key)) return resolvedLanguage[key]
        val hasOwn = el.hasAttr("lang") || el.hasAttr("xml:lang")
        val rawLang = el.attr("lang").ifBlank { el.attr("xml:lang") }
        val own = LayoutLanguageRouter.normalizeTag(rawLang)
        val result = when {
            own != null -> own
            hasOwn && rawLang.isBlank() -> null
            else -> languageOf(el.parent())
        }
        resolvedLanguage[key] = result
        return result
    }

    fun cloneWithAlignment(element: Element): Element {
        val clone = element.clone()
        val originals = element.allElements
        val copies = clone.allElements
        check(originals.size == copies.size)
        originals.indices.forEach {
            val copyKey = IdentityBox(copies[it])
            resolved[copyKey] = alignmentOf(originals[it])
            resolvedLanguage[copyKey] = languageOf(originals[it])
        }
        return clone
    }

    fun paragraphs(root: Element, images: MutableList<HtmlText.ImageRef>? = null,
        formats: MutableList<ParagraphFormat>? = null, resolveHref: ((String) -> HrefTarget?)? = null,
        audios: MutableList<org.ao3reader.core.model.ParsedAudio>? = null,
        resolveSrc: ((String) -> String)? = null): List<String> =
        FormattedHtml.paragraphs(root, images, formats, resolveHref, resolveSrc, this, audios)

    private companion object {
        val VALUES = setOf("right", "center", "inherit", "unset", "match-parent", "left", "justify",
            "start", "end", "initial", "justify-all", "revert", "revert-layer")
    }
}
