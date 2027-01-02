package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer

internal const val SELECTION_OVERLAY_DAY = 0x33801F2D
internal val SELECTION_OVERLAY_EINK = 0xFFDCDCDC.toInt()
internal val LINK_DAY = 0xFF1F4E79.toInt()

data class HighlightSpan(
    val id: Long,
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val quote: String? = null,
    val hasNote: Boolean = false,
    val selected: Boolean = false,
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationProfile: String = "",
    val translationQuote: String? = null,
    val translationStartOffset: Int? = null,
    val translationEndOffset: Int? = null,
    val translationKey: String = "",
    val beforeText: String = "",
    val afterText: String = "",
    val searchResult: Boolean = false,
)

/** 引文唯一时可随重排移动；重复引文必须由上下文消歧。 */
internal fun locateExcerpt(body: String, quote: String, offset: Int, before: String = "", after: String = ""): Int? {
    if (quote.isEmpty() || quote.length > body.length) return null
    fun contextMatches(at: Int): Boolean =
        body.regionMatches(at - before.length, before, 0, before.length) &&
            body.regionMatches(at + quote.length, after, 0, after.length)
    if (offset in 0..body.length - quote.length && body.startsWith(quote, offset) && contextMatches(offset)) return offset
    val first = body.indexOf(quote)
    if (first < 0) return null
    if (body.indexOf(quote, first + 1) < 0) return first
    var candidate: Int? = null
    var at = first
    while (at >= 0) {
        if (contextMatches(at)) {
            if (candidate != null) return null
            candidate = at
        }
        at = body.indexOf(quote, at + 1)
    }
    return candidate
}
