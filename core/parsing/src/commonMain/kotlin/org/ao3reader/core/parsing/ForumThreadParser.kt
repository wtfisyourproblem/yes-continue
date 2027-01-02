package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.WorkCompletion
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode

internal enum class ForumLayout { DISCUZ_PRINTABLE, DISCUZ_THREAD, PHPBB }

internal data class ForumPostDiagnostic(
    val index: Int,
    val postId: String?,
    val floor: String?,
    val authorRole: String,
    val verdict: String,
    val chapter: String?,
    val chars: Int,
    val reason: String,
)

internal data class ForumParseOutput(
    val book: ParsedBook,
    val diagnostics: List<ForumPostDiagnostic>,
    val warnings: List<String>,
)

internal object ForumThreadParser {

    private const val FIRST_POST_AUTHOR_ROLE = "主发帖人"
    private const val OTHER_AUTHOR_ROLE = "其他账号"

    private data class RawPost(
        val index: Int,
        val postId: String?,
        val floor: String?,
        val author: String,
        val time: String,
        val title: String,
        val content: ParsedContent,
        val hasQuote: Boolean,
        val isPrimaryAuthor: Boolean,
    )

    private enum class Verdict { STORY, COMMENT, AMBIGUOUS }

    private data class Decision(val verdict: Verdict, val reason: String)

    fun detect(doc: Document): ForumLayout? {
        val body = doc.body() ?: return null
        val boldLabels = body.select("b").map { headerLabel(it.text()) }
        val authorHeaders = boldLabels.count { it == "作者" }
        val timeHeaders = boldLabels.count { it == "时间" }
        val printableHint = body.text().let {
            it.contains("打印本页") || it.contains("本帖最后由") || it.contains("Powered by Discuz", true)
        }
        if (authorHeaders >= 2 && timeHeaders >= 1) return ForumLayout.DISCUZ_PRINTABLE
        if (authorHeaders == 1 && timeHeaders >= 1 && printableHint) return ForumLayout.DISCUZ_PRINTABLE

        val postMessages = body.select("[id^=postmessage_]").filter { Regex("""postmessage_\d+""").matches(it.id()) }
        val discuzThreadBlocks = body.select("div[id^=post_]").filter { Regex("""post_\d+""").matches(it.id()) }
        val discuzHint = body.text().contains("Powered by Discuz", ignoreCase = true) ||
            body.select(".authi, .t_f, .pi").isNotEmpty()
        if (postMessages.isNotEmpty() && (discuzThreadBlocks.isNotEmpty() || discuzHint)) {
            return ForumLayout.DISCUZ_THREAD
        }
        if (discuzThreadBlocks.size >= 2 && discuzThreadBlocks.any { it.selectFirst(".t_f") != null }) {
            return ForumLayout.DISCUZ_THREAD
        }

        val phpbbHint = body.text().contains("Powered by phpBB", ignoreCase = true) ||
            body.select("li[data-icon=quote], .phpbb_quote").isNotEmpty()
        if (phpbbHint && body.select("div.post, article.post").any { it.selectFirst(".content, .postbody") != null }) {
            return ForumLayout.PHPBB
        }
        return null
    }

