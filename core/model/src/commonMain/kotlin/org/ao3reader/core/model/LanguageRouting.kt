package org.ao3reader.core.model

enum class LanguageRoute { ZH_HANS, EN, OTHER, UNKNOWN }

enum class LanguageEvidence {
    WORK_LANGUAGE,
    PARAGRAPH_TAG,
    DOCUMENT_METADATA,
    TRANSLATION_TARGET,
    GENERATED_TEXT,
    SCRIPT_HEURISTIC,
    NONE,
}

data class LanguageDecision(
    val route: LanguageRoute,
    val normalizedTag: String?,
    val evidence: LanguageEvidence,
    val reasonCode: String,
)

object LayoutLanguageRouter {
    const val REASON_WORK_LANGUAGE = "WORK_LANGUAGE"
    const val REASON_TRANSLATION_TARGET = "TRANSLATION_TARGET"
    const val REASON_PARAGRAPH_TAG = "PARAGRAPH_TAG"
    const val REASON_GENERATED_TEXT = "GENERATED_TEXT"
    const val REASON_DOCUMENT_LANGUAGE = "DOCUMENT_LANGUAGE"
    const val REASON_SCRIPT_HEURISTIC = "SCRIPT_HEURISTIC"
    const val REASON_NO_EVIDENCE = "NO_EVIDENCE"

    private const val MAX_TAG_LENGTH = 64
    private val SIMPLIFIED_REGIONS = setOf("CN", "SG")
    private val TRADITIONAL_REGIONS = setOf("TW", "HK", "MO")

    fun normalizeTag(raw: String?): String? {
        val candidate = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TAG_LENGTH } ?: return null
        if (candidate.any { it.code > 0x7F || it.isISOControl() }) return null
        val parts = candidate.replace('_', '-').split('-').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val lang = parts[0].lowercase()
        if (lang.length !in 2..3 || !lang.all { it in 'a'..'z' } || lang == "und") return null
        var idx = 1
        var script: String? = null
        var region: String? = null
        val rest = mutableListOf<String>()
        if (idx < parts.size && parts[idx].length == 4 && parts[idx].all { it.isLetter() }) {
            val s = parts[idx++].lowercase()
            script = s.replaceFirstChar { it.uppercaseChar() }
        }
        if (idx < parts.size && ((parts[idx].length == 2 && parts[idx].all { it.isLetter() }) ||
                (parts[idx].length == 3 && parts[idx].all { it.isDigit() }))
        ) {
            region = parts[idx++].uppercase()
        }
        while (idx < parts.size) {
            val sub = parts[idx++]
            if (sub.all { it.isLetterOrDigit() }) rest += sub.lowercase()
        }
        return buildString {
            append(lang)
            if (script != null) append('-').append(script)
            if (region != null) append('-').append(region)
            rest.forEach { append('-').append(it) }
        }
    }

    fun routeOf(normalizedTag: String): LanguageRoute {
        val parts = normalizedTag.split('-')
        val language = parts.firstOrNull()?.lowercase().orEmpty()
        var script = ""
        var country = ""
        for (i in 1 until parts.size) {
            val p = parts[i]
            if (script.isEmpty() && p.length == 4 && p.all { it.isLetter() }) {
                script = p
            } else if (country.isEmpty() && ((p.length == 2 && p.all { it.isLetter() }) ||
                    (p.length == 3 && p.all { it.isDigit() }))
            ) {
                country = p.uppercase()
            }
        }
        return when (language) {
            "en" -> LanguageRoute.EN
            "zh" -> when {
                script.equals("Hans", ignoreCase = true) -> LanguageRoute.ZH_HANS
                script.equals("Hant", ignoreCase = true) -> LanguageRoute.OTHER
                country in SIMPLIFIED_REGIONS -> LanguageRoute.ZH_HANS
                country in TRADITIONAL_REGIONS -> LanguageRoute.OTHER
                country.isNotEmpty() -> LanguageRoute.OTHER
                else -> LanguageRoute.UNKNOWN
            }
            "" -> LanguageRoute.UNKNOWN
            else -> LanguageRoute.OTHER
        }
    }

    fun decideForWork(route: LanguageRoute): LanguageDecision =
        LanguageDecision(route, null, LanguageEvidence.WORK_LANGUAGE, REASON_WORK_LANGUAGE)

    fun decideForWork(languageTag: String?): LanguageDecision {
        val tag = normalizeTag(languageTag) ?: return decideForWork(LanguageRoute.UNKNOWN)
        val route = if (tag.substringBefore('-') == "zh") LanguageRoute.ZH_HANS else routeOf(tag)
        return decideForWork(route).copy(normalizedTag = tag)
    }

    fun decideSource(
        paragraphTag: String?,
        documentTag: String?,
        text: CharSequence = "",
    ): LanguageDecision {
        normalizeTag(paragraphTag)?.let {
            return decisionFor(it, LanguageEvidence.PARAGRAPH_TAG, REASON_PARAGRAPH_TAG)
        }
        normalizeTag(documentTag)?.let {
            return decisionFor(it, LanguageEvidence.DOCUMENT_METADATA, REASON_DOCUMENT_LANGUAGE)
        }
        return scriptDecision(text)
    }

    fun decideTranslation(
        targetTag: String?,
        text: CharSequence = "",
    ): LanguageDecision {
        normalizeTag(targetTag)?.let {
            return decisionFor(it, LanguageEvidence.TRANSLATION_TARGET, REASON_TRANSLATION_TARGET)
        }
        return scriptDecision(text)
    }

    fun decideGenerated(languageTag: String?, text: CharSequence = ""): LanguageDecision {
        normalizeTag(languageTag)?.let {
            return decisionFor(it, LanguageEvidence.GENERATED_TEXT, REASON_GENERATED_TEXT)
        }
        return scriptDecision(text)
    }

    private fun decisionFor(tag: String, evidence: LanguageEvidence, reason: String): LanguageDecision =
        LanguageDecision(routeOf(tag), tag, evidence, reason)

    fun scriptDecision(text: CharSequence): LanguageDecision {
        var index = 0
        while (index < text.length) {
            val code = unicodeCodePointAt(text, index)
            if (isKanaOrHangul(code)) {
                return LanguageDecision(
                    LanguageRoute.OTHER, null, LanguageEvidence.SCRIPT_HEURISTIC, REASON_SCRIPT_HEURISTIC,
                )
            }
            index += unicodeCharCount(code)
        }
        return LanguageDecision(LanguageRoute.UNKNOWN, null, LanguageEvidence.NONE, REASON_NO_EVIDENCE)
    }

    private fun isKanaOrHangul(code: Int): Boolean =
        code in 0x3040..0x30FF || // 平假名 + 片假名
            code in 0x31F0..0x31FF || // 片假名扩展
            code in 0xAC00..0xD7AF || // 韩文音节
            code in 0x1100..0x11FF || // 韩文字母
            code in 0x3130..0x318F // 韩文兼容字母
}
