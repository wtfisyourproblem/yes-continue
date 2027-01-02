package org.ao3reader.core.parsing

import org.ao3reader.core.model.WorkCompletion
import com.fleeksoft.ksoup.nodes.Document

data class MobiFrontMatter(
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val category: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val language: String = "",
    val summary: String = "",
    val sourceUrl: String = "",
    val publishedAt: String = "",
    val updatedAt: String = "",
    val wordCount: Int? = null,
    val publishedChapters: Int? = null,
    val chapterCount: Int? = null,
    val completion: WorkCompletion? = null,
)

object MobiFrontMatterParser {
    private enum class Field {
        RATING, WARNINGS, CATEGORY, FANDOMS, RELATIONSHIPS, CHARACTERS,
        ADDITIONAL_TAGS, LANGUAGE, SUMMARY, STATS,
    }

    private val aliases: Map<String, Field> = buildMap {
        listOf("rating", "rated").forEach { put(it, Field.RATING) }
        listOf("archive warning", "archive warnings", "warning", "warnings").forEach { put(it, Field.WARNINGS) }
        listOf("category", "categories").forEach { put(it, Field.CATEGORY) }
        listOf("fandom", "fandoms").forEach { put(it, Field.FANDOMS) }
        listOf("relationship", "relationships", "pairing", "pairings").forEach { put(it, Field.RELATIONSHIPS) }
        listOf("character", "characters").forEach { put(it, Field.CHARACTERS) }
        listOf("additional tag", "additional tags", "freeform", "freeforms")
            .forEach { put(it, Field.ADDITIONAL_TAGS) }
        listOf("language", "languages").forEach { put(it, Field.LANGUAGE) }
        listOf("summary", "description").forEach { put(it, Field.SUMMARY) }
        listOf("stats", "statistics").forEach { put(it, Field.STATS) }
    }

    fun parse(document: Document): MobiFrontMatter {
        val values = linkedMapOf<Field, MutableList<String>>()
        var current: Field? = null
        var pending = false
        document.body().children().forEach { element ->
            val text = element.text().trim()
            if (text.isBlank()) return@forEach
            val label = if (element.normalName() == "blockquote") null else splitLabel(text)
            if (label != null) {
                val field = aliases[label.first.lowercase().replace(Regex("\\s+"), " ")]
                if (field == null) {
                    current = null
                    pending = false
                    return@forEach
                }
                current = field
                pending = label.second.isBlank()
                if (label.second.isNotBlank()) {
                    values.getOrPut(field) { mutableListOf() }.add(label.second)
                }
                return@forEach
            }
            val field = current ?: return@forEach
            if (pending || element.normalName() == "blockquote" || element.hasClass("userstuff")) {
                values.getOrPut(field) { mutableListOf() }.add(text)
                pending = false
            }
        }

        val stats = values[Field.STATS].orEmpty().joinToString(" ")
        val words = Regex("""(?i)Words\s*:\s*([\d,]+)""")
            .find(stats)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
        fun statDate(label: String): String = Regex("""(?i)\b$label\s*:\s*(\d{4}-\d{2}-\d{2})""")
            .find(stats)?.groupValues?.get(1).orEmpty()
        val chapterStats = Regex("""(?i)Chapters\s*:\s*(\d+)\s*/\s*(\d+|\?)""")
            .find(stats)
        val published = chapterStats?.groupValues?.get(1)?.toIntOrNull()
        val total = chapterStats?.groupValues?.get(2)?.toIntOrNull()
        val completion = when {
            chapterStats == null -> null
            total == null -> WorkCompletion.IN_PROGRESS
            published != null && published >= total -> WorkCompletion.COMPLETE
            else -> WorkCompletion.IN_PROGRESS
        }

        return MobiFrontMatter(
            rating = values[Field.RATING].orEmpty().joinToString(" ").trim(),
            warnings = TagSanitizer.cleanWarnings(tags(values[Field.WARNINGS].orEmpty())),
            category = values[Field.CATEGORY].orEmpty().flatMap(TagList::split).joinToString(", "),
            fandoms = tags(values[Field.FANDOMS].orEmpty()),
            relationships = tags(values[Field.RELATIONSHIPS].orEmpty()),
            characters = tags(values[Field.CHARACTERS].orEmpty()),
            additionalTags = tags(values[Field.ADDITIONAL_TAGS].orEmpty()),
            language = values[Field.LANGUAGE].orEmpty().joinToString(" ").trim(),
            summary = values[Field.SUMMARY].orEmpty().joinToString("\n\n").trim(),
            sourceUrl = findSourceUrl(document),
            publishedAt = statDate("Published"),
            updatedAt = statDate("Updated"),
            wordCount = words,
            publishedChapters = published,
            chapterCount = total,
            completion = completion,
        )
    }