    fun parse(doc: Document, sourceName: String): ForumParseOutput {
        val layout = detect(doc) ?: throw IllegalArgumentException("这个页面不是可识别的论坛帖子。")
        val extracted = when (layout) {
            ForumLayout.DISCUZ_PRINTABLE -> extractPrintable(doc)
            ForumLayout.DISCUZ_THREAD -> extractDiscuzThread(doc)
            ForumLayout.PHPBB -> extractPhpBb(doc)
        }
        require(extracted.isNotEmpty()) { "这个论坛页面里没有识别到帖子。" }

        val primaryAuthor = extracted.first().author
        val rawPosts = extracted.map { post ->
            post.copy(isPrimaryAuthor = primaryAuthor.isNotBlank() && post.author == primaryAuthor)
        }
        val feasible = rawPosts.filter { it.content.paragraphs.isNotEmpty() }
        if (feasible.isEmpty()) throw IllegalArgumentException("这个论坛页面里没有可读的帖子正文。")

        val decisions = rawPosts.map { post -> decide(post) }.toMutableList()

        for (i in rawPosts.indices) {
            if (decisions[i].verdict != Verdict.AMBIGUOUS) continue
            val post = rawPosts[i]
            val stats = analyzeText(post.content.paragraphs)
            val neighborStory = (i > 0 && decisions[i - 1].verdict == Verdict.STORY) ||
                (i + 1 < decisions.size && decisions[i + 1].verdict == Verdict.STORY)
            decisions[i] = when {
                stats.metaHits >= 1 && stats.metaDensity >= 2.0 ->
                    Decision(Verdict.COMMENT, "含作者附言 / 评论用语，非连续叙事")
                neighborStory && stats.proseParagraphs >= 2 && stats.proseChars >= 220 &&
                    !post.hasQuote ->
                    Decision(Verdict.STORY, "与相邻正文楼层的叙事连续性明确")
                else -> throw IllegalArgumentException(
                    "无法可靠区分第 ${post.index} 条帖子是正文还是评论，已保留旧书库。",
                )
            }
        }

        val reconstruction = Reconstruction(primaryAuthor)
        val postChapterIds = mutableMapOf<Int, MutableList<ChapterBuilder>>()
        for ((post, decision) in rawPosts.zip(decisions)) {
            if (decision.verdict == Verdict.STORY) {
                reconstruction.addStoryPost(post, postChapterIds)
            }
        }
        val finished = reconstruction.finish()
        if (finished.isEmpty()) throw IllegalArgumentException("这个论坛页面里没有找到可阅读的正文。")

        val titlePlan = planTitles(finished)
        val chapters = finished.mapIndexed { index, builder ->
            builder.toChapter(index, titlePlan.getValue(builder))
        }
        val warnings = buildWarnings(finished, titlePlan)

        val titleByIdentity = HashMap<ChapterBuilder, String>()
        finished.forEach { builder -> titleByIdentity[builder] = titlePlan.getValue(builder) }

        val diagnostics = rawPosts.mapIndexed { i, post ->
            val decision = decisions[i]
            val titles = postChapterIds[post.index].orEmpty()
                .mapNotNull { titleByIdentity[it] }
                .distinct()
                .joinToString("；")
                .takeIf { it.isNotBlank() }
            ForumPostDiagnostic(
                index = post.index,
                postId = post.postId,
                floor = post.floor ?: "文件内第 ${post.index} 条帖子",
                authorRole = if (post.isPrimaryAuthor) FIRST_POST_AUTHOR_ROLE else OTHER_AUTHOR_ROLE,
                verdict = when (decision.verdict) {
                    Verdict.STORY -> "正文"
                    Verdict.COMMENT -> "评论"
                    Verdict.AMBIGUOUS -> "不确定"
                },
                chapter = titles,
                chars = analyzeText(post.content.paragraphs).chars,
                reason = decision.reason,
            )
        }

        val workTitle = rawPosts.firstNotNullOfOrNull { it.title.trim().takeIf(String::isNotBlank) }
            ?: forumDocumentTitle(doc).ifBlank { sourceName.substringBeforeLast('.') }
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")?.trim()
            ?.takeIf { it.startsWith("http", ignoreCase = true) }

        val book = ParsedBook(
            title = ChapterHeading.clean(workTitle),
            author = "Unknown creator",
            language = ImportLanguage.resolve(documentLanguage(doc), chapters),
            wordCount = chapters.sumOf { WordCounter.count(it.body) },
            publishedChapters = chapters.size,
            chapterCount = chapters.size,
            completion = WorkCompletion.UNKNOWN,
            summary = "",
            sourceName = sourceName,
            sourceUrl = canonical,
            chapters = chapters,
        )
        return ForumParseOutput(book, diagnostics, warnings)
    }

