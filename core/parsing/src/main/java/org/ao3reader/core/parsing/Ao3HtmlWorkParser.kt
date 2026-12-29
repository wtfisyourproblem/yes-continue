package org.ao3reader.core.parsing

import org.ao3reader.core.model.HrefTarget
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.clipNoteLinks
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI

object Ao3HtmlWorkParser {

    /** 相对图片地址按 baseUrl 补全，缺省时保留原值。 */
    fun parse(html: String, sourceName: String, baseUrl: String? = null): ParsedBook {
        require(html.isNotBlank()) { "HTML 内容为空" }
        return parseDocument(Jsoup.parse(html), sourceName, baseUrl)
    }

    internal fun parseDocument(doc: org.jsoup.nodes.Document, sourceName: String, baseUrl: String? = null): ParsedBook {
        val alignment = HtmlText.alignmentContext(doc)
        val chaptersRoot = doc.selectFirst("#chapters")
        val root = chaptersRoot ?: doc.body() ?: error("HTML 没有正文")
        val blocks = chapterBlocks(root).ifEmpty {
            if (chaptersRoot != null) singleChapterBlock(root)?.let { listOf(it) } ?: emptyList()
            else emptyList()
        }
        require(blocks.isNotEmpty()) { "这段 HTML 里没有识别到章节" }

        val afterword = doc.selectFirst("#afterword")?.let { node ->
            val clone = node.clone()
            clone.select("h2.toc-heading, p.message").remove()
            notesBlock(clone, absoluteHrefResolver(baseUrl))
        }

        val chapters = blocks.mapIndexed { index, block -> parseChapter(block, index, alignment, baseUrl) }
        val merged = if (afterword == null || afterword.text.isBlank()) {
            chapters
        } else {
            val last = chapters.last()
            chapters.dropLast(1) + last.copy(
                afterword = afterword.text,
                afterwordLinks = afterword.groups,
            )
        }
        require(merged.any { it.paragraphs.isNotEmpty() }) {
            "这个下载文件里没有可读的正文，请改用 EPUB 缓存。"
        }

        val metadata = Ao3Metadata.from(doc)
        val stats = metadata.stats
        val declaredWords = metadata.declaredWords
        val linkedSummary = summaryOf(doc, baseUrl)
        val authors = doc.select(".byline a").map { it.text().trim() }.filter(String::isNotBlank).distinct()
        val fallbackAuthor = doc.selectFirst(".byline")?.text()?.let { raw ->
            raw.replace(Regex("\\s+"), " ").trim().removePrefix("by ").removePrefix("By ").trim()
        }.orEmpty()
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty()
            .ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty() }
            .ifBlank { sourceName }
        return ParsedBook(
            title = title,
            author = authors.joinToString(", ").ifBlank { fallbackAuthor }.ifBlank { "Unknown creator" },
            rating = metadata.rating,
            warnings = metadata.warnings,
            category = metadata.category,
            fandoms = metadata.fandoms,
            relationships = metadata.relationships,
            characters = metadata.characters,
            additionalTags = metadata.additionalTags,
            language = metadata.language,
            wordCount = declaredWords ?: merged.sumOf { chapter -> WordCounter.count(chapter.body) },
            publishedChapters = stats.published,
            chapterCount = stats.total ?: merged.size,
            completion = stats.completion,
            summary = linkedSummary.text,
            summaryLinks = linkedSummary.links,
            sourceName = sourceName,
            sourceUrl = doc.selectFirst("link[rel=canonical]")?.attr("href")?.ifBlank { null }
                ?: metadata.sourceUrl,
            publishedAt = metadata.publishedAt,
            updatedAt = metadata.updatedAt,
            chapters = merged,
        )
    }

    private class Ao3Metadata(
        val rating: String,
        val warnings: List<String>,
        val category: String,
        val fandoms: List<String>,
        val relationships: List<String>,
        val characters: List<String>,
        val additionalTags: List<String>,
        val language: String,
        val declaredWords: Int?,
        val stats: ChapterStats,
        val publishedAt: String?,
        val updatedAt: String?,
        val sourceUrl: String?,
    ) {
        companion object {
            private val datePattern = Regex("""\d{4}-\d{2}-\d{2}""")
            private val worksPattern = Regex("""(?i)^https?://(?:www\.)?archiveofourown\.org/works/\d+(?:[/?#].*)?$""")

            fun from(doc: org.jsoup.nodes.Document): Ao3Metadata {
                val tagMap = linkedMapOf<String, MutableList<String>>()
                val statChunks = mutableListOf<String>()
                val separateStats = linkedMapOf<String, String>()

                val blocks = mutableListOf<Element>()
                doc.selectFirst("#preface dl.tags")?.let { blocks += it }
                if (blocks.isEmpty()) doc.selectFirst("dl.tags")?.let { blocks += it }
                if (blocks.isEmpty()) doc.selectFirst("#preface .meta dl")?.let { blocks += it }

                for (dl in blocks) {
                    var currentKey: String? = null
                    for (child in dl.children()) {
                        when (child.normalName()) {
                            "dt" -> currentKey = normalizeKey(child.text())
                            "dd" -> {
                                val key = currentKey ?: continue
                                if (key == "stats") {
                                    statChunks += child.text()
                                    continue
                                }
                                if (key in STAT_KEYS) {
                                    separateStats[key] = child.text().trim()
                                    continue
                                }
                                if (key !in TAG_KEYS) continue
                                val links = child.select("a").map { it.text().trim() }.filter(String::isNotBlank)
                                val values = links.ifEmpty {
                                    val text = child.text().trim()
                                    if (key == "language") listOf(text).filter(String::isNotBlank)
                                    else TagList.split(text)
                                }
                                tagMap.getOrPut(key) { mutableListOf() }.addAll(values)
                            }
                        }
                    }
                }

                fun tags(vararg keys: String): List<String> =
                    keys.firstNotNullOfOrNull { key -> tagMap[key]?.takeIf { it.isNotEmpty() } } ?: emptyList()

                val statsText = buildString {
                    statChunks.forEach { chunk -> if (isNotBlank(chunk)) append(' ').append(chunk) }
                    separateStats.forEach { (key, value) ->
                        if (isNotBlank(value)) append(' ').append(labelFor(key)).append(": ").append(value)
                    }
                    doc.selectFirst("dd.chapters")?.text()?.takeIf(String::isNotBlank)?.let {
                        append(" Chapters: ").append(it)
                    }
                    doc.selectFirst("dd.words")?.text()?.takeIf(String::isNotBlank)?.let {
                        append(" Words: ").append(it)
                    }
                }.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

                fun statValue(label: String): String? {
                    val pattern = Regex(
                        """(?i)(?:^|\s)${Regex.escape(label)}\s*:\s*(.*?)(?=\s+[A-Za-z][A-Za-z ]{0,24}:|$)""",
                    )
                    return pattern.find(statsText)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotBlank)
                }

                val chaptersText = statValue("Chapters") ?: doc.selectFirst("dd.chapters")?.text()
                val chaptersStats = ChapterStatsParser.parse(chaptersText)
                val words = statValue("Words")?.filter(Char::isDigit)?.toIntOrNull()
                val published = statValue("Published")?.let { datePattern.find(it)?.value }
                val updated = statValue("Updated")?.let { datePattern.find(it)?.value }
                val sourceUrl = doc.select("a[href]").map { it.attr("href").trim() }
                    .firstOrNull { worksPattern.matches(it) }

                return Ao3Metadata(
                    rating = tags("rating").firstOrNull().orEmpty(),
                    warnings = TagSanitizer.cleanWarnings(tags("archive warning", "archive warnings", "warnings")),
                    category = tags("category", "categories").distinct().joinToString(", "),
                    fandoms = tags("fandom", "fandoms").distinct(),
                    relationships = tags("relationship", "relationships").distinct(),
                    characters = tags("character", "characters").distinct(),
                    additionalTags = tags("additional tags", "additional tag", "freeform", "freeform tags").distinct(),
                    language = tags("language").firstOrNull().orEmpty(),
                    declaredWords = words,
                    stats = chaptersStats,
                    publishedAt = published,
                    updatedAt = updated,
                    sourceUrl = sourceUrl,
                )
            }

            private val TAG_KEYS = setOf(
                "rating", "archive warning", "archive warnings", "warning", "warnings",
                "category", "categories", "fandom", "fandoms", "relationship", "relationships",
                "character", "characters", "additional tags", "additional tag", "freeform", "freeform tags",
                "language",
            )
            private val STAT_KEYS = setOf(
                "words", "chapters", "published", "updated", "completed", "comments", "kudos",
                "bookmarks", "hits",
            )

            private fun normalizeKey(raw: String): String = raw
                .replace('\u00A0', ' ')
                .trim()
                .trimEnd(':', '：')
                .lowercase()
                .replace(Regex("\\s+"), " ")
                .trim()

            private fun labelFor(key: String): String = when (key) {
                "words" -> "Words"
                "chapters" -> "Chapters"
                "published" -> "Published"
                "updated" -> "Updated"
                "completed" -> "Completed"
                "comments" -> "Comments"
                "kudos" -> "Kudos"
                "bookmarks" -> "Bookmarks"
                "hits" -> "Hits"
                else -> key.replaceFirstChar { it.uppercase() }
            }

            private fun isNotBlank(value: String): Boolean = value.any { !it.isWhitespace() }
        }
    }

    private fun chapterBlocks(root: Element): List<List<Element>> {
        val blocks = mutableListOf<MutableList<Element>>()
        for (child in root.children()) {
            if (isChapterMeta(child)) blocks += mutableListOf(child) else blocks.lastOrNull()?.add(child)
        }
        return blocks.filter { block -> block.any { it.selectFirst(HEADING_SELECTOR) != null } }
    }

    private fun singleChapterBlock(root: Element): List<Element>? {
        val children = root.children()
        val hasHeading = children.any { it.tagName() == "h2" && it.hasClass("toc-heading") }
        val hasBody = children.any { it.tagName() == "div" && it.hasClass("userstuff") }
        return if (hasHeading && hasBody) children else null
    }

    private fun isChapterMeta(element: Element): Boolean =
        element.tagName() == "div" && element.hasClass("meta") &&
            element.selectFirst("h2.heading, h2.title, h3.title") != null

    private fun parseChapter(
        block: List<Element>,
        index: Int,
        alignment: HtmlAlignmentContext,
        baseUrl: String?,
    ): ParsedChapter {
        val meta = block.firstOrNull { it.hasClass("meta") }
        val heading = meta?.selectFirst("h2.heading, h2.title, h3.title")
            ?: block.firstNotNullOfOrNull { it.selectFirst(HEADING_SELECTOR) }
        val title = HtmlText.decodeTitleEntities(
            HtmlText.cleanHeading(heading?.text().orEmpty()).ifBlank { "Chapter ${index + 1}" },
        )
        val bodyRoot = block.firstOrNull { it.tagName() == "div" && it.hasClass("userstuff") && !it.hasClass("meta") }
            ?: heading?.parent()

        val formats = mutableListOf<ParagraphFormat>()
        val imageRefs = mutableListOf<HtmlText.ImageRef>()
        val audioRefs = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val paragraphs = bodyRoot?.let { root ->
            alignment.paragraphs(
                root,
                images = imageRefs,
                formats = formats,
                resolveHref = absoluteHrefResolver(baseUrl),
                resolveSrc = absoluteSrcResolver(baseUrl),
                audios = audioRefs,
            ).also { root.select("script, style").remove() }
        }.orEmpty()
        val images = imageRefs.mapIndexed { ord, ref ->
            ParsedImage(
                ord = ord,
                sourceUrl = ref.src,
                alt = ref.alt,
                ext = cleanImageExt(ref.src),
            )
        }

        val endNotesNode = block.firstOrNull { it.tagName() == "div" && it.id().startsWith("endnotes", true) }
        val href = absoluteHrefResolver(baseUrl)
        val summary = labeledBlock(meta, "summary", href)
        val notes = labeledNotes(meta, "note", href)
        val endNotes = endNotesNode?.let { notesBlock(it, href) }

        return ParsedChapter(
            index = index,
            title = title,
            paragraphs = paragraphs,
            notes = notes.text,
            endNotes = endNotes?.text.orEmpty(),
            chapterSummary = summary.text,
            images = images,
            audios = audioRefs,
            formatting = formats,
            titleAlignment = alignment.alignmentOf(heading),
            titleLanguageTag = alignment.languageOf(heading),
            noteLinks = notes.groups,
            endNoteLinks = endNotes?.groups.orEmpty(),
            summaryLinks = summary.groups,
        )
    }

    private class NoteBlock(val text: String, val groups: List<List<LinkFormat>>)

    private fun labeledNotes(
        meta: Element?,
        keyword: String,
        href: (String) -> HrefTarget?,
    ): NoteBlock = labeledBlock(meta, keyword, href) { text ->
        // 摘要标签也含有 "notes" 之外的词，但必须显式排除，免得摘要块被当成章前注。
        text.contains(keyword, ignoreCase = true) && !text.contains("summary", ignoreCase = true)
    }

    private fun labeledBlock(
        meta: Element?,
        keyword: String,
        href: (String) -> HrefTarget?,
        matches: (String) -> Boolean = { it.contains(keyword, ignoreCase = true) },
    ): NoteBlock {
        if (meta == null) return NoteBlock("", emptyList())
        val collected = mutableListOf<NoteBlock>()
        var armed = false
        for (child in meta.children()) {
            when {
                child.tagName() == "p" -> armed = matches(child.text().trim())
                armed && child.hasClass("userstuff") -> {
                    val block = notesBlock(child, href)
                    if (block.text.isNotBlank()) collected += block
                }
            }
        }
        if (collected.isEmpty()) return NoteBlock("", emptyList())
        return NoteBlock(
            collected.joinToString("\n\n") { it.text }.trim(),
            collected.flatMap { it.groups },
        )
    }

    private fun notesBlock(root: Element, href: (String) -> HrefTarget?): NoteBlock {
        val quotes = if (root.normalName() == "blockquote") listOf(root) else root.select("blockquote")
        if (quotes.isEmpty()) {
            return NoteBlock(root.text().replace(Regex("[ \\t]+"), " ").trim(), emptyList())
        }
        val text = StringBuilder()
        val groups = mutableListOf<List<LinkFormat>>()
        quotes.forEach { quote ->
            val linked = HtmlText.withBreaksAndLinks(quote, resolveHref = href)
            if (linked.text.isBlank()) return@forEach
            if (text.isNotEmpty()) text.append("\n\n")
            text.append(linked.text.trim())
            groups += clipNoteLinks(linked.text.trim(), linked.links)
        }
        return NoteBlock(text.toString().replace(Regex("[ \\t]+"), " ").trim(), groups)
    }

    internal fun absoluteHrefResolver(baseUrl: String?): (String) -> HrefTarget? = { raw ->
        val href = raw.trim()
        if (href.isEmpty() || href.startsWith("#")) {
            null
        } else {
            val absolute = when {
                href.startsWith("http://", true) || href.startsWith("https://", true) -> href
                href.startsWith("//") -> "https:$href"
                baseUrl != null -> runCatching { URI(baseUrl).resolve(href).toString() }.getOrNull()
                else -> null
            }
            absolute?.let(LinkTargets::external)?.let { HrefTarget(it, LinkKind.EXTERNAL) }
        }
    }

    private fun summaryOf(doc: Element, baseUrl: String?): HtmlText.LinkedText {
        fun outsideChapters(element: Element): Boolean =
            element.parents().none { it.id().equals("chapters", ignoreCase = true) }

        val label = doc.select("p").firstOrNull {
            outsideChapters(it) && it.text().trim().equals("Summary", ignoreCase = true)
        }
        val quote = label?.nextElementSibling()?.takeIf { it.tagName() == "blockquote" }
            ?: doc.select("blockquote.userstuff").firstOrNull(::outsideChapters)
            ?: return HtmlText.LinkedText("", emptyList())
        return HtmlText.withBreaksAndLinks(quote, resolveHref = absoluteHrefResolver(baseUrl))
            .stripLeading(emptyList())
    }

    internal fun absoluteSrcResolver(baseUrl: String?): (String) -> String {
        val base = baseUrl?.let { runCatching { URI(it) }.getOrNull() }
        return { raw ->
            val src = raw.trim()
            when {
                src.isEmpty() -> ""
                src.startsWith("data:", ignoreCase = true) -> src
                src.startsWith("http://", ignoreCase = true) -> src
                src.startsWith("https://", ignoreCase = true) -> src
                src.startsWith("//") -> "https:$src"
                base != null -> runCatching { base.resolve(src).toString() }.getOrDefault(src)
                else -> src
            }
        }
    }

    private const val HEADING_SELECTOR = "h2.heading, h2.title, h3.title"
}
