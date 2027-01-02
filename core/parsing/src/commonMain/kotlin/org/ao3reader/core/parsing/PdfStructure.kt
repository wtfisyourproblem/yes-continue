package org.ao3reader.core.parsing

import org.ao3reader.core.model.*
import kotlin.math.abs

internal object PdfStructure {
    private val ao3Heading = Regex("""Chapter \d+(?:[:. ].*)?""")
    private val heading = Regex("""(?i)^(?:第[零〇一二两三四五六七八九十百千0-9]+[章节卷部回篇]|番外|序章|尾声|楔子|后记|(?:chapter|part)\s+(?:[0-9]+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten)|epilogue|prologue)(?:$|[ :：.、·—-].{0,60})$""")
    private val label = Regex("""^(?:题目|标题|作品名|书名)[:：]\s*(.+)""")
    private val credit = Regex("""(?i)^(?:作者\s*[:：]|by\s+|written by\s+|author\s*:)\s*(.{1,80})$""")
    private val dialogue = Regex("""^[\p{L}]{1,10}[:：].+""")
    private val separator = Regex("""^[-*~—=_＊·•◆◇]{3,}$""")
    private val pageNo = Regex("""(?i)^(?:page\s*|第|[-—]\s*)?\d+(?:\s*(?:of|/)\s*\d+|页|\s*[-—])?$""")