    private fun decide(post: RawPost): Decision {
        val paragraphs = post.content.paragraphs
        val stats = analyzeText(paragraphs)
        if (stats.chars == 0) {
            return Decision(Verdict.COMMENT, if (post.hasQuote) "仅含论坛引用回复" else "空楼层 / 仅附件")
        }
        val headingKinds = paragraphs.map { paragraph ->
            when {
                ChapterHeading.isChapter(paragraph) -> "chapter"
                ChapterHeading.isPart(paragraph) -> "part"
                else -> null
            }
        }
        val hasHeading = headingKinds.any { it != null }
        if (hasHeading) {
            if (stats.chars <= 120 && stats.metaHits >= 2 && stats.proseParagraphs == 0) {
                return Decision(Verdict.COMMENT, "疑似带章节字样的评论")
            }
            val label = if (headingKinds.any { it == "chapter" }) "含独立章节标题" else "含独立分部标题"
            return Decision(Verdict.STORY, label)
        }

        val metaHeavy = stats.metaDensity >= 8.0 || (stats.metaHits >= 2 && stats.metaDensity >= 2.5)
        if (post.hasQuote && (stats.proseChars < 400 || stats.proseParagraphs < 3)) {
            return Decision(Verdict.COMMENT, "论坛引用回复后的短答复")
        }
        if (stats.chars < 220 && stats.proseParagraphs <= 1) {
            return Decision(Verdict.COMMENT, "短回复 / 感叹，不含连续叙事")
        }
        if (metaHeavy && !(stats.proseParagraphs >= 4 && stats.proseChars >= 1200)) {
            return Decision(Verdict.COMMENT, "作者附言 / 感想，非叙事正文")
        }
        if (stats.proseParagraphs >= 3 && stats.proseChars >= 300 && stats.metaDensity < 6.0) {
            return Decision(Verdict.STORY, "多段叙事正文，续接连载")
        }
        if (post.isPrimaryAuthor && stats.proseParagraphs >= 2 && stats.proseChars >= 100 &&
            stats.metaHits <= 1 && !post.hasQuote
        ) {
            return Decision(Verdict.STORY, "主发帖人发布的短篇续文")
        }
        if (!post.hasQuote && stats.proseParagraphs >= 2 && stats.proseChars >= 300 &&
            stats.metaDensity < 2.0
        ) {
            return Decision(Verdict.STORY, "其他账号的连续叙事正文")
        }
        if (!post.hasQuote && stats.metaHits == 0 && stats.proseChars >= 500 && stats.proseParagraphs <= 1) {
            return Decision(Verdict.AMBIGUOUS, "单段长文，无法仅凭结构判断是正文还是长评论")
        }
        if (!post.hasQuote && stats.metaHits == 0 && stats.proseParagraphs >= 2 && stats.proseChars >= 180) {
            return Decision(Verdict.AMBIGUOUS, "短叙事片段，需要结合相邻楼层复核")
        }
        return Decision(Verdict.COMMENT, if (post.hasQuote) "引用回复" else "评论 / 非叙事内容")
    }

    private class Reconstruction(private val primaryAuthor: String) {
        private val finished = mutableListOf<ChapterBuilder>()
        private var current: ChapterBuilder? = null
        private var currentPart: String? = null
        private val pendingNotes = mutableListOf<String>()
        private var syntheticChapter = 0

