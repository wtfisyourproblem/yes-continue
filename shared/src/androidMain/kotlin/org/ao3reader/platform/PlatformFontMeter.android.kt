package org.ao3reader.platform

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.inkPadding
import java.util.Locale

private fun buildPaint(key: PlatformFontKey): TextPaint {
    val style = when {
        key.bold && key.italic -> Typeface.BOLD_ITALIC
        key.bold -> Typeface.BOLD
        key.italic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    }
    val base = if (key.bodyFont == ReaderBodyFont.SOURCE_HAN_SANS) Typeface.SANS_SERIF else Typeface.SERIF
    return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = key.sizePx.coerceAtLeast(1f)
        typeface = Typeface.create(base, style)
        key.languageTag?.takeIf { it.isNotBlank() }?.let { textLocale = Locale.forLanguageTag(it) }
    }
}

internal actual fun platformFontMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformFontMetrics {
    val fm = buildPaint(key).fontMetrics
    return PlatformFontMetrics(fm.ascent, fm.descent)
}

internal actual fun platformSpaceWidth(
    context: PlatformContext?,
    key: PlatformFontKey,
): Float {
    val paint = buildPaint(key)
    val w = paint.measureText(" ")
    return if (w.isFinite() && w > 0f) w else paint.textSize * 0.25f
}

internal actual fun platformRunAdvance(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
    ctxStart: Int,
    ctxEnd: Int,
    offset: Int,
): Float {
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    val o = offset.coerceIn(s, e)
    if (s >= e || o <= s) return 0f
    val cs = ctxStart.coerceIn(0, s)
    val ce = ctxEnd.coerceIn(e, text.length)
    val paint = buildPaint(key)
    val adv = runCatching { paint.getRunAdvance(text, s, e, cs, ce, false, o) }.getOrDefault(0f)
    if (adv.isFinite() && adv > 0f) return adv
    val fallback = runCatching { paint.measureText(text, s, o) }.getOrDefault(0f)
    return if (fallback.isFinite() && fallback > 0f) fallback else (o - s) * paint.textSize * 0.5f
}

internal actual fun platformTextBounds(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
): PlatformTextBounds {
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    if (s >= e) return PlatformTextBounds(0f, 0f, 0f, 0f, isEmpty = true)
    val box = Rect()
    buildPaint(key).getTextBounds(text, s, e, box)
    return PlatformTextBounds(
        left = box.left.toFloat(),
        top = box.top.toFloat(),
        right = box.right.toFloat(),
        bottom = box.bottom.toFloat(),
        isEmpty = box.isEmpty,
    )
}

internal actual fun platformHyphenMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformHyphenMetrics {
    val paint = buildPaint(key)
    val box = Rect()
    paint.getTextBounds("-", 0, 1, box)
    val advance = paint.measureText("-").takeIf { it.isFinite() && it > 0f } ?: (paint.textSize * 0.30f)
    return PlatformHyphenMetrics(
        advance = advance,
        inkLeft = box.left.toFloat(),
        inkRight = box.right.toFloat(),
        padding = inkPadding(paint.textSize),
    )
}
