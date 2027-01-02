package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.platform.graphemeClusterBoundaries

/**
 * Multiplatform port of Android `BodySelectionIndex.drag`: treats every visible text block
 * (original paragraph / translation block / 60k-char slice block, in display order) as one
 * unified index so handle dragging can freely cross layers and slice chunks.
 *
 * Offsets follow the existing storage convention:
 * - ORIGINAL blocks use global paragraph offsets (`block.paragraphOffset + local`).
 * - TRANSLATION blocks use block-local offsets (`0..block.text.length`) keyed by the block's own
 *   `translationKey` (including any `@start-end` chunk suffix), never a synthesized `chapter:para`.
 */
internal class ReaderSelectionIndex(
    blocks: List<ReaderItem.TextBlock>,
    private val translationProfile: String,
    private val boundariesOf: (text: String, languageTag: String?) -> IntArray = ::graphemeClusterBoundaries,
) {
    private val blocks: List<ReaderItem.TextBlock> = blocks.filter {
        it.selectable && it.paragraphIndex >= 0 && !it.isNoteSurface && it.text.isNotEmpty()
    }.distinctBy { it.key }
    private val flat: IntArray = IntArray(this.blocks.size + 1).also { arr ->
        for (i in this.blocks.indices) arr[i + 1] = arr[i] + this.blocks[i].text.length
    }

    private fun baseOf(block: ReaderItem.TextBlock): Int =
        if (block.layer == HighlightAnchorLayer.TRANSLATION) 0 else block.paragraphOffset

    private fun blockIndex(key: String): Int = blocks.indexOfFirst { it.key == key }

    private fun chunkStartOf(block: ReaderItem.TextBlock): Int =
        block.translationKey?.let(::contentKeyParagraphStart) ?: block.paragraphOffset

    private fun isBeforeAll(seg: SelectionSegment): Boolean {
        val first = blocks.firstOrNull() ?: return false
        val firstChunk = chunkStartOf(first)
        return seg.paragraphIndex < first.paragraphIndex ||
            (seg.paragraphIndex == first.paragraphIndex &&
                contentKeyParagraphStart(seg.translationKey) < firstChunk)
    }

    private fun isAfterAll(seg: SelectionSegment): Boolean {
        val last = blocks.lastOrNull() ?: return false
        val lastChunk = chunkStartOf(last)
        return seg.paragraphIndex > last.paragraphIndex ||
            (seg.paragraphIndex == last.paragraphIndex &&
                contentKeyParagraphStart(seg.translationKey) > lastChunk)
    }

    /**
     * Exact Android `BodySelectionIndex.range`: match by `(paragraph, chunk, layer)` id, require
     * exact key + quote at the stored offset, and only use the legacy translation fallback when
     * `translationKey` is empty. Never relocate to a repeated quote in another chunk.
     */
    private fun locate(seg: SelectionSegment): Triple<Int, Int, Int>? {
        val segChunk = contentKeyParagraphStart(seg.translationKey)
        val bi = blocks.indices.firstOrNull { i ->
            val b = blocks[i]
            b.paragraphIndex == seg.paragraphIndex &&
                b.layer == seg.layer &&
                chunkStartOf(b) == segChunk
        }
        if (bi != null) {
            val b = blocks[bi]
            val base = baseOf(b)
            val from = seg.startOffset - base
            val to = seg.endOffset - base
            if (from >= 0 && to > from && to <= b.text.length &&
                (seg.translationKey.isEmpty() || seg.translationKey == b.translationKey.orEmpty()) &&
                seg.quote.length == to - from &&
                b.text.startsWith(seg.quote, from)
            ) {
                return Triple(bi, from, to)
            }
            return null
        }
        if (seg.translationKey.isEmpty() && seg.displayLength > 0) {
            val legacyBi = blocks.indices.firstOrNull { i ->
                val b = blocks[i]
                b.layer == HighlightAnchorLayer.TRANSLATION &&
                    b.paragraphIndex == seg.paragraphIndex &&
                    chunkStartOf(b) == segChunk
            }
            if (legacyBi != null) {
                val b = blocks[legacyBi]
                if (b.text.length == seg.displayLength && b.text.startsWith(seg.quote, seg.startOffset)) {
                    return Triple(legacyBi, seg.startOffset, seg.startOffset + seg.quote.length)
                }
            }
        }
        return null
    }

    private fun segmentFor(blockIndex: Int, from: Int, to: Int): SelectionSegment? {
        val block = blocks[blockIndex]
        val a = from.coerceIn(0, block.text.length)
        val b = to.coerceIn(a, block.text.length)
        if (b <= a) return null
        // Snap endpoints to grapheme cluster boundaries like Android `BodySelectionIndex.Block.segment`.
        val (snappedFrom, snappedTo) = snapRange(blockIndex, a, b)
        if (snappedTo <= snappedFrom) return null
        val quote = block.text.substring(snappedFrom, snappedTo)
        val translated = block.layer == HighlightAnchorLayer.TRANSLATION
        val base = baseOf(block)
        val (before, after) = ReaderWordResolver.surroundingContext(block.text, snappedFrom, snappedTo)
        return SelectionSegment(
            paragraphIndex = block.paragraphIndex,
            startOffset = base + snappedFrom,
            endOffset = base + snappedTo,
            quote = quote,
            displayLength = block.text.length,
            layer = block.layer,
            translationKey = block.translationKey.orEmpty(),
            translationProfile = if (translated) translationProfile else "",
            beforeText = before,
            afterText = after,
        )
    }

    private val boundaryCache = HashMap<Int, IntArray>()

    private fun snapRange(blockIndex: Int, from: Int, to: Int): Pair<Int, Int> {
        val block = blocks[blockIndex]
        val text = block.text
        if (text.isEmpty()) return 0 to 0
        val boundaries = boundaryCache.getOrPut(blockIndex) {
            boundariesOf(text, block.languageTag)
        }
        if (boundaries.isEmpty()) return from to to
        fun before(off: Int): Int {
            var lo = 0
            var hi = boundaries.lastIndex
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (boundaries[mid] <= off) lo = mid else hi = mid - 1
            }
            return boundaries[lo].coerceIn(0, text.length)
        }
        fun after(off: Int): Int {
            var lo = 0
            var hi = boundaries.lastIndex
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (boundaries[mid] >= off) hi = mid else lo = mid + 1
            }
            return boundaries[lo].coerceIn(0, text.length)
        }
        val a = before(from)
        val b = after(to)
        return a to b.coerceAtLeast(a)
    }

    fun drag(
        active: ReaderSelection,
        role: DragRole,
        targetKey: String,
        targetLocalOffset: Int,
        allowCollapse: Boolean = false,
    ): DragOutcome {
        if (role == DragRole.None || blocks.isEmpty() || active.segments.isEmpty()) return DragOutcome.Unchanged
        val targetIdx = blockIndex(targetKey)
        if (targetIdx < 0) return DragOutcome.Unchanged
        val total = flat[blocks.size]
        val targetFlat = flat[targetIdx] + targetLocalOffset.coerceIn(0, blocks[targetIdx].text.length)

        val fixed = if (role == DragRole.End) active.segments.first() else active.segments.last()
        val fixedLoc = locate(fixed)
        val anchor = when {
            fixedLoc != null -> {
                val (bi, f, t) = fixedLoc
                if (role == DragRole.End) flat[bi] + f else flat[bi] + t
            }
            isBeforeAll(fixed) -> -1
            isAfterAll(fixed) -> total + 1
            else -> return DragOutcome.Unchanged
        }
        val from = minOf(anchor, targetFlat)
        val to = maxOf(anchor, targetFlat)
        val pieces = ArrayList<SelectionSegment>()
        if (anchor < 0) pieces += active.segments.takeWhile { isBeforeAll(it) }
        for (i in blocks.indices) {
            val bs = flat[i]
            val be = flat[i + 1]
            if (be <= from) continue
            if (bs >= to) break
            val a = maxOf(bs, from) - bs
            val b = minOf(be, to) - bs
            if (a >= b) continue
            segmentFor(i, a, b)?.let { pieces += it }
        }
        if (anchor > total) pieces += active.segments.takeLastWhile { isAfterAll(it) }
        val next = ReaderSelection.of(pieces)?.takeUnless { pieces.all { it.quote.isBlank() } }
            ?: return if (allowCollapse) DragOutcome.Collapsed else DragOutcome.Unchanged
        val newRole = if (targetFlat < anchor) DragRole.Start else DragRole.End
        return if (next == active && role == newRole) DragOutcome.Unchanged else DragOutcome.Move(next, newRole)
    }

    /** 对齐 Android `BodySelectionIndex.edge`：向前取末块末尾，向后取首块开头。 */
    fun edge(forward: Boolean): Pair<String, Int>? {
        val block = (if (forward) blocks.lastOrNull() else blocks.firstOrNull()) ?: return null
        return block.key to (if (forward) block.text.length else 0)
    }

    /** 对齐 Android `BodySelectionIndex.entry`：切入新切片后落在边界块内侧 1 字符处。 */
    fun entry(forward: Boolean): Pair<String, Int>? {
        val block = (if (forward) blocks.firstOrNull() else blocks.lastOrNull()) ?: return null
        return block.key to (if (forward) 1.coerceAtMost(block.text.length) else (block.text.length - 1).coerceAtLeast(0))
    }
}

