package org.ao3reader.core.model

import java.util.Locale

enum class WorkLanguageClass { CHINESE, ENGLISH, OTHER, UNKNOWN }

object WorkLanguagePolicy {

    fun classify(raw: String?): WorkLanguageClass {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (value.isEmpty() || value == "und") return WorkLanguageClass.UNKNOWN
        return when {
            value.contains("中文") || value.contains("chinese") ||
                value.startsWith("zh") -> WorkLanguageClass.CHINESE
            value == "en" || value.startsWith("en-") || value.startsWith("en_") ||
                value.contains("english") -> WorkLanguageClass.ENGLISH
            else -> WorkLanguageClass.OTHER
        }
    }

    /** 作品级语言只规范化一次。保留显式地区，避免把其他语种降级为英语。 */
    fun layoutTag(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-') ?: return null
        if (value.isBlank() || value == "und") return null
        if (value == "português brasileiro") return "pt-BR"
        if (value == "português europeu") return "pt-PT"
        // 只接受合法的短语言代码开头，避免把 English / Deutsch 当成 BCP 47 标签。
        val head = value.substringBefore('-')
        if (head.length in 2..3 && head.all { it in 'a'..'z' }) {
            val tag = LayoutLanguageRouter.normalizeTag(value) ?: return null
            return if (tag == "zh") "zh-Hans" else tag
        }
        return when (classify(value)) {
            WorkLanguageClass.CHINESE -> "zh-Hans"
            WorkLanguageClass.ENGLISH -> "en"
            else -> RecommendLanguage.exactCode(value)
        }
    }

    fun bodyLayoutTag(text: CharSequence): String? {
        var hanzi = 0
        var latin = 0
        var index = 0
        while (index < text.length) {
            val code = Character.codePointAt(text, index)
            if (isKanaOrHangul(code)) return null
            if (isCjkIdeograph(code)) hanzi++ else if (isLatinLetter(code)) latin++
            index += Character.charCount(code)
        }
        return when {
            hanzi == 0 && latin == 0 -> null
            hanzi * 4 >= latin -> "zh-Hans"
            else -> "en"
        }
    }

    private fun isLatinLetter(code: Int): Boolean =
        code in 0x0041..0x005A || // A-Z
            code in 0x0061..0x007A || // a-z
            code in 0x00C0..0x024F || // Latin-1 Supplement + Extended-A/B（Português / Français）
            code in 0x1E00..0x1EFF // Latin Extended Additional

    private fun isCjkIdeograph(code: Int): Boolean =
        code in 0x3400..0x4DBF || // CJK 扩展 A
            code in 0x4E00..0x9FFF || // CJK 基本区
            code in 0xF900..0xFAFF || // CJK 兼容表意文字
            code in 0x20000..0x2FA1F // CJK 扩展 B 及以后

    private fun isKanaOrHangul(code: Int): Boolean =
        code in 0x3040..0x30FF || // 平假名 + 片假名
            code in 0x31F0..0x31FF || // 片假名扩展
            code in 0xAC00..0xD7AF || // 谚文音节
            code in 0x1100..0x11FF || // 谚文字母
            code in 0x3130..0x318F // 谚文兼容字母
}
