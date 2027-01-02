package org.ao3reader.core.parsing

object SoftBreakHeuristics {

    const val SPLIT_ENABLED: Boolean = true

    const val MIN_LINES: Int = 4

    const val MIN_AVG_LINE_CJK: Double = 40.0

    /** 门槛 3（拉丁文）：同一版面宽度下英文一行约 70~90 字符，取 60 仍留有诗行余量。 */
    const val MIN_AVG_LINE_LATIN: Double = 60.0

    const val MIN_SENTENCE_RATIO: Double = 0.5

    private val TERMINATORS = charArrayOf('。', '！', '？', '…', '.', '!', '?')

    private val CLOSERS = charArrayOf(
        '\u201D', // ”
        '\u2019', // ’
        '\u300D', // 」
        '\u300F', // 』
        '\uFF09', // ）
        '\u300B', // 》
        '\u3011', // 】
        ')', ']', '"',
    )

    /** 否决原因按判据的检查顺序排列。 */
    enum class Veto {
        NONE,

        BLANK_LINE,

        TOO_FEW_LINES,

        SHORT_LINES,

        WEAK_SENTENCE_END,
    }

    data class Decision(
        val lines: List<String>,
        val avgLine: Double,
        val sentenceRatio: Double,
        val cjk: Boolean,
        val threshold: Double,
        val veto: Veto,
    ) {
        val canSplit: Boolean get() = veto == Veto.NONE
    }

    fun decide(text: String): Decision {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val cjk = isCjkDominant(text)
        val threshold = if (cjk) MIN_AVG_LINE_CJK else MIN_AVG_LINE_LATIN
        if (lines.size < 2) {
            return Decision(lines, lines.firstOrNull()?.length?.toDouble() ?: 0.0, 0.0, cjk, threshold, Veto.TOO_FEW_LINES)
        }
        val avg = lines.sumOf { it.length }.toDouble() / lines.size
        val ratio = lines.count(::endsWithSentencePunctuation).toDouble() / lines.size
        val veto = when {
            text.contains("\n\n") -> Veto.BLANK_LINE
            lines.size < MIN_LINES -> Veto.TOO_FEW_LINES
            avg < threshold -> Veto.SHORT_LINES
            ratio < MIN_SENTENCE_RATIO -> Veto.WEAK_SENTENCE_END
            else -> Veto.NONE
        }
        return Decision(lines, avg, ratio, cjk, threshold, veto)
    }

    /** 按判据展开一块文字。 [SPLIT_ENABLED] 为 false 时原样返回单个元素，保证与改动前逐字节一致。 */
    fun expand(text: String): List<String> {
        if (!SPLIT_ENABLED) return listOf(text)
        val decision = decide(text)
        return if (decision.canSplit) decision.lines else listOf(text)
    }

    private fun endsWithSentencePunctuation(line: String): Boolean {
        var end = line.length - 1
        while (end >= 0 && line[end] in CLOSERS) end--
        if (end < 0) return false
        return line[end] in TERMINATORS
    }

    private fun isCjkDominant(text: String): Boolean {
        var cjk = 0
        var latin = 0
        for (ch in text) {
            when {
                ch in '\u4E00'..'\u9FFF' -> cjk++
                ch in '\u3400'..'\u4DBF' -> cjk++
                ch in '\uF900'..'\uFAFF' -> cjk++
                ch in '\u3040'..'\u30FF' -> cjk++
                ch in 'a'..'z' -> latin++
                ch in 'A'..'Z' -> latin++
            }
        }
        if (cjk + latin == 0) return false
        return cjk >= latin
    }
}
