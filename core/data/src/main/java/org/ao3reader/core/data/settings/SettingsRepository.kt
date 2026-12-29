package org.ao3reader.core.data.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.ao3reader.core.model.AiPreset
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.core.model.AutoPageSpeed
import org.ao3reader.core.model.EinkUiSettings
import org.ao3reader.core.model.PageMode
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationLanguage
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.TranslationTextColor

private val Context.settingsStore by preferencesDataStore(name = "reader_settings")

/** 语言配置的存储结构版本：1 = 已从「固定英译中」迁移到可选语言。 */
private const val TRANSLATION_LANGUAGE_VERSION_CURRENT = 1

private const val LEGACY_FORCED_SOURCE_LANGUAGE = "en"

internal fun resolveStoredSourceLanguage(raw: String?, languageVersion: Int): String {
    if (languageVersion < TRANSLATION_LANGUAGE_VERSION_CURRENT &&
        (raw == null || raw.trim().equals(LEGACY_FORCED_SOURCE_LANGUAGE, ignoreCase = true))
    ) {
        return TranslationLanguage.AUTO_CODE
    }
    return TranslationLanguage.normalizeSource(raw)
}

class SettingsRepository(private val context: Context) {
    private val migrationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        migrationScope.launch { migrateTranslationLanguagesOnce() }
    }

    private object Keys {
        val fontSize = floatPreferencesKey("font_size")
        val lineHeight = floatPreferencesKey("line_height")
        val margin = intPreferencesKey("margin")
        val brightness = floatPreferencesKey("brightness")
        val preserveStyles = booleanPreferencesKey("reader_preserve_styles")
        val paragraphIndent = booleanPreferencesKey("reader_paragraph_indent")
        val bodyTextColor = stringPreferencesKey("reader_body_text_color")
        /** 纸面底色（[ReaderBackground] 的 name）。键缺失 = 纯白。 */
        val background = stringPreferencesKey("reader_background")
        /** 全站背景色（[ReaderBackground] 的 name）。键缺失 = 纯白。 */
        val appBackground = stringPreferencesKey("app_background")
        val appSyncReaderBackground = booleanPreferencesKey("app_background_sync_reader")
        val ink = stringPreferencesKey("reader_ink")
        val pageMode = stringPreferencesKey("reader_page_mode")
        val pageTurnEffect = stringPreferencesKey("reader_page_turn_effect")
        /** 定时自动翻页：开关与间隔（秒/页）。键缺失 = 关闭 / 15 秒，与"新增功能默认关闭"一致。 */
        val autoPageEnabled = booleanPreferencesKey("reader_auto_page_enabled")
        val autoPageIntervalSeconds = intPreferencesKey("reader_auto_page_interval_seconds")
        val provider = stringPreferencesKey("translation_provider")
        val sourceLanguage = stringPreferencesKey("translation_source")
        val targetLanguage = stringPreferencesKey("translation_target")
        val translationLanguageVersion = intPreferencesKey("translation_language_version")
        val batchParagraphs = intPreferencesKey("translation_batch_paragraphs")
        val batchCharacters = intPreferencesKey("translation_batch_characters")
        val requestRate = floatPreferencesKey("translation_request_rate")
        val aiPreset = stringPreferencesKey("translation_ai_preset")
        val aiBaseUrl = stringPreferencesKey("translation_ai_base_url")
        val aiModel = stringPreferencesKey("translation_ai_model")
        val aiTemperature = floatPreferencesKey("translation_ai_temperature")
        val aiMaxTokens = intPreferencesKey("translation_ai_max_tokens")
        val aiPrompt = stringPreferencesKey("translation_ai_prompt")
        val aiBatchParagraphs = intPreferencesKey("translation_ai_batch_paragraphs")
        val aiBatchCharacters = intPreferencesKey("translation_ai_batch_characters")
        val sectionCharacters = intPreferencesKey("translation_section_characters")
        val textColor = stringPreferencesKey("translation_text_color")
        val readerTextColor = stringPreferencesKey("translation_reader_text_color")
        val syncReaderColor = booleanPreferencesKey("translation_sync_reader_color")
        val displayMode = stringPreferencesKey("translation_display_mode")
        val readerDisplayMode = stringPreferencesKey("translation_reader_display_mode")
        val recommendProfileEnabled = booleanPreferencesKey("recommend_profile_enabled")
        val recommendEnabled = booleanPreferencesKey("recommend_enabled")
        val notificationPermissionAsked = booleanPreferencesKey("notification_permission_asked")
        val readingStatsEnabled = booleanPreferencesKey("reading_stats_enabled")
        val einkUiMode = stringPreferencesKey("eink_ui_mode")
        /** 正文中文字体（[ReaderBodyFont.storageId]）。键缺失 = 系统默认，升级后零变化。 */
        val chineseFont = stringPreferencesKey("reader_chinese_font")
        /** 正文英文字体（[ReaderBodyFont.storageId]）。键缺失 = 系统默认，升级后零变化。 */
        val englishFont = stringPreferencesKey("reader_english_font")
    }

    val readerSettings: Flow<ReaderSettings> = context.settingsStore.data.map { prefs ->
        ReaderSettings(
            preserveStyles = prefs[Keys.preserveStyles] ?: true,
            paragraphIndent = prefs[Keys.paragraphIndent] ?: true,
            bodyTextColor = prefs[Keys.bodyTextColor].toTranslationTextColor(),
            fontSizeSp = prefs[Keys.fontSize] ?: 19f,
            lineHeight = prefs[Keys.lineHeight] ?: 1.7f,
            marginDp = prefs[Keys.margin] ?: 24,
            brightness = if (prefs.contains(Keys.brightness)) prefs[Keys.brightness] else null,
            pageMode = runCatching {
                PageMode.valueOf(prefs[Keys.pageMode] ?: PageMode.PAGED.name)
            }.getOrDefault(PageMode.PAGED),
            pageTurnEffect = runCatching {
                PageTurnEffect.valueOf(prefs[Keys.pageTurnEffect] ?: PageTurnEffect.NONE.name)
            }.getOrDefault(PageTurnEffect.NONE),
            ink = ReaderInk.from(prefs[Keys.ink]),
            background = ReaderBackground.from(prefs[Keys.background]),
            autoPageEnabled = prefs[Keys.autoPageEnabled] ?: false,
            autoPageIntervalSeconds =
                AutoPageSpeed.fromSeconds(prefs[Keys.autoPageIntervalSeconds]).seconds,
            chineseFont = ReaderBodyFont.fromStored(prefs[Keys.chineseFont]),
            englishFont = ReaderBodyFont.fromStored(prefs[Keys.englishFont]),
        )
    }

    val appearance: Flow<AppearanceSettings> = context.settingsStore.data.map { prefs ->
        AppearanceSettings(
            background = ReaderBackground.from(prefs[Keys.appBackground]),
            syncReaderBackground = prefs[Keys.appSyncReaderBackground] ?: false,
        )
    }

    val translationSettings: Flow<TranslationSettings> = context.settingsStore.data.map { prefs ->
        TranslationSettings(
            provider = TranslationProviderType.fromStored(prefs[Keys.provider]),
            sourceLanguage = resolveStoredSourceLanguage(
                prefs[Keys.sourceLanguage],
                prefs[Keys.translationLanguageVersion] ?: 0,
            ),
            targetLanguage = TranslationLanguage.normalizeTarget(prefs[Keys.targetLanguage]),
            batchParagraphs = prefs[Keys.batchParagraphs] ?: 8,
            batchCharacters = prefs[Keys.batchCharacters] ?: 1600,
            requestRate = prefs[Keys.requestRate] ?: 0.5f,
            aiPreset = AiPreset.from(prefs[Keys.aiPreset]),
            aiBaseUrl = prefs[Keys.aiBaseUrl] ?: "https://api.openai.com/v1",
            aiModel = prefs[Keys.aiModel] ?: "gpt-4o-mini",
            aiTemperature = prefs[Keys.aiTemperature] ?: 0.2f,
            aiMaxTokens = prefs[Keys.aiMaxTokens] ?: 0,
            aiPrompt = "",
            aiBatchParagraphs = prefs[Keys.aiBatchParagraphs] ?: 10,
            aiBatchCharacters = prefs[Keys.aiBatchCharacters] ?: 3000,
            sectionCharacters = prefs[Keys.sectionCharacters] ?: 3000,
            textColor = prefs[Keys.textColor].toTranslationTextColor(),
            readerTextColor = prefs[Keys.readerTextColor].toTranslationTextColor(),
            syncReaderColor = prefs[Keys.syncReaderColor] ?: false,
            displayMode = TranslationDisplayMode.from(prefs[Keys.displayMode]),
            readerDisplayMode = TranslationDisplayMode.from(prefs[Keys.readerDisplayMode]),
        )
    }

    val recommendProfileEnabled: Flow<Boolean> = context.settingsStore.data.map { prefs ->
        prefs[Keys.recommendProfileEnabled] ?: true
    }

    suspend fun setRecommendProfileEnabled(enabled: Boolean) {
        context.settingsStore.edit { prefs -> prefs[Keys.recommendProfileEnabled] = enabled }
    }

    val recommendEnabled: Flow<Boolean> = context.settingsStore.data.map { prefs ->
        prefs[Keys.recommendEnabled] ?: true
    }

    suspend fun setRecommendEnabled(enabled: Boolean) {
        context.settingsStore.edit { prefs -> prefs[Keys.recommendEnabled] = enabled }
    }

    val notificationPermissionAsked: Flow<Boolean> = context.settingsStore.data.map { prefs ->
        prefs[Keys.notificationPermissionAsked] ?: false
    }

    suspend fun markNotificationPermissionAsked() {
        context.settingsStore.edit { prefs -> prefs[Keys.notificationPermissionAsked] = true }
    }

    val readingStatsEnabled: Flow<Boolean> = context.settingsStore.data.map { prefs ->
        prefs[Keys.readingStatsEnabled] ?: true
    }

    suspend fun setReadingStatsEnabled(enabled: Boolean) {
        context.settingsStore.edit { prefs -> prefs[Keys.readingStatsEnabled] = enabled }
    }

    val einkUiSettings: Flow<EinkUiSettings> = context.settingsStore.data.map { prefs ->
        EinkUiSettings(
            mode = EinkUiSettings.modeFrom(prefs[Keys.einkUiMode]),
        )
    }

    suspend fun updateEinkUiSettings(value: EinkUiSettings) {
        context.settingsStore.edit { prefs ->
            prefs[Keys.einkUiMode] = value.mode.name
        }
    }

    suspend fun updateReader(settings: ReaderSettings) {
        context.settingsStore.edit { prefs ->
            prefs[Keys.fontSize] = settings.fontSizeSp
            prefs[Keys.lineHeight] = settings.lineHeight
            prefs[Keys.margin] = settings.marginDp
            val brightness = settings.brightness
            if (brightness == null) prefs.remove(Keys.brightness) else prefs[Keys.brightness] = brightness
            prefs[Keys.preserveStyles] = settings.preserveStyles
            prefs[Keys.paragraphIndent] = settings.paragraphIndent
            prefs[Keys.bodyTextColor] = settings.bodyTextColor.name
            prefs[Keys.background] = settings.background.name
            prefs[Keys.ink] = settings.ink.name
            prefs[Keys.pageMode] = settings.pageMode.name
            prefs[Keys.pageTurnEffect] = settings.pageTurnEffect.name
            prefs[Keys.autoPageEnabled] = settings.autoPageEnabled
            prefs[Keys.autoPageIntervalSeconds] = settings.autoPageIntervalSeconds
            prefs[Keys.chineseFont] = settings.chineseFont.storageId
            prefs[Keys.englishFont] = settings.englishFont.storageId
        }
    }

    suspend fun updateAppearance(value: AppearanceSettings) {
        context.settingsStore.edit { prefs ->
            prefs[Keys.appBackground] = value.background.name
            prefs[Keys.appSyncReaderBackground] = value.syncReaderBackground
        }
    }

    suspend fun updateTranslation(settings: TranslationSettings) {
        context.settingsStore.edit { prefs ->
            prefs[Keys.provider] = settings.provider.name
            prefs[Keys.sourceLanguage] = TranslationLanguage.normalizeSource(settings.sourceLanguage)
            prefs[Keys.targetLanguage] = TranslationLanguage.normalizeTarget(settings.targetLanguage)
            prefs[Keys.translationLanguageVersion] = TRANSLATION_LANGUAGE_VERSION_CURRENT
            prefs[Keys.batchParagraphs] = settings.batchParagraphs
            prefs[Keys.batchCharacters] = settings.batchCharacters
            prefs[Keys.requestRate] = settings.requestRate
            prefs[Keys.aiPreset] = settings.aiPreset.name
            prefs[Keys.aiBaseUrl] = settings.aiBaseUrl
            prefs[Keys.aiModel] = settings.aiModel
            prefs[Keys.aiTemperature] = settings.aiTemperature
            prefs[Keys.aiMaxTokens] = settings.aiMaxTokens
            prefs.remove(Keys.aiPrompt)
            prefs[Keys.aiBatchParagraphs] = settings.aiBatchParagraphs
            prefs[Keys.aiBatchCharacters] = settings.aiBatchCharacters
            prefs[Keys.sectionCharacters] = settings.sectionCharacters
            prefs[Keys.textColor] = settings.textColor.name
            prefs[Keys.readerTextColor] = settings.readerTextColor.name
            prefs[Keys.syncReaderColor] = settings.syncReaderColor
            prefs[Keys.displayMode] = settings.displayMode.name
            prefs[Keys.readerDisplayMode] = settings.readerDisplayMode.name
        }
    }

    private suspend fun migrateTranslationLanguagesOnce() {
        context.settingsStore.edit { prefs ->
            val version = prefs[Keys.translationLanguageVersion] ?: 0
            if (version >= TRANSLATION_LANGUAGE_VERSION_CURRENT) return@edit
            val rawSource = prefs[Keys.sourceLanguage]
            prefs[Keys.sourceLanguage] =
                if (rawSource == null ||
                    rawSource.trim().equals(LEGACY_FORCED_SOURCE_LANGUAGE, ignoreCase = true)
                ) {
                    TranslationLanguage.AUTO_CODE
                } else {
                    TranslationLanguage.normalizeSource(rawSource)
                }
            prefs[Keys.targetLanguage] = TranslationLanguage.normalizeTarget(prefs[Keys.targetLanguage])
            prefs[Keys.translationLanguageVersion] = TRANSLATION_LANGUAGE_VERSION_CURRENT
        }
    }

    fun aiApiKey(): String = SecretStore.load(context, SecretStore.AI_KEY)

    fun saveAiApiKey(value: String) {
        if (value.isBlank()) SecretStore.clear(context, SecretStore.AI_KEY)
        else SecretStore.save(context, SecretStore.AI_KEY, value)
    }
}

private fun String?.toTranslationTextColor(): TranslationTextColor =
    this?.let { raw -> runCatching { TranslationTextColor.valueOf(raw) }.getOrNull() }
        ?: TranslationTextColor.GRAY
