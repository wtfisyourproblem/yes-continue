package org.ao3reader.ui.reader

import org.ao3reader.core.model.HyphenationCollector
import org.ao3reader.core.model.LiangPatternHyphenator
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/** Delegates to `:core:model`'s shared [LiangPatternHyphenator]. */
internal class PatternHyphenator(private val delegate: LiangPatternHyphenator) {
    fun positions(word: String): IntArray = delegate.positions(word)
}

internal object HyphenationRepository {
    private val languages = HyphenationCollector.bundledLanguages.associateWith { language ->
        lazy {
            try {
                val stream = javaClass.getResourceAsStream("/hyphenation/$language.dat")
                val bytes = stream?.buffered()?.use { it.readBytes() } ?: return@lazy null
                LiangPatternHyphenator.parse(bytes)?.let(::PatternHyphenator)
            } catch (_: IOException) {
                null
            }
        }
    }

    private val turkish = Locale.forLanguageTag("tr")

    private val protectedToken = Regex("""(?i)(?:@|://|www\.|\p{L}[./]\p{L}|[\d_#]|\u00ad|\u2011|\u2060)""")
    private val words = Regex("""\p{L}[\p{L}\p{M}]*""")
    private val tokens = Regex("""[^\s\u00a0\u202f\ufffc]+""")

    fun collect(language: String, text: String, out: BooleanArray, shortWords: BooleanArray? = null): Boolean {
        val patterns = languages[language]?.value
        if (patterns == null && language != "id") return false
        val script = when (language) {
            "ru", "uk" -> Character.UnicodeScript.CYRILLIC
            "el" -> Character.UnicodeScript.GREEK
            else -> Character.UnicodeScript.LATIN
        }
        val locale = if (language == "tr") turkish else Locale.ROOT
        for (token in tokens.findAll(text)) {
            if (token.value.length < 5 || protectedToken.containsMatchIn(token.value)) continue
            for (match in words.findAll(token.value)) {
                val raw = match.value
                val target = if (language == "en" && raw.length < 6) shortWords ?: continue else out
                if (raw.length !in 5..128 || raw.all { it.isUpperCase() }) continue
                val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC).lowercase(locale)
                if (normalized.length < 5 || normalized.any { Character.UnicodeScript.of(it.code) != script }) continue
                val start = token.range.first + match.range.first
                for (at in patterns?.positions(normalized) ?: HyphenationCollector.indonesianBreaks(normalized)) {
                    // 组合重音可能占多个 UTF-16 位置。只接受能准确映射回原文的断点。
                    val offset = if (raw.length == normalized.length) at else {
                        var letters = 0
                        raw.indices.firstOrNull { raw[it].isLetter() && letters++ == at } ?: continue
                    }
                    target[start + offset] = true
                }
            }
        }
        return true
    }
}

