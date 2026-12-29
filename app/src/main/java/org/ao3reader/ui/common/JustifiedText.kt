package org.ao3reader.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.AndroidView
import org.ao3reader.core.model.LinkFormat

internal val SerifTypeface: Typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)

private const val SEMIBOLD_STROKE_RATIO = 0.010f

private const val DEFAULT_LINE_HEIGHT_EM = 1.56f

private const val PARAGRAPH_GAP_EM = 0.85f

@Composable
fun JustifiedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: ComposeColor = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    links: List<LinkFormat> = emptyList(),
    linkColor: ComposeColor = MaterialTheme.colorScheme.primary,
    onLinkClick: ((LinkFormat) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val textSizePx = with(density) {
        if (style.fontSize.isSpecified) style.fontSize.toPx() else 16f * density.density
    }
    val lineHeightPx = with(density) {
        if (style.lineHeight.isSpecified) style.lineHeight.toPx()
        else textSizePx * DEFAULT_LINE_HEIGHT_EM
    }
    val gapPx = textSizePx * PARAGRAPH_GAP_EM
    val textColor = color.toArgb()
    val linkArgb = linkColor.toArgb()
    val click = onLinkClick?.takeIf { links.isNotEmpty() }
    val viewRef = remember { mutableStateOf<SummaryTextView?>(null) }
    val tapModifier = if (click == null) {
        Modifier
    } else {
        Modifier.pointerInput(links, click) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val view = viewRef.value ?: return@awaitEachGesture
                val hit = view.linkAt(down.position.x, down.position.y)
                    ?: return@awaitEachGesture
                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                up.consume()
                click(hit)
            }
        }
    }

    AndroidView(
        modifier = modifier.then(tapModifier),
        factory = { context -> SummaryTextView(context).also { viewRef.value = it } },
        update = { view ->
            view.update(
                text = text,
                sizePx = textSizePx,
                heightPx = lineHeightPx,
                gapPx = gapPx,
                color = textColor,
                linkColor = linkArgb,
                links = if (click == null) emptyList() else links,
                lines = maxLines,
            )
        },
    )
}

private class SummaryTextView(context: Context) : View(context) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = SerifTypeface
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private var value = ""
    private var textSizePx = 16f * resources.spScale
    private var lineHeightPx = 0f
    private var paragraphGapPx = 0f
    private var textColor = Color.BLACK
    private var linkColor = Color.BLACK
    private var links: List<LinkFormat> = emptyList()
    private var maxLines = Int.MAX_VALUE
    private var layout: SummaryTextLayout? = null

    private var builtWidth = 0

    fun update(
        text: String,
        sizePx: Float,
        heightPx: Float,
        gapPx: Float,
        color: Int,
        linkColor: Int,
        links: List<LinkFormat>,
        lines: Int,
    ) {
        if (
            text == value && sizePx == textSizePx && heightPx == lineHeightPx &&
            gapPx == paragraphGapPx && color == textColor && linkColor == this.linkColor &&
            links == this.links && lines == maxLines
        ) {
            return
        }
        value = text
        textSizePx = sizePx
        lineHeightPx = heightPx
        paragraphGapPx = gapPx
        textColor = color
        this.linkColor = linkColor
        this.links = links
        maxLines = lines
        builtWidth = 0
        requestLayout()
        invalidate()
    }

    fun linkAt(x: Float, y: Float): LinkFormat? =
        layout?.linkAt(x - paddingLeft, y - paddingTop)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        if (available > 0) rebuild(available)
        val height = (layout?.height ?: 0) + paddingTop + paddingBottom
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height)
    }

    private fun rebuild(width: Int) {
        if (width == builtWidth) return
        builtWidth = width
        val text = value
        if (text.isBlank() || width <= 0) {
            layout = null
            return
        }
        paint.textSize = textSizePx
        paint.color = textColor
        paint.strokeWidth = textSizePx * SEMIBOLD_STROKE_RATIO
        layout = SummaryTextLayout(
            text = text,
            basePaint = paint,
            widthPx = width,
            lineHeightPx = lineHeightPx,
            maxLines = maxLines,
            paragraphGapPx = paragraphGapPx,
            firstLineIndentPx = 0f,
            links = links,
            linkColor = linkColor,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val current = layout ?: return
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        current.draw(canvas)
        canvas.restore()
    }
}
