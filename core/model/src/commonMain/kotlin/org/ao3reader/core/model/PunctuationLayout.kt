package org.ao3reader.core.model

/** Shared ink safety margin matching Android `HyphenMetrics.inkPadding`. */
fun inkPadding(fontPx: Float): Float = 1f + fontPx * ReaderInk.budgetRatio / 2f

/**
 * Shared punctuation optical compression metrics derived from real glyph ink bounds.
 * Matches Android `PunctuationMetrics` and `MixedLineBreaker.mark` 1:1.
 */
data class PunctuationMetrics(
    val leading: Float,
    val trailing: Float,
    val edgeDelta: Float,
    val expansion: Float = 0f,
) {
    companion object {
        val NONE = PunctuationMetrics(0f, 0f, 0f)

        fun measure(
            char: Char,
            width: Float,
            fontPx: Float,
            boundsLeft: Float,
            boundsRight: Float,
            boundsEmpty: Boolean,
        ): PunctuationMetrics {
            if (boundsEmpty || width <= 0f) return NONE
            val safety = inkPadding(fontPx)
            val guard = (boundsRight + safety - width).coerceAtLeast(0f)
            val minimumEm = when (char) {
                in "，。、‘’“”" -> 0.50f
                in "：；（〔［【《〈「『〖）〕］】》〉」』〗" -> 0.55f
                '！' -> 0.60f
                '？' -> 0.65f
                else -> return PunctuationMetrics(0f, 0f, guard)
            }
            val open = char in "‘“（〔［【《〈「『〖"
            val centered = char in "：；！？"
            val margin = maxOf(safety, fontPx * 0.09f)
            val left = if (open || centered) (boundsLeft - margin).coerceAtLeast(0f) else 0f
            val right = if (open) 0f else (width - boundsRight - margin).coerceAtLeast(0f)
            val budget = (width - minimumEm * fontPx).coerceAtLeast(0f)
            val scale = if (left + right > budget) budget / (left + right) else 1f
            val edge = if (open || width < 0.75f * fontPx) guard else boundsRight + safety - width
            return PunctuationMetrics(left * scale, right * scale, edge, fontPx * 0.05f)
        }

        fun measureMultilingual(
            char: Char,
            width: Float,
            fontPx: Float,
            boundsLeft: Float,
            boundsRight: Float,
            boundsEmpty: Boolean,
            isOpen: Boolean,
            isClose: Boolean,
            japanese: Boolean,
        ): PunctuationMetrics {
            if (boundsEmpty || width <= 0f) return NONE
            val guard = inkPadding(fontPx)
            val left = (boundsLeft - guard).coerceAtLeast(0f)
            val right = (width - boundsRight - guard).coerceAtLeast(0f)
            val limit = width * when {
                japanese && char in "、。！？，：；「」『』【】（）" -> 0.5f
                width >= fontPx * 0.75f -> 0.35f
                char in "«»‹›„“”¿¡" -> 0.18f
                else -> 0.14f
            }
            return PunctuationMetrics(
                leading = if (isOpen) minOf(left, limit) else 0f,
                trailing = if (isClose) minOf(right, limit) else 0f,
                edgeDelta = boundsRight + guard - width,
                expansion = fontPx * 0.05f,
            )
        }
    }
}

/** Shared line-level compression & expansion budget solver matching Android `PunctuationCompression`. */
object PunctuationCompression {
    class Adjustment(
        room: Float,
        paired: Float,
        single: Float,
        cross: Float,
        crossExtra: Float,
        spaces: Float,
        punctuation: Float,
        hanCount: Int,
        otherCount: Int,
        last: Boolean,
    ) {
        val squeeze = (-room).coerceAtLeast(0f)
        val pairRatio = ratio(squeeze, paired)
        val singleRatio = ratio(squeeze - paired, single)
        val crossRatio = ratio(room, cross)

        private val extra = if (last) 0f else (room - cross).coerceAtLeast(0f)
        val crossExtraRatio = ratio(extra, crossExtra)
        val spaceRatio = ratio(extra - crossExtra, spaces)
        val punctuationRatio = ratio(extra - crossExtra - spaces, punctuation)
        val residual = (extra - crossExtra - spaces - punctuation).coerceAtLeast(0f)

        val slots = if (hanCount > 0) hanCount else otherCount
        val tracking = if (slots > 0) residual / slots else 0f
        val useOther = hanCount == 0

        private fun ratio(amount: Float, capacity: Float) =
            if (capacity > 0f) (amount / capacity).coerceIn(0f, 1f) else 0f
    }
}

/**
 * Full Unicode CJK ideograph check covering BMP and supplementary Extensions B–I,
 * matching Android `Character.isIdeographic(cp)` for Han/CJK scripts.
 */
fun isIdeographicCodePoint(cp: Int): Boolean =
    cp in 0x3400..0x4DBF ||
        cp in 0x4E00..0x9FFF ||
        cp in 0xF900..0xFAFF ||
        cp in 0x20000..0x2A6DF ||
        cp in 0x2A700..0x2B73F ||
        cp in 0x2B740..0x2B81F ||
        cp in 0x2B820..0x2CEAF ||
        cp in 0x2CEB0..0x2EBEF ||
        cp in 0x2F800..0x2FA1F ||
        cp in 0x30000..0x3134F ||
        cp in 0x31350..0x323AF

fun codePointAtUtf16(text: CharSequence, index: Int): Int {
    val c1 = text[index]
    if (c1.isHighSurrogate() && index + 1 < text.length) {
        val c2 = text[index + 1]
        if (c2.isLowSurrogate()) {
            return 0x10000 + ((c1.code - 0xD800) shl 10) + (c2.code - 0xDC00)
        }
    }
    return c1.code
}

fun charCountUtf16(cp: Int): Int = if (cp >= 0x10000) 2 else 1
