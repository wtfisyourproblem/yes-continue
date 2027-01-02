package org.ao3reader.ui.reader

import androidx.compose.ui.geometry.Offset
import org.ao3reader.core.model.HighlightAnchorLayer
import kotlin.math.hypot

/** 选区手柄拖拽的角色。 */
internal enum class DragRole { None, Start, End }

/** 拖拽一次的结果，语义对齐 Android `BodySelectionIndex.drag`。 */
internal sealed interface DragOutcome {
    data class Move(val selection: ReaderSelection, val role: DragRole) : DragOutcome

    data object Collapsed : DragOutcome

    data object Unchanged : DragOutcome
}

internal data class HandleHitCandidate(
    val role: DragRole,
    val layer: HighlightAnchorLayer,
    val center: Offset,
)

/** 单层 18dp 圆形手柄命中检测，对齐 Android `SelectionHandlePainter.hitTest`。 */
internal fun findNearestHandleHit(
    down: Offset,
    handles: List<HandleHitCandidate>,
    hitRadiusPx: Float,
): HandleHitCandidate? {
    if (handles.isEmpty() || hitRadiusPx <= 0f) return null
    var best: HandleHitCandidate? = null
    var bestDist = hitRadiusPx
    for (h in handles) {
        val d = hypot(down.x - h.center.x, down.y - h.center.y)
        if (d <= bestDist) {
            bestDist = d
            best = h
        }
    }
    return best
}

/** 将手柄 Y 夹紧在视口内，超出视口上下 `cullMarginPx`（28dp）时隐藏，对齐 Android `SelectionHandlePainter`。 */
internal fun clampHandleYForViewport(
    y: Float,
    viewportTopPx: Float,
    viewportBottomPx: Float,
    cullMarginPx: Float,
): Float? {
    if (viewportBottomPx < viewportTopPx) return null
    if (y < viewportTopPx - cullMarginPx || y > viewportBottomPx + cullMarginPx) return null
    return y.coerceIn(viewportTopPx, viewportBottomPx)
}

/** 跨 60k 切片拖拽前的回滚快照，对齐 Android `DragOrigin`。 */
internal data class CrossSliceDragOrigin(
    val sliceIndex: Int,
    val pageIndex: Int = 0,
    val scrollItemIndex: Int = 0,
    val scrollItemOffset: Int = 0,
    val selection: ReaderSelection,
    val role: DragRole,
)
