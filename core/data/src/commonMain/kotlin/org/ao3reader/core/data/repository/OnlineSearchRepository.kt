package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchQuery

class OnlineSearchRepository(
    private val session: OnlineSessionController,
) {
    private val client: Ao3Client get() = session.client

    suspend fun search(query: SearchQuery, page: Int): OnlineSearchPage = withContext(Dispatchers.IO) {
        try {
            client.search(query, page)
        } catch (failure: Exception) {
            session.noteFailure(failure)
            throw failure
        }
    }

    suspend fun catalog(): SearchCatalog = withContext(Dispatchers.IO) {
        try {
            client.searchCatalog()
        } catch (failure: Exception) {
            session.noteFailure(failure)
            SearchCatalog()
        }
    }

    suspend fun suggestions(type: String, term: String): TagSuggestionResult = withContext(Dispatchers.IO) {
        val query = term.trim()
        if (query.length < 2) return@withContext TagSuggestionResult()
        if (type !in setOf("fandom", "relationship", "character", "freeform")) {
            return@withContext TagSuggestionResult(error = "不支持的标签类型。")
        }
        try {
            val items = withTimeoutOrNull(20_000L) {
                client.suggestions(type, query)
            }
            if (items == null) {
                TagSuggestionResult(error = "获取 AO3 标签建议超时，请检查网络后重试。")
            } else {
                TagSuggestionResult(items = items)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val challenge = failure is Ao3ChallengeRequiredException || client.challenge != null
            session.noteFailure(failure)
            TagSuggestionResult(
                error = failure.toUserMessage(),
                needsVerification = challenge,
            )
        }
    }
}
