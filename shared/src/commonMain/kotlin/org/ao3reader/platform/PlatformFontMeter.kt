package org.ao3reader.platform

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ReaderBodyFont

internal data class PlatformFontMetrics(
    val ascent: Float,
    val descent: Float,
) {
    val naturalHeight: Float get() = descent - ascent
}

internal data class PlatformTextBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isEmpty: Boolean,
)

internal data class PlatformHyphenMetrics(
    val advance: Float,
    val inkLeft: Float,
    val inkRight: Float,
    val padding: Float,
) {
    val reservedWidth: Float get() = maxOf(advance, inkRight + padding)
}

internal data class PlatformFontKey(
    val bodyFont: ReaderBodyFont,
    val sizePx: Float,
    val bold: Boolean,
    val italic: Boolean,
    val languageTag: String? = null,
)

internal expect fun platformFontMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformFontMetrics

internal expect fun platformRunAdvance(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
    ctxStart: Int = start,
    ctxEnd: Int = end,
    offset: Int = end,
): Float

internal expect fun platformSpaceWidth(
    context: PlatformContext?,
    key: PlatformFontKey,
): Float

internal expect fun platformTextBounds(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
): PlatformTextBounds

internal expect fun platformHyphenMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformHyphenMetrics
