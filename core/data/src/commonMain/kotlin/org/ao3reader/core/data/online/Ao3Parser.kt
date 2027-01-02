package org.ao3reader.core.data.online

import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ParsedImage
import org.ao3reader.core.model.ParsedPagination
import org.ao3reader.core.model.SubscriptionEntry
import org.ao3reader.core.model.SubscriptionPage
import org.ao3reader.core.model.SubscriptionPageState
import org.ao3reader.core.model.clipNoteLinks
import org.ao3reader.core.parsing.HtmlText
import org.ao3reader.core.parsing.TagSanitizer
import org.ao3reader.core.parsing.ao3TitleWithoutNumericIndexPrefix
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import org.ao3reader.core.data.platform.CalendarDate

private val ENGLISH_MONTHS = mapOf(
    "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
    "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
)

internal fun normalizeUpdated(raw: String): String {
    val value = raw.trim()
    if (value.isBlank()) return ""
    if (value.length >= 10 && value[4] == '-' && value[7] == '-') return value.substring(0, 10)
    val parts = value.split(Regex("\\s+"))
    if (parts.size == 3) {
        val day = parts[0].toIntOrNull()
        val month = ENGLISH_MONTHS[parts[1].lowercase().take(3)]
        val year = parts[2].toIntOrNull()
        if (day != null && month != null && year != null) {
            return runCatching { CalendarDate.of(year, month, day).toString() }.getOrNull() ?: value
        }
    }
    return value
}

data class Ao3ChapterOutline(
    val index: Int,
    val remoteChapterId: String?,
    val title: String,
)

/** 只去掉与目录位置一致的一层序号，保留小数、纯序号和标题内部的句点。 */
internal fun String.withoutAo3IndexPrefix(index: Int): String {
    return ao3TitleWithoutNumericIndexPrefix(this, index)
}

data class ParsedSearchPage(
    val works: List<OnlineWork>,
    val incompleteIds: List<String>,
    val pagination: ParsedPagination,
) {
    val maxPage: Int get() = pagination.maxPage ?: pagination.currentPage
    val hasNext: Boolean get() = pagination.hasNext
    val isValidSearchPage: Boolean get() = pagination.isValidSearchPage
}

/** 远端快照残缺时保留本地数据。 */
class Ao3IncompleteSnapshotException(message: String) : Exception(message)

class Ao3ParserException(message: String) : Exception(message)

class Ao3ChapterRemovedException(message: String) : Exception(message)

data class Ao3ChapterCounts(
    val published: Int? = null,
    val total: Int? = null,
) {
    companion object {
        private val PATTERN = Regex("(\\d+)\\s*/\\s*(\\d+|\\?)")

        fun parse(text: String): Ao3ChapterCounts {
            val groups = PATTERN.find(text)?.groupValues ?: return Ao3ChapterCounts()
            return Ao3ChapterCounts(
                published = groups.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 },
                total = groups.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 },
            )
        }
    }
}

fun isAo3ChapterIndexComplete(published: Int?, parsedCount: Int): Boolean =
    parsedCount > 0 && (published == null || published <= 1 || parsedCount >= published)

data class Ao3WorkOutline(
    val summary: OnlineWork,
    val chapters: List<Ao3ChapterOutline>,
    val firstChapter: ParsedChapter? = null,
    val publishedChapters: Int? = null,
    /** 概要里 "x/y" 的 y（计划总章数），仅用于展示；未知时为 null。 */
    val totalChapters: Int? = null,
    val indexIncomplete: Boolean = false,
)

data class Ao3WorkBundle(
    val summary: OnlineWork,
    val chapters: List<Ao3ChapterOutline>,
    val publishedChapters: Int? = null,
    val totalChapters: Int? = null,
    /** 索引少于已发布数；入库时需回退到完整抓取。 */
    val indexIncomplete: Boolean = false,
) {
    fun toOutline(): Ao3WorkOutline = Ao3WorkOutline(
        summary = summary,
        chapters = chapters,
        publishedChapters = publishedChapters,
        totalChapters = totalChapters,
        indexIncomplete = indexIncomplete,
    )
}

object Ao3Parser {
    private val BASE: String get() = SiteEndpoint.origin

