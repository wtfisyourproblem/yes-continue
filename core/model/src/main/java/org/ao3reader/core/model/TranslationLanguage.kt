package org.ao3reader.core.model

enum class TranslationLanguage(
    val code: String,
    val displayName: String,
) {
    SIMPLIFIED_CHINESE("zh-CN", "简体中文"),
    TRADITIONAL_CHINESE("zh-TW", "繁体中文"),
    ENGLISH("en", "英语"),
    RUSSIAN("ru", "俄语"),
    JAPANESE("ja", "日语"),
    KOREAN("ko", "韩语"),
    SPANISH("es", "西班牙语"),
    PORTUGUESE("pt", "葡萄牙语"),
    FRENCH("fr", "法语"),
    GERMAN("de", "德语"),
    ;

    companion object {
        const val AUTO_CODE: String = "auto"

        /** 目标语言下拉可选项；顺序即界面的展示顺序。 */
        val targets: List<TranslationLanguage> = entries.toList()

        fun fromCode(raw: String?): TranslationLanguage? {
            val value = raw?.trim()?.lowercase()?.replace('_', '-').orEmpty()
            if (value.isEmpty()) return null
            entries.firstOrNull { it.code.lowercase() == value }?.let { return it }
            return when (value) {
                "zh", "zh-hans", "zh-chs", "cn", "chinese" -> SIMPLIFIED_CHINESE
                "zh-hant", "zh-hk", "zh-tw", "traditional-chinese" -> TRADITIONAL_CHINESE

                "en-us", "en-gb", "english" -> ENGLISH
                "ru-ru", "russian" -> RUSSIAN
                "ja-jp", "jp", "japanese" -> JAPANESE
                "ko-kr", "kr", "korean" -> KOREAN
                "es-es", "es-419", "spanish" -> SPANISH
                "pt-br", "pt-pt", "portuguese" -> PORTUGUESE
                "fr-fr", "french" -> FRENCH
                "de-de", "german" -> GERMAN
                else -> null
            }
        }

        fun isValidTarget(raw: String?): Boolean = fromCode(raw) != null

        /** 目标语言归一化：未知或损坏值统一回退简体中文。 */
        fun normalizeTarget(raw: String?): String = fromCode(raw)?.code ?: SIMPLIFIED_CHINESE.code

        fun normalizeSource(raw: String?): String {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty() || value.equals(AUTO_CODE, ignoreCase = true)) return AUTO_CODE
            return fromCode(value)?.code ?: AUTO_CODE
        }

        fun sourceLabel(raw: String?): String {
            val code = normalizeSource(raw)
            if (code == AUTO_CODE) return "自动检测"
            return fromCode(code)?.displayName ?: "自动检测"
        }

        fun targetLabel(raw: String?): String = fromCode(raw)?.displayName ?: SIMPLIFIED_CHINESE.displayName
    }
}
