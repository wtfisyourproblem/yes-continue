package org.ao3reader.core.model

fun compactWordCount(value: Int): String = when {
    value <= 0 -> "—"
    value < 100_000 -> {
        // 用整数四舍五入到 0.1k，避免浮点在 2.35 这类边界上舍入成 2.3k。
        val tenths = (value + 50) / 100
        "${tenths / 10}.${tenths % 10}k"
    }
    else -> "${(value + 500) / 1_000}k"
}

enum class SourceType { LOCAL, ONLINE }

data class RetainedChapter(
    val workId: Long,
    val detachedIndex: Int,
    val title: String,
    val originalOrder: Int,
    val body: String = "",
    val notes: String = "",
    val endNotes: String = "",
    val afterword: String = "",
    val formattingData: String = "",
    val audioData: String = "",
    val chapterSummary: String? = null,
    val jumpDisabled: Boolean = false,
    val retainedAt: Long = 0,
    val contentHash: Int = 0,
    val sourceCacheFile: String? = null,
) {
    val readable: Boolean get() = body.isNotBlank() && !jumpDisabled
}

enum class CacheStatus { NONE, ONLINE, CACHING, CACHED, STALE, FAILED }

enum class LibraryOrigin(val label: String) {
    LOCAL_IMPORT("本地导入"),
    ONLINE_CACHED("在线已缓存"),
    ONLINE_READ("在线阅读"),
}

fun Work.libraryOrigin(): LibraryOrigin = when {
    sourceType == SourceType.LOCAL -> LibraryOrigin.LOCAL_IMPORT
    cacheStatus == CacheStatus.CACHED -> LibraryOrigin.ONLINE_CACHED
    else -> LibraryOrigin.ONLINE_READ
}

enum class WorkCompletion {
    COMPLETE, IN_PROGRESS, UNKNOWN;

    val label: String
        get() = when (this) {
            COMPLETE -> "已完结"
            IN_PROGRESS -> "连载中"
            UNKNOWN -> "状态未知"
        }
}

fun WorkCompletion.matchesSerializationFilter(filter: WorkCompletion): Boolean = when (filter) {
    WorkCompletion.COMPLETE -> this != WorkCompletion.IN_PROGRESS
    WorkCompletion.IN_PROGRESS -> this == WorkCompletion.IN_PROGRESS
    WorkCompletion.UNKNOWN -> false
}

data class ReadProgress(val chapter: Int, val total: Int, val currentVersionRead: Boolean? = null) {
    val label: String
        get() = if (total <= 0) {
            "第 ${chapter + 1} 章"
        } else {
            "${(chapter + 1).coerceAtMost(total)}/$total"
        }
}

enum class ReadingStatus(val label: String) {
    UNREAD("未阅读"),
    READING("阅读中"),
    CAUGHT_UP("追平"),
    FINISHED("已读完"),
}

val ReadingStatusOptions = listOf(
    ReadingStatus.FINISHED,
    ReadingStatus.CAUGHT_UP,
    ReadingStatus.READING,
    ReadingStatus.UNREAD,
)

fun readingStatusOf(
    completion: WorkCompletion,
    finishedAt: Long?,
    lastReadAt: Long?,
    progress: ReadProgress?,
): ReadingStatus {
    if (finishedAt != null) {
        if (progress?.currentVersionRead == false) return ReadingStatus.READING
        if (completion == WorkCompletion.IN_PROGRESS) {
            val atEnd = progress?.currentVersionRead == true || progress == null || progress.total <= 0 || progress.chapter >= progress.total - 1
            return if (atEnd) ReadingStatus.CAUGHT_UP else ReadingStatus.READING
        }
        return ReadingStatus.FINISHED
    }
    return if (progress != null || lastReadAt != null) ReadingStatus.READING else ReadingStatus.UNREAD
}