    fun isLoginPage(document: Document): Boolean {
        val hasUserForm = document.selectFirst("form#new_user") != null
        val hasPassword = document.selectFirst("input[name=user\\[password\\]]") != null
        if (hasUserForm && hasPassword) return true

        val path = runCatching { io.ktor.http.Url(document.location().orEmpty()).encodedPath }.getOrNull().orEmpty()
        if (path.trimEnd('/') != "/users/login") return false
        return document.selectFirst("#workskin, dl.work.meta.group, #chapters") == null
    }

    fun parseWorkSummary(document: Document, remoteId: String): OnlineWork {
        val meta = document.selectFirst("dl.work.meta.group")
        fun tags(field: String): List<String> =
            meta?.select("dd.$field.tags a.tag, dd.$field a.tag")
                ?.map { it.text().trim() }
                ?.filter(String::isNotBlank)
                .orEmpty()

        val title = document.selectFirst("#workskin h2.title")
            ?.text()?.trim()
            ?: document.selectFirst("h2.title")?.text()?.trim().orEmpty()
        val author = document.selectFirst("#workskin h3.byline a[rel=author]")
            ?.text()?.trim()
            ?: document.selectFirst("h3.byline a[rel=author]")?.text()?.trim().orEmpty()
        val workPreface = document.selectFirst("#workskin > .preface.group")
            ?: document.selectFirst("#workskin > .preface")
            ?: document.select(".preface:not(.chapter)")
                .firstOrNull { it.parents().none { parent -> parent.id().equals("chapters", ignoreCase = true) } }
        val summaryLinked = workPreface?.selectFirst(".summary blockquote.userstuff, .summary blockquote")
            ?.let { HtmlText.withBreaksAndLinks(it, resolveHref = hrefResolver(document)) }
        val summary = summaryLinked?.text.orEmpty()
        val stats = meta?.selectFirst("dd.stats dl.stats")
        fun stat(className: String): String = stats?.selectFirst("dd.$className")?.text()?.trim().orEmpty()
        val chaptersText = stat("chapters")
        val published = stat("published")
        // 与 Published 相同的取值方式；Updated 缺失时回退到 Published（未修订即同日）。
        val rawUpdated = stat("updated").ifBlank { stat("status") }
        val updated = normalizeUpdated(
            rawUpdated.ifBlank { published },
        )
        val words = stat("words").replace(",", "").ifBlank { null }?.toIntOrNull()
        return OnlineWork(
            remoteId = remoteId,
            title = title,
            author = author.ifBlank { "Unknown creator" },
            summary = summary,
            summaryLinks = summaryLinked?.links.orEmpty(),
            published = published,
            updated = updated,
            updatedKnown = rawUpdated.isNotBlank(),
            words = words ?: 0,
            wordsKnown = words != null,
            chapters = chaptersText,
            language = meta?.selectFirst("dd.language")?.text()?.trim().orEmpty(),
            rating = tags("rating").firstOrNull().orEmpty(),
            category = tags("category").joinToString(", "),
            warnings = TagSanitizer.cleanWarnings(tags("warning")),
            fandoms = tags("fandom"),
            relationships = tags("relationship"),
            characters = tags("character"),
            additionalTags = tags("freeform"),
            url = "$BASE/works/$remoteId",
            kudos = stat("kudos").replace(",", "").toIntOrNull(),
            comments = stat("comments").replace(",", "").toIntOrNull(),
            bookmarks = stat("bookmarks").replace(",", "").toIntOrNull(),
            hits = stat("hits").replace(",", "").toIntOrNull(),
        )
    }

