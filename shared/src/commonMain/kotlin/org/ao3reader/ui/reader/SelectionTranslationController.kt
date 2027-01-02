package org.ao3reader.ui.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings

data class SelectionTranslationConfig(
    val settings: TranslationSettings,
    val aiApiKey: String,
)

sealed interface SelectionTranslationState {
    data object Idle : SelectionTranslationState
    data class Loading(val text: String) : SelectionTranslationState
    data class Success(val text: String, val translation: String) : SelectionTranslationState
    data class Error(val text: String, val message: String) : SelectionTranslationState
}

val SelectionTranslationState.isOpen: Boolean get() = this !is SelectionTranslationState.Idle

class ReaderSelectionTranslationController(
    private val repository: TranslationRepository,
    private val scope: CoroutineScope,
    private val config: suspend () -> SelectionTranslationConfig,
    private val workId: Long,
    private val chapterIndex: () -> Int,
) {
    private val _state = MutableStateFlow<SelectionTranslationState>(SelectionTranslationState.Idle)
    val state: StateFlow<SelectionTranslationState> = _state

    private var job: Job? = null
    private var requestId = 0L
    private var lastLookup: SelectionLookup? = null

    fun translate(lookup: SelectionLookup) {
        val text = lookup.text.trim()
        if (text.isEmpty()) return
        lastLookup = lookup
        start(text, lookup.paragraphIndex)
    }

    fun retry() {
        lastLookup?.let { start(it.text.trim(), it.paragraphIndex) }
    }

    private fun start(text: String, paragraphIndex: Int) {
        if (text.length > MAX_SELECTION_CHARS) {
            job?.cancel()
            job = null
            requestId++
            _state.value = SelectionTranslationState.Error(
                text,
                "选区过长（超过 $MAX_SELECTION_CHARS 字），请分段翻译",
            )
            return
        }
        job?.cancel()
        val id = ++requestId
        _state.value = SelectionTranslationState.Loading(text)
        job = scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val current = config()
                    if (current.settings.provider == TranslationProviderType.AI && current.aiApiKey.isBlank()) {
                        error("请先在设置中填写 AI API Key")
                    }
                    repository.translate(
                        text = text,
                        settings = current.settings,
                        aiApiKey = current.aiApiKey,
                        workId = workId,
                        chapterIndex = chapterIndex(),
                        paragraphIndex = paragraphIndex,
                        fieldType = SELECTION_FIELD_TYPE,
                    )
                }
            }
            if (id != requestId) return@launch
            _state.value = result.fold(
                onSuccess = { SelectionTranslationState.Success(text, it) },
                onFailure = { failure ->
                    val message = failure.message?.takeIf { it.isNotBlank() }
                        ?: "翻译失败，请检查网络或翻译源设置"
                    SelectionTranslationState.Error(text, message)
                },
            )
        }
    }

    fun dismiss() {
        job?.cancel()
        job = null
        requestId++
        lastLookup = null
        _state.value = SelectionTranslationState.Idle
    }

    private companion object {
        const val MAX_SELECTION_CHARS = 2000
        const val SELECTION_FIELD_TYPE = "selection"
    }
}

internal fun routeSelectionLookup(
    lookup: SelectionLookup,
    dictionary: ReaderDictionaryController?,
    translation: ReaderSelectionTranslationController?,
) {
    if (SelectionClassifier.isSingleWord(lookup.text, lookup.candidates)) {
        translation?.dismiss()
        dictionary?.query(lookup.word)
    } else {
        dictionary?.dismiss()
        translation?.translate(lookup)
    }
}