        fun addStoryPost(post: RawPost, touched: MutableMap<Int, MutableList<ChapterBuilder>>) {
            val paragraphs = post.content.paragraphs
            val headingIndices = paragraphs.indices.filter {
                ChapterHeading.isChapter(paragraphs[it]) || ChapterHeading.isPart(paragraphs[it])
            }
            if (headingIndices.isEmpty()) {
                val target = current ?: startChapter(
                    title = currentPart ?: "Chapter ${++syntheticChapter}",
                    partName = currentPart,
                )
                appendRange(target, post, 0, paragraphs.size)
                touched.getOrPut(post.index) { mutableListOf() } += target
                return
            }
            var cursor = 0
            for (headingIndex in headingIndices) {
                val headingText = paragraphs[headingIndex]
                val preRange = cursor until headingIndex
                if (ChapterHeading.isPart(headingText)) {
                    if (!preRange.isEmpty()) {
                        if (current != null && looksLikeContinuation(paragraphs, preRange)) {
                            val target = current!!
                            appendRange(target, post, preRange.first, preRange.last + 1)
                            touched.getOrPut(post.index) { mutableListOf() } += target
                        } else {
                            pendingNotes += paragraphs.subList(preRange.first, preRange.last + 1)
                        }
                    }
                    finalizeCurrent()
                    currentPart = ChapterHeading.clean(headingText)
                    cursor = headingIndex + 1
                    continue
                }

                if (!preRange.isEmpty()) {
                    if (current == null) {
                        pendingNotes += paragraphs.subList(preRange.first, preRange.last + 1)
                    } else if (looksLikeContinuation(paragraphs, preRange)) {
                        val target = current!!
                        appendRange(target, post, preRange.first, preRange.last + 1)
                        touched.getOrPut(post.index) { mutableListOf() } += target
                    } else {
                        pendingNotes += paragraphs.subList(preRange.first, preRange.last + 1)
                    }
                }
                finalizeCurrent()
                val chapterTitle = ChapterHeading.clean(headingText)
                val chapter = startChapter(chapterTitle, currentPart)
                current = chapter
                touched.getOrPut(post.index) { mutableListOf() } += chapter
                cursor = headingIndex + 1
            }
            if (cursor < paragraphs.size) {
                var target = current
                if (target == null) {
                    val fallbackTitle = currentPart ?: "Chapter ${++syntheticChapter}"
                    target = startChapter(fallbackTitle, currentPart)
                    current = target
                }
                appendRange(target, post, cursor, paragraphs.size)
                touched.getOrPut(post.index) { mutableListOf() } += target
            }
        }

        private fun startChapter(title: String, partName: String?): ChapterBuilder {
            val builder = ChapterBuilder(rawTitle = title, partName = partName)
            if (pendingNotes.isNotEmpty()) {
                builder.appendNotes(pendingNotes)
                pendingNotes.clear()
            }
            return builder
        }

        private fun looksLikeContinuation(paragraphs: List<String>, range: IntRange): Boolean {
            val slice = paragraphs.subList(range.first, range.last + 1)
            val stats = analyzeText(slice)
            val metaHeavy = stats.metaDensity >= 8.0 || (stats.metaHits >= 2 && stats.metaDensity >= 2.5)
            return stats.proseParagraphs >= 2 && stats.proseChars >= 140 && !metaHeavy
        }

        private fun appendRange(target: ChapterBuilder, post: RawPost, from: Int, to: Int) {
            target.append(
                content = post.content,
                from = from,
                to = to,
                sourcePost = post.index,
            )
        }

        private fun finalizeCurrent() {
            val chapter = current ?: return
            current = null
            if (!chapter.isEmpty()) finished += chapter
        }

        fun finish(): List<ChapterBuilder> {
            finalizeCurrent()
            return finished
        }
    }

