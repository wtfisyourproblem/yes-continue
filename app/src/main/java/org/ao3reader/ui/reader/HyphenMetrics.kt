package org.ao3reader.ui.reader

import android.graphics.Rect
import org.ao3reader.core.model.inkPadding as sharedInkPadding

internal fun inkPadding(fontPx: Float): Float = sharedInkPadding(fontPx)

internal data class HyphenMetrics(
    val advance: Float,
    val inkLeft: Float,
    val inkRight: Float,
    val padding: Float,
) {
    val reservedWidth = maxOf(advance, inkRight + padding)

    companion object {
        fun measure(style: EnglishStyle): HyphenMetrics {
            val paint = style.paint
            val box = Rect()
            paint.getTextBounds("-", 0, 1, box)
            val advance = paint.measureText("-").takeIf { it.isFinite() && it > 0f }
                ?: style.fontSizePx * 0.30f
            return HyphenMetrics(advance, box.left.toFloat(), box.right.toFloat(), inkPadding(style.fontSizePx))
        }
    }
}
