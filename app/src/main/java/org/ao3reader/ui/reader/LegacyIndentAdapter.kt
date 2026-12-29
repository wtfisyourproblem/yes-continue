package org.ao3reader.ui.reader

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.ReplacementSpan
import android.graphics.Typeface
import org.ao3reader.core.model.ReaderBodyFont

/** 适配结果：显示文本、显示↔原文映射，以及已按显示坐标平移过的样式/对象/块。 */
internal class AdaptedLayoutText(
    val display: SpannableStringBuilder,
    val map: DisplayOffsetMap,
    val spans: List<LayoutSpan>,
    val objects: List<LayoutObject>,
    val blocks: List<LangBlock>,
)

internal object LegacyIndentAdapter {
    fun adapt(
        sourceText: String,
        spanned: Spanned?,
        insertions: List<Int>,
        fontPx: Float,
        typeface: Typeface,
        textSpans: List<LayoutSpan>,
        inlineObjects: List<LayoutObject>,
        blocks: List<LangBlock>,
        fontFaceFor: ((ReaderBodyFont) -> ReaderFontFace)? = null,
    ): AdaptedLayoutText? {
        if (insertions.isEmpty()) return null
        val map = DisplayOffsetMap(insertions)
        val display = SpannableStringBuilder()
        var previous = 0
        for (at in map.insertions) {
            display.append(sourceText, previous, at).append(PARAGRAPH_INDENT)
            previous = at
        }
        display.append(sourceText, previous, sourceText.length)
        if (spanned != null) for (span in spanned.getSpans(0, sourceText.length, Any::class.java)) {
            if (span is SoftBreakIndentSpan || span is ParagraphIndentSpan) continue
            val start = spanned.getSpanStart(span)
            val end = spanned.getSpanEnd(span)
            if (span is CharacterStyle && span !is ReplacementSpan) {
                // 逐段平移，避免样式跨过插入的空格。
                for (range in map.segments(start, end)) {
                    display.setSpan(CharacterStyle.wrap(span), range.first, range.last + 1, spanned.getSpanFlags(span))
                }
            } else {
                display.setSpan(span, map.toDisplay(start), map.toDisplay(end), spanned.getSpanFlags(span))
            }
        }
        val mappedSpans = textSpans.flatMap { span ->
            map.segments(span.range.start, span.range.end).map { r ->
                span.copy(range = LayoutRange(r.first, r.last + 1))
            }
        }.toMutableList()
        for ((i, at) in map.insertions.withIndex()) {
            val start = at + i * 2
            val blockFont = bodyFontAt(blocks, at)
            val indentTypeface = fontFaceFor?.invoke(blockFont)?.regularTypeface ?: typeface
            display.setSpan(ReaderIndentMetricSpan(fontPx, indentTypeface), start, start + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (textSpans.isNotEmpty()) {
                mappedSpans += LayoutSpan(LayoutRange(start, start + 2), LayoutStyle(fontSize = fontPx))
            }
        }
        mappedSpans.sortBy { it.range.start }
        val mappedObjects = inlineObjects.map {
            it.copy(range = LayoutRange(map.toDisplay(it.range.start), map.toDisplay(it.range.end)))
        }
        val mappedBlocks = blocks.map {
            it.copy(
                start = map.toDisplayBoundary(it.start),
                end = map.toDisplayBoundary(it.end),
                softBreakOffsets = it.softBreakOffsets.map { offset -> map.toDisplay(offset) },
            )
        }
        return AdaptedLayoutText(display, map, mappedSpans, mappedObjects, mappedBlocks)
    }

    /** 插入点所在的块字体。插入点位于块起点或块内的 `[start, end)`；越界时取最近的前一块。 */
    private fun bodyFontAt(blocks: List<LangBlock>, offset: Int): ReaderBodyFont {
        if (blocks.isEmpty()) return ReaderBodyFont.SYSTEM
        var fallback = blocks.first()
        for (block in blocks) {
            if (block.start > offset) break
            fallback = block
            if (offset < block.end) return block.bodyFont
        }
        return fallback.bodyFont
    }
}