    private fun parseChapter(chapter: Element, index: Int): ParsedChapter? {
        val alignmentContext = HtmlText.alignmentContext(chapter)
        val titleElement = chapter.selectFirst("h3.title") ?: chapter.selectFirst("h2.title")
        val title = titleElement?.text()?.trim()
            ?: "Chapter ${index + 1}"
        val notesRoot = chapter.selectFirst(".chapter.preface .notes:not(.end), .notes.module:not(.end)")
        val endNotesRoot = chapter.selectFirst(".notes.end, .end.notes, .notes.module.end")
        val noteHref = hrefResolver(chapter)
        // 章节摘要严格限定在当前章节容器内取，避免把作品简介当成首章摘要。
        val summaryRoot = chapter.selectFirst(
            ".chapter.preface .summary blockquote.userstuff, .chapter.preface .summary blockquote, " +
                ".preface .summary blockquote.userstuff, .preface .summary blockquote",
        )
        val summaryImages = mutableListOf<HtmlText.ImageRef>()
        val notesImages = mutableListOf<HtmlText.ImageRef>()
        val endNotesImages = mutableListOf<HtmlText.ImageRef>()
        val sectionAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val notesBlock = notesRoot?.selectFirst("blockquote.userstuff, blockquote")
        val endNoteBlock = endNotesRoot?.selectFirst("blockquote.userstuff, blockquote")
        val summarySection = summaryRoot?.let {
            parseRichSection(it, alignmentContext, noteHref, ::absolutizeImageUrl, summaryImages, sectionAudios)
        }
        val notesSection = notesBlock?.let {
            parseRichSection(it, alignmentContext, noteHref, ::absolutizeImageUrl, notesImages, sectionAudios)
        }
        val endNotesSection = endNoteBlock?.let {
            parseRichSection(it, alignmentContext, noteHref, ::absolutizeImageUrl, endNotesImages, sectionAudios)
        }
        val mainBody = chapter.children().firstOrNull {
            it.hasClass("userstuff") || it.hasClass("userstuff2")
        }
        val body = (mainBody ?: chapter.select(".userstuff, .userstuff2")
            .filter { it.parents().none { parent -> parent.hasClass("notes") } }
            .maxByOrNull { it.text().length })
            ?.let(alignmentContext::cloneWithAlignment)
            ?: return null
        body.select(".notes, .endnote-link, .chapter.preface, .landmark").remove()
        val imageRefs = mutableListOf<HtmlText.ImageRef>()
        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val audioRefs = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val paragraphs = alignmentContext.paragraphs(body, imageRefs, formats, resolveHref = hrefResolver(body), resolveSrc = ::absolutizeImageUrl, audios = audioRefs)
        if (paragraphs.isEmpty()) return null
        return ParsedChapter(
            index = index,
            title = title,
            paragraphs = paragraphs,
            notes = notesSection?.text.orEmpty(),
            endNotes = endNotesSection?.text.orEmpty(),
            chapterSummary = summarySection?.text.orEmpty(),
            remoteChapterId = null,
            // 视觉流顺序（summary → notes → 正文 → endNotes）与渲染端占位段扫描一致。
            images = onlineImages(summaryImages + notesImages + imageRefs + endNotesImages),
            // section 音频负数段号：避开 -1（正文翻译上下文会命中「首段-1」）；播放匹配按 URL。
            audios = audioRefs + sectionAudios.mapIndexed { i, audio ->
                audio.copy(paragraphIndex = SECTION_AUDIO_PARAGRAPH_BASE - i)
            },
            formatting = formats,
            noteLinks = notesSection?.links.orEmpty(),
            endNoteLinks = endNotesSection?.links.orEmpty(),
            summaryLinks = summarySection?.links.orEmpty(),
            noteFormatting = notesSection?.formats.orEmpty(),
            endNoteFormatting = endNotesSection?.formats.orEmpty(),
            summaryFormatting = summarySection?.formats.orEmpty(),
            titleAlignment = if (titleElement != null && titleElement.text().isNotBlank() && body.select("h3.title, h2.title").none { it.text().trim() == title }) alignmentContext.alignmentOf(titleElement) else org.ao3reader.core.model.ReaderBlockAlign.DEFAULT,
            titleLanguageTag = if (titleElement != null && titleElement.text().isNotBlank() && body.select("h3.title, h2.title").none { it.text().trim() == title }) alignmentContext.languageOf(titleElement) else null,
        )
    }