data class Work(
    val id: Long = 0,
    val remoteId: String? = null,
    val sourceType: SourceType = SourceType.LOCAL,
    val title: String,
    val author: String = "Unknown creator",
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val category: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val language: String = "",
    val wordCount: Int = 0,
    val publishedChapters: Int? = null,
    val chapterCount: Int? = null,
    val completion: WorkCompletion = WorkCompletion.UNKNOWN,
    val summary: String = "",
    val summaryLinks: List<LinkFormat> = emptyList(),
    val sourceName: String = "",
    val sourceUrl: String? = null,
    val publishedAt: String? = null,
    val remoteUpdatedAt: String? = null,
    val kudos: Int? = null,
    val hits: Int? = null,
    val kudosGiven: Boolean = false,
    val markedForLater: Boolean = false,
    val subscribed: Boolean = false,
    val cachedAt: Long? = null,
    val cacheStatus: CacheStatus = CacheStatus.NONE,
    val createdAt: Long = currentTimeMillis(),
    val lastReadAt: Long? = null,
    val progress: ReadProgress? = null,
    val finishedAt: Long? = null,
    /** 确认追平时的目录章数；null = 未按当前目录确认过。 */
    val finishedTotal: Int? = null,
    /** 确认末尾那一刻作品是否已完结；null = 未按完结状态确认过。 */
    val finishedCompleted: Boolean? = null,
) {
    val wordLabel: String
        get() = compactWordCount(wordCount)
}

private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")

private fun splitNotes(value: String): List<String> {
    val text = value.trim()
    if (text.isEmpty()) return emptyList()
    val byBlank = text.split(PARAGRAPH_BREAK)
    if (byBlank.size > 1) {
        return byBlank.flatMap { chunk -> chunk.split('\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
    return text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
}

/** 返回各段在 [value] 中去除首尾空白后的闭区间，顺序与 [splitNotes] 一致。 */
fun noteParagraphRanges(value: String): List<IntRange> {
    val first = value.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return emptyList()
    val last = value.indexOfLast { !it.isWhitespace() } + 1
    val text = value.substring(first, last)
    fun emit(out: MutableList<IntRange>, from: Int, to: Int) {
        var a = from
        var b = to
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b - 1].isWhitespace()) b--
        if (b > a) out += (a + first)..(b - 1 + first)
    }
    val out = ArrayList<IntRange>(8)
    val blanks = PARAGRAPH_BREAK.findAll(text).map { it.range.first to it.range.last + 1 }.toList()
    val chunks = ArrayList<IntRange>(blanks.size + 1)
    var cursor = 0
    blanks.forEach { (a, b) ->
        if (a > cursor) chunks += cursor until a
        cursor = b
    }
    if (cursor < text.length) chunks += cursor until text.length
    fun emitNewlineSplit(from: Int, to: Int) {
        var s = from
        while (s <= to) {
            val newline = text.indexOf('\n', s)
            val e = if (newline < 0 || newline > to) to else newline
            emit(out, s, e)
            if (e >= to) break
            s = e + 1
        }
    }
    if (chunks.size > 1) {
        chunks.forEach { chunk -> emitNewlineSplit(chunk.first, chunk.last + 1) }
    } else {
        emitNewlineSplit(0, text.length)
    }
    return out
}

fun clipNoteLinks(text: String, links: List<LinkFormat>): List<List<LinkFormat>> {
    if (links.isEmpty()) return emptyList()
    val ranges = noteParagraphRanges(text)
    if (ranges.isEmpty()) return emptyList()
    return ranges.map { range ->
        val a = range.first
        val b = range.last + 1
        links.mapNotNull { link ->
            var x = maxOf(a, link.start)
            var y = minOf(b, link.end)
            while (x < y && text[x].isWhitespace()) x++
            while (y > x && text[y - 1].isWhitespace()) y--
            if (y <= x) null else LinkFormat(x - a, y - a, link.target, link.kind)
        }
    }
}

private fun splitBodyParagraphs(value: String): List<String> {
    val text = value.trim()
    if (text.isEmpty()) return emptyList()
    return text.split(PARAGRAPH_BREAK)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

/**
 * 按版本分流切段：
 * - 新版（v8，存在对应 `ParagraphFormat` 且段数一致）：走与正文完全相同的空行切段，保留段内软换行；
 * - 旧版（v1–v7，无 `ParagraphFormat` 或段数不匹配）：沿用旧 `splitNotes`，保证历史链接与译文缓存不偏移。
 */
private fun splitSectionParagraphs(value: String, formats: List<ParagraphFormat>): List<String> {
    if (formats.isNotEmpty()) {
        val rich = splitBodyParagraphs(value)
        if (rich.size == formats.size) return rich
    }
    return splitNotes(value)
}

data class Chapter(
    val workId: Long,
    val index: Int,
    val title: String,
    val body: String,
    val audios: List<ParsedAudio> = emptyList(),
    val notes: String = "",
    val endNotes: String = "",
    val remoteChapterId: String? = null,
    val formatting: List<ParagraphFormat> = emptyList(),
    val titleAlignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    val titleLanguageTag: String? = null,
    /** 章前注里每段的链接，与 [notesParagraphs] 一一对应（段内偏移）。 */
    val noteLinks: List<List<LinkFormat>> = emptyList(),
    val endNoteLinks: List<List<LinkFormat>> = emptyList(),
    val chapterSummary: String = "",
    val summaryLinks: List<List<LinkFormat>> = emptyList(),
    val afterword: String = "",
    val afterwordLinks: List<List<LinkFormat>> = emptyList(),
    val noteFormatting: List<ParagraphFormat> = emptyList(),
    val endNoteFormatting: List<ParagraphFormat> = emptyList(),
    val summaryFormatting: List<ParagraphFormat> = emptyList(),
    val afterwordFormatting: List<ParagraphFormat> = emptyList(),
) {
    val paragraphs: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        body.split(PARAGRAPH_BREAK)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(body.trim()).filter(String::isNotBlank) }
    }

    val notesParagraphs: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        splitSectionParagraphs(notes, noteFormatting)
    }

    val endNotesParagraphs: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        splitSectionParagraphs(endNotes, endNoteFormatting)
    }

    val summaryParagraphs: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        splitSectionParagraphs(chapterSummary, summaryFormatting)
    }

    val afterwordParagraphs: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        splitSectionParagraphs(afterword, afterwordFormatting)
    }
}

