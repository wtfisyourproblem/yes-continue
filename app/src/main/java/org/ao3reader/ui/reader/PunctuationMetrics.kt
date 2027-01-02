package org.ao3reader.ui.reader

import android.graphics.Rect
import org.ao3reader.core.model.PunctuationMetrics as SharedPunctuationMetrics

internal data class PunctuationMetrics(
    val leading: Float,
    val trailing: Float,
    val edgeDelta: Float,
    val expansion: Float = 0f,
) {
    companion object {
        val NONE = PunctuationMetrics(0f, 0f, 0f)

        fun measure(char: Char, width: Float, fontPx: Float, bounds: Rect): PunctuationMetrics {
            val m = SharedPunctuationMetrics.measure(
                char = char,
                width = width,
                fontPx = fontPx,
                boundsLeft = bounds.left.toFloat(),
                boundsRight = bounds.right.toFloat(),
                boundsEmpty = bounds.isEmpty,
            )
            return if (m === SharedPunctuationMetrics.NONE) NONE
            else PunctuationMetrics(m.leading, m.trailing, m.edgeDelta, m.expansion)
        }
    }
}
