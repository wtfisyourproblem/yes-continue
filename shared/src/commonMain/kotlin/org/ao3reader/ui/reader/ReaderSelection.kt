package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.HighlightPiece
import org.ao3reader.core.model.excerpt
import org.ao3reader.core.model.isImageParagraph
import kotlin.math.roundToInt

/** 当前正文块里的摘录。原文偏移相对完整自然段，译文偏移相对实际翻译块。 */
data class SelectionSegment(
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val quote: String,
    val displayLength: Int = -1,
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationKey: String = "",
    val translationProfile: String = "",
    val beforeText: String = "",
    val afterText: String = "",
)

data class ReaderSelection(
    val startParagraph: Int,
    val startOffset: Int,
    val endParagraph: Int,
    val endOffset: Int,
    val segments: List<SelectionSegment>,
) {
    fun pieces(): List<HighlightPiece> = segments.map { segment ->
        HighlightPiece(
            segment.paragraphIndex - startParagraph, segment.layer,
            segment.translationKey.substringAfter('@', "").let { if (it.isEmpty()) "" else "@$it" },
            segment.startOffset, segment.endOffset, segment.quote, segment.translationProfile,
            segment.beforeText, segment.afterText,
        )
    }

    val quote: String get() = pieces().excerpt()

    val isMultiParagraph: Boolean get() = startParagraph != endParagraph

    val first: SelectionSegment? get() = segments.firstOrNull()

    companion object {
        fun single(
            paragraphIndex: Int,
            startOffset: Int,
            endOffset: Int,
            quote: String,
            displayLength: Int,
            layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
            translationKey: String = "",
            translationProfile: String = "",
        ) = ReaderSelection(
            startParagraph = paragraphIndex,
            startOffset = startOffset,
            endParagraph = paragraphIndex,
            endOffset = endOffset,
            segments = listOf(
                SelectionSegment(
                    paragraphIndex, startOffset, endOffset, quote, displayLength,
                    layer, translationKey, translationProfile,
                ),
            ),
        )

        fun of(segments: List<SelectionSegment>): ReaderSelection? {
            if (segments.isEmpty()) return null
            val head = segments.first()
            val tail = segments.last()
            return ReaderSelection(
                startParagraph = head.paragraphIndex,
                startOffset = head.startOffset,
                endParagraph = tail.paragraphIndex,
                endOffset = tail.endOffset,
                segments = segments,
            )
        }
    }
}

/** 同一条记录的所有可见片段共用 ID、选中状态和感想。 */
internal fun ReaderNote.highlightSpans(paragraphs: List<String>, selected: Boolean = false): List<HighlightSpan> =
    selectionSegments(this, paragraphs).map { segment ->
        HighlightSpan(
            id = id, paragraphIndex = segment.paragraphIndex, startOffset = segment.startOffset,
            endOffset = segment.endOffset, quote = segment.quote, hasNote = hasThought, selected = selected,
            layer = segment.layer, translationProfile = segment.translationProfile,
            translationQuote = segment.quote, translationStartOffset = segment.startOffset,
            translationEndOffset = segment.endOffset, translationKey = segment.translationKey,
            beforeText = segment.beforeText, afterText = segment.afterText,
        )
    }

internal fun selectionSegments(
    note: ReaderNote,
    paragraphs: List<String>,
): List<SelectionSegment> {
    val first = note.paragraphIndex ?: return emptyList()
    if (note.anchorLost) return emptyList()
    if (note.pieces.isNotEmpty()) return note.pieces.map { piece ->
        val paragraph = first + piece.paragraphDelta
        SelectionSegment(
            paragraph, piece.startOffset, piece.endOffset, piece.quote, layer = piece.layer,
            translationKey = "${note.chapterIndex}:$paragraph${piece.chunk}",
            translationProfile = piece.profile, beforeText = piece.beforeText, afterText = piece.afterText,
        )
    }
    if (note.isTranslationAnchor) {
        val quote = note.translationQuote ?: return emptyList()
        val start = note.translationStartOffset ?: return emptyList()
        if (start < 0 || quote.isBlank() || note.endParagraphIndex != null) return emptyList()
        return listOf(SelectionSegment(first, start, start + quote.length, quote,
            layer = note.anchorLayer, translationKey = note.translationKey, translationProfile = note.translationProfile))
    }
    val start = note.startOffset ?: return emptyList()
    val end = note.endOffset ?: return emptyList()
    if (first !in paragraphs.indices) return emptyList()
    val last = (note.endParagraphIndex ?: first).coerceIn(first, paragraphs.lastIndex)
    if (start < 0 || end <= 0 || (last == first && end <= start)) return emptyList()
    val snapshot = note.quote?.split('\n').orEmpty()

    val drawable = (first..last).filter { paragraph ->
        val text = paragraphs.getOrNull(paragraph)?.trim().orEmpty()
        text.isNotEmpty() && !text.isImageParagraph()
    }
    val exact = snapshot.size == drawable.size

    val out = ArrayList<SelectionSegment>(drawable.size)
    drawable.forEachIndexed { index, paragraph ->
        val text = paragraphs.getOrNull(paragraph)!!.trim()
        val from = if (paragraph == first) start.coerceIn(0, text.length) else 0
        val to = if (paragraph == last) end.coerceIn(from, text.length) else text.length
        if (to <= from) return@forEachIndexed
        val quote = if (exact) snapshot[index] else text.substring(from, to)
        out += SelectionSegment(paragraph, from, to, quote)
    }
    return out
}

