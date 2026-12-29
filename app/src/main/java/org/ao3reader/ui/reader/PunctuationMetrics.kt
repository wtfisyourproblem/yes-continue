package org.ao3reader.ui.reader

import android.graphics.Rect

internal data class PunctuationMetrics(
    val leading: Float,
    val trailing: Float,
    val edgeDelta: Float,
    val expansion: Float = 0f,
) {
    companion object {
        val NONE = PunctuationMetrics(0f, 0f, 0f)

        fun measure(char: Char, width: Float, fontPx: Float, bounds: Rect): PunctuationMetrics {
            if (bounds.isEmpty || width <= 0f) return NONE
            val safety = inkPadding(fontPx)
            val guard = (bounds.right + safety - width).coerceAtLeast(0f)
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
            val left = if (open || centered) (bounds.left - margin).coerceAtLeast(0f) else 0f
            val right = if (open) 0f else (width - bounds.right - margin).coerceAtLeast(0f)
            val budget = (width - minimumEm * fontPx).coerceAtLeast(0f)
            val scale = if (left + right > budget) budget / (left + right) else 1f
            val edge = if (open || width < 0.75f * fontPx) guard else bounds.right + safety - width
            return PunctuationMetrics(left * scale, right * scale, edge, fontPx * 0.05f)
        }
    }
}
