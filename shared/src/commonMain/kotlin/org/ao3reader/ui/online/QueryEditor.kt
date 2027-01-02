package org.ao3reader.ui.online

import androidx.compose.runtime.MutableState
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.model.SearchQuery

interface QueryEditor {
    fun update(transform: (SearchQuery) -> SearchQuery)

    suspend fun suggest(type: String, term: String): TagSuggestionResult
}

class VmQueryEditor(private val vm: OnlineViewModel) : QueryEditor {
    override fun update(transform: (SearchQuery) -> SearchQuery) = vm.updateQuery(transform)

    override suspend fun suggest(type: String, term: String): TagSuggestionResult =
        vm.suggestions(type, term)
}

class StateQueryEditor(
    private val state: MutableState<SearchQuery>,
    private val suggestImpl: suspend (String, String) -> TagSuggestionResult,
) : QueryEditor {
    override fun update(transform: (SearchQuery) -> SearchQuery) {
        state.value = transform(state.value)
    }

    override suspend fun suggest(type: String, term: String): TagSuggestionResult =
        suggestImpl(type, term)
}
