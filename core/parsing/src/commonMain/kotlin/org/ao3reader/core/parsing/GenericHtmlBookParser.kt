package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.WorkLanguagePolicy
import org.ao3reader.core.model.isImageParagraph
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element

internal object GenericHtmlBookParser {

    private val candidateSelectors = listOf(
        "article", "main", "[role=main]", "#article", "#content", "#chapter-content", "#book-content",
        ".article-content", ".post-content", ".entry-content", ".novel-content", ".read-content",
        ".chapter-content", ".book-content", ".article", ".content", ".txt",
    )

    private val navNoiseSelectors = """
        nav, aside, footer, [role=navigation], [role=complementary], [role=contentinfo],
        .nav, .navbar, .menu, .sidebar, .breadcrumb, .breadcrumbs, .pagination, .pages,
        .share, .social, .related, .recommend, .recommendation, .comment, .comments,
        #comments, .comment-list, .ad, .ads, .advert, .advertisement, .site-header, .site-footer
    """.trimIndent()

    private val metadataNoiseSelectors = """
        .byline, .author, .author-bio, .bio, .post-meta, .article-meta, .entry-meta, .meta, .date, .timestamp,
        .tags, .tag-list, .share, .source, .copyright, .reading-time, .word-count
    """.trimIndent()

    fun parse(doc: Document, sourceName: String): ParsedBook {
        val title = extractTitle(doc, sourceName)
        val author = extractAuthor(doc)

        val hasPasswordInput = doc.select("input[type=password]").isNotEmpty()
        val work = doc.clone()
        stripBoilerplate(work)
        work.select(navNoiseSelectors).remove()
        val body = work.body() ?: throw IllegalArgumentException("这个网页里没有可读的正文。")
        val bodyTextChars = body.text().count { !it.isWhitespace() }
        if (bodyTextChars < MIN_BODY_CHARS) {
            throw IllegalArgumentException("这个网页里没有可读的正文。")
        }

        if (hasPasswordInput && bodyTextChars < 900) {
            throw IllegalArgumentException("这个页面需要登录或验证，无法导入。")
        }
        if (bodyTextChars < 600 && looksLikeErrorPage(doc, body)) {
            throw IllegalArgumentException("这个页面像是错误页或访问验证页，无法导入。")
        }

        val best = pickContentElement(body)
            ?: throw IllegalArgumentException("这个网页里没有找到可读的正文。")
        val contentRoot = best.el.clone()
        contentRoot.select(metadataNoiseSelectors).forEach { element ->
            val hasBlockChildren = element.select("p, div, article, section").any { it !== element }
            if (!hasBlockChildren && element.text().trim().length <= 160) {
                element.remove()
            }
        }
        contentRoot.select("h1, h2, h3").forEach { heading ->
            val text = ChapterHeading.clean(heading.text())
            if (text == title && !ChapterHeading.isChapter(heading.text())) heading.remove()
        }
        stripBoilerplate(contentRoot)

        val declaredLanguage = documentLanguage(doc)
        val language = WorkLanguagePolicy.layoutTag(declaredLanguage)
            ?: ImportLanguage.infer(contentRoot.text())
        val primary = WorkLanguagePolicy.layoutTag(language)?.substringBefore('-')
        val content = parseContentElement(
            contentRoot, preserveNbsp = primary != null && primary != "zh" && primary != "en",
            baseUrl = extractChapterSourceUrl(doc),
        )
        if (content.paragraphs.isEmpty()) {
            throw IllegalArgumentException("这个网页里没有找到可读的正文。")
        }

        val chapters = splitChapters(content)
        if (chapters.isEmpty()) {
            throw IllegalArgumentException("这个网页里没有找到可读的正文。")
        }
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")?.trim()
            ?.takeIf { it.startsWith("http", ignoreCase = true) }
        return ParsedBook(
            title = title,
            author = author,
            language = ImportLanguage.resolve(declaredLanguage, chapters),
            wordCount = chapters.sumOf { WordCounter.count(it.body) },
            publishedChapters = chapters.size,
            chapterCount = chapters.size,
            completion = WorkCompletion.UNKNOWN,
            summary = "",
            sourceName = sourceName,
            sourceUrl = canonical,
            chapters = chapters,
        )
    }

