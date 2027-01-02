package org.ao3reader.core.data.repository

import org.ao3reader.core.model.LibraryFilter
import org.ao3reader.core.model.LibraryOrigin
import org.ao3reader.core.model.ReadingStatus
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.WordCountRange
import org.ao3reader.core.model.libraryOrigin
import org.ao3reader.core.model.matchesSerializationFilter
import org.ao3reader.core.model.readingStatusOf

object LibraryFilterEngine {
    fun apply(works: List<Work>, filter: LibraryFilter, groupWorkIds: Set<Long>? = null): List<Work> {
        val query = filter.query.trim()
        val wordCount = filter.wordCount
        val universe = Universe.of(works)
        return works.filter { work ->
            (groupWorkIds == null || work.id in groupWorkIds) &&
                (query.isBlank() || work.matches(query)) &&
                matchesWordCount(work.wordCount, wordCount) &&
                matchesReadingStatus(work, filter.readingStatuses) &&
                matchesCompletion(work.completion, filter.completions) &&
                matchesOrigin(work.libraryOrigin(), filter.origins) &&
                matchesAny(work.rating.trim(), filter.ratings, universe.ratings) &&
                matchesAllList(work.warnings, filter.warnings, universe.warnings) &&
                matchesAllList(work.category.split(',').map(String::trim), filter.categories, universe.categories) &&
                matchesAllList(work.fandoms, filter.fandoms, universe.fandoms) &&
                matchesAllList(work.relationships, filter.relationships, universe.relationships) &&
                matchesAllList(work.characters, filter.characters, universe.characters) &&
                matchesAllList(work.additionalTags, filter.additionalTags, universe.additionalTags) &&
                matchesAny(work.language.trim(), filter.languages, universe.languages) &&
                !excludesAny(work.rating.trim(), filter.excludedRatings) &&
                !excludesAnyList(work.warnings, filter.excludedWarnings) &&
                !excludesAnyList(work.category.split(',').map(String::trim), filter.excludedCategories) &&
                !excludesAnyList(work.fandoms, filter.excludedFandoms) &&
                !excludesAnyList(work.relationships, filter.excludedRelationships) &&
                !excludesAnyList(work.characters, filter.excludedCharacters) &&
                !excludesAnyList(work.additionalTags, filter.excludedAdditionalTags)
        }
    }

    private class Universe(
        val ratings: Set<String>,
        val warnings: Set<String>,
        val categories: Set<String>,
        val fandoms: Set<String>,
        val relationships: Set<String>,
        val characters: Set<String>,
        val additionalTags: Set<String>,
        val languages: Set<String>,
    ) {
        companion object {
            fun of(works: List<Work>): Universe = Universe(
                ratings = works.map { it.rating.trim() }.filter(String::isNotEmpty).toSet(),
                warnings = works.flatMap { it.warnings }.toSet(),
                categories = works.flatMap { it.category.split(',').map(String::trim) }
                    .filter(String::isNotEmpty)
                    .toSet(),
                fandoms = works.flatMap { it.fandoms }.toSet(),
                relationships = works.flatMap { it.relationships }.toSet(),
                characters = works.flatMap { it.characters }.toSet(),
                additionalTags = works.flatMap { it.additionalTags }.toSet(),
                languages = works.map { it.language.trim() }.filter(String::isNotEmpty).toSet(),
            )
        }
    }

    private fun matchesWordCount(words: Int, raw: String): Boolean {
        val value = raw.trim()
        val range = WordCountRange.parseInput(value) ?: return true
        if (range.isAll) return true
        return when {
            value.startsWith(">") -> range.min?.let { words > it } ?: true
            value.startsWith("<") -> range.max?.let { words < it } ?: true
            else -> range.contains(words)
        }
    }

    private fun matchesReadingStatus(work: Work, selected: Set<ReadingStatus>): Boolean =
        selected.isEmpty() || readingStatusOf(
            completion = work.completion,
            finishedAt = work.finishedAt,
            lastReadAt = work.lastReadAt,
            progress = work.progress,
        ) in selected

    private fun matchesCompletion(value: WorkCompletion, selected: Set<WorkCompletion>): Boolean =
        selected.isEmpty() || selected.any { value.matchesSerializationFilter(it) }

    private fun matchesOrigin(value: LibraryOrigin, selected: Set<LibraryOrigin>): Boolean =
        selected.isEmpty() || value in selected

    private fun matchesAny(value: String, selected: Set<String>, universe: Set<String>): Boolean =
        selected.isEmpty() ||
            isUnconstrained(selected, universe) ||
            selected.any { it.equals(value, ignoreCase = true) }

    /** 多值标签仍要求同时包含所选标签。 */
    private fun matchesAllList(values: List<String>, selected: Set<String>, universe: Set<String>): Boolean =
        selected.isEmpty() ||
            isUnconstrained(selected, universe) ||
            selected.all { candidate -> values.any { it.equals(candidate, ignoreCase = true) } }

    private fun isUnconstrained(selected: Set<String>, universe: Set<String>): Boolean =
        universe.isNotEmpty() && universe.all { candidate -> selected.any { it.equals(candidate, ignoreCase = true) } }

    private fun excludesAny(value: String, excluded: Set<String>): Boolean =
        excluded.any { it.equals(value, ignoreCase = true) }

    private fun excludesAnyList(values: List<String>, excluded: Set<String>): Boolean =
        excluded.isNotEmpty() && values.any { value ->
            val trimmed = value.trim()
            trimmed.isNotEmpty() && excluded.any { it.equals(trimmed, ignoreCase = true) }
        }

    private fun Work.matches(query: String): Boolean {
        val lower = query.lowercase()
        return title.lowercase().contains(lower) ||
            author.lowercase().contains(lower) ||
            summary.lowercase().contains(lower) ||
            (fandoms + relationships + characters + additionalTags + warnings)
                .any { it.lowercase().contains(lower) }
    }
}