    fun parseChapterIndex(document: Document, remoteId: String): List<Ao3ChapterOutline> {
        val ordered = linkedMapOf<String, String>()

        fun put(rawId: String?, rawTitle: String, fromHeading: Boolean = false) {
            val id = rawId?.trim()?.takeIf { it.matches(Regex("\\d+")) } ?: return
            if (id in ordered) return
            // 先排除占位项和重复链接，再按实际章序识别前缀。
            val index = ordered.size
            val title = if (fromHeading) rawTitle.trim() else rawTitle.withoutAo3IndexPrefix(index)
            ordered[id] = title.ifBlank { "Chapter ${index + 1}" }
        }

        document.select("select#selected_id option[value], select[name=selected_id] option[value]")
            .forEach { option ->
                put(option.attr("value"), option.text())
            }

        document.select("#chapter_index a[href*=/chapters/], ol.chapter.index a[href*=/chapters/]")
            .forEach { anchor ->
                put(chapterIdOf(anchor.attr("href"), remoteId), anchor.text())
            }

        document.select("#chapters .chapter[id^=chapter-]")
            .forEach { chapter ->
                val href = chapter.selectFirst("h3.title a[href*=/chapters/]")?.attr("href")
                val id = href?.let { chapterIdOf(it, remoteId) } ?: return@forEach
                val heading = chapter.selectFirst("h3.title")?.text()
                    ?: chapter.selectFirst("h2.title")?.text()
                    ?: ""
                put(id, heading.substringAfter(": ", heading), fromHeading = true)
            }

        if (ordered.isNotEmpty()) {
            return ordered.entries.mapIndexed { index, (id, title) ->
                Ao3ChapterOutline(index = index, remoteChapterId = id, title = title)
            }
        }

        val loose = linkedMapOf<String, String>()
        document.select("a[href*=/chapters/]").forEach { anchor ->
            val id = chapterIdOf(anchor.attr("href"), remoteId) ?: return@forEach
            if (!loose.containsKey(id)) loose[id] = anchor.text().trim()
        }
        return loose.entries
            .sortedBy { it.key.toLong() }
            .mapIndexed { index, (id, title) ->
                Ao3ChapterOutline(index, id, title.withoutAo3IndexPrefix(index).ifBlank { "Chapter ${index + 1}" })
            }
    }

    private fun chapterIdOf(href: String, remoteId: String): String? =
        Regex("/works/" + remoteId + "/chapters/(\\d+)").find(href)?.groupValues?.get(1)

    fun isAdultContentGate(document: Document): Boolean =
        document.selectFirst("#chapters .chapter") == null &&
            (
                document.selectFirst("h2.landmark.heading")?.text()?.contains("Adult Content Warning") == true ||
                    document.selectFirst("p.caution.notice") != null
                )

    fun isAdultContentGateOnListing(document: Document): Boolean {
        val hasCards = document.selectFirst(
            "li.work.blurb, li.bookmark.blurb, li.work.blurb.group, dl.subscription",
        ) != null
        if (hasCards) return false
        val heading = document.selectFirst("h2.landmark.heading")?.text().orEmpty()
        if (heading.contains("Adult Content Warning", ignoreCase = true)) return true
        return document.select("p.caution.notice, div.caution.notice").any { notice ->
            notice.text().contains("adult content", ignoreCase = true)
        }
    }

    fun parseChapterPage(
        document: Document,
        index: Int,
        fallbackTitle: String,
        chapterId: String?,
    ): ParsedChapter? {
        val containers = document.select("#chapters .chapter").filterNot { it.hasClass("preface") }
        val base = if (containers.isEmpty()) {
            parseWorkskinBody(document, index, fallbackTitle, chapterId)
        } else {
            val position = index + 1
            val target = when {
                containers.size == 1 -> containers.first()
                else -> containers.firstOrNull { it.id() == "chapter-" + position }
                    ?: containers.firstOrNull { it.id().endsWith("-" + position) }
            } ?: return null
            val parsed = parseChapter(target, index) ?: return null
            parsed.copy(
                title = fallbackTitle.ifBlank { parsed.title },
                titleAlignment = if (fallbackTitle.isBlank() || fallbackTitle.trim() == parsed.title.trim()) parsed.titleAlignment else org.ao3reader.core.model.ReaderBlockAlign.DEFAULT,
                titleLanguageTag = if (fallbackTitle.isBlank() || fallbackTitle.trim() == parsed.title.trim()) parsed.titleLanguageTag else null,
                remoteChapterId = chapterId,
            )
        } ?: return null
        return base.withWorkAfterword(document)
    }

