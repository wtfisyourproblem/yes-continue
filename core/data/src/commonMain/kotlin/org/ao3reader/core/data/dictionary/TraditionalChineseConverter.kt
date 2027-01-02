package org.ao3reader.core.data.dictionary

import org.ao3reader.core.data.platform.readOpenCcTsvText

internal object TraditionalChineseConverter {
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
            val codePoint = cpAt(text, i)
            val mapped = tables.chars[codePoint]
            appendCp(out, mapped ?: codePoint)
            i += cpCount(codePoint)
        }
        return out.toString()
    }

    private fun load(): Tables {
        val raw = readOpenCcTsvText()
        if (raw.isEmpty()) return Tables(emptyMap(), emptyMap(), 0)
        val phrases = HashMap<String, String>(600)
        val chars = HashMap<Int, Int>(4200)
        var maxPhraseLength = 0
        raw.lineSequence().forEach { line ->
            if (line.isEmpty() || line[0] == '#') return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab >= line.length - 1) return@forEach
            val key = line.substring(0, tab)
            val value = line.substring(tab + 1)
            if (totalCodePoints(key) == 1 && totalCodePoints(value) == 1) {
                chars[cpAt(key, 0)] = cpAt(value, 0)
            } else {
                phrases[key] = value
                if (key.length > maxPhraseLength) maxPhraseLength = key.length
            }
        }
        return Tables(phrases, chars, maxPhraseLength)
    }

    private fun cpAt(text: CharSequence, index: Int): Int {
        val c1 = text[index]
        if (c1.isHighSurrogate() && index + 1 < text.length) {
            val c2 = text[index + 1]
            if (c2.isLowSurrogate()) {
                return 0x10000 + ((c1.code - 0xD800) shl 10) + (c2.code - 0xDC00)
            }
        }
        return c1.code
    }

    private fun cpCount(cp: Int): Int = if (cp >= 0x10000) 2 else 1

    private fun totalCodePoints(text: String): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            i += cpCount(cpAt(text, i))
            count++
        }
        return count
    }

    private fun appendCp(sb: StringBuilder, cp: Int) {
        if (cp < 0x10000) {
            sb.append(cp.toChar())
        } else {
            val offset = cp - 0x10000
            sb.append((0xD800 + (offset ushr 10)).toChar())
            sb.append((0xDC00 + (offset and 0x3FF)).toChar())
        }
    }
}
