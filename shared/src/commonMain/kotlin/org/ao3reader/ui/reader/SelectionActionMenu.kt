package org.ao3reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class SelectionAction(val label: String) {
    HIGHLIGHT("划线"),
    THOUGHT("感想"),
    COPY("复制"),
    DELETE("删除"),
    QUERY("查词"),
}

internal const val SELECTION_MENU_CELL_DP = 38.4f
internal const val SELECTION_MENU_HEIGHT_DP = 38.4f
internal const val SELECTION_MENU_GAP_DP = 10f

/**
 * Maps a touch position (relative to the toolbar touch container) to an action cell index, or -1 when
 * outside `touchBounds`. Responds across the entire touch region (including the 16dp strip above the
 * bar), matching Android `SelectionActionMenu.touch`.
 */
internal fun toolbarCellIndexAt(
    pos: Offset,
    touchWidthPx: Float,
    touchHeightPx: Float,
    barTopInTouchPx: Float,
    barHeightPx: Float,
    actionCount: Int,
): Int {
    if (actionCount <= 0 || touchWidthPx <= 0f || touchHeightPx <= 0f || barHeightPx <= 0f) return -1
    if (pos.x < 0f || pos.x >= touchWidthPx || pos.y < 0f || pos.y >= touchHeightPx) return -1
    return (pos.x * actionCount / touchWidthPx).toInt().coerceIn(0, actionCount - 1)
}

internal fun selectionActions(
    saved: Boolean,
    overlap: Boolean = false,
    readOnly: Boolean = false,
): List<SelectionAction> = when {
    readOnly -> listOf(SelectionAction.QUERY)
    overlap -> listOf(SelectionAction.QUERY, SelectionAction.COPY)
    saved -> listOf(SelectionAction.THOUGHT, SelectionAction.QUERY, SelectionAction.COPY, SelectionAction.DELETE)
    else -> listOf(SelectionAction.HIGHLIGHT, SelectionAction.THOUGHT, SelectionAction.QUERY, SelectionAction.COPY)
}

/**
 * Pixel-exact port of Android's flat floating `SelectionActionMenu`:
 * `38.4dp × 38.4dp` per cell, `6.4dp` radius, `0.8dp` `#BEBEBE` border, no drop shadow,
 * `#E1E1E1` vertical dividers, `#A0A0A0` custom minimalist glyphs.
 */
@Composable
internal fun FloatingSelectionToolbar(
    actions: List<SelectionAction>,
    placement: SelectionToolbarPlacement,
    onAction: (SelectionAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (actions.isEmpty() || placement.widthPx <= 0f || placement.heightPx <= 0f) return
    val density = LocalDensity.current
    val latestOnAction by rememberUpdatedState(onAction)
    val shape = RoundedCornerShape(6.4.dp)
    val visualOffsetYPx = (placement.topLeft.y - placement.touchTopPx).coerceAtLeast(0f)
    val touchW = placement.widthPx
    val touchH = placement.touchHeightPx

    // Android `touchBounds` is the touch region (expanded up to 16dp above the bar when above the anchor).
    // Custom pointer stream mirrors `SelectionActionMenu.touch` and consumes the entire gesture stream.
    Box(
        modifier = modifier
            .offset {
                IntOffset(placement.topLeft.x.roundToInt(), placement.touchTopPx.roundToInt())
            }
            .size(
                width = with(density) { touchW.toDp() },
                height = with(density) { touchH.toDp() },
            )
            .pointerInput(actions, placement) {
                fun indexAt(pos: Offset): Int = toolbarCellIndexAt(
                    pos = pos,
                    touchWidthPx = touchW,
                    touchHeightPx = touchH,
                    barTopInTouchPx = visualOffsetYPx,
                    barHeightPx = placement.heightPx,
                    actionCount = actions.size,
                )

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    var pressed = indexAt(down.position)
                    if (pressed < 0) return@awaitEachGesture
                    down.consume()
                    val pointerId = down.id
                    var actionToFire: SelectionAction? = null

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change == null) {
                            pressed = -1
                            break
                        }
                        val idx = indexAt(change.position)
                        when {
                            !change.pressed -> {
                                // ACTION_UP: fires only if still on the initially pressed cell.
                                if (pressed >= 0 && idx == pressed) {
                                    actionToFire = actions.getOrNull(pressed)
                                }
                                change.consume()
                                break
                            }
                            else -> {
                                // ACTION_MOVE: leaving the initial cell cancels permanently for this stream.
                                if (idx != pressed) pressed = -1
                                change.consume()
                            }
                        }
                    }
                    actionToFire?.let(latestOnAction)
                }
            },
    ) {
        val cellWidthPx = touchW / actions.size
        val cellWidthDp = with(density) { cellWidthPx.toDp() }
        val barHeightDp = with(density) { placement.heightPx.toDp() }

        Box(
            modifier = Modifier
                .offset { IntOffset(0, visualOffsetYPx.roundToInt()) }
                .width(with(density) { touchW.toDp() })
                .height(barHeightDp)
                .clip(shape)
                .background(Color.White)
                .border(0.8.dp, Color(0xFFBEBEBE), shape),
        ) {
            // Dividers drawn at exact slot boundaries like Android Canvas (no layout width consumed).
            Canvas(Modifier.fillMaxSize()) {
                val topY = 10.4.dp.toPx()
                val bottomY = size.height - 10.4.dp.toPx()
                for (i in 1 until actions.size) {
                    val x = cellWidthPx * i
                    drawLine(
                        color = Color(0xFFE1E1E1),
                        start = Offset(x, topY),
                        end = Offset(x, bottomY),
                        strokeWidth = 0.8.dp.toPx(),
                    )
                }
            }
            actions.forEachIndexed { index, action ->
                val iconSize = if (action == SelectionAction.QUERY) 19.dp else 17.6.dp
                Box(
                    modifier = Modifier
                        .offset { IntOffset((cellWidthPx * index).roundToInt(), 0) }
                        .width(cellWidthDp)
                        .height(barHeightDp)
                        .semantics {
                            contentDescription = action.label
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    SelectionActionGlyph(action = action, modifier = Modifier.size(iconSize))
                }
            }
        }
    }
}