    private fun parseWorkskinBody(
        document: Document,
        index: Int,
        fallbackTitle: String,
        chapterId: String?,
    ): ParsedChapter? {
        val body = document.select("#chapters .userstuff, #chapters .userstuff2")
            .filter { element -> element.parents().none { it.hasClass("notes") || it.hasClass("summary") || it.hasClass("preface") } }
            .maxByOrNull { it.text().length }
            ?: return null
        val alignmentContext = HtmlText.alignmentContext(document)
        val clone = alignmentContext.cloneWithAlignment(body)
        clone.select(".notes, .endnote-link, .preface, h3.byline, .landmark").remove()
        val imageRefs = mutableListOf<HtmlText.ImageRef>()
        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val audioRefs = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val paragraphs = alignmentContext.paragraphs(clone, imageRefs, formats, resolveHref = hrefResolver(clone), resolveSrc = ::absolutizeImageUrl, audios = audioRefs)
        if (paragraphs.isEmpty()) return null
        val notesHref = hrefResolver(document)
        val summaryImages = mutableListOf<HtmlText.ImageRef>()
        val notesImages = mutableListOf<HtmlText.ImageRef>()
        val endNotesImages = mutableListOf<HtmlText.ImageRef>()
        val sectionAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val summaryRoot = document.selectFirst(
            "#chapters .chapter.preface .summary blockquote.userstuff, " +
                "#chapters .chapter.preface .summary blockquote, " +
                "#chapters .summary blockquote.userstuff, #chapters .summary blockquote",
        )
        val notesBlock = document.selectFirst("#chapters .preface .notes blockquote.userstuff, #chapters .preface .notes blockquote")
        val endNoteBlock = document.selectFirst("#chapters .notes.end blockquote, #chapters .end.notes blockquote")
        val summarySection = summaryRoot?.let {
            parseRichSection(it, alignmentContext, notesHref, ::absolutizeImageUrl, summaryImages, sectionAudios)
        }
        val notesSection = notesBlock?.let {
            parseRichSection(it, alignmentContext, notesHref, ::absolutizeImageUrl, notesImages, sectionAudios)
        }
        val endNotesSection = endNoteBlock?.let {
            parseRichSection(it, alignmentContext, notesHref, ::absolutizeImageUrl, endNotesImages, sectionAudios)
        }
        return ParsedChapter(
            index = index,
            title = fallbackTitle.ifBlank { "Chapter " + (index + 1) },
            paragraphs = paragraphs,
            notes = notesSection?.text.orEmpty(),
            endNotes = endNotesSection?.text.orEmpty(),
            chapterSummary = summarySection?.text.orEmpty(),
            remoteChapterId = chapterId,
            images = onlineImages(summaryImages + notesImages + imageRefs + endNotesImages),
            audios = audioRefs + sectionAudios.mapIndexed { i, audio ->
                audio.copy(paragraphIndex = SECTION_AUDIO_PARAGRAPH_BASE - i)
            },
            formatting = formats,
            noteLinks = notesSection?.links.orEmpty(),
            endNoteLinks = endNotesSection?.links.orEmpty(),
            summaryLinks = summarySection?.links.orEmpty(),
            noteFormatting = notesSection?.formats.orEmpty(),
            endNoteFormatting = endNotesSection?.formats.orEmpty(),
            summaryFormatting = summarySection?.formats.orEmpty(),
        )
    }

    private fun ParsedChapter.withWorkAfterword(document: Document): ParsedChapter {
        val quote = document.selectFirst(
            "#workskin .afterword #work_endnotes blockquote.userstuff, " +
                "#workskin .afterword #work_endnotes blockquote",
        ) ?: return this
        val alignmentContext = HtmlText.alignmentContext(document)
        val afterwordImages = mutableListOf<HtmlText.ImageRef>()
        val afterwordAudios = mutableListOf<org.ao3reader.core.model.ParsedAudio>()
        val section = parseRichSection(
            quote,
            alignmentContext,
            hrefResolver(document),
            ::absolutizeImageUrl,
            afterwordImages,
            afterwordAudios,
        )
        if (section.text.isBlank() && section.images.isEmpty()) return this
        return copy(
            afterword = section.text,
            afterwordLinks = section.links,
            afterwordFormatting = section.formats,
            // 后记图片排在视觉流最后，ord 在整章列表末尾续编。
            images = images + onlineImages(section.images, ordBase = images.size),
            audios = audios + section.audios.mapIndexed { i, audio ->
                audio.copy(paragraphIndex = AFTERWORD_AUDIO_PARAGRAPH_BASE - i)
            },
        )
    }

