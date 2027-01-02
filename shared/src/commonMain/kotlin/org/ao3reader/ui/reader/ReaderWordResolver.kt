package org.ao3reader.ui.reader

import org.ao3reader.platform.graphemeClusterBoundaries
import org.ao3reader.platform.platformWordBoundaryAt

/** Display-text word range `[from, to)` (half-open). */
internal data class WordSpan(val from: Int, val to: Int)

/**
 * Multiplatform port of Android's `WordBoundaryResolver`, supporting Latin/European words
 * (including internal apostrophes & hyphens like `wasn't` and `well-known`) and CJK scripts,
 * plus 18-char surrounding context extraction for `locateExcerpt` disambiguation.
 */
internal object ReaderWordResolver {
    const val MAX_CANDIDATES = 20
    private const val CONTEXT_RADIUS = 18

    fun wordAt(text: CharSequence, index: Int, languageTag: String? = null): WordSpan? {
        if (text.isEmpty() || index !in text.indices) return null
        var i = index
        // If user touched right on trailing/inter-word punctuation or space, check adjacent char first?
        // Match Android WordBoundaryResolver: require core char at index (or combining mark attached to letter).
        if (isCombiningMark(text[i])) {
            while (i > 0 && isCombiningMark(text[i])) i--
            if (!text[i].isLetterOrDigit()) return null
        }
        val ch = text[i]
        if (!isWordCore(ch)) return null
        if (isLatinLike(ch) || ch.isDigit()) return latinWord(text, i)
        // Non-Latin scripts: exact Android `breakIteratorWord` trim rules with
        // `characterCluster` fallback (never splitting surrogate pairs or clusters).
        return breakIteratorWord(text, i, languageTag)
    }

    /** Deduplicated words in `[from, to)` in reading order, up to [limit]. */
    fun wordsIn(
        text: CharSequence,
        from: Int,
        to: Int,
        limit: Int = MAX_CANDIDATES,
        languageTag: String? = null,
    ): List<String> {
        if (text.isEmpty() || from >= to || to <= 0 || from >= text.length || limit <= 0) return emptyList()
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(text.length)
        val out = LinkedHashSet<String>()
        var index = start
        while (index < end && out.size < limit) {
            val span = wordAt(text, index, languageTag)
            if (span == null) {
                index++
                continue
            }
            if (span.to > start && span.from < end) {
                val w = text.subSequence(span.from, span.to).toString().trim()
                if (w.isNotEmpty()) out += w
            }
            index = span.to.coerceAtLeast(index + 1)
        }
        return out.take(limit)
    }

    /** Returns up to 18 chars before `[start, end)` and after `[start, end)` (surrogate-safe). */
    fun surroundingContext(text: String, start: Int, end: Int): Pair<String, String> {
        val a = start.coerceIn(0, text.length)
        val b = end.coerceIn(a, text.length)
        val left = (a - CONTEXT_RADIUS).coerceAtLeast(0)
        val right = (b + CONTEXT_RADIUS).coerceAtMost(text.length)
        val ctxStart = if (left > 0 && text[left].isLowSurrogate()) left - 1 else left
        val ctxEnd = if (right < text.length && text[right].isLowSurrogate()) right + 1 else right
        return text.substring(ctxStart, a) to text.substring(b, ctxEnd)
    }

    private fun latinWord(text: CharSequence, index: Int): WordSpan? {
        var from = index
        while (from > 0) {
            val prev = from - 1
            val c = text[prev]
            when {
                isWordCore(c) -> from = prev
                isHyphen(c) && prev > 0 && isWordCore(text[prev - 1]) && isWordCore(text[from]) -> {
                    from = prev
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
        if (to <= from || !(from until to).any { text[it].isLetterOrDigit() }) return null
        return WordSpan(from, to)
    }

    /** Exact Android `WordBoundaryResolver.breakIteratorWord`. */
    private fun breakIteratorWord(text: CharSequence, index: Int, languageTag: String?): WordSpan? {
        val source = text.toString()
        val bounds = platformWordBoundaryAt(source, index, languageTag)
        if (bounds != null && bounds.size == 2) {
            var start = bounds[0]
            var end = bounds[1]
            if (start >= 0 && end > start && end <= source.length) {
                val word = source.substring(start, end)
                if (!word.isBlank() && word.any { it.isLetterOrDigit() }) {
                    while (start < end && !source[start].isLetterOrDigit() && !isApostrophe(source[start])) start++
                    while (end > start && !isWordCore(source[end - 1])) end--
                    if (end > start) return WordSpan(start, end)
                }
            }
        }
        return characterCluster(source, index, languageTag)
    }

    /** Exact Android `WordBoundaryResolver.characterCluster` backed by grapheme cluster boundaries. */
    private fun characterCluster(source: String, index: Int, languageTag: String?): WordSpan? {
        val stops = graphemeClusterBoundaries(source, languageTag)
        if (stops.size < 2 || index !in source.indices) return null
        var start = 0
        for (i in 0 until stops.size - 1) {
            if (stops[i] <= index) start = stops[i] else break
        }
        var end = source.length
        for (b in stops) {
            if (b > start) {
                end = b
                break
            }
        }
        val s = start.coerceIn(0, source.length)
        val e = end.coerceIn(s, source.length)
        if (e <= s) return null
        val cluster = source.substring(s, e)
        if (cluster.none { it.isLetterOrDigit() }) return null
        return WordSpan(s, e)
    }

    private fun isMark(c: Char): Boolean {
        val cat = c.category
        return cat == CharCategory.NON_SPACING_MARK ||
            cat == CharCategory.COMBINING_SPACING_MARK ||
            cat == CharCategory.ENCLOSING_MARK
    }

    private fun isWordCore(c: Char): Boolean =
        c.isLetterOrDigit() || isApostrophe(c) || isMark(c)

    /** Mirrors Android `Character.UnicodeScript.LATIN` over BMP code points used in prose. */
    private fun isLatinLike(c: Char): Boolean {
        val code = c.code
        return (code in 0x0041..0x005A) ||
            (code in 0x0061..0x007A) ||
            code == 0x00AA ||
            code == 0x00BA ||
            (code in 0x00C0..0x024F) ||
            (code in 0x0250..0x02AF) || // IPA Extensions
            (code in 0x1D00..0x1D25) || // Phonetic Extensions (Latin portion)
            (code in 0x1E00..0x1EFF) ||
            (code in 0x2C60..0x2C7F) || // Latin Extended-C
            (code in 0xA720..0xA7FF) || // Latin Extended-D
            (code in 0xAB30..0xAB69) || // Latin Extended-E
            (code in 0xFB00..0xFB06) || // Latin ligatures (ff, fi, fl, ffi, ffl, st)
            (code in 0xFF21..0xFF3A) || // Fullwidth A-Z
            (code in 0xFF41..0xFF5A)    // Fullwidth a-z
    }

    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '\u2019'

    private fun isHyphen(c: Char): Boolean = c == '-' || c == '\u2010' || c == '\u2011'

    private fun isCombiningMark(c: Char): Boolean = isMark(c)
}
