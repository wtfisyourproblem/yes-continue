package org.ao3reader.core.data.online

import okhttp3.HttpUrl
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.excludedTagNames

internal const val AO3_BASE = "https://archiveofourown.org"

internal fun siteUrlBuilder(): HttpUrl.Builder = SiteEndpoint.baseHttpUrl().newBuilder()

internal fun buildSearchUrl(query: SearchQuery, page: Int): String =
    siteUrlBuilder()
        .addPathSegments("works/search")
        .apply {
            addIf("work_search[query]", query.anyField)
            addIf("work_search[title]", query.title)
            addIf("work_search[creators]", query.creator)
            addUpdatedDate(query.date)
            if (query.completion != CompletionFilter.ALL) addIf("work_search[complete]", query.completion.ao3Value)
            if (query.crossovers != CrossoverFilter.INCLUDE) addIf("work_search[crossover]", query.crossovers.ao3Value)
            if (query.singleChapter) addQueryParameter("work_search[single_chapter]", "1")
            addIf("work_search[word_count]", query.wordCount)
            addIf("work_search[language_id]", query.language)
            addIf("work_search[fandom_names]", query.fandoms)
            addIf("work_search[rating_ids]", query.rating)
            query.warnings.forEach { addQueryParameter("work_search[archive_warning_ids][]", it) }
            query.categories.forEach { addQueryParameter("work_search[category_ids][]", it) }
            addIf("work_search[character_names]", query.characters)
            addIf("work_search[relationship_names]", query.relationships)
            addIf("work_search[freeform_names]", query.additionalTags)
            addIf("work_search[excluded_tag_names]", query.excludedTagNames())
            addQueryParameter("work_search[sort_column]", query.sort.ao3Value)
            addQueryParameter("work_search[sort_direction]", query.direction.ao3Value)
            if (page > 1) addQueryParameter("page", page.toString())
            addQueryParameter("commit", "Search")
        }
        .build()
        .toString()

private fun HttpUrl.Builder.addIf(name: String, value: String) {
    if (value.isNotBlank()) addQueryParameter(name, value)
}