const val IMAGE_PLACEHOLDER = '\uFFFC'

fun String.isImageParagraph(): Boolean {
    val t = trim()
    return t.length == 1 && t[0] == IMAGE_PLACEHOLDER
}

class ParsedImage(
    val ord: Int,
    val sourceUrl: String,
    val alt: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val bytes: ByteArray? = null,
    val ext: String = "",
)

/** 重编章内序号（合并多来源图片时保持 ord 连续，避免落盘文件名互相覆盖）。 */
fun ParsedImage.withOrd(newOrd: Int): ParsedImage = ParsedImage(
    ord = newOrd,
    sourceUrl = sourceUrl,
    alt = alt,
    width = width,
    height = height,
    bytes = bytes,
    ext = ext,
)

data class AudioSource(val url: String, val mimeType: String = "")
data class ParsedAudio(val paragraphIndex: Int, val sources: List<AudioSource>, val title: String = "", val loop: Boolean = false)

data class ParsedChapter(
    val index: Int,
    val title: String,
    val paragraphs: List<String>,
    val notes: String = "",
    val endNotes: String = "",
    val remoteChapterId: String? = null,
    /** 章内图片，[ParsedImage.ord] 与 [paragraphs] 里占位段落的顺序一致。 */
    val images: List<ParsedImage> = emptyList(),
    val audios: List<ParsedAudio> = emptyList(),
    val formatting: List<ParagraphFormat> = emptyList(),
    val titleAlignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    val titleLanguageTag: String? = null,
    val noteLinks: List<List<LinkFormat>> = emptyList(),
    val endNoteLinks: List<List<LinkFormat>> = emptyList(),
    val chapterSummary: String = "",
    val summaryLinks: List<List<LinkFormat>> = emptyList(),
    val afterword: String = "",
    val afterwordLinks: List<List<LinkFormat>> = emptyList(),
    val noteFormatting: List<ParagraphFormat> = emptyList(),
    val endNoteFormatting: List<ParagraphFormat> = emptyList(),
    val summaryFormatting: List<ParagraphFormat> = emptyList(),
    val afterwordFormatting: List<ParagraphFormat> = emptyList(),
) {
    val body: String get() = paragraphs.joinToString("\n\n")
}

data class ParsedBook(
    val title: String,
    val author: String = "Unknown creator",
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val category: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val language: String = "",
    val wordCount: Int = 0,
    val publishedChapters: Int? = null,
    val chapterCount: Int? = null,
    val completion: WorkCompletion = WorkCompletion.UNKNOWN,
    val summary: String = "",
    /** 简介里的超链接，坐标是 [summary] 的 UTF-16 `[start, end)`（口径同 [Work.summaryLinks]）。 */
    val summaryLinks: List<LinkFormat> = emptyList(),
    val sourceName: String,
    val sourceUrl: String? = null,
    val publishedAt: String? = null,
    val updatedAt: String? = null,
    val chapters: List<ParsedChapter>,
)