    private class RichSection(
        val text: String,
        val formats: List<org.ao3reader.core.model.ParagraphFormat>,
        val links: List<List<org.ao3reader.core.model.LinkFormat>>,
        val images: List<HtmlText.ImageRef> = emptyList(),
        val audios: List<org.ao3reader.core.model.ParsedAudio> = emptyList(),
    )

    private fun parseRichSection(
        element: Element,
        alignmentContext: org.ao3reader.core.parsing.HtmlAlignmentContext,
        resolveHref: (String) -> org.ao3reader.core.model.HrefTarget?,
        resolveSrc: ((String) -> String)? = null,
        images: MutableList<HtmlText.ImageRef>? = null,
        audios: MutableList<org.ao3reader.core.model.ParsedAudio>? = null,
    ): RichSection {
        val clone = alignmentContext.cloneWithAlignment(element)
        val formats = mutableListOf<org.ao3reader.core.model.ParagraphFormat>()
        val paragraphs = alignmentContext.paragraphs(
            clone,
            images = images,
            formats = formats,
            resolveHref = resolveHref,
            resolveSrc = resolveSrc,
            audios = audios,
        )
        if (paragraphs.isEmpty()) return RichSection("", emptyList(), emptyList())
        return RichSection(
            text = paragraphs.joinToString("\n\n"),
            formats = formats,
            links = formats.map { it.links },
            images = images.orEmpty().toList(),
            audios = audios.orEmpty().toList(),
        )
    }

    private fun absolutizeImageUrl(src: String): String = when {
        src.startsWith("http://", ignoreCase = true) || src.startsWith("https://", ignoreCase = true) -> SiteEndpoint.toTransport(src)
        src.startsWith("data:", ignoreCase = true) -> src
        src.startsWith("//") -> "https:$src"
        src.startsWith("/") -> SiteEndpoint.origin + src
        else -> src
    }

    private fun hrefResolver(root: Element): (String) -> org.ao3reader.core.model.HrefTarget? = { raw ->
        val href = raw.trim()
        if (href.isEmpty() || href.startsWith("#")) null
        else {
            val absolute = when {
                href.startsWith("http://", true) || href.startsWith("https://", true) -> SiteEndpoint.toTransport(href)
                href.startsWith("//") -> "https:$href"
                href.startsWith("/") -> SiteEndpoint.origin + href
                else -> runCatching {
                    val base = root.ownerDocument()?.baseUri().orEmpty()
                    if (base.isBlank()) null else SiteEndpoint.resolveAgainst(base, href)
                }.getOrNull()
            }
            org.ao3reader.core.model.LinkTargets.external(absolute.orEmpty())
                ?.let { org.ao3reader.core.model.HrefTarget(it, org.ao3reader.core.model.LinkKind.EXTERNAL) }
        }
    }

    private fun onlineImages(refs: List<HtmlText.ImageRef>, ordBase: Int = 0): List<ParsedImage> =
        refs.mapIndexed { ord, ref ->
            ParsedImage(
                ord = ordBase + ord,
                sourceUrl = ref.src,
                alt = ref.alt,
                ext = ref.src.substringAfterLast('.', "").lowercase().takeIf { it in ONLINE_IMAGE_EXTS }.orEmpty(),
            )
        }

    private val ONLINE_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

    /** section 音频的负数段号基线；刻意远离 `-1`（正文翻译上下文会计算「首段-1」）。 */
    private const val SECTION_AUDIO_PARAGRAPH_BASE = -1_000_000
    private const val AFTERWORD_AUDIO_PARAGRAPH_BASE = -2_000_000