    private fun planTitles(chapters: List<ChapterBuilder>): Map<ChapterBuilder, String> {
        val cleaned = chapters.associateWith { ChapterHeading.clean(it.rawTitle) }
        val duplicateTitles = cleaned.values.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
        val partByTitle = mutableMapOf<String, MutableSet<String?>>()
        cleaned.values.forEach { title ->
            partByTitle.getOrPut(title) { mutableSetOf() }
        }
        chapters.forEach { chapter ->
            partByTitle.getValue(cleaned.getValue(chapter)).add(chapter.partName)
        }
        val result = HashMap<ChapterBuilder, String>()
        val firstPartByOrdinal = mutableMapOf<Int, String?>()
        for ((chapter, title) in cleaned) {
            val part = chapter.partName
            val duplicateTitleAcrossParts = title in duplicateTitles &&
                partByTitle[title]?.size?.let { it > 1 } == true
            val ordinal = ChapterHeading.chapterOrdinal(title)
            val repeatedOrdinalAcrossParts = ordinal != null && !part.isNullOrBlank() &&
                firstPartByOrdinal.containsKey(ordinal) && firstPartByOrdinal[ordinal] != part
            val needsPartPrefix = (duplicateTitleAcrossParts || repeatedOrdinalAcrossParts) &&
                !part.isNullOrBlank() &&
                !title.contains(part, ignoreCase = true)
            if (ordinal != null && !firstPartByOrdinal.containsKey(ordinal)) {
                firstPartByOrdinal[ordinal] = part
            }
            result[chapter] = if (needsPartPrefix) "$part · $title" else title
        }
        return result
    }

    private fun buildWarnings(chapters: List<ChapterBuilder>, titles: Map<ChapterBuilder, String>): List<String> {
        val warnings = mutableListOf<String>()
        val byPart = chapters.groupBy { it.partName.orEmpty() }
        for ((part, list) in byPart) {
            val numbers = list.mapNotNull { ChapterHeading.chapterOrdinal(it.rawTitle) }
            if (numbers.isEmpty()) continue
            val label = part.ifBlank { "正文" }
            val duplicates = numbers.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.sorted()
            if (duplicates.isNotEmpty()) {
                warnings += "$label 存在重复章节号：${duplicates.joinToString(", ")}（按文件顺序保留）"
            }
            val missing = (numbers.min()..numbers.max()).filter { it !in numbers }
            if (missing.isNotEmpty()) {
                warnings += "$label 缺少第 ${missing.joinToString(", ")} 章（文件中不存在，未补写）"
            }
        }
        return warnings
    }

    private fun extractPrintable(doc: Document): List<RawPost> {
        val baseUrl = extractChapterSourceUrl(doc)
        val body = doc.body() ?: return emptyList()
        val nodes = body.childNodes().toList()
        val headerIndices = nodes.indices.filter { index ->
            val node = nodes[index]
            node is Element && node.normalName() == "b" && headerLabel(node.text()) == "作者"
        }
        if (headerIndices.isNotEmpty()) {
            val posts = mutableListOf<RawPost>()
            headerIndices.forEachIndexed { order, start ->
                val end = headerIndices.getOrNull(order + 1) ?: nodes.size
                val container = Element("div")
                for (index in start until end) container.appendChild(nodes[index].clone())
                parsePrintableContainer(container, posts.size + 1, postId = null, floor = null, baseUrl = baseUrl)
                    ?.let { posts += it }
            }
            return posts
        }
        val headers = body.select("b").filter { headerLabel(it.text()) == "作者" }
        val posts = mutableListOf<RawPost>()
        headers.forEachIndexed { order, header ->
            val container = header.parents().firstOrNull { parent ->
                val innerHeaders = parent.select("b").count { headerLabel(it.text()) == "作者" }
                innerHeaders == 1 && parent !== body
            } ?: header.parent() ?: return@forEachIndexed
            parsePrintableContainer(container.clone(), posts.size + 1, postId = null, floor = null, baseUrl = baseUrl)
                ?.let { posts += it }
        }
        return posts
    }