@Composable
private fun SelectionActionGlyph(action: SelectionAction, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val tint = Color(0xFFA0A0A0)
        val sw = 1.8f * sx
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (action) {
            SelectionAction.HIGHLIGHT -> {
                val p = Path().apply {
                    moveTo(5f * sx, 14f * sy); lineTo(15f * sx, 4f * sy)
                    lineTo(20f * sx, 9f * sy); lineTo(10f * sx, 19f * sy)
                    lineTo(4f * sx, 20f * sy); close()
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(12f * sx, 7f * sy), Offset(17f * sx, 12f * sy), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(3f * sx, 23f * sy), Offset(19f * sx, 23f * sy), strokeWidth = sw, cap = StrokeCap.Round)
            }
            SelectionAction.THOUGHT -> {
                val bubble = Path().apply {
                    moveTo(19f * sx, 10f * sy); lineTo(19f * sx, 5f * sy)
                    quadraticTo(19f * sx, 3f * sy, 17f * sx, 3f * sy); lineTo(5f * sx, 3f * sy)
                    quadraticTo(3f * sx, 3f * sy, 3f * sx, 5f * sy); lineTo(3f * sx, 15f * sy)
                    quadraticTo(3f * sx, 17f * sy, 5f * sx, 17f * sy); lineTo(6f * sx, 17f * sy)
                    lineTo(6f * sx, 21f * sy); lineTo(10f * sx, 17f * sy)
                }
                drawPath(bubble, tint, style = stroke)
                val pen = Path().apply {
                    moveTo(12f * sx, 18f * sy); lineTo(19f * sx, 11f * sy)
                    lineTo(22f * sx, 14f * sy); lineTo(15f * sx, 21f * sy)
                    lineTo(11f * sx, 22f * sy); close()
                }
                drawPath(pen, tint, style = stroke)
            }
            SelectionAction.COPY -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(8f * sx, 8f * sy),
                    size = Size(13f * sx, 13f * sy),
                    cornerRadius = CornerRadius(2f * sx, 2f * sy),
                    style = stroke,
                )
                val back = Path().apply {
                    moveTo(16f * sx, 5f * sy); lineTo(16f * sx, 3f * sy)
                    lineTo(3f * sx, 3f * sy); lineTo(3f * sx, 16f * sy)
                    lineTo(5f * sx, 16f * sy)
                }
                drawPath(back, tint, style = stroke)
            }
            SelectionAction.DELETE -> {
                drawLine(tint, Offset(3f * sx, 6f * sy), Offset(21f * sx, 6f * sy), strokeWidth = sw, cap = StrokeCap.Round)
                val p = Path().apply {
                    moveTo(8f * sx, 6f * sy); lineTo(8f * sx, 3f * sy)
                    lineTo(16f * sx, 3f * sy); lineTo(16f * sx, 6f * sy)
                    moveTo(5f * sx, 6f * sy); lineTo(6f * sx, 21f * sy)
                    lineTo(18f * sx, 21f * sy); lineTo(19f * sx, 6f * sy)
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(10f * sx, 10f * sy), Offset(10f * sx, 17f * sy), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(14f * sx, 10f * sy), Offset(14f * sx, 17f * sy), strokeWidth = sw, cap = StrokeCap.Round)
            }
            SelectionAction.QUERY -> {
                drawCircle(tint, radius = 6.4f * sx, center = Offset(10.5f * sx, 10.5f * sy), style = stroke)
                drawLine(tint, Offset(15.4f * sx, 15.4f * sy), Offset(21f * sx, 21f * sy), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(7.6f * sx, 9.2f * sy), Offset(13.4f * sx, 9.2f * sy), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(7.6f * sx, 12.4f * sy), Offset(11.6f * sx, 12.4f * sy), strokeWidth = sw, cap = StrokeCap.Round)
            }
        }
    }
}