    /** True when this chunk contains at least two explicit AO3 metadata labels. */
    fun isFrontMatter(document: Document): Boolean {
        val labels = document.body().children().mapNotNull { element ->
            splitLabel(element.text().trim())?.first?.lowercase()?.replace(Regex("\\s+"), " ")
        }.filter { it in aliases }
        return labels.distinct().size >= 2
    }

    /** True when this chunk is the standalone AO3 Summary page. */
    fun isSummaryPage(document: Document): Boolean {
        if (document.body().children().any { isChapterTitle(it.text()) }) return false
        return document.body().children().any { element ->
            val text = element.text().trim()
            text.equals("summary", ignoreCase = true) || text.startsWith("summary:", ignoreCase = true)
        }
    }

    fun isChapterTitle(text: String): Boolean {
        val line = text.trim()
        if (line.isEmpty() || line.length > 80) return false
        val head = line.lowercase().substringBefore(':').substringBefore('：').trim()
        if (head in standaloneChapterTitles) return true
        return chapterTitlePatterns.any { pattern -> pattern.containsMatchIn(line) }
    }

    private val standaloneChapterTitles = setOf(
        "prologue", "epilogue", "afterword", "foreword", "preface", "interlude",
        "序", "序章", "序言", "楔子", "引子", "前言", "尾声", "终章", "終章",
        "后记", "後記", "番外", "番外篇", "作者的话", "作者的話",
    )

    private val numberWords =
        "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|" +
            "fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|" +
            "forty|fifty|sixty|seventy|eighty|ninety|hundred"

    private val chapterTitlePatterns = listOf(
        Regex("^(chapter|ch\\.?)\\s*(\\d+|[ivxlcdm]+|$numberWords)\\b", RegexOption.IGNORE_CASE),
        // 中文标题：单位之后只能是结尾、空白或分隔符。 否则「第十二章里发生的事情」这类以章号开头的正文句子会被当成标题。
        Regex("^第\\s*[0-9０-９]+\\s*[章節节回卷部篇集话話]?(\\s|$|[：:、，,·—\\-].*)"),
        Regex("^第\\s*[一二三四五六七八九十百千零〇两]+\\s*[章節节回卷部篇集话話](\\s|$|[：:、，,·—\\-].*)"),
    )

    fun isTableOfContents(document: Document): Boolean {
        val first = document.body().children()
            .map { it.text().trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        return first.equals("Table of Contents", ignoreCase = true) ||
            first.equals("目录", ignoreCase = true) ||
            first.equals("目錄", ignoreCase = true)
    }

    fun isEndPage(document: Document): Boolean {
        val text = document.body().text()
        return text.startsWith("Please drop by the Archive", ignoreCase = true) ||
            text.contains("let the creator know if you enjoyed their work", ignoreCase = true)
    }

    fun summaryText(document: Document): String {
        val elements = document.body().children()
        val summaryIndex = elements.indexOfFirst { element ->
            val text = element.text().trim()
            text.equals("summary", ignoreCase = true) || text.startsWith("summary:", ignoreCase = true)
        }
        if (summaryIndex >= 0) {
            val inline = splitLabel(elements[summaryIndex].text().trim())?.second.orEmpty()
            val following = elements.drop(summaryIndex + 1)
                .takeWhile { element ->
                    val text = element.text().trim()
                    !isChapterTitle(text) && !text.equals("notes", ignoreCase = true)
                }
                .joinToString("\n\n") { HtmlText.withBreaks(it) }
            return listOf(inline, following).filter(String::isNotBlank).joinToString("\n\n").trim()
        }
        return ""
    }

    private fun tags(values: List<String>): List<String> =
        values.flatMap(TagList::split).distinct()

    private fun splitLabel(text: String): Pair<String, String>? {
        val match = Regex("^([A-Za-z][A-Za-z /-]{0,30}|[\\u3400-\\u4DBF\\u4E00-\\u9FFF]{1,8})\\s*[:：]\\s*(.*)$")
            .matchEntire(text)
            ?: return null
        return match.groupValues[1].trim() to match.groupValues[2].trim()
    }

    private fun findSourceUrl(document: Document): String {
        val fromHref = document.select("a[href]")
            .map { it.attr("href").replace("&amp;", "&") }
            .firstOrNull { it.contains("/works/") }
        val fromText = Regex("https?://archiveofourown\\.org/works/\\d+")
            .find(document.text())
            ?.value
        return (fromText ?: fromHref.orEmpty()).trim()
    }
}