data class OnlineWork(
    val remoteId: String,
    val title: String,
    val author: String,
    val summary: String = "",
    /** 简介里的链接，坐标与 [summary] 对齐（口径同 [Work.summaryLinks]）。 */
    val summaryLinks: List<LinkFormat> = emptyList(),
    val published: String = "",
    val updated: String = "",
    val updatedKnown: Boolean = true,
    val words: Int = 0,
    val wordsKnown: Boolean = false,
    val chapters: String = "",
    val language: String = "",
    val rating: String = "",
    val category: String = "",
    val warnings: List<String> = emptyList(),
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val url: String = "https://archiveofourown.org/works/$remoteId",
    val kudos: Int? = null,
    val comments: Int? = null,
    val bookmarks: Int? = null,
    val hits: Int? = null,
    val pendingCheck: Boolean = false,
) {
    val completion: WorkCompletion
        get() {
            val match = Regex("(\\d+)\\s*/\\s*(\\d+|\\?)").find(chapters) ?: return WorkCompletion.UNKNOWN
            val published = match.groupValues[1].toIntOrNull() ?: return WorkCompletion.UNKNOWN
            val total = match.groupValues[2].toIntOrNull() ?: return WorkCompletion.IN_PROGRESS
            return if (published >= total) WorkCompletion.COMPLETE else WorkCompletion.IN_PROGRESS
        }

    val chapterCount: Int?
        get() = Regex("(\\d+)\\s*/\\s*(\\d+|\\?)").find(chapters)
            ?.groupValues?.get(2)?.toIntOrNull()
            ?: chapters.substringBefore('/').toIntOrNull()
}

fun OnlineWork.readingStatus(progress: ReadProgress?, finished: Boolean): ReadingStatus =
    readingStatusOf(
        completion = completion,
        finishedAt = if (finished) 1L else null,
        lastReadAt = null,
        progress = progress,
    )

data class OnlineSearchPage(
    val works: List<OnlineWork>,
    val currentPage: Int,
    val maxPage: Int,
    val hasNext: Boolean = maxPage > currentPage,
    val maxPageKnown: Boolean = true,
    val isValidSearchPage: Boolean = true,
    val redirected: Boolean = false,
)

enum class CompletionFilter(val label: String, val ao3Value: String) {
    ALL("所有作品", ""),
    COMPLETE("仅完结作品", "T"),
    IN_PROGRESS("仅连载作品", "F"),
}

enum class CrossoverFilter(val label: String, val ao3Value: String) {
    INCLUDE("包含跨圈作品", ""),
    EXCLUDE("排除跨圈作品", "F"),
    ONLY("仅跨圈作品", "T"),
}

enum class SortColumn(val label: String, val ao3Value: String) {
    BEST_MATCH("最佳匹配", "_score"),
    CREATOR("作者", "authors_to_sort_on"),
    TITLE("标题", "title_to_sort_on"),
    DATE_POSTED("发布日期", "created_at"),
    DATE_UPDATED("更新日期", "revised_at"),
    WORD_COUNT("字数", "word_count"),
    HITS("点击", "hits"),
    KUDOS("Kudos", "kudos_count"),
    COMMENTS("评论", "comments_count"),
    BOOKMARKS("书签", "bookmarks_count"),
}

enum class SortDirection(val label: String, val ao3Value: String) {
    DESCENDING("降序", "desc"),
    ASCENDING("升序", "asc"),
}

data class SearchQuery(
    val anyField: String = "",
    val title: String = "",
    val creator: String = "",
    val date: String = "",
    val completion: CompletionFilter = CompletionFilter.ALL,
    val crossovers: CrossoverFilter = CrossoverFilter.INCLUDE,
    val singleChapter: Boolean = false,
    val wordCount: String = "",
    val language: String = "",
    val fandoms: String = "",
    val rating: String = "",
    val warnings: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val characters: String = "",
    val relationships: String = "",
    val additionalTags: String = "",
    val sort: SortColumn = SortColumn.BEST_MATCH,
    val direction: SortDirection = SortDirection.DESCENDING,
    val excludedRatings: Set<String> = emptySet(),
    val excludedWarnings: Set<String> = emptySet(),
    val excludedCategories: Set<String> = emptySet(),
    val excludedFandoms: String = "",
    val excludedCharacters: String = "",
    val excludedRelationships: String = "",
    val excludedAdditionalTags: String = "",
)

