package org.ao3reader.core.data.dictionary

internal object TraditionalChineseConverter {
    private const val RESOURCE = "opencc_t2s.tsv"

    private class Tables(
        val phrases: Map<String, String>,
        val chars: Map<Int, Int>,
        val maxPhraseLength: Int,
    )

    private val tables: Tables by lazy { load() }

    fun toSimplified(text: String): String {
        if (text.isEmpty() || text.all { it.code < 0x2E80 }) return text
        val tables = tables
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            var mappedPhrase: String? = null
            var mappedLength = 0
            val maxLen = minOf(tables.maxPhraseLength, text.length - i)
            if (maxLen >= 2) {
                for (len in maxLen downTo 2) {
                    val candidate = text.substring(i, i + len)
                    val mapped = tables.phrases[candidate]
                    if (mapped != null) {
                        mappedPhrase = mapped
                        mappedLength = len
                        break
                    }
                }
            }
            if (mappedPhrase != null) {
                out.append(mappedPhrase)
                i += mappedLength
                continue
            }
            val codePoint = text.codePointAt(i)
            val mapped = tables.chars[codePoint]
            if (mapped != null) out.appendCodePoint(mapped) else out.appendCodePoint(codePoint)
            i += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private fun load(): Tables {
        val stream = TraditionalChineseConverter::class.java.getResourceAsStream(RESOURCE)
            ?: error("缺少繁简转换词典资源：$RESOURCE")
        val phrases = HashMap<String, String>(600)
        val chars = HashMap<Int, Int>(4200)
        var maxPhraseLength = 0
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                if (line.isEmpty() || line[0] == '#') return@forEach
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab >= line.length - 1) return@forEach
                val key = line.substring(0, tab)
                val value = line.substring(tab + 1)
                if (key.codePointCount(0, key.length) == 1 && value.codePointCount(0, value.length) == 1) {
                    chars[key.codePointAt(0)] = value.codePointAt(0)
                } else {
                    phrases[key] = value
                    if (key.length > maxPhraseLength) maxPhraseLength = key.length
                }
            }
        }
        return Tables(phrases, chars, maxPhraseLength)
    }
}
