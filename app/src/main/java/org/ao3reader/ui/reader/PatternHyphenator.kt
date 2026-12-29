package org.ao3reader.ui.reader

import java.io.DataInputStream
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/** Liang 模式树按广度优先存储，子节点按字符排序。 */
internal class PatternHyphenator(input: DataInputStream) {
    private val letters: CharArray
    private val children: IntArray
    private val marks: IntArray
    private val weights: ByteArray
    private val left: Int
    private val right: Int

    init {
        if (input.readInt() != 0x48595031) throw IOException("Unknown hyphenation format")
        left = input.readUnsignedByte()
        right = input.readUnsignedByte()
        val count = input.readInt()
        if (count !in 1..200000) throw IOException("Invalid trie size")
        letters = CharArray(count) { input.readChar() }
        children = IntArray(count + 1) { input.readInt() }
        marks = IntArray(count) { input.readInt() }
        weights = input.readBytes()
    }

    // 断点相对于规范化后的单词。
    private val cache = object : LinkedHashMap<String, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>) = size > 2048
    }

    @Synchronized
    fun positions(word: String): IntArray = cache.getOrPut(word) {
        val padded = ".$word."
        val scores = IntArray(padded.length + 1)
        for (start in padded.indices) {
            var node = 0
            for (i in start until padded.length) {
                node = letters.binarySearch(padded[i], children[node], children[node + 1])
                if (node < 0) break
                val mark = marks[node]
                if (mark < 0) continue
                for (k in 0 until weights[mark].toInt()) {
                    scores[start + k] = maxOf(scores[start + k], weights[mark + 1 + k].toInt())
                }
            }
        }
        // 重叠模式取最大值，奇数表示允许断词。
        (left..word.length - right).filter { scores[it + 1] % 2 == 1 }.toIntArray()
    }
}

internal object HyphenationRepository {
    private val languages = listOf("en", "de", "ru", "fr", "es", "pt", "it", "nl", "pl", "uk", "el", "tr").associateWith { language ->
        lazy {
            try {
                val stream = javaClass.getResourceAsStream("/hyphenation/$language.dat")
                stream?.buffered()?.use { PatternHyphenator(DataInputStream(it)) }
            } catch (_: IOException) {
                null
            }
        }
    }

    private val turkish = Locale.forLanguageTag("tr")
    private val digraphs = setOf("ng", "ny", "kh", "sy")

    // 按 EYD V Pemenggalan Kata §1d–g，仅取两元音间明确的辅音边界。
    private fun indonesian(word: String): IntArray {
        if (word.any { it !in 'a'..'z' }) return intArrayOf()
        val breaks = mutableListOf<Int>()
        var previous = -1
        for (i in word.indices) {
            if (word[i] !in "aeiou") continue
            if (previous >= 0 && i > previous + 1) {
                val start = previous + 1
                val firstEnd = if (start + 1 < i && word.substring(start, start + 2) in digraphs)
                    start + 2 else start + 1
                val at = if (firstEnd == i) start else firstEnd
                if (at in 2..word.length - 2 && !(i == word.length - 2 && word.endsWith("an"))) {
                    breaks += at
                }
            }
            previous = i
        }
        return breaks.toIntArray()
    }

    private val protectedToken = Regex("""(?i)(?:@|://|www\.|\p{L}[./]\p{L}|[\d_#]|\u00ad|\u2011|\u2060)""")
    private val words = Regex("""\p{L}[\p{L}\p{M}]*""")
    private val tokens = Regex("""[^\s\u00a0\u202f\ufffc]+""")

    fun collect(language: String, text: String, out: BooleanArray): Boolean {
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
                if (language == "en" && raw.length < 6) continue
                if (raw.length !in 5..128 || raw.all { it.isUpperCase() }) continue
                val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC).lowercase(locale)
                if (normalized.length < 5 || normalized.any { Character.UnicodeScript.of(it.code) != script }) continue
                val start = token.range.first + match.range.first
                for (at in patterns?.positions(normalized) ?: indonesian(normalized)) {
                    // 组合重音可能占多个 UTF-16 位置。只接受能准确映射回原文的断点。
                    val offset = if (raw.length == normalized.length) at else {
                        var letters = 0
                        raw.indices.firstOrNull { raw[it].isLetter() && letters++ == at } ?: continue
                    }
                    out[start + offset] = true
                }
            }
        }
        return true
    }
}