fun SearchQuery.excludedTagNames(): String =
    buildList {
        addAll(excludedRatings)
        addAll(excludedWarnings)
        addAll(excludedCategories)
        addAll(excludedFandoms.splitTagNames())
        addAll(excludedCharacters.splitTagNames())
        addAll(excludedRelationships.splitTagNames())
        addAll(excludedAdditionalTags.splitTagNames())
    }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .joinToString(",")

fun SearchQuery.includeConditionCount(defaultSort: SortColumn = SortColumn.BEST_MATCH): Int {
    var count = 0
    if (fandoms.isNotBlank()) count++
    if (rating.isNotBlank()) count++
    if (warnings.isNotEmpty()) count++
    if (categories.isNotEmpty()) count++
    if (characters.isNotBlank()) count++
    if (relationships.isNotBlank()) count++
    if (additionalTags.isNotBlank()) count++
    if (title.isNotBlank()) count++
    if (creator.isNotBlank()) count++
    if (date.isNotBlank()) count++
    if (completion != CompletionFilter.ALL) count++
    if (crossovers != CrossoverFilter.INCLUDE) count++
    if (singleChapter) count++
    if (wordCount.isNotBlank()) count++
    if (language.isNotBlank()) count++
    if (sort != defaultSort || direction != SortDirection.DESCENDING) count++
    return count
}

fun SearchQuery.excludeConditionCount(): Int = listOf(
    excludedRatings.isNotEmpty(),
    excludedWarnings.isNotEmpty(),
    excludedCategories.isNotEmpty(),
    excludedFandoms.isNotBlank(),
    excludedCharacters.isNotBlank(),
    excludedRelationships.isNotBlank(),
    excludedAdditionalTags.isNotBlank(),
).count { it }

private fun String.splitTagNames(): List<String> =
    split(',').map { it.trim() }.filter { it.isNotEmpty() }

data class SearchOption(val label: String, val value: String)

data class SearchCatalog(
    val ratings: List<SearchOption> = DEFAULT_RATINGS,
    val warnings: List<SearchOption> = DEFAULT_WARNINGS,
    val categories: List<SearchOption> = DEFAULT_CATEGORIES,
    val languages: List<SearchOption> = DEFAULT_LANGUAGES,
) {
    companion object {
        val DEFAULT_RATINGS = listOf(
            SearchOption("Not Rated", "9"),
            SearchOption("General Audiences", "10"),
            SearchOption("Teen And Up Audiences", "11"),
            SearchOption("Mature", "12"),
            SearchOption("Explicit", "13"),
        )
        val DEFAULT_WARNINGS = listOf(
            SearchOption("Creator Chose Not To Use Archive Warnings", "14"),
            SearchOption("Graphic Depictions Of Violence", "17"),
            SearchOption("Major Character Death", "18"),
            SearchOption("No Archive Warnings Apply", "16"),
            SearchOption("Rape/Non-Con", "19"),
            SearchOption("Underage", "20"),
        )
        val DEFAULT_CATEGORIES = listOf(
            SearchOption("F/F", "116"),
            SearchOption("F/M", "22"),
            SearchOption("Gen", "21"),
            SearchOption("M/M", "23"),
            SearchOption("Multi", "2246"),
            SearchOption("Other", "24"),
        )
        val DEFAULT_LANGUAGES = listOf(
            SearchOption("English", "en"),
            SearchOption("中文-普通话 國語", "zh"),
            SearchOption("日本語", "ja"),
            SearchOption("한국어", "ko"),
            SearchOption("Español", "es"),
            SearchOption("Français", "fr"),
            SearchOption("Deutsch", "de"),
            SearchOption("Português brasileiro", "ptBR"),
            SearchOption("Русский", "ru"),
        )
    }
}

sealed interface ImportResult {
    val workId: Long

    data class Added(override val workId: Long) : ImportResult

    data class Duplicate(override val workId: Long, val title: String) : ImportResult

    data class Conflict(override val workId: Long, val title: String) : ImportResult

    data class Replaced(override val workId: Long) : ImportResult
}
