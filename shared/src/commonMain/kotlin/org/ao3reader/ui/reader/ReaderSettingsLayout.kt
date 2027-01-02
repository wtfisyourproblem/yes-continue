package org.ao3reader.ui.reader

import androidx.compose.ui.graphics.Color
import org.ao3reader.core.model.HighlightAnchorLayer

import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderSettings

/**
 * Layout-relevant subset of [ReaderSettings] used as the Compose layout key.
 *
 * Non-layout reading preferences (brightness, page mode, page-turn effect, auto-page flags,
 * ink weight, body text color, translation color) must NOT invalidate measured layout —
 * ink and base text colors are applied at draw time (see `ReaderSliceView` / `ReaderBlockLayout.draw`),
 * so changing them keeps the reading position like Android instead of triggering a full reflow.
 * `background`/`surfaceColor` stays in the key because it drives inline source-color contrast
 * fallback (`readableSourceColor`) and heading color selection.
 *
 * Kept as a derived value so `core:model` stays untouched (the Android app shares that model).
 */
internal data class ReaderLayoutSignature(
    val fontSizeSp: Float,
    val lineHeight: Float,
    val marginDp: Int,
    val preserveStyles: Boolean,
    val paragraphIndent: Boolean,
    val background: ReaderBackground,
    val chineseFont: ReaderBodyFont,
    val englishFont: ReaderBodyFont,
)

internal fun ReaderSettings.layoutSignature(): ReaderLayoutSignature = ReaderLayoutSignature(
    fontSizeSp = fontSizeSp,
    lineHeight = lineHeight,
    marginDp = marginDp,
    preserveStyles = preserveStyles,
    paragraphIndent = paragraphIndent,
    background = background,
    chineseFont = chineseFont,
    englishFont = englishFont,
)

internal fun readerDrawTimeBaseColor(
    item: ReaderItem.TextBlock,
    bodyColor: Color,
    translationColor: Color,
): Color = when {
    item.isAudioBlock -> item.style.color
    item.layer == HighlightAnchorLayer.TRANSLATION && item.sourceLength == null -> translationColor
    // Android `ReaderTextComposer`: headings are ColorRole.Explicit (fixed normalColor) and never
    // follow bodyTextColor; bilingual headings were already baked with transColor above.
    item.isHeading -> item.style.color
    // Note body paragraphs use fixed DKGRAY (#444444) on light surfaces and follow bodyColor on dark surfaces.
    item.isNoteSurface -> {
        val s = item.surfaceColor
        val isDark = (s.red * 0.299f + s.green * 0.587f + s.blue * 0.114f) < 0.45f
        if (isDark) bodyColor else item.style.color
    }
    else -> bodyColor
}