    private const val MIN_BODY_CHARS = 16

    private val errorPagePattern = Regex(
        """(?i)(?:\b(?:404|403|500|502|503)\b|not\s+found|page\s+not\s+found|access\s+denied|forbidden|bad\s+gateway|internal\s+server\s+error|just\s+a\s+moment|attention\s+required|security\s+check|页面不存在|找不到(?:该|您要的)?页面?|访问受限|禁止访问|无权访问|出错了|系统错误|验证码|人机验证|安全验证)""",
    )

    private fun looksLikeErrorPage(doc: Document, body: Element): Boolean {
        val signals = listOf(
            doc.title(),
            body.selectFirst("h1, h2")?.text().orEmpty(),
            doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty(),
        ).joinToString(" ")
        return errorPagePattern.containsMatchIn(signals)
    }

    private data class Candidate(val el: Element, val score: Double, val textChars: Int, val linkChars: Int)

    private fun pickContentElement(body: Element): Candidate? {
        val candidates = linkedMapOf<Element, Unit>()
        candidateSelectors.forEach { selector ->
            body.select(selector).forEach { element ->
                if (element.select("p, div, article, section, br").isNotEmpty() || element === body) {
                    candidates[element] = Unit
                }
            }
        }
        candidates[body] = Unit

        var best: Candidate? = null
        for (element in candidates.keys) {
            val text = element.text()
            val textChars = text.count { !it.isWhitespace() }
            if (textChars < MIN_BODY_CHARS) continue
            val linkChars = element.select("a").sumOf { it.text().count { ch -> !ch.isWhitespace() } }
            val linkDensity = linkChars.toDouble() / textChars
            if (linkDensity > 0.45) continue
            val paragraphText = element.select("p").sumOf { it.text().count { ch -> !ch.isWhitespace() } }
            val semanticBonus = when {
                element.normalName() == "article" -> 120.0
                element.normalName() == "main" -> 60.0
                element === body -> 0.0
                else -> 30.0
            }
            val score = textChars + paragraphText * 0.35 + semanticBonus - linkChars * 1.6
            val current = best
            if (current == null || score > current.score) {
                best = Candidate(element, score, textChars, linkChars)
            }
        }
        val winner = best ?: return null
        val linkDensity = winner.linkChars.toDouble() / winner.textChars.coerceAtLeast(1)
        if (linkDensity > 0.4) return null
        return winner
    }

    private fun splitChapters(content: ParsedContent): List<org.ao3reader.core.model.ParsedChapter> {
        val paragraphs = content.paragraphs
        val headingIndices = paragraphs.indices.filter {
            ChapterHeading.isChapter(paragraphs[it]) || ChapterHeading.isPart(paragraphs[it])
        }
        val chapterHeadingIndices = headingIndices.filter { ChapterHeading.isChapter(paragraphs[it]) }
        val shouldSplit = chapterHeadingIndices.isNotEmpty() && (
            chapterHeadingIndices.size >= 2 && hasContentBetween(paragraphs, chapterHeadingIndices) ||
                chapterHeadingIndices.singleOrNull()?.let { index ->
                    (index <= 3 || content.formats.getOrNull(index)?.headingLevel?.let { it > 0 } == true) &&
                        (index + 1 until paragraphs.size).any { !paragraphs[it].isImageParagraph() }
                } == true
            )
        if (!shouldSplit) {
            val builder = ChapterBuilder("Chapter 1", null)
            builder.append(content, 0, paragraphs.size)
            return if (builder.isEmpty()) emptyList() else listOf(builder.toChapter(0, "Chapter 1"))
        }

        val finished = mutableListOf<ChapterBuilder>()
        var current: ChapterBuilder? = null
        val pendingNotes = mutableListOf<String>()
        var currentPart: String? = null
        var cursor = 0

        fun finalizeCurrent() {
            val chapter = current ?: return
            current = null
            if (!chapter.isEmpty()) finished += chapter
        }

        for (headingIndex in headingIndices) {
            if (cursor < headingIndex) {
                val target = current
                if (target != null) {
                    target.append(content, cursor, headingIndex)
                } else {
                    pendingNotes += paragraphs.subList(cursor, headingIndex)
                }
            }
            val heading = paragraphs[headingIndex]
            if (ChapterHeading.isPart(heading)) {
                finalizeCurrent()
                currentPart = ChapterHeading.clean(heading)
            } else {
                finalizeCurrent()
                val builder = ChapterBuilder(ChapterHeading.clean(heading), currentPart)
                if (pendingNotes.isNotEmpty()) {
                    builder.appendNotes(pendingNotes)
                    pendingNotes.clear()
                }
                current = builder
            }
            cursor = headingIndex + 1
        }
        if (cursor < paragraphs.size) {
            var target = current
            if (target == null) {
                val fallbackTitle = currentPart ?: "Chapter 1"
                target = ChapterBuilder(fallbackTitle, currentPart).also { builder ->
                    if (pendingNotes.isNotEmpty()) {
                        builder.appendNotes(pendingNotes)
                        pendingNotes.clear()
                    }
                }
                current = target
            }
            target.append(content, cursor, paragraphs.size)
        }
        finalizeCurrent()
        if (finished.isEmpty()) {
            val builder = ChapterBuilder("Chapter 1", null)
            builder.append(content, 0, paragraphs.size)
            if (builder.isEmpty()) return emptyList()
            return listOf(builder.toChapter(0, "Chapter 1"))
        }
        val titlePlan = planTitles(finished)
        return finished.mapIndexed { index, builder -> builder.toChapter(index, titlePlan.getValue(builder)) }
    }

    private fun hasContentBetween(paragraphs: List<String>, headings: List<Int>): Boolean {
        for (i in headings.indices) {
            val from = headings[i] + 1
            val to = headings.getOrNull(i + 1) ?: paragraphs.size
            if ((from until to).any { paragraphs[it].isImageParagraph() || paragraphs[it].isNotBlank() }) return true
        }
        return false
    }

    private fun planTitles(chapters: List<ChapterBuilder>): Map<ChapterBuilder, String> {
        val cleaned = chapters.associateWith { ChapterHeading.clean(it.rawTitle) }
        val duplicateTitles = cleaned.values.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
        val result = HashMap<ChapterBuilder, String>()
        chapters.forEach { chapter ->
            val title = cleaned.getValue(chapter)
            val duplicateAcrossParts = duplicateTitles.contains(title) &&
                chapters.filter { cleaned[it] == title }.map { it.partName }.distinct().size > 1
            result[chapter] = if (duplicateAcrossParts && !chapter.partName.isNullOrBlank()) {
                "${chapter.partName} · $title"
            } else {
                title
            }
        }
        return result
    }

    private fun extractTitle(doc: Document, sourceName: String): String {
        val og = doc.selectFirst("meta[property=og:title]")?.attr("content")
        val h1 = doc.selectFirst("article h1, main h1, h1")?.text()
        val titleTag = doc.title()
        val raw = listOf(og, h1, titleTag).firstOrNull { !it.isNullOrBlank() } ?: sourceName.substringBeforeLast('.')
        return stripSiteSuffix(ChapterHeading.clean(raw), doc)
    }

    private fun stripSiteSuffix(title: String, doc: Document): String {
        val site = doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim().orEmpty()
        if (site.isNotBlank() && title.endsWith(" - $site")) return title.removeSuffix(" - $site").trim()
        return title
    }

    private fun extractAuthor(doc: Document): String {
        val meta = doc.selectFirst("meta[name=author], meta[property=article:author], meta[property=og:author]")
            ?.attr("content")
            ?.let(::cleanMetaAuthor)
        if (!meta.isNullOrBlank()) return meta
        val explicit = doc.selectFirst(
            "article a[rel=author], main a[rel=author], a[rel=author], [itemprop=author], " +
                "article .byline, article .author, main .author, .entry-author, .post-author",
        )?.text()
        val cleaned = cleanMetaAuthor(explicit)
        return cleaned.ifBlank { "Unknown creator" }
    }
}
