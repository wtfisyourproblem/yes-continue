package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.isImageParagraph

internal enum class DragRole { None, Start, End }

internal sealed interface DragOutcome {
    data class Move(val selection: ReaderSelection, val role: DragRole) : DragOutcome

    data object Collapsed : DragOutcome

    data object Unchanged : DragOutcome
}

/** 手柄拖拽的纯逻辑：触点偏移 → 新的选区。 */
internal object SelectionDragResolver {

    fun pointAt(originalRanges: List<IntRange>, offset: Int): SelectionPoint? {
        if (originalRanges.isEmpty()) return null
        val index = originalRanges.indexOfLast { offset >= it.first }
        if (index < 0) return SelectionPoint(0, 0)
        val range = originalRanges[index]
        val total = range.last - range.first + 1
        return SelectionPoint(index, (offset - range.first).coerceIn(0, total))
    }

    /** 两个「段落号 + 段内偏移」→ 一次选区（顺序无关，内部会排好）。 */
    fun between(
        paragraphs: List<String>,
        a: SelectionPoint,
        b: SelectionPoint,
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        translationProfile: String = "",
        translationKeyOf: (Int) -> String = { "" },
    ): ReaderSelection? {
        val forward = a.before(b)
        val start = if (forward) a else b
        val end = if (forward) b else a
        if (start == end) return null
        val translated = layer == HighlightAnchorLayer.TRANSLATION
        fun segment(paragraph: Int, from: Int, to: Int, text: String, quote: String) = SelectionSegment(
            paragraphIndex = paragraph,
            startOffset = from,
            endOffset = to,
            quote = quote,
            displayLength = text.length,
            layer = layer,
            translationKey = if (translated) translationKeyOf(paragraph) else "",
            translationProfile = if (translated) translationProfile else "",
        )
        val segments = ArrayList<SelectionSegment>(end.paragraph - start.paragraph + 1)
        if (start.paragraph == end.paragraph) {
            val text = paragraphs.getOrNull(start.paragraph).orEmpty()
            val from = start.offset.coerceIn(0, text.length)
            val to = end.offset.coerceIn(0, text.length)
            if (to <= from) return null
            segments += segment(start.paragraph, from, to, text, text.substring(from, to))
        } else {
            val first = paragraphs.getOrNull(start.paragraph).orEmpty()
            val from = start.offset.coerceIn(0, first.length)
            if (from < first.length && !first.isImageParagraph()) {
                segments += segment(start.paragraph, from, first.length, first, first.substring(from))
            }
            for (paragraph in (start.paragraph + 1) until end.paragraph) {
                val text = paragraphs.getOrNull(paragraph).orEmpty()
                if (text.isEmpty() || text.isImageParagraph()) continue
                segments += segment(paragraph, 0, text.length, text, text)
            }
            val last = paragraphs.getOrNull(end.paragraph).orEmpty()
            val to = end.offset.coerceIn(0, last.length)
            if (to > 0 && !last.isImageParagraph()) {
                segments += segment(end.paragraph, 0, to, last, last.substring(0, to))
            }
        }
        return ReaderSelection.of(segments)
    }

    fun resolve(
        paragraphs: List<String>,
        active: ReaderSelection,
        role: DragRole,
        point: SelectionPoint,
        allowCollapse: Boolean = true,
        translationKeyOf: (Int) -> String = { "" },
        layer: HighlightAnchorLayer? = null,
    ): DragOutcome {
        if (role == DragRole.None) return DragOutcome.Unchanged
        val head = active.segments.firstOrNull()
        val effectiveLayer = layer ?: head?.layer ?: HighlightAnchorLayer.ORIGINAL
        val profile = if (effectiveLayer == HighlightAnchorLayer.TRANSLATION) head?.translationProfile.orEmpty() else ""
        val startPoint = SelectionPoint(active.startParagraph, active.startOffset)
        val endPoint = SelectionPoint(active.endParagraph, active.endOffset)
        fun build(from: SelectionPoint, to: SelectionPoint): ReaderSelection? =
            between(paragraphs, from, to, effectiveLayer, profile, translationKeyOf)
        return when (role) {
            DragRole.Start -> when {
                point.before(endPoint) -> moved(build(point, endPoint), DragRole.Start, active, allowCollapse)
                endPoint.before(point) -> moved(build(endPoint, point), DragRole.End, active, allowCollapse)
                else -> collapsed(allowCollapse)
            }
            DragRole.End -> when {
                endPoint.before(point) -> moved(build(startPoint, point), DragRole.End, active, allowCollapse)
                point.before(startPoint) -> moved(build(point, startPoint), DragRole.Start, active, allowCollapse)
                else -> moved(build(startPoint, point), DragRole.End, active, allowCollapse)
            }
            DragRole.None -> DragOutcome.Unchanged
        }
    }

    private fun moved(
        next: ReaderSelection?,
        role: DragRole,
        active: ReaderSelection,
        allowCollapse: Boolean,
    ): DragOutcome = when {
        next == null -> collapsed(allowCollapse)
        next == active -> DragOutcome.Unchanged
        else -> DragOutcome.Move(next, role)
    }

    private fun collapsed(allowCollapse: Boolean): DragOutcome =
        if (allowCollapse) DragOutcome.Collapsed else DragOutcome.Unchanged
}
