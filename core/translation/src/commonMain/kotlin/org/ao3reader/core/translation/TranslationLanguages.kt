package org.ao3reader.core.translation

import org.ao3reader.core.model.TranslationLanguage
import org.ao3reader.core.model.TranslationProviderType

const val TRANSLATION_PROMPT_VERSION: Int = 7

data class TranslationProviderCapability(
    val supportsAutoDetect: Boolean,
    val sources: Set<String>,
    val targets: Set<String>,
    val returnsDetectedLanguage: Boolean,
    val supportsBatch: Boolean,
) {
    fun supports(sourceLanguage: String, targetLanguage: String): Boolean {
        val target = TranslationLanguage.fromCode(targetLanguage) ?: return false
        val source = TranslationLanguage.normalizeSource(sourceLanguage)
        if (source == TranslationLanguage.AUTO_CODE) return supportsAutoDetect && target.code in targets
        val sourceCode = TranslationLanguage.fromCode(source) ?: return false
        return sourceCode.code in sources && target.code in targets
    }
}

private val ALL_LANGUAGES: Set<String> =
    TranslationLanguage.targets.map { it.code }.toSet()

private val DEFAULT_CAPABILITY = TranslationProviderCapability(
    supportsAutoDetect = true,
    sources = ALL_LANGUAGES,
    targets = ALL_LANGUAGES,
    returnsDetectedLanguage = false,
    supportsBatch = true,
)

internal fun TranslationProviderType.capability(): TranslationProviderCapability = when (this) {
    TranslationProviderType.GOOGLE_FREE,
    -> DEFAULT_CAPABILITY.copy(supportsBatch = false)

    TranslationProviderType.BING,
    TranslationProviderType.TENCENT,
    TranslationProviderType.AI,
    -> DEFAULT_CAPABILITY
}

internal fun providerSupports(
    provider: TranslationProviderType,
    sourceLanguage: String,
    targetLanguage: String,
): Boolean = provider.capability().supports(sourceLanguage, targetLanguage)

internal fun bingLanguage(language: String): String = when (val code = canonical(language)) {
    TranslationLanguage.AUTO_CODE -> ""
    TranslationLanguage.SIMPLIFIED_CHINESE.code -> "zh-Hans"
    TranslationLanguage.TRADITIONAL_CHINESE.code -> "zh-Hant"
    else -> code
}

internal fun tencentLanguage(language: String): String = when (val code = canonical(language)) {
    TranslationLanguage.AUTO_CODE -> "auto"
    TranslationLanguage.SIMPLIFIED_CHINESE.code -> "zh"
    else -> code
}

internal fun googleLanguage(language: String): String = canonical(language)

private fun canonical(language: String): String {
    val value = language.trim()
    if (value.equals(TranslationLanguage.AUTO_CODE, ignoreCase = true)) {
        return TranslationLanguage.AUTO_CODE
    }
    return TranslationLanguage.fromCode(value)?.code ?: value.lowercase()
}
