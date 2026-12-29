package org.ao3reader.core.data.repository

import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.translation.ReaderTranslationContext
import org.ao3reader.core.translation.TRANSLATION_PROMPT_VERSION
import java.security.MessageDigest

fun translationProfileKey(settings: TranslationSettings): String = sha256(
    buildString {
        append(settings.provider.name)
        append('\u0000').append(settings.sourceLanguage)
        append('\u0000').append(settings.targetLanguage)
        if (settings.provider == TranslationProviderType.AI) {
            append('\u0000').append(settings.aiModel.trim())
            append('\u0000').append(settings.aiBaseUrl.trim().trimEnd('/'))
            append('\u0000').append(settings.aiTemperature)
            append('\u0000').append(sha256(settings.aiPrompt.trim()))
            append('\u0000').append("prompt-v").append(TRANSLATION_PROMPT_VERSION)
            append('\u0000').append("context-v").append(ReaderTranslationContext.PROMPT_VERSION)
        }
    },
)

private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
