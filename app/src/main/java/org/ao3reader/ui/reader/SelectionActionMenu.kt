package org.ao3reader.ui.reader

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent

enum class SelectionAction(val label: String) {
    HIGHLIGHT("划线"), THOUGHT("感想"), COPY("复制"), DELETE("删除"), QUERY("查词")
}

private const val MENU_CELL_DP = 38.4f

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

/** 覆盖层仅参与绘制。 */
internal class SelectionActionMenu(private val density: Float) {
    val bounds = RectF()
    private val touchBounds = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPath = Path()
    private var actions = emptyList<SelectionAction>()
    val availableActions: List<SelectionAction> get() = actions
    private var pressed = -1
    private var tracking = false

    fun hide() { bounds.setEmpty(); touchBounds.setEmpty(); actions = emptyList() }

    fun place(anchor: RectF, viewport: RectF, saved: Boolean) =
        place(anchor, viewport, selectionActions(saved))

    fun place(anchor: RectF, viewport: RectF, actions: List<SelectionAction>) {
        this.actions = actions
        if (actions.isEmpty()) {
            bounds.setEmpty()
            touchBounds.setEmpty()
            return
        }
        val width = minOf(MENU_CELL_DP * density * actions.size, viewport.width())
        val height = minOf(38.4f * density, viewport.height())
        val gap = 10f * density
        val left = (anchor.centerX() - width / 2).coerceIn(viewport.left, viewport.right - width)
        val preferred = if (anchor.centerY() - height >= viewport.top) anchor.centerY() - height
            else anchor.bottom + gap
        val top = preferred.coerceIn(viewport.top, viewport.bottom - height)
        bounds.set(left, top, left + width, top + height)
        // Expand upward only, keeping the end handle and lower text free of invisible hit areas.
        touchBounds.set(left, maxOf(viewport.top, if (top >= anchor.bottom) top else top - 16f * density), left + width, top + height)
    }

    fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawRoundRect(bounds, (8f / 1.5f * 1.2f) * density, (8f / 1.5f * 1.2f) * density, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density / 1.5f * 1.2f
        paint.color = Color.rgb(190, 190, 190)
        canvas.drawRoundRect(bounds, (8f / 1.5f * 1.2f) * density, (8f / 1.5f * 1.2f) * density, paint)
        val cellWidth = bounds.width() / actions.size
        for (i in 1 until actions.size) {
            val x = bounds.left + cellWidth * i
            paint.color = Color.rgb(225, 225, 225)
            canvas.drawLine(x, bounds.top + (13f / 1.5f * 1.2f) * density, x, bounds.bottom - (13f / 1.5f * 1.2f) * density, paint)
        }
        actions.forEachIndexed { i, action ->
            val preferred = if (action == SelectionAction.QUERY) 19f * density else (22f / 1.5f * 1.2f) * density
            val size = minOf(preferred, cellWidth - (8f / 1.5f * 1.2f) * density, bounds.height() - (8f / 1.5f * 1.2f) * density).coerceAtLeast(1f)
            val checkpoint = canvas.save()
            canvas.translate(bounds.left + cellWidth * (i + .5f) - size / 2, bounds.centerY() - size / 2)
            canvas.scale(size / 24f, size / 24f)
            paint.color = Color.rgb(160, 160, 160)
            paint.strokeWidth = 1.8f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            drawIcon(canvas, action)
            canvas.restoreToCount(checkpoint)
        }
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawIcon(canvas: Canvas, action: SelectionAction) {
        iconPath.rewind()
        when (action) {
            SelectionAction.HIGHLIGHT -> {
                iconPath.moveTo(5f, 14f); iconPath.lineTo(15f, 4f)
                iconPath.lineTo(20f, 9f); iconPath.lineTo(10f, 19f)
                iconPath.lineTo(4f, 20f); iconPath.close()
                iconPath.moveTo(12f, 7f); iconPath.lineTo(17f, 12f)
                canvas.drawPath(iconPath, paint)
                canvas.drawLine(3f, 23f, 19f, 23f, paint)
            }
            SelectionAction.THOUGHT -> {
                iconPath.moveTo(19f, 10f); iconPath.lineTo(19f, 5f)
                iconPath.quadTo(19f, 3f, 17f, 3f); iconPath.lineTo(5f, 3f)
                iconPath.quadTo(3f, 3f, 3f, 5f); iconPath.lineTo(3f, 15f)
                iconPath.quadTo(3f, 17f, 5f, 17f); iconPath.lineTo(6f, 17f)
                iconPath.lineTo(6f, 21f); iconPath.lineTo(10f, 17f)
                canvas.drawPath(iconPath, paint)
                iconPath.rewind()
                iconPath.moveTo(12f, 18f); iconPath.lineTo(19f, 11f)
                iconPath.lineTo(22f, 14f); iconPath.lineTo(15f, 21f)
                iconPath.lineTo(11f, 22f); iconPath.close()
                canvas.drawPath(iconPath, paint)
            }
            SelectionAction.COPY -> {
                canvas.drawRoundRect(8f, 8f, 21f, 21f, 2f, 2f, paint)
                iconPath.moveTo(16f, 5f); iconPath.lineTo(16f, 3f)
                iconPath.lineTo(3f, 3f); iconPath.lineTo(3f, 16f)
                iconPath.lineTo(5f, 16f)
                canvas.drawPath(iconPath, paint)
            }
            SelectionAction.DELETE -> {
                canvas.drawLine(3f, 6f, 21f, 6f, paint)
                iconPath.moveTo(8f, 6f); iconPath.lineTo(8f, 3f)
                iconPath.lineTo(16f, 3f); iconPath.lineTo(16f, 6f)
                iconPath.moveTo(5f, 6f); iconPath.lineTo(6f, 21f)
                iconPath.lineTo(18f, 21f); iconPath.lineTo(19f, 6f)
                iconPath.moveTo(10f, 10f); iconPath.lineTo(10f, 17f)
                iconPath.moveTo(14f, 10f); iconPath.lineTo(14f, 17f)
                canvas.drawPath(iconPath, paint)
            }
            SelectionAction.QUERY -> {
                canvas.drawCircle(10.5f, 10.5f, 6.4f, paint)
                canvas.drawLine(15.4f, 15.4f, 21f, 21f, paint)
                canvas.drawLine(7.6f, 9.2f, 13.4f, 9.2f, paint)
                canvas.drawLine(7.6f, 12.4f, 11.6f, 12.4f, paint)
            }
        }
    }

    /** Consume the whole pointer stream, including a drag or cancellation outside the button. */
    fun touch(event: MotionEvent, onAction: (SelectionAction) -> Unit): Boolean {
        fun index(): Int = if (touchBounds.contains(event.x, event.y) && actions.isNotEmpty())
            ((event.x - bounds.left) * actions.size / bounds.width()).toInt().coerceIn(actions.indices) else -1
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pressed = index()
            tracking = pressed >= 0
        }
        if (!tracking) return false
        if (event.actionMasked == MotionEvent.ACTION_MOVE && index() != pressed) pressed = -1
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val action = actions.getOrNull(pressed)?.takeIf { index() == pressed }
            tracking = false
            pressed = -1
            action?.let(onAction)
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            tracking = false
            pressed = -1
        }
        return true
    }
}

/** 菜单以实际选区端点为锚点。 */
internal fun selectionMenuAnchor(
    layout: ReaderTextLayout, ranges: List<Pair<Int, Int>>, viewport: RectF, originY: Float,
): RectF? {
    if (layout.text.isEmpty() || viewport.isEmpty) return null
    val to = ranges.filter { it.first >= 0 && it.first < it.second && it.second <= layout.text.length }
        .maxByOrNull { it.second }?.second ?: return null
    val line = layout.getLineForOffset(to - 1)
    val top = originY + layout.getLineTop(line)
    val bottom = originY + layout.getLineBottom(line)
    // A partially clipped end line would put the menu on a different visual line.
    if (top < viewport.top || bottom > viewport.bottom) return null
    // 与下划线、右手柄同一口径：行末取本行真实字形右边界，行内取插入点 x。
    val x = viewport.left + layout.selectionEndXOnLine(to, line)
    return RectF(x, top, x, bottom)
}