    fun parseSearchPage(document: Document, requestedPage: Int): ParsedSearchPage {
        val blurbs = document.select("li.work.blurb, li.bookmark.blurb, li.work.blurb.group")
        val parsed = blurbs.mapNotNull { item ->
            parseBlurb(item)?.let { work -> work to isIncompleteBlurb(item) }
        }
        val works = parsed.map { it.first }.distinctBy { it.remoteId }
        val incompleteIds = parsed
            .filter { it.second }
            .map { it.first.remoteId }
            .distinct()
        val pagination = parseSearchPagination(document, requestedPage, works.size)
        return ParsedSearchPage(works, incompleteIds, pagination)
    }

    private const val DEFAULT_PAGE_SIZE = 20

    /** 验证页 / Cloudflare 挑战页判定：它们与「空结果页」必须分开。 */
    fun isChallengePage(document: Document): Boolean {
        val body = document.body()?.html().orEmpty()
        if (body.contains("_cf_chl_opt", ignoreCase = true)) return true
        if (document.selectFirst("form#challenge-form, #challenge-running, #challenge-stage, #cf-challenge-running") != null) {
            return true
        }
        val title = document.title().orEmpty()
        return title.contains("Just a moment", ignoreCase = true) ||
            title.contains("Attention Required", ignoreCase = true)
    }

