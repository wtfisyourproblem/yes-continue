package org.ao3reader.core.model

/**
 * Shared Liang pattern hyphenation trie (`HYP1` binary format) used by both Android (`:app`)
 * and multiplatform/iOS (`:shared`).
 */
class LiangPatternHyphenator private constructor(
    private val letters: CharArray,
    private val children: IntArray,
    private val marks: IntArray,
    private val weights: ByteArray,
    private val left: Int,
    private val right: Int,
) {
    private val cacheLock = ModelLock()
    private val cache = LinkedHashMap<String, IntArray>(256)

    fun positions(word: String): IntArray = withModelLock(cacheLock) {
        cache[word]?.let {
            // LRU touch
            cache.remove(word)
            cache[word] = it
            return@withModelLock it
        }
        val padded = ".$word."
        val scores = IntArray(padded.length + 1)
        for (start in padded.indices) {
            var node = 0
            for (i in start until padded.length) {
                val found = binarySearchChar(letters, padded[i], children[node], children[node + 1])
                if (found < 0) break
                node = found
                val mark = marks[node]
                if (mark < 0) continue
                val count = weights[mark].toInt() and 0xFF
                for (k in 0 until count) {
                    val w = weights[mark + 1 + k].toInt() and 0xFF
                    if (w > scores[start + k]) scores[start + k] = w
                }
            }
        }
        val out = (left..word.length - right).filter { scores[it + 1] % 2 == 1 }.toIntArray()
        if (cache.size >= 2048) {
            cache.remove(cache.keys.first())
        }
        cache[word] = out
        out
    }

    companion object {
        private const val MAGIC = 0x48595031 // "HYP1"

        fun parse(bytes: ByteArray): LiangPatternHyphenator? {
            if (bytes.size < 10) return null
            var pos = 0
            fun readInt(): Int {
                val v = ((bytes[pos].toInt() and 0xFF) shl 24) or
                    ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 3].toInt() and 0xFF)
                pos += 4
                return v
            }
            fun readUByte(): Int = bytes[pos++].toInt() and 0xFF
            fun readChar(): Char {
                val hi = bytes[pos].toInt() and 0xFF
                val lo = bytes[pos + 1].toInt() and 0xFF
                pos += 2
                return ((hi shl 8) or lo).toChar()
            }

            if (readInt() != MAGIC) return null
            val left = readUByte()
            val right = readUByte()
            val count = readInt()
            if (count !in 1..200_000) return null
            val needed = pos + count * 2 + (count + 1) * 4 + count * 4
            if (needed > bytes.size) return null

            val letters = CharArray(count) { readChar() }
            val children = IntArray(count + 1) { readInt() }
            val marks = IntArray(count) { readInt() }
            val weights = bytes.copyOfRange(pos, bytes.size)
            return LiangPatternHyphenator(letters, children, marks, weights, left, right)
        }

        private fun binarySearchChar(arr: CharArray, target: Char, from: Int, to: Int): Int {
            var lo = from
            var hi = to - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val c = arr[mid]
                when {
                    c < target -> lo = mid + 1
                    c > target -> hi = mid - 1
                    else -> return mid
                }
            }
            return -1
        }
    }
}

/**
 * Shared word-scanning and hyphenation-break collection matching Android `HyphenationRepository.collect`.
 */
object HyphenationCollector {
    val bundledLanguages: Set<String> = setOf("en", "de", "ru", "fr", "es", "pt", "it", "nl", "pl", "uk", "el", "tr")
    val supportedLanguages: Set<String> = bundledLanguages + "id"

    private val digraphs = setOf("ng", "ny", "kh", "sy")
    private val tokens = Regex("""[^\s\u00a0\u202f\ufffc]+""")
    private val protectedChars = Regex("""(?i)(?:@|://|www\.|[\d_#]|\u00ad|\u2011|\u2060)""")

    /** EYD V Pemenggalan Kata §1d–g, exact match with Android `HyphenationRepository.indonesian`. */
    fun indonesianBreaks(word: String): IntArray {
        if (word.any { it !in 'a'..'z' }) return intArrayOf()
        val breaks = mutableListOf<Int>()
        var previous = -1
        for (i in word.indices) {
            if (word[i] !in "aeiou") continue
            if (previous >= 0 && i > previous + 1) {
                val start = previous + 1
                val firstEnd = if (start + 1 < i && word.substring(start, start + 2) in digraphs) {
                    start + 2
                } else {
                    start + 1
                }
                val at = if (firstEnd == i) start else firstEnd
                if (at in 2..word.length - 2 && !(i == word.length - 2 && word.endsWith("an"))) {
                    breaks += at
                }
            }
            previous = i
        }
        return breaks.toIntArray()
    }

    fun lowercaseForLanguage(word: String, language: String): String {
        if (language != "tr") return word.lowercase()
        val sb = StringBuilder(word.length)
        for (c in word) {
            when (c) {
                'I' -> sb.append('ı')
                'İ' -> sb.append('i')
                else -> sb.append(c.lowercaseChar())
            }
        }
        return sb.toString()
    }

    private fun isProtectedToken(token: String, isWordChar: (Char) -> Boolean): Boolean {
        if (protectedChars.containsMatchIn(token)) return true
        for (i in 1 until token.length - 1) {
            val c = token[i]
            if ((c == '.' || c == '/') && isWordChar(token[i - 1]) && isWordChar(token[i + 1])) {
                return true
            }
        }
        return false
    }

    fun collect(
        language: String,
        text: String,
        out: BooleanArray,
        shortWords: BooleanArray? = null,
        patternProvider: (String) -> LiangPatternHyphenator?,
        normalizeNfc: (String) -> String,
        isExpectedScript: (Char, String) -> Boolean,
        isWordChar: (Char) -> Boolean,
        isCombiningMark: (Char) -> Boolean,
    ): Boolean {
        val patterns = if (language == "id") null else patternProvider(language)
        if (patterns == null && language != "id") return false
        for (token in tokens.findAll(text)) {
            val tVal = token.value
            if (tVal.length < 5 || isProtectedToken(tVal, isWordChar)) continue
            var i = 0
            while (i < tVal.length) {
                if (!isWordChar(tVal[i])) {
                    i++
                    continue
                }
                val wStart = i
                i++
                while (i < tVal.length && (isWordChar(tVal[i]) || isCombiningMark(tVal[i]))) i++
                val raw = tVal.substring(wStart, i)
                val target = if (language == "en" && raw.length < 6) shortWords ?: continue else out
                if (raw.length !in 5..128 || raw.all { it.isUpperCase() }) continue
                val normalized = lowercaseForLanguage(normalizeNfc(raw), language)
                if (normalized.length < 5 || normalized.any { !isExpectedScript(it, language) }) continue
                val start = token.range.first + wStart
                val positions = patterns?.positions(normalized) ?: indonesianBreaks(normalized)
                for (at in positions) {
                    val offset = if (raw.length == normalized.length) at else {
                        var letters = 0
                        raw.indices.firstOrNull { isWordChar(raw[it]) && letters++ == at } ?: continue
                    }
                    if (offset in 2..(raw.length - 2)) {
                        target[start + offset] = true
                    }
                }
            }
        }
        return true
    }
}