/**
 * Local `[from, to)` display range of [seg] inside [item], or null when the segment belongs to
 * another block or its quote no longer matches at the pinned offset (strict Android `BodySelectionIndex.range`
 * parity: exact non-empty `translationKey`, chunk-aware base, bounds and quote length/text check).
 */
internal fun selectionSegmentDisplayRange(seg: SelectionSegment, item: ReaderItem.TextBlock): IntRange? {
    if (!item.selectable || item.isNoteSurface || item.paragraphIndex < 0) return null
    if (seg.paragraphIndex != item.paragraphIndex || seg.layer != item.layer) return null
    val translated = item.layer == HighlightAnchorLayer.TRANSLATION
    if (seg.translationKey.isNotEmpty()) {
        if (seg.translationKey != item.translationKey.orEmpty()) return null
        if (!translated && contentKeyParagraphStart(seg.translationKey) != item.paragraphOffset) return null
    } else if (!translated && item.paragraphOffset != 0) {
        // Unpinned legacy segments carry chunk=0 identity; never attach them to a later 60k slice.
        return null
    }
    val base = if (translated) 0 else item.paragraphOffset
    val from = seg.startOffset - base
    val to = seg.endOffset - base
    if (from < 0 || to <= from || to > item.text.length) return null
    if (to - from != seg.quote.length || !item.text.startsWith(seg.quote, from)) return null
    return from until to
}
