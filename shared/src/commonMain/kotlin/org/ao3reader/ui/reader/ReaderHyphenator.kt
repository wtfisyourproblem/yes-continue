package org.ao3reader.ui.reader

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.HyphenationCollector
import org.ao3reader.core.model.LiangPatternHyphenator
import org.ao3reader.platform.normalizeNfc
import org.ao3reader.platform.readHyphenationData

internal object ReaderHyphenator {
    private val supported = HyphenationCollector.supportedLanguages
    private val lock = PlatformLock()
    private val loaded = HashMap<String, LiangPatternHyphenator?>()

    private fun isWordChar(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' ||
            c.code in 0x00C0..0x024F ||
            c.code in 0x0370..0x03FF ||
            c.code in 0x0400..0x052F ||
            c.code in 0x1E00..0x1FFF

    private fun isCombiningMark(c: Char): Boolean =
        c.code in 0x0300..0x036F || c.code in 0x1AB0..0x1AFF || c.code in 0x1DC0..0x1DFF || c.code in 0x20D0..0x20FF

    private fun matchesExpectedScript(c: Char, language: String): Boolean = when (language) {
        "ru", "uk" -> c.code in 0x0400..0x052F
        "el" -> c.code in 0x0370..0x03FF || c.code in 0x1F00..0x1FFF
        else -> c in 'a'..'z' || c.code in 0x00C0..0x024F || c.code in 0x1E00..0x1EFF
    }

    fun resolveLanguage(tag: String?, isChinese: Boolean): String? {
        if (isChinese) return null
        val primary = tag?.trim()?.lowercase()
            ?.substringBefore('-')
            ?.substringBefore('_')
            ?.takeIf { it.isNotEmpty() }
        if (primary != null) {
            return if (primary in supported) primary else null
        }
        return "en"
    }

    private fun hyphenatorFor(context: PlatformContext?, language: String): LiangPatternHyphenator? {
        if (context == null || language == "id" || language !in supported) return null
        lock.withSync {
            if (loaded.containsKey(language)) return loaded[language]
        }
        val parsed = runCatching {
            readHyphenationData(context, language)?.let(LiangPatternHyphenator::parse)
        }.getOrNull()
        lock.withSync {
            loaded[language] = parsed
        }
        return parsed
    }

    /**
     * Populates a boolean table of legal intra-word hyphenation offsets for [text] without
     * mutating the source string (delegates to `:core:model`'s shared [HyphenationCollector]).
     */
    fun collectLegalBreaks(
        context: PlatformContext?,
        language: String?,
        text: String,
        shortWords: BooleanArray? = null,
    ): BooleanArray {
        val out = BooleanArray(text.length + 1)
        if (language == null || text.length < 5) return out
        HyphenationCollector.collect(
            language = language,
            text = text,
            out = out,
            shortWords = shortWords,
            patternProvider = { lang -> hyphenatorFor(context, lang) },
            normalizeNfc = ::normalizeNfc,
            isExpectedScript = ::matchesExpectedScript,
            isWordChar = ::isWordChar,
            isCombiningMark = ::isCombiningMark,
        )
        return out
    }

    fun hasLocalHyphenator(context: PlatformContext?, language: String?, text: String, out: BooleanArray, shortWords: BooleanArray? = null): Boolean {
        if (language == null || text.length < 5) return false
        return HyphenationCollector.collect(
            language = language,
            text = text,
            out = out,
            shortWords = shortWords,
            patternProvider = { lang -> hyphenatorFor(context, lang) },
            normalizeNfc = ::normalizeNfc,
            isExpectedScript = ::matchesExpectedScript,
            isWordChar = ::isWordChar,
            isCombiningMark = ::isCombiningMark,
        )
    }
}
