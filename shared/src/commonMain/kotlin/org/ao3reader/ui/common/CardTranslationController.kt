package org.ao3reader.ui.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.TranslationSettings

class CardTranslationController(
    private val translation: TranslationRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val _states = MutableStateFlow<Map<String, CardTranslation>>(emptyMap())
    val states: StateFlow<Map<String, CardTranslation>> = _states

    private var latestSettings: TranslationSettings = TranslationSettings()

    private data class Request(
        val key: String,
        val summary: String,
        val title: String,
        val fandoms: List<String>,
        val relationships: List<String>,
        val tags: List<String>,
        val workId: Long?,
        val settings: TranslationSettings,
    )

    private data class Translated(
        val summary: String?,
        val tags: List<String>?,
        val title: String?,
        val fandoms: List<String>?,
        val relationships: List<String>?,
    )

    private val queue = ArrayDeque<Request>()
    private val queuedKeys = mutableSetOf<String>()
    private var worker: Job? = null

    init {
        scope.launch {
            settings.translationSettings.collect { value ->
                val changed = !translation.hasSameTranslationProfile(latestSettings, value)
                latestSettings = value
                if (changed) {
                    queue.clear()
                    queuedKeys.clear()
                    worker?.cancel()
                    worker = null
                    _states.value = emptyMap()
                }
            }
        }
    }

    fun toggle(
        key: String,
        summary: String,
        tags: List<String>,
        title: String = "",
        fandoms: List<String> = emptyList(),
        relationships: List<String> = emptyList(),
        workId: Long? = null,
    ) {
        val current = _states.value[key]
        if (hasResult(current)) {
            _states.value = _states.value + (key to current!!.copy(showing = !current.showing))
            return
        }
        if (current?.loading == true || key in queuedKeys) return
        queuedKeys += key
        queue.addLast(
            Request(key, summary, title, fandoms, relationships, tags, workId, latestSettings),
        )
        if (worker?.isActive != true) {
            worker = scope.launch { drain() }
        }
    }

    private fun hasResult(state: CardTranslation?): Boolean = state != null &&
        state.error == null &&
        state.hasResult

    private suspend fun drain() {
        while (true) {
            val request = queue.removeFirstOrNull() ?: break
            queuedKeys -= request.key
            _states.value = _states.value + (request.key to CardTranslation(loading = true))
            runCatching { translate(request) }
                .onSuccess { result ->
                    if (!translation.hasSameTranslationProfile(request.settings, latestSettings)) {
                        return@onSuccess
                    }
                    put(
                        request.key,
                        CardTranslation(
                            summary = result.summary,
                            tags = result.tags,
                            title = result.title,
                            fandoms = result.fandoms,
                            relationships = result.relationships,
                            showing = true,
                        ),
                    )
                }
                .onFailure { failure ->
                    if (!translation.hasSameTranslationProfile(request.settings, latestSettings)) {
                        return@onFailure
                    }
                    put(request.key, CardTranslation(error = failure.message ?: "翻译失败"))
                }
        }
    }

    private suspend fun translate(request: Request): Translated {
        val settingsValue = request.settings
        val aiKey = settings.aiApiKey()
        val preview = request.workId == null
        return withContext(Dispatchers.IO) {
            val workId = request.workId ?: TranslationRepository.PREVIEW_WORK_ID
            var firstError: Throwable? = null

            suspend fun <T> attempt(block: suspend () -> T): T? = try {
                block()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                if (firstError == null) firstError = failure
                null
            }

            val summary = if (request.summary.isBlank()) {
                null
            } else {
                attempt {
                    translation.translate(
                        text = request.summary,
                        settings = settingsValue,
                        aiApiKey = aiKey,
                        workId = workId,
                        chapterIndex = -1,
                        paragraphIndex = -1,
                        fieldType = if (preview) "preview_summary" else "summary",
                    )
                }.takeIfTranslatedFrom(request.summary)
            }
            val title = if (request.title.isBlank()) {
                null
            } else {
                attempt {
                    translation.translate(
                        text = request.title,
                        settings = settingsValue,
                        aiApiKey = aiKey,
                        workId = workId,
                        chapterIndex = -1,
                        paragraphIndex = -1,
                        fieldType = if (preview) "preview_title" else "work_title",
                    )
                }.takeIfTranslatedFrom(request.title)
            }
            val fandoms = if (request.fandoms.isEmpty()) {
                null
            } else {
                attempt {
                    translation.translateTags(
                        tags = request.fandoms,
                        settings = settingsValue,
                        aiApiKey = aiKey,
                        workId = workId,
                        fieldType = if (preview) "preview_fandoms" else "tag:fandoms",
                    )
                }.takeIfTranslatedFrom(request.fandoms)
            }
            val relationships = if (request.relationships.isEmpty()) {
                null
            } else {
                attempt {
                    translation.translateTags(
                        tags = request.relationships,
                        settings = settingsValue,
                        aiApiKey = aiKey,
                        workId = workId,
                        fieldType = if (preview) "preview_relationships" else "tag:relationships",
                    )
                }.takeIfTranslatedFrom(request.relationships)
            }
            val tags = if (request.tags.isEmpty()) {
                null
            } else {
                attempt {
                    translation.translateTags(
                        tags = request.tags,
                        settings = settingsValue,
                        aiApiKey = aiKey,
                        workId = workId,
                        fieldType = if (preview) "preview_additional" else "tag:additionalTags",
                    )
                }.takeIfTranslatedFrom(request.tags)
            }
            val result = Translated(summary, tags, title, fandoms, relationships)
            if (result.summary == null && result.tags == null && result.title == null &&
                result.fandoms == null && result.relationships == null
            ) {
                throw firstError ?: IllegalStateException("翻译失败")
            }
            result
        }
    }

    private fun put(key: String, value: CardTranslation) {
        val next = _states.value + (key to value)
        _states.value = if (next.size <= MAX_STATES) {
            next
        } else {
            next.entries.drop(next.size - MAX_STATES).associate { it.key to it.value }
        }
    }

    private companion object {
        /** 状态只用来撑卡片，最多留最近 100 张，避免翻几百页后无限增长。 */
        const val MAX_STATES = 100
    }
}

internal fun String?.takeIfTranslatedFrom(original: String): String? {
    val value = this?.trim().orEmpty()
    return value.takeIf { it.isNotEmpty() && it != original.trim() }
}

internal fun List<String>?.takeIfTranslatedFrom(original: List<String>): List<String>? {
    val values = this ?: return null
    if (values.size != original.size) return values
    val changed = values.indices.any { index ->
        values[index].trim() != original[index].trim()
    }
    return values.takeIf { changed }
}