    fun parse(name: String, lines: List<PdfLine>, outlines: Set<String>, metadata: String?, documentLanguage: String? = null): ParsedBook {
        require(lines.isNotEmpty()) { "PDF 中没有可提取的正文。" }
        val intro = lines.asSequence().filter { it.jpeg == null }.take(80).toList()
        require(intro.isNotEmpty()) { "PDF 中没有可提取的正文。" }
        val ao3 = intro.any { it.text.contains("Posted originally on the Archive of Our Own") } &&
            intro.any { it.text.contains("archiveofourown.org/works/") }
        val forum = intro.any { it.text.contains("发表于") && "楼层" in it.text }
        val platform = intro.any { it.text.startsWith("作品集：") } && intro.any { "发布" in it.text }
        val body = removeMargins(lines)
        require(body.isNotEmpty()) { "PDF 中没有可提取的正文。" }
        val front = body.takeWhile { it.page <= 2 }
        val anchor = body.filter { it.text.length >= 14 }.ifEmpty { body }
            .groupBy { (it.x / 12).toInt() }.values.maxByOrNull { group -> group.sumOf { it.text.length } }
            ?: error("Empty PDF")
        val left = anchor.map { it.x }.median()
        val em = anchor.map { it.size }.median()
        val right = anchor.map { it.right }.sorted().let { it[it.lastIndex * 95 / 100] }
        val column = body.filter { it.x >= left - 2 * em && it.x < right + em }
        val title = when {
            ao3 -> intro.first().text
            platform -> column.firstOrNull { it.size > em * 1.3 && it.text.length < 120 }?.text
            else -> intro.firstNotNullOfOrNull { label.matchEntire(it.text)?.groupValues?.get(1) }
        } ?: metadata?.takeUnless { it.isBlank() || it.startsWith("Microsoft Word") || "Discuz!" in it || it=="Untitled" }
            ?: name.substringBeforeLast('.')
        val author = intro.takeWhile { it.page <= (if (ao3) 2 else 1) }.firstNotNullOfOrNull { credit.matchEntire(it.text)?.groupValues?.get(1) }
            ?: if (platform) intro.zipWithNext().firstOrNull { (a,b) ->
                a.x > right && a.text.length < 32 && "关注" in b.text
            }?.first?.text else null
        val base = ParsedBook(title, author ?: "Unknown creator", sourceName = name, chapters = emptyList())
        val book = if (ao3) ao3Book(base, body) else base
        val selected = when {
            ao3 -> {
                val first = body.indexOfFirst { it.text.matches(ao3Heading) }
                val start = if (first >= 0) first else {
                    val byline = front.indexOfFirst { it.page == 2 && credit.matches(it.text) }
                    if (byline >= 0 && front.drop(byline + 1).none { it.text in setOf("Summary", "Notes") })
                        byline + 1 else body.indexOfFirst { it.page >= 3 }
                }
                require(start >= 0) { "无法定位 PDF 正文起始位置。" }
                body.drop(start).takeWhile { !it.text.startsWith("Please drop by the Archive and comment") }
            }
            forum -> forumPosts(column, em, title)
            platform -> {
                val series = intro.first { it.text.startsWith("作品集：") }.text.substringAfter('：')
                val start = column.indexOfFirst { it.text.endsWith("发布") && it.text.any(Char::isDigit) }
                require(start >= 0) { "无法定位 PDF 正文起始位置。" }
                column.drop(start + 1).dropWhile { title.endsWith(it.text) }
                    .takeWhile { !it.text.startsWith("上一篇") && !it.text.startsWith("下一篇") && it.text != "评论" }
                    .dropLastWhile { it.text == series }
            }
            else -> body.dropWhile { it.text == title || credit.matches(it.text) }
        }
        val chapters = mutableListOf<ParsedChapter>()
        var current = title
        val section = mutableListOf<PdfLine>()
        fun flush() {
            if (section.isEmpty()) return
            val end = if (ao3) section.indexOfFirst { it.text == "Chapter End Notes" || it.text == "End Notes" } else -1
            val tail = if (end >= 0) section.drop(end + 1) else emptyList()
            var story = if (end >= 0) section.take(end) else section.toList()
            var notes = if (ao3 && chapters.isEmpty()) front.dropWhile { it.text != "Notes" }.drop(1)
                .takeWhile { !ao3Heading.matches(it.text) } else emptyList()
            var summary = ""
            if (ao3 && story.firstOrNull()?.text == "Chapter Summary") {
                val boundary = story.indexOfFirst { it.text == "Chapter Notes" || it.x > story.first().x + em * 1.5 }
                if (boundary > 1) {
                    summary = story.subList(1, boundary).joinToString(" ") { it.text }
                    story = story.drop(boundary)
                }
            }
            if (ao3 && story.firstOrNull()?.text in setOf("Chapter Notes", "Notes")) {
                val stop = story.indexOfFirst { it.text.startsWith("See the end of the chapter") }
                if (stop >= 0) {
                    notes = notes + story.subList(1, stop)
                    story = story.drop(stop + 1)
                } else {
                    val boundary = story.indexOfFirst { it.x > story.first().x + em * 1.5 }
                    if (boundary > 1) {
                        notes = notes + story.subList(1, boundary)
                        story = story.drop(boundary)
                    }
                }
            }
            if (story.all { it.jpeg != null } && chapters.isEmpty()) return
            require(story.isNotEmpty()) { "PDF 中没有可提取的正文。" }
            val blocks = paragraphs(story, right, left, em)
            chapters += ParsedChapter(chapters.size, current, blocks.map { it.first },
                notes = paragraphs(notes, right, left, em, allowImages = false).joinToString("\n\n") { it.first },
                endNotes = paragraphs(tail, right, left, em, allowImages = false).joinToString("\n\n") { it.first },
                formatting = blocks.map { it.second }, chapterSummary = summary,
                images = story.filter { it.jpeg != null }.mapIndexed { index, line ->
                    ParsedImage(index, "", bytes = line.jpeg, ext = line.imageExt)
                })
            section.clear()
        }
        for (line in selected) {
            val t = line.text
            val isTitle = if (ao3) ao3Heading.matches(t) else line.sectionTitle || heading.matches(t) ||
                (t in outlines && t.length <= 120 && t != title) ||
                (!ao3 && line.size > em * 1.35 && t.length < 48 && abs(line.x + line.right - 1000) < 100)
            if (isTitle) {
                flush()
                current = t
            } else section += line
        }
        flush()
        val text = chapters.flatMap { it.paragraphs }
        require(text.sumOf { t -> t.count(Char::isLetterOrDigit) } >= 12) { "PDF 中没有可提取的正文。" }
        if (ao3 && book.publishedChapters != null) require(book.publishedChapters == chapters.size) { "AO3 PDF 章节数与元信息不一致。" }
        val language = ImportLanguage.resolve(book.language.ifBlank { documentLanguage.orEmpty() }, chapters)
        return book.copy(language = language, chapters = chapters, wordCount = book.wordCount.takeIf { it > 0 }
            ?: text.sumOf { WordCounter.count(it) })
    }