    fun parseSearchPagination(
        document: Document,
        requestedPage: Int,
        workCount: Int,
    ): ParsedPagination {
        val current = document.selectFirst("ol.pagination .current, ul.pagination .current")
            ?.text()
            ?.trim()
            ?.toIntOrNull()
            ?: Regex("[?&]page=(\\d+)").find(document.location().orEmpty())
                ?.groupValues?.get(1)?.toIntOrNull()
            ?: requestedPage

        val paginationSelector = "ol.pagination, ul.pagination, ol[class~=pagination], ul[class~=pagination]"
        val pagination = document.selectFirst(paginationSelector)
        val links = document.select(
            "ol.pagination a[href], ul.pagination a[href], " +
                "ol[class~=pagination] a[href], ul[class~=pagination] a[href]",
        )
        fun isNext(link: Element) = link.hasClass("next") || link.parent()?.hasClass("next") == true ||
            link.attr("rel").equals("next", ignoreCase = true)
        val hasNextLink = links.any(::isNext)
        val pageNumber = Regex("[?&]page=(\\d+)")
        val pages = links.filterNot(::isNext).mapNotNull { link ->
            pageNumber.find(link.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }
        val hasPagination = pagination != null

        val challenge = isChallengePage(document)
        val login = isLoginPage(document)
        val bodyText = document.body()?.text().orEmpty()
        val emptyResult = document.selectFirst("#no-results") != null ||
            bodyText.contains("No results found", ignoreCase = true) ||
            bodyText.contains("No works found", ignoreCase = true) ||
            Regex("Found\\s+0\\s+Works", RegexOption.IGNORE_CASE).containsMatchIn(bodyText)
        val hasSearchStructure = workCount > 0 ||
            hasPagination ||
            emptyResult ||
            document.selectFirst("form#work_filters, #work_filters, ol.work.index.group, #search-results") != null

        if (challenge || login || !hasSearchStructure) {
            return ParsedPagination(
                currentPage = current,
                maxPage = null,
                hasNext = false,
                isValidSearchPage = false,
            )
        }

        val maxPage: Int? = when {
            hasNextLink && pages.none { it > current } -> null
            pages.isNotEmpty() -> maxOf(current, pages.max())
            hasPagination -> current
            workCount == 0 -> current
            current == 1 && workCount < DEFAULT_PAGE_SIZE -> 1
            else -> null
        }
        val hasNext = when {
            maxPage != null -> current < maxPage
            hasNextLink -> true
            hasPagination -> true
            workCount == 0 -> false
            current == 1 && workCount < DEFAULT_PAGE_SIZE -> false
            else -> true
        }
        return ParsedPagination(
            currentPage = current,
            maxPage = maxPage,
            hasNext = hasNext,
            isValidSearchPage = true,
        )
    }

    private fun isIncompleteBlurb(item: Element): Boolean {
        val hasTitleLink = item.selectFirst("h4.heading a[href*=/works/]") != null
        return hasTitleLink &&
            (item.selectFirst("ul.required-tags") == null || item.selectFirst("dl.stats") == null)
    }

    fun parseSubscriptionPage(document: Document): SubscriptionPage {
        val container = document.selectFirst("dl.subscription")
            ?: document.selectFirst("dl.index.group")
            ?: return SubscriptionPage(emptyList(), SubscriptionPageState.UNRECOGNIZED)
        val items = container.select("dt")
        var opaqueCount = 0
        var malformedCount = 0
        val entries = items.mapNotNull { dt ->
            val link = dt.selectFirst("a[href*=/works/]")
            if (link == null) {
                if (dt.selectFirst("a") == null) opaqueCount++ else malformedCount++
                return@mapNotNull null
            }
            val id = Regex("/works/(\\d+)").find(link.attr("href"))?.groupValues?.get(1)
            if (id == null) {
                malformedCount++
                return@mapNotNull null
            }
            val title = link.text().trim().ifBlank { "未命名作品" }
            val author = dt.selectFirst("a[rel=author]")?.text()?.trim().orEmpty()
            SubscriptionEntry(remoteId = id, title = title, author = author)
        }.distinctBy { it.remoteId }
        val state = when {
            items.isEmpty() -> SubscriptionPageState.EMPTY
            malformedCount > 0 -> SubscriptionPageState.UNRECOGNIZED
            entries.isEmpty() -> SubscriptionPageState.UNRECOGNIZED
            else -> SubscriptionPageState.ITEMS
        }
        return SubscriptionPage(entries, state, opaqueCount)
    }

    fun parseBlurb(item: Element): OnlineWork? {
        val link = item.selectFirst("h4.heading a[href*=/works/]")
            ?: item.selectFirst("a[href*=/works/]")
            ?: return null
        val id = Regex("/works/(\\d+)").find(link.attr("href"))?.groupValues?.get(1) ?: return null
        val heading = item.selectFirst("h4.heading")
        val author = heading?.selectFirst("a[rel=author]")?.text()?.trim().orEmpty()
            .ifBlank { item.selectFirst("a[rel=author]")?.text()?.trim().orEmpty() }
        val summary = item.selectFirst("blockquote.userstuff.summary")?.let { HtmlText.withBreaks(it) }.orEmpty()
        val dateElement = item.selectFirst("p.datetime")
        val updated = normalizeUpdated(
            dateElement?.selectFirst("time")?.attr("datetime")
                ?.takeIf(String::isNotBlank)
                ?: dateElement?.text()?.trim().orEmpty(),
        )
        val stats = item.selectFirst("dl.stats")
        fun stat(name: String): String = stats?.selectFirst("dd.$name")?.text()?.trim().orEmpty()
        val required = item.select("ul.required-tags span")
        fun requiredTag(kind: String): String =
            required.firstOrNull { span -> span.classNames().any { it.contains(kind) } }?.attr("title").orEmpty()
        val tags = item.select("ul.tags li")
        fun tagValues(kind: String): List<String> = tags
            .filter { li -> li.classNames().any { it.contains(kind) } }
            .map { it.text().trim() }
            .filter(String::isNotBlank)
        val words = stat("words").replace(",", "").ifBlank { null }?.toIntOrNull()
        return OnlineWork(
            remoteId = id,
            title = link.text().trim(),
            author = author.ifBlank { "Unknown creator" },
            summary = summary,
            updated = updated,
            words = words ?: 0,
            wordsKnown = words != null,
            chapters = stat("chapters"),
            language = stat("language"),
            rating = requiredTag("rating"),
            category = requiredTag("category"),
            fandoms = item.select("h5.fandoms a.tag").map { it.text().trim() },
            relationships = tagValues("relationship"),
            characters = tagValues("character"),
            additionalTags = tagValues("freeform"),
            url = "$BASE/works/$id",
            kudos = stat("kudos").replace(",", "").toIntOrNull(),
            comments = stat("comments").replace(",", "").toIntOrNull(),
            bookmarks = stat("bookmarks").replace(",", "").toIntOrNull(),
            hits = stat("hits").replace(",", "").toIntOrNull(),
        )
    }
}

