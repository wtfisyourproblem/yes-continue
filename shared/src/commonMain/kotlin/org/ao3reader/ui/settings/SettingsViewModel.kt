package org.ao3reader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.core.model.EinkUiSettings
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.platform.isIosPlatform

data class TranslationTestResult(
    val provider: TranslationProviderType,
    val ok: Boolean,
    val detail: String,
)

class SettingsViewModel(
    private val settings: SettingsRepository,
    private val translation: TranslationRepository,
) : ViewModel() {
    private val _translation = MutableStateFlow(TranslationSettings())
    val translationSettings: StateFlow<TranslationSettings> = _translation
    private val _appearance = MutableStateFlow(AppearanceSettings())
    val appearance: StateFlow<AppearanceSettings> = _appearance
    private val _aiKey = MutableStateFlow("")
    val aiKey: StateFlow<String> = _aiKey
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _einkUi = MutableStateFlow(EinkUiSettings())
    val einkUi: StateFlow<EinkUiSettings> = _einkUi

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing

    private val _testResult = MutableStateFlow<TranslationTestResult?>(null)
    val testResult: StateFlow<TranslationTestResult?> = _testResult

    private var testToken = 0
    private var testJob: Job? = null

    init {
        viewModelScope.launch { _translation.value = settings.translationSettings.first() }
        viewModelScope.launch { _appearance.value = settings.appearance.first() }
        viewModelScope.launch { _einkUi.value = settings.einkUiSettings.first() }
        _aiKey.value = settings.aiApiKey()
    }

    val recommendEnabled: StateFlow<Boolean> = settings.recommendEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setRecommendEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setRecommendEnabled(enabled) }
    }

    /** 与 [updateAppearance] 同一模式：先改内存值让界面立刻响应，再异步落盘。 */
    fun updateEinkUi(value: EinkUiSettings) {
        _einkUi.value = value
        viewModelScope.launch { settings.updateEinkUiSettings(value) }
    }

    fun updateTranslation(value: TranslationSettings) {
        _translation.value = value
        viewModelScope.launch { settings.updateTranslation(value) }
    }

    /** 与 [updateTranslation] 同一模式：先改内存值让界面立刻响应，再异步落盘。 */
    fun updateAppearance(value: AppearanceSettings) {
        _appearance.value = value
        viewModelScope.launch { settings.updateAppearance(value) }
    }

    fun selectProvider(
        provider: TranslationProviderType,
        aiKey: String,
    ) {
        updateTranslation(_translation.value.copy(provider = provider))
        testTranslation(aiKey)
    }

    fun testTranslation(aiKey: String, delayMs: Long = 0) {
        testJob?.cancel()
        val token = ++testToken
        val provider = _translation.value.provider
        testJob = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            if (token != testToken) return@launch
            _testing.value = true
            val outcome = runCatching {
                translation.testConnection(
                    settings = _translation.value,
                    aiApiKey = aiKey.trim(),
                )
            }
            if (token != testToken) return@launch
            _testing.value = false
            outcome.onSuccess {
                _testResult.value = TranslationTestResult(provider, true, it)
            }.onFailure {
                _testResult.value = TranslationTestResult(provider, false, it.message ?: "未知错误")
            }
        }
    }

    fun dismissTestStatus() {
        testToken++
        testJob?.cancel()
        testJob = null
        _testing.value = false
        _testResult.value = null
    }

    fun saveAiKey(aiKey: String, notify: Boolean = true) {
        val key = aiKey.trim()
        _aiKey.value = key
        settings.saveAiApiKey(key)
        if (notify) {
            val vault = if (isIosPlatform) "iOS Keychain" else "Android Keystore"
            _message.value = "大模型 API Key 已保存（$vault 加密）。"
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