    private fun List<Float>.median() = sorted()[size / 2]

    private fun removeMargins(lines: List<PdfLine>): List<PdfLine> {
        val pages = lines.groupBy { it.page }
        if (pages.size < 3) return lines
        val digit = Regex("\\d+")
        fun key(l: PdfLine) = digit.replace(l.text, "#")
        val edges = pages.values.flatMap { listOf(it.first(), it.last()) }
        val repeats = edges.filter { it.jpeg == null && it.text.length < 100 && it.text.last() !in "。！？！”" && !heading.matches(it.text) && !separator.matches(it.text) }
            .groupBy(::key).filterValues { group -> group.distinctBy { it.page }.size >= maxOf(3, (pages.size * .4).toInt()) }.keys
        val remove = edges.filter { key(it) in repeats || pageNo.matches(it.text) }.toSet()
        return lines.filterNot { it in remove }
    }

    private fun forumPosts(column: List<PdfLine>, em: Float, title: String): List<PdfLine> {
        val headers = column.indices.filter { "发表于" in column[it].text && "楼层" in column[it].text }
        val story = mutableListOf<PdfLine>()
        headers.forEachIndexed { n, index ->
            val rawPost = column.subList(index + 1, headers.getOrNull(n + 1) ?: column.size)
            val post = rawPost.takeWhile { it.text != "举报" && !it.text.startsWith("收藏 ") }
                .filter { it.size >= em * .91 && !it.text.startsWith("本帖") && it.text != "#" }
            if (n == 0) {
                val start = post.take(15).indexOfFirst { it.text == title }
                story += post.drop(start + 1)
            } else {
                val explicit = post.indexOfFirst { heading.matches(it.text) }
                val script = post.count { dialogue.matches(it.text) } >= 6
                val long = post.count { it.text.length >= 25 } >= 6
                if (explicit >= 0) story += post.drop(explicit)
                else if ((script || long) && rawPost.none { "发表于" in it.text || it.text.startsWith("引用") }) {
                    val continuation = post.dropWhile { it.text.startsWith("TO：", true) }
                    if (script && continuation.first().text.length < 30 && !dialogue.matches(continuation.first().text)) {
                        // Keep the original short title of a dialogue extra separate from the previous chapter.
                        story += continuation.first().copy(sectionTitle = true)
                        story += continuation.drop(1)
                    } else story += continuation
                }
            }
        }
        return story
    }