    private fun parsePrintableContainer(
        container: Element,
        index: Int,
        postId: String?,
        floor: String?,
        baseUrl: String? = null,
    ): RawPost? {
        var author = ""
        var time = ""
        var title = ""
        val nodes = container.childNodes().toList()
        var cursor = 0
        var contentStart = nodes.size
        while (cursor < nodes.size) {
            val node = nodes[cursor]
            when {
                node is Element && node.normalName() == "b" -> {
                    val label = headerLabel(node.text())
                    if (label == "作者" || label == "时间" || label == "标题") {
                        val (value, next) = headerValue(nodes, cursor + 1)
                        when (label) {
                            "作者" -> author = value
                            "时间" -> time = value
                            "标题" -> title = value
                        }
                        cursor = next
                    } else {
                        contentStart = cursor
                        break
                    }
                }
                node is Element && node.normalName() == "i" && node.hasClass("pstatus") -> cursor++
                node is Element && node.normalName() == "br" -> cursor++
                node is TextNode && isBlank(node.text()) -> cursor++
                node is com.fleeksoft.ksoup.nodes.Comment -> cursor++
                else -> {
                    contentStart = cursor
                    break
                }
            }
        }
        if (contentStart >= nodes.size) return null
        val contentRoot = Element("div")
        for (i in contentStart until nodes.size) contentRoot.appendChild(nodes[i].clone())
        trimTrailingRules(contentRoot)

        val hasQuote = removeForumQuotes(contentRoot)
        stripBoilerplate(contentRoot)
        removePostNoise(contentRoot)
        val parsed = parseContentElement(contentRoot, baseUrl = baseUrl)
        if (parsed.paragraphs.isEmpty() && author.isBlank()) return null
        return RawPost(
            index = index,
            postId = postId,
            floor = floor,
            author = cleanInline(author),
            time = cleanInline(time),
            title = cleanInline(title),
            content = parsed,
            hasQuote = hasQuote,
            isPrimaryAuthor = false,
        )
    }

    private fun headerValue(nodes: List<Node>, from: Int): Pair<String, Int> {
        val text = StringBuilder()
        var i = from
        while (i < nodes.size) {
            val node = nodes[i]
            if (node is TextNode) {
                text.append(node.text())
                i++
                continue
            }
            if (node is Element) {
                val tag = node.normalName()
                if (tag == "br" || tag == "b" || (tag == "i" && node.hasClass("pstatus"))) break
                if (tag in setOf("a", "span", "font", "em", "strong")) {
                    text.append(node.text())
                    i++
                    continue
                }
            }
            break
        }
        return cleanInline(text.toString()) to i
    }

    private fun trimTrailingRules(root: Element) {
        while (true) {
            val meaningful = root.childNodes().lastOrNull { node ->
                when (node) {
                    is TextNode -> !isBlank(node.text())
                    is com.fleeksoft.ksoup.nodes.Comment -> false
                    else -> true
                }
            } ?: return
            if (meaningful is Element && meaningful.normalName() == "hr") {
                meaningful.remove()
                continue
            }
            return
        }
    }