/** 按选区生成时的 [SelectionSegment.displayLength] 将显示偏移换算为原文偏移。 */
internal fun toStoredSelection(
    selection: ReaderSelection,
    originalParagraphs: List<String>,
): ReaderSelection {
    if (selection.segments.none { it.displayLength > 0 }) return selection
    val segments = selection.segments.map { segment ->
        val original = originalParagraphs.getOrNull(segment.paragraphIndex)?.trim().orEmpty()
        val displayed = segment.displayLength
        if (original.isEmpty() || displayed <= 0) return@map segment
        val from = (segment.startOffset.toFloat() * original.length / displayed)
            .roundToInt().coerceIn(0, original.length - 1)
        val to = (segment.endOffset.toFloat() * original.length / displayed)
            .roundToInt().coerceIn(from + 1, original.length)
        segment.copy(
            startOffset = from,
            endOffset = to,
            quote = original.substring(from, to),
            displayLength = original.length,
        )
    }
    return ReaderSelection.of(segments) ?: selection
}

internal data class StoredHighlight(
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val endParagraphIndex: Int?,
    val quote: String,
    val anchorLayer: HighlightAnchorLayer,
    val translationProfile: String = "",
    val translationQuote: String? = null,
    val translationStartOffset: Int? = null,
    val translationEndOffset: Int? = null,
    val translationKey: String = "",
    val pieces: List<HighlightPiece> = emptyList(),
)

internal fun toStoredHighlight(
    selection: ReaderSelection,
    originalParagraphs: List<String>,
): StoredHighlight? {
    val head = selection.segments.firstOrNull() ?: return null
    if (selection.segments.all { it.quote.isBlank() }) return null
    val ranges = linkedMapOf<Int, IntRange>()
    for (segment in selection.segments) {
        val paragraph = segment.paragraphIndex
        val text = originalParagraphs.getOrNull(paragraph)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val translated = segment.layer == HighlightAnchorLayer.TRANSLATION
        val base = contentKeyParagraphStart(segment.translationKey)
        val limit = segment.translationKey.substringAfter('@', "").substringAfter('-').toIntOrNull() ?: text.length
        if (base >= limit || limit > text.length || segment.startOffset < 0 || segment.endOffset <= segment.startOffset) return null
        if (translated) {
            if (segment.displayLength > 0 && segment.endOffset > segment.displayLength) return null
        } else if (segment.startOffset < base || segment.endOffset > limit ||
            segment.quote.length != segment.endOffset - segment.startOffset ||
            !text.startsWith(segment.quote, segment.startOffset)
        ) return null
        fun sourceOffset(offset: Int): Int {
            if (!translated || segment.displayLength <= 0) return offset
            return base + (offset.toDouble() * (limit - base) / segment.displayLength).roundToInt()
        }
        var from = sourceOffset(segment.startOffset).coerceIn(base, limit - 1)
        var to = sourceOffset(segment.endOffset).coerceIn(from + 1, limit)
        // 译文投影可能落在一个 UTF-16 代理对中间。导航引文也必须能无损落库。
        if (from > 0 && text[from].isLowSurrogate()) from--
        if (to < text.length && text[to].isLowSurrogate()) to++
        val previous = ranges[paragraph]
        val start = if (paragraph == head.paragraphIndex && head.layer == HighlightAnchorLayer.ORIGINAL) {
            previous?.first ?: from
        } else minOf(previous?.first ?: from, from)
        ranges[paragraph] = start until maxOf(previous?.let { it.last + 1 } ?: to, to)
    }
    val first = ranges.keys.first()
    val last = ranges.keys.last()
    val translated = head.layer == HighlightAnchorLayer.TRANSLATION
    return StoredHighlight(
        paragraphIndex = first,
        startOffset = ranges.getValue(first).first,
        endOffset = ranges.getValue(last).last + 1,
        endParagraphIndex = last.takeIf { it > first },
        quote = (first..last).joinToString("\n\n") { p ->
            val text = originalParagraphs[p].trim()
            ranges[p]?.let { text.substring(it) } ?: text
        },
        anchorLayer = head.layer,
        translationProfile = head.translationProfile,
        translationQuote = head.quote.takeIf { translated },
        translationStartOffset = head.startOffset.takeIf { translated },
        translationEndOffset = head.endOffset.takeIf { translated },
        translationKey = head.translationKey.takeIf { translated }.orEmpty(),
        pieces = selection.pieces(),
    )
}

internal data class SelectionPoint(val paragraph: Int, val offset: Int) {
    fun before(other: SelectionPoint): Boolean =
        paragraph < other.paragraph || (paragraph == other.paragraph && offset < other.offset)
}
