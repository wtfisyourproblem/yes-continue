package org.ao3reader.ui.reader

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import org.ao3reader.core.model.ReaderBodyFont
import kotlin.math.pow

/** Marker for a display-only indent after an explicit source break. */
internal class SoftBreakIndentSpan

/** Marker for a display-only paragraph first-line indent; zero-length, position = insertion point. */
internal class ParagraphIndentSpan

internal fun markParagraphIndent(builder: SpannableStringBuilder, at: Int) {
    if (at < 0 || at > builder.length) return
    builder.setSpan(ParagraphIndentSpan(), at, at, android.text.Spanned.SPAN_MARK_MARK)
}

internal fun markSoftBreaks(builder: SpannableStringBuilder, start: Int, body: String,
    explicit: List<Int>?, enabled: Boolean = true) {
    if (!enabled) return
    val candidates = explicit ?: body.indices.filter { body[it] == '\n' }
    for (i in candidates) {
        if (!shouldIndentAfterSoftBreak(body, i)) continue
        builder.setSpan(SoftBreakIndentSpan(), start + i, start + i + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/** Shared soft-break eligibility; raw break metadata stays intact. */
internal fun shouldIndentAfterSoftBreak(text: CharSequence, offset: Int): Boolean =
    offset > 0 && offset + 1 < text.length && text[offset] == '\n' &&
        text[offset - 1] != '\n' && !text[offset + 1].isWhitespace() && text[offset + 1] != '\uFFFC'

/** Exactly the same typeface is used by StaticLayout and cluster drawing. */
internal fun readerTypeface(base: Typeface, bold: Boolean, italic: Boolean): Typeface =
    Typeface.create(base, when {
        bold && italic -> Typeface.BOLD_ITALIC
        bold -> Typeface.BOLD
        italic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    })

internal class ReaderRunSpan(
    private val run: StyleRun,
    private val palette: ReaderPalette,
    private val face: ReaderFontFace = ReaderFontFaces.system,
) : MetricAffectingSpan() {
    val fingerprint: Int get() = run.hashCode()
    override fun updateMeasureState(tp: TextPaint) = apply(tp)
    override fun updateDrawState(tp: TextPaint) = apply(tp)
    private fun apply(tp: TextPaint) {
        tp.textSize *= run.scale
        tp.typeface = face.typeface(run.weight == Weight.Bold, run.italic)
        tp.color = palette.resolve(run.role, run.color)
        tp.style = if (run.weight == Weight.SemiBold) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
        tp.strokeWidth = if (run.weight == Weight.SemiBold) tp.textSize * InkStroke.ratio else 0f
        tp.strokeJoin = Paint.Join.ROUND
    }
}

internal class BodyFontSpan(
    private val face: ReaderFontFace,
) : MetricAffectingSpan() {
    override fun updateMeasureState(tp: TextPaint) {
        tp.typeface = face.typeface(bold = false, italic = false)
    }

    override fun updateDrawState(tp: TextPaint) = updateMeasureState(tp)
}

internal class RoleColorSpan(
    private val palette: ReaderPalette,
    private val role: ColorRole,
) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        tp.color = palette.resolve(role, tp.color)
    }
}

internal fun readableSourceColor(value: Int?, fallback: Int): Int {
    val color = value ?: return fallback
    fun component(c: Int): Double { val v = c / 255.0; return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4) }
    val luminance = .2126 * component(Color.red(color)) + .7152 * component(Color.green(color)) + .0722 * component(Color.blue(color))
    val contrast = 1.05 / (luminance + .05)
    return if (contrast >= 4.5) color else fallback
}

/** Indents use the reader's base size, independent of adjacent enlarged or reduced text. */
internal class ReaderIndentMetricSpan(private val size: Float, private val base: Typeface) : MetricAffectingSpan() {
    override fun updateMeasureState(tp: TextPaint) { tp.textSize = size; tp.typeface = base }
    override fun updateDrawState(tp: TextPaint) = updateMeasureState(tp)
}