    private fun extractDiscuzThread(doc: Document): List<RawPost> {
        val baseUrl = extractChapterSourceUrl(doc)
        val body = doc.body() ?: return emptyList()
        val contentElements = body.select("[id^=postmessage_]")
            .filter { Regex("""postmessage_\d+""").matches(it.id()) }
            .filter { element -> element.parents().none { it.id().startsWith("postmessage_") } }
        val posts = mutableListOf<RawPost>()
        val seenPostIds = mutableSetOf<String>()
        for (contentEl in contentElements) {
            val postId = contentEl.id().substringAfter("postmessage_")
            if (!seenPostIds.add(postId)) continue
            val container = contentEl.parents().firstOrNull { parent ->
                Regex("""post_\d+""").matches(parent.id()) || parent.hasClass("plc") ||
                    Regex("""pid\d+""").matches(parent.id())
            } ?: contentEl.parents().firstOrNull { it.hasClass("pcb") }
                ?: contentEl.parent() ?: contentEl
            val author = threadAuthor(container)
            val floor = threadFloor(container)
            val contentRoot = contentEl.clone()
            val hasQuote = removeForumQuotes(contentRoot)
            stripBoilerplate(contentRoot)
            removePostNoise(contentRoot)
            val parsed = parseContentElement(contentRoot, baseUrl = baseUrl)
            if (parsed.paragraphs.isEmpty() && author.isBlank()) continue
            posts += RawPost(
                index = posts.size + 1,
                postId = postId,
                floor = floor,
                author = author,
                time = threadTime(container),
                title = "",
                content = parsed,
                hasQuote = hasQuote,
                isPrimaryAuthor = false,
            )
        }
        if (posts.isEmpty()) {
            val blocks = body.select("div[id^=post_]").filter {
                Regex("""post_\d+""").matches(it.id()) && it.selectFirst(".t_f") != null
            }
            blocks.forEach { block ->
                val contentEl = block.selectFirst(".t_f") ?: return@forEach
                val postId = block.id().removePrefix("post_")
                val contentRoot = contentEl.clone()
                val hasQuote = removeForumQuotes(contentRoot)
                removePostNoise(contentRoot)
                val parsed = parseContentElement(contentRoot, baseUrl = baseUrl)
                posts += RawPost(
                    index = posts.size + 1,
                    postId = postId,
                    floor = threadFloor(block),
                    author = threadAuthor(block),
                    time = threadTime(block),
                    title = "",
                    content = parsed,
                    hasQuote = hasQuote,
                    isPrimaryAuthor = false,
                )
            }
        }
        return posts
    }

    private fun threadAuthor(container: Element): String {
        val selectors = listOf(
            ".authi a.xw1", ".authi .xw1", ".favatar .xw1", ".pi .xw1", "a.xw1",
            ".userinfo .xw1", ".userinfo a", ".author a", ".author .username", ".username", ".author",
        )
        for (selector in selectors) {
            val value = container.selectFirst(selector)?.text()?.let(::cleanInline).orEmpty()
            if (value.isNotBlank()) return value
        }
        return ""
    }

    private fun threadTime(container: Element): String =
        container.selectFirst("em[id^=authorposton], .authi em, .pi em, .username em")
            ?.text()?.let(::cleanInline).orEmpty()

    private fun threadFloor(container: Element): String? {
        val candidates = listOfNotNull(
            container.selectFirst(".pi strong a")?.text(),
            container.selectFirst(".pi strong")?.text(),
            container.selectFirst("em[id^=authorposton]")?.text(),
            container.selectFirst(".authi em")?.text(),
            container.selectFirst(".floor")?.text(),
        ).map { cleanInline(it) }.filter { it.isNotBlank() }
        for (text in candidates) {
            floorLabel(text)?.let { return it }
        }
        return null
    }

    private fun floorLabel(text: String): String? {
        val trimmed = text.trim()
        if (trimmed == "楼主" || trimmed.equals("OP", ignoreCase = true)) return trimmed
        Regex("""^(\d{1,6})\s*#""").find(trimmed)?.let { return "${it.groupValues[1]}#" }
        Regex("""^#\s*(\d{1,6})\b""").find(trimmed)?.let { return "${it.groupValues[1]}#" }
        Regex("""^(\d{1,6})\s*楼""").find(trimmed)?.let { return "${it.groupValues[1]}楼" }
        Regex("""(\d{1,6})\s*#""").find(trimmed)?.let { return "${it.groupValues[1]}#" }
        return null
    }