    private fun ao3Book(base: ParsedBook, rows: List<PdfLine>): ParsedBook {
        val header = rows.takeWhile { it.page == 1 }.joinToString(" ") { it.text }
        fun field(key: String) = Regex("""(?:^| )$key:\s*(.+?)(?= (?:Archive Warning[s]?|Category|Categories|Fandoms?|Relationships?|Characters?|Additional Tags|Language|Stats|Published|Updated|Completed|Words|Chapters):|$)""")
            .find(header)?.groupValues?.get(1)?.trim().orEmpty()
        fun tags(key: String) = field(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val counts = field("Chapters").split('/')
        val published = counts.first().toIntOrNull()
        val total = counts.getOrNull(1)?.toIntOrNull()
        val summary = rows.filter { it.page == 2 }.dropWhile { it.text != "Summary" }.drop(1)
            .takeWhile { it.text != "Notes" && !heading.matches(it.text) }.joinToString("\n") { it.text }
        return base.copy(rating = field("Rating"), warnings = tags("Archive Warnings?"),
            category = field("Categor(?:y|ies)"), fandoms = tags("Fandoms?"), relationships = tags("Relationships?"),
            characters = tags("Characters?"), additionalTags = tags("Additional Tags"), language = field("Language"),
            wordCount = field("Words").replace(",", "").toIntOrNull() ?: 0, summary = summary,
            publishedChapters = published, chapterCount = total,
            publishedAt = field("Published").ifBlank { null }, updatedAt = field("Updated").ifBlank { null },
            completion = when {
                published == null -> WorkCompletion.UNKNOWN
                published == total -> WorkCompletion.COMPLETE
                else -> WorkCompletion.IN_PROGRESS
            })
    }

    private fun paragraphs(
        rows: List<PdfLine>,
        right: Float,
        left: Float,
        em: Float,
        allowImages: Boolean = true,
    ): List<Pair<String, ParagraphFormat>> {
        val result = mutableListOf<Pair<String, ParagraphFormat>>()
        val text = StringBuilder()
        val runs = mutableListOf<InlineFormat>()
        val links = mutableListOf<LinkFormat>()
        fun finish() {
            if (text.isEmpty()) return
            result += text.toString() to ParagraphFormat(runs = runs.toList(), links = links.toList())
            text.clear()
            runs.clear()
            links.clear()
        }
        val spellings = if (rows.any { it.text.endsWith('-') }) {
            val words = Regex("[A-Za-z]{3,}(?:-[A-Za-z]+)*")
            rows.flatMap { row -> words.findAll(row.text).map { it.value.lowercase() } }.toHashSet()
        } else emptySet()
        var previous: PdfLine? = null
        for (line in rows) {
            if (line.jpeg != null) {
                finish()
                if (allowImages) result += line.text to ParagraphFormat()
                previous = null
                continue
            }
            val prev = previous
            if (prev != null) {
                val nearEdge = prev.right >= right - 3.5f * em
                val wrap = if (prev.page != line.page) nearEdge && prev.text.last() !in "。！？！”"
                    else line.y - prev.y < em * 1.95 && (nearEdge || prev.text.last() !in "。！？！”?.")
                if (!wrap || line.x > left + em * 1.4 && prev.x < left + em ||
                    separator.matches(line.text) || separator.matches(prev.text)) finish()
            }
            if (text.isNotEmpty()) {
                val brokenWord = if (text.last() == '-' && line.text.first().isLowerCase()) {
                    val prefix = prev?.text.orEmpty().dropLast(1).takeLastWhile(Char::isLetter).lowercase()
                    val suffix = line.text.takeWhile(Char::isLetter).lowercase()
                    prefix.isNotEmpty() && prefix + suffix in spellings && "$prefix-$suffix" !in spellings
                } else false
                if (text.last() == '\u00ad' || brokenWord) {
                    text.deleteAt(text.lastIndex)
                    if (runs.lastOrNull()?.end == text.length + 1) {
                        val last = runs.removeAt(runs.lastIndex)
                        if (last.start < text.length) runs += last.copy(end = text.length)
                    }
                    if (links.lastOrNull()?.end == text.length + 1) {
                        val last = links.removeAt(links.lastIndex)
                        if (last.start < text.length) links += last.copy(end = text.length)
                    }
                }
                else if (text.last() != '-' && text.last().code < 0x3000 && line.text.first().code < 0x3000) text.append(' ')
            }
            val offset = text.length
            runs += line.styles.map { it.copy(start = it.start + offset, end = it.end + offset) }
            links += line.links.map { it.copy(start = it.start + offset, end = it.end + offset) }
            text.append(line.text)
            previous = line
        }
        finish()
        return result
    }
}
