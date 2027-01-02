package org.ao3reader.ui.reader

import kotlin.math.abs

internal enum class TurnRelease {
    COMMIT,

    BOUNCE,

    CHAPTER_EDGE,
}

/** Android `ViewConfiguration` minimum fling velocity in dp/s (used when Compose viewConfig lacks it). */
internal const val NONE_FLING_MIN_VELOCITY_DP = 50f
internal const val NONE_FLING_MIN_DISTANCE_PX = 48f

/**
 * `PageTurnEffect.NONE` commit rule (Android `ReaderPageView` `onFling` + gesture detector velocity floor):
 * horizontal dominance (`|dx| > |dy|`), raw travel strictly greater than 48px, and horizontal fling
 * speed at least [minFlingVelocityPx]. Slow drags past 1/3 screen width must NOT commit in NONE mode.
 */
internal fun shouldCommitNonePageTurn(
    dx: Float,
    dy: Float,
    velocityX: Float,
    minFlingVelocityPx: Float,
): Boolean =
    abs(dx) > abs(dy) &&
        abs(dx) > NONE_FLING_MIN_DISTANCE_PX &&
        abs(velocityX) >= minFlingVelocityPx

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
