package org.ao3reader.core.parsing

data class SentenceRange(val start: Int, val endExclusive: Int) {
    val length: Int get() = (endExclusive - start).coerceAtLeast(0)

    companion object {
        val EMPTY = SentenceRange(0, 0)
    }
}

/** 长按取句：给定段内任一偏移，返回它所在的那一句。 */
object SentenceSplitter {
    /** 一句的上限。 */
    const val MAX_SENTENCE = 160

    private val CLOSERS = charArrayOf(
        '\u201D', // ”
        '\u2019', // ’
        '\u300D', // 」
        '\u300F', // 』
        '\uFF09', // ）
        '\u300B', // 》
        '\u3011', // 】
        ')',
        ']',
        '"',
        '\u2026', // … 连续省略号整段吸收
    )

    private val CJK_TERMINATORS = charArrayOf('。', '！', '？', '；', '…', '\n')

    private val CLAUSE_BREAKS = charArrayOf('，', ',', '、', '：', ':')

    private val ABBREVIATIONS = arrayOf(
        "mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "e.g", "i.e", "no", "vol",
    )

    fun sentenceRangeAt(paragraph: CharSequence, offset: Int): SentenceRange {
        val length = paragraph.length
        if (length == 0) return SentenceRange.EMPTY
        val anchor = offset.coerceIn(0, length - 1)
        val start = findStart(paragraph, anchor)
        val end = findEnd(paragraph, start).coerceAtLeast(start)
        var range = SentenceRange(start, end)
        if (range.length > MAX_SENTENCE) range = clauseRangeAt(paragraph, anchor, range)
        if (range.length > MAX_SENTENCE) range = windowRangeAt(anchor, range)
        return range
    }

    private fun findStart(text: CharSequence, anchor: Int): Int {
        var index = anchor
        while (index > 0) {
            if (endsSentenceAt(text, index - 1)) {
                var start = index
                while (start < text.length && (isCloser(text[start]) || text[start].isWhitespace())) start++
                return start
            }
            index--
        }
        return 0
    }

    /** 从起点向后找本句的结束符，返回半开区间右端。 */
    private fun findEnd(text: CharSequence, start: Int): Int {
        var index = start
        while (index < text.length) {
            if (text[index] == '\n') return index
            if (endsSentenceAt(text, index)) {
                var end = index + 1
                while (end < text.length && isCloser(text[end])) end++
                return end
            }
            index++
        }
        return text.length
    }

    private fun endsSentenceAt(text: CharSequence, index: Int): Boolean {
        val value = text[index]
        for (terminator in CJK_TERMINATORS) if (value == terminator) return true
        return value == '.' && isAsciiPeriodTerminator(text, index)
    }

    private fun isAsciiPeriodTerminator(text: CharSequence, index: Int): Boolean {
        val next = if (index + 1 < text.length) text[index + 1] else return true
        if (next.isLetterOrDigit()) return false
        if (next == '.') return false
        if (!next.isWhitespace() && !isCloser(next)) return false
        return !isAbbreviation(text, index)
    }

    private fun isAbbreviation(text: CharSequence, dotIndex: Int): Boolean {
        var start = dotIndex
        while (start > 0 && text[start - 1].isLetter()) start--
        if (start == dotIndex) return false
        val word = text.subSequence(start, dotIndex).toString()
        return ABBREVIATIONS.any { it.equals(word, ignoreCase = true) }
    }

    private fun isCloser(value: Char) = CLOSERS.any { it == value }

    private fun clauseRangeAt(text: CharSequence, anchor: Int, sentence: SentenceRange): SentenceRange {
        var start = sentence.start
        var index = anchor
        while (index > sentence.start) {
            if (isClauseBreak(text[index - 1])) {
                start = index
                break
            }
            index--
        }
        var end = sentence.endExclusive
        index = anchor
        while (index < sentence.endExclusive) {
            if (isClauseBreak(text[index])) {
                end = index
                break
            }
            index++
        }
        var left = start
        while (left < end && text[left].isWhitespace()) left++
        var right = end
        while (right > left && text[right - 1].isWhitespace()) right--
        return if (right > left) SentenceRange(left, right) else sentence
    }

    private fun isClauseBreak(value: Char) = CLAUSE_BREAKS.any { it == value }

    private fun windowRangeAt(anchor: Int, sentence: SentenceRange): SentenceRange {
        val half = MAX_SENTENCE / 2
        var start = (anchor - half).coerceAtLeast(sentence.start)
        var end = (start + MAX_SENTENCE).coerceAtMost(sentence.endExclusive)
        if (end - start < MAX_SENTENCE) start = (end - MAX_SENTENCE).coerceAtLeast(sentence.start)
        return SentenceRange(start, end)
    }
}
