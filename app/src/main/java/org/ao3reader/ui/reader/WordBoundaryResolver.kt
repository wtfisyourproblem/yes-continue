package org.ao3reader.ui.reader

import java.text.BreakIterator
import java.util.Locale

/** 显示层文字上的一个词区间 `[from, to)`。 */
internal data class WordSpan(val from: Int, val to: Int)

internal object WordBoundaryResolver {
    fun wordAt(text: CharSequence, index: Int, locale: Locale = Locale.getDefault()): WordSpan? {
        if (text.isEmpty() || index !in text.indices) return null
        if (isMark(text[index])) {
            var base = index
            while (base > 0 && isMark(text[base])) base--
            if (!text[base].isLetterOrDigit()) return null
            return wordAt(text, base, locale)
        }
        val ch = text[index]
        if (!isWordCore(ch)) return null
        if (isLatin(ch) || ch.isDigit()) return latinWord(text, index)
        return breakIteratorWord(text, index, locale)
    }

    /** 区间内按阅读顺序去重取词，限制数量（候选词上限）。 */
    fun wordsIn(text: CharSequence, from: Int, to: Int, limit: Int = 20, locale: Locale = Locale.getDefault()): List<String> {
        if (text.isEmpty() || from >= to || to <= 0 || from >= text.length || limit <= 0) return emptyList()
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(text.length)
        val out = LinkedHashSet<String>()
        var index = start
        while (index < end && out.size < limit) {
            val span = wordAt(text, index, locale)
            if (span == null) {
                index++
                continue
            }
            if (span.to > start && span.from < end) {
                val word = text.subSequence(span.from, span.to).toString().trim()
                if (word.isNotEmpty()) out += word
            }
            index = span.to.coerceAtLeast(index + 1)
        }
        return out.take(limit)
    }

    private fun latinWord(text: CharSequence, index: Int): WordSpan? {
        var from = index
        while (from > 0) {
            val previous = from - 1
            val c = text[previous]
            when {
                isWordCore(c) -> from = previous
                isHyphen(c) && previous > 0 && isWordCore(text[previous - 1]) && isWordCore(text[from]) -> {
                    from = previous
                }
                else -> break
            }
        }
        var to = index + 1
        while (to < text.length) {
            val c = text[to]
            when {
                isWordCore(c) -> to++
                isHyphen(c) && to + 1 < text.length && isWordCore(text[to - 1]) && isWordCore(text[to + 1]) -> {
                    to++
                }
                else -> break
            }
        }
        while (from < to && isApostrophe(text[from])) from++
        while (to > from && isApostrophe(text[to - 1])) to--
        if (to <= from || !(from..<to).any { text[it].isLetterOrDigit() }) return null
        return WordSpan(from, to)
    }

    private fun breakIteratorWord(text: CharSequence, index: Int, locale: Locale): WordSpan? {
        val source = text.toString()
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(source)
        var start = iterator.preceding(index + 1)
        var end = iterator.following(index)
        if (start == BreakIterator.DONE || end == BreakIterator.DONE || end <= start) {
            return characterCluster(source, index, locale)
        }
        val word = source.substring(start, end)
        if (word.isBlank() || word.none { it.isLetterOrDigit() }) return characterCluster(source, index, locale)
        while (start < end && !source[start].isLetterOrDigit() && !isApostrophe(source[start])) start++
        while (end > start && !isWordCore(source[end - 1])) end--
        if (end <= start) return characterCluster(source, index, locale)
        return WordSpan(start, end)
    }

    private fun characterCluster(source: String, index: Int, locale: Locale): WordSpan? {
        val characters = BreakIterator.getCharacterInstance(locale)
        characters.setText(source)
        val start = characters.preceding(index + 1)
        val end = characters.following(index)
        if (start == BreakIterator.DONE || end == BreakIterator.DONE || end <= start) return null
        val cluster = source.substring(start, end)
        if (cluster.none { it.isLetterOrDigit() }) return null
        return WordSpan(start, end)
    }

    private fun isMark(c: Char): Boolean = c.category == CharCategory.NON_SPACING_MARK ||
        c.category == CharCategory.COMBINING_SPACING_MARK || c.category == CharCategory.ENCLOSING_MARK

    private fun isWordCore(c: Char): Boolean =
        c.isLetterOrDigit() || isApostrophe(c) || isMark(c)

    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '’'

    private fun isHyphen(c: Char): Boolean = c == '-' || c == '‐' || c == '‑'

    private fun isLatin(c: Char): Boolean =
        Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN
}
