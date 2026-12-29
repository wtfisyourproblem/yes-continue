package org.ao3reader.ui.reader

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

internal class SelectionHandlePainter(density: Float) {

    val radius: Float = 4.5f * density

    private val haloPad: Float = 4.5f * density

    private val haloRadius: Float = radius + haloPad

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** 圆心的纵向落点：行基线。 */
    fun centerY(lineBaseline: Int, offsetY: Float): Float = lineBaseline + offsetY

    fun draw(canvas: Canvas, xs: FloatArray, ys: FloatArray, count: Int) {
        if (count <= 0) return
        paint.color = Color.WHITE
        for (i in 0 until count) canvas.drawCircle(xs[i], ys[i], haloRadius, paint)
        paint.color = Color.BLACK
        for (i in 0 until count) canvas.drawCircle(xs[i], ys[i], radius, paint)
    }
}