    private fun extractPhpBb(doc: Document): List<RawPost> {
        val baseUrl = extractChapterSourceUrl(doc)
        val body = doc.body() ?: return emptyList()
        val posts = mutableListOf<RawPost>()
        for (post in body.select("div.post, article.post")) {
            val contentEl = post.selectFirst(".content, .postbody .content, .postbody") ?: continue
            val author = post.selectFirst(".author strong, .author .username, .username, .author")
                ?.text()?.let(::cleanInline).orEmpty()
            val postId = post.id().takeIf { it.isNotBlank() }?.removePrefix("p")
                ?: post.selectFirst("a[href*=#p]")?.attr("href")?.substringAfterLast("#p")?.takeIf { it.isNotBlank() }
            val contentRoot = contentEl.clone()
            val hasQuote = removeForumQuotes(contentRoot)
            stripBoilerplate(contentRoot)
            removePostNoise(contentRoot)
            val parsed = parseContentElement(contentRoot, baseUrl = baseUrl)
            if (parsed.paragraphs.isEmpty() && author.isBlank()) continue
            posts += RawPost(
                index = posts.size + 1,
                postId = postId,
                floor = null,
                author = author,
                time = post.selectFirst(".author .datetime, time")?.text()?.let(::cleanInline).orEmpty(),
                title = "",
                content = parsed,
                hasQuote = hasQuote,
                isPrimaryAuthor = false,
            )
        }
        return posts
    }

    private fun headerLabel(text: String): String =
        cleanInline(text).trimEnd(':', '：').trim()

    private fun cleanInline(raw: String): String =
        raw.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    private fun isBlank(text: String): Boolean =
        text.all { it == ' ' || it == '\t' || it == '\r' || it == '\n' || it == '\u00A0' || it == '\u3000' }

    private fun removeForumQuotes(root: Element): Boolean {
        val selectors = listOf(
            "div.quote", "blockquote.quote", "blockquote[cite]",
            ".bbCodeBlock--quote", ".quote-container", ".phpbb_quote",
        )
        val matched = mutableListOf<Element>()
        selectors.forEach { selector -> root.select(selector).forEach { matched.add(it) } }
        root.select("blockquote").forEach { quote ->
            if (quote.parents().any { it in matched }) return@forEach
            val text = quote.text().replace('\u00A0', ' ').trim()
            val looksLikeForumQuote = Regex(
                """^\s*\S.{0,40}?\s*发表于\s*\d{4}-\d{1,2}-\d{1,2}""",
            ).containsMatchIn(text) || text.contains("发表于", ignoreCase = false) && text.length < 600 &&
                Regex("""\d{4}-\d{1,2}-\d{1,2}""").containsMatchIn(text)
            if (looksLikeForumQuote) matched.add(quote)
        }
        // 只移除最外层命中节点，避免子 blockquote 被重复处理。
        val outer = matched.filter { element -> element.parents().none { it in matched } }
        outer.forEach { it.remove() }
        return outer.isNotEmpty()
    }

    private fun removePostNoise(root: Element) {
        root.select(
            """
            .pstatus, .jammer, .sign, .pob, .postactions, .attach_noperm, .aimg_tip, .mct,
            .xi1, .xi2, .tip, .tip_4, .tip_horn, .ratelink, .share, .postsource, .modact,
            [id^=aimg_], .pcb .plc, .ad, .ads, .advert, .advertisement, .pagination, .pages
            """.trimIndent(),
        ).remove()
    }

    private fun forumDocumentTitle(doc: Document): String {
        val siteName = doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim().orEmpty()
        val candidates = listOfNotNull(
            doc.selectFirst("#thread_subject")?.text()?.let(::cleanInline)?.takeIf { it.isNotBlank() },
            doc.selectFirst("meta[property=og:title]")?.attr("content")?.let(::cleanInline)?.takeIf { it.isNotBlank() },
            doc.title().let(::cleanInline).takeIf { it.isNotBlank() },
        )
        for (raw in candidates) {
            var value = raw
            Regex("""(?i)\s*-\s*Powered by\s+(?:Discuz|phpBB)!?.*$""").find(value)?.let {
                value = value.substring(0, it.range.first)
            }
            if (siteName.isNotBlank() && value.endsWith(" - $siteName")) {
                value = value.removeSuffix(" - $siteName")
            }
            value = value.replace(Regex("""\s+-\s+[^-]{1,20}(?:论坛|版|社区|居)$"""), "").trim()
            if (value.isNotBlank()) return value
        }
        return ""
    }
}
