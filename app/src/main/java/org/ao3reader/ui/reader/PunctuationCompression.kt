package org.ao3reader.ui.reader

internal object PunctuationCompression {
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
