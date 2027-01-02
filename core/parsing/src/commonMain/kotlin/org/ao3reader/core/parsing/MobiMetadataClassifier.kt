package org.ao3reader.core.parsing

object MobiMetadataClassifier {
    data class Result(
        val rating: String = "",
        val category: String = "",
        val fandoms: List<String> = emptyList(),
        val relationships: List<String> = emptyList(),
        val characters: List<String> = emptyList(),
        val additionalTags: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
        val language: String = "",
    )

    private enum class Field { RATING, CATEGORY, FANDOMS, RELATIONSHIPS, CHARACTERS, TAGS, WARNINGS, LANGUAGE, IGNORE }

    private val fields: Map<String, Field> = buildMap {
        listOf("rating", "rated").forEach { put(it, Field.RATING) }
        listOf("category", "categories").forEach { put(it, Field.CATEGORY) }
        listOf("fandom", "fandoms").forEach { put(it, Field.FANDOMS) }
        listOf("relationship", "relationships", "pairing", "pairings").forEach { put(it, Field.RELATIONSHIPS) }
        listOf("character", "characters").forEach { put(it, Field.CHARACTERS) }
        listOf("additional tag", "additional tags", "tag", "tags", "freeform", "freeforms")
            .forEach { put(it, Field.TAGS) }
        listOf("warning", "warnings", "archive warning", "archive warnings").forEach { put(it, Field.WARNINGS) }
        listOf("language", "languages").forEach { put(it, Field.LANGUAGE) }
        listOf(
            "title", "author", "creator", "creator(s)", "summary", "description", "words",
            "word count", "chapters", "chapter count", "status", "complete", "completion",
            "published", "updated", "series", "collections", "url", "link", "source",
            "publisher", "isbn", "asin", "uuid", "identifier", "rights", "subject", "date",
        ).forEach { put(it, Field.IGNORE) }
    }

    private val embeddedFieldBoundary: Regex = Regex(
        "(?i),\\s*(?=(?:" +
            fields.keys.sortedByDescending(String::length).joinToString("|") { Regex.escape(it) } +
            ")\\s*[:：])",
    )

    private val canonicalRatings = setOf(
        "not rated", "general audiences", "teen and up audiences", "mature", "explicit",
    )
    private val canonicalCategories = setOf("f/f", "f/m", "gen", "m/m", "multi", "other")
    private val canonicalWarnings = setOf(
        "creator chose not to use archive warnings",
        "choose not to use archive warnings",
        "graphic depictions of violence",
        "major character death",
        "no archive warnings apply",
        "rape/non-con",
        "underage",
    )

    fun classify(rawValues: List<String>): Result {
        val rating = mutableListOf<String>()
        val category = mutableListOf<String>()
        val fandoms = linkedSetOf<String>()
        val relationships = linkedSetOf<String>()
        val characters = linkedSetOf<String>()
        val additionalTags = linkedSetOf<String>()
        val warnings = linkedSetOf<String>()
        val languages = linkedSetOf<String>()

        rawValues.asSequence()
            .flatMap { splitEntries(it).asSequence() }
            .forEach { entry ->
                val parsed = parseEntry(entry)
                if (parsed == null) {
                    TagList.split(entry).forEach { value -> addUnprefixed(value, rating, category, warnings) }
                    return@forEach
                }
                val (field, value) = parsed
                val values = TagList.split(value)
                when (field) {
                    Field.RATING -> rating.addAll(values)
                    Field.CATEGORY -> category.addAll(values)
                    Field.FANDOMS -> fandoms.addAll(values)
                    Field.RELATIONSHIPS -> relationships.addAll(values)
                    Field.CHARACTERS -> characters.addAll(values)
                    Field.TAGS -> additionalTags.addAll(values)
                    Field.WARNINGS -> warnings.addAll(values)
                    Field.LANGUAGE -> languages.addAll(values)
                    Field.IGNORE -> Unit
                }
            }

        return Result(
            rating = rating.firstOrNull().orEmpty(),
            category = category.joinToString(", "),
            fandoms = fandoms.toList(),
            relationships = relationships.toList(),
            characters = characters.toList(),
            additionalTags = additionalTags.toList(),
            warnings = TagSanitizer.cleanWarnings(warnings.toList()),
            language = languages.firstOrNull().orEmpty(),
        )
    }

    private fun addUnprefixed(
        value: String,
        rating: MutableList<String>,
        category: MutableList<String>,
        warnings: MutableSet<String>,
    ) {
        val normalized = value.trim().lowercase().replace(Regex("\\s+"), " ")
        when (normalized) {
            in canonicalRatings -> rating.add(value)
            in canonicalCategories -> category.add(value)
            in canonicalWarnings -> warnings.add(value)
            else -> Unit
        }
    }

    /** AO3 exports may put several `Field: value` pairs on one line, separated by `;` or newlines. */
    internal fun splitEntries(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        val normalized = value.replace(embeddedFieldBoundary, ";")
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var round = 0
        var square = 0
        normalized.forEach { char ->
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
                (char == ';' || char == '\n' || char == '\r') && round == 0 && square == 0 -> {
                    current.toString().trim().takeIf(String::isNotBlank)?.let(result::add)
                    current.clear()
                }
                else -> current.append(char)
            }
        }
        current.toString().trim().takeIf(String::isNotBlank)?.let(result::add)
        return result
    }

    private fun parseEntry(entry: String): Pair<Field, String>? {
        val separator = entry.indexOfFirst { it == ':' || it == '：' }
        if (separator <= 0) return null
        val label = entry.substring(0, separator).trim().lowercase().replace(Regex("\\s+"), " ")
        val value = entry.substring(separator + 1).trim()
        if (value.isBlank()) return null
        // 解析元数据前缀时跳过 URL 中的冒号。
        if (value.startsWith("//")) return null
        val field = fields[label] ?: return null
        return field to value
    }
}
