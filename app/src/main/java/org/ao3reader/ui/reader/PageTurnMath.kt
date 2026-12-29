package org.ao3reader.ui.reader

import kotlin.math.abs

internal enum class TurnRelease {
    COMMIT,

    BOUNCE,

    CHAPTER_EDGE,
}

internal data class TurnThresholds(
    val commitFraction: Float,
    /** 甩动速度下限（px/s）。 */
    val flingVelocityPx: Float,
    val edgeChapterPx: Float,
    val edgeFlickMinPx: Float,
    /** 章边界拖拽的阻尼系数。 */
    val edgeDamping: Float,
    /** 章边界拖拽的进度上限。 */
    val edgeMaxProgress: Float,
)

internal fun turnProgressFor(
    dx: Float,
    width: Float,
    direction: Int,
    edgeDrag: Boolean,
    thresholds: TurnThresholds,
): Float {
    if (width <= 0f) return 0f
    val raw = -direction * dx / width
    return if (edgeDrag) {
        (abs(raw) * thresholds.edgeDamping).coerceAtMost(thresholds.edgeMaxProgress)
    } else {
        raw.coerceIn(0f, 1f)
    }
}

internal fun decideTurnRelease(
    progress: Float,
    dx: Float,
    velocityX: Float,
    direction: Int,
    edgeDrag: Boolean,
    thresholds: TurnThresholds,
): TurnRelease {
    val fling = abs(velocityX) > thresholds.flingVelocityPx
    val continues = velocityX * direction < 0f
    if (edgeDrag) {
        val beyond = abs(dx) > thresholds.edgeChapterPx
        val flickyBeyond = fling && continues && abs(dx) > thresholds.edgeFlickMinPx
        return if (beyond || flickyBeyond) TurnRelease.CHAPTER_EDGE else TurnRelease.BOUNCE
    }
    return if (progress >= thresholds.commitFraction || (fling && continues)) {
        TurnRelease.COMMIT
    } else {
        TurnRelease.BOUNCE
    }
}
