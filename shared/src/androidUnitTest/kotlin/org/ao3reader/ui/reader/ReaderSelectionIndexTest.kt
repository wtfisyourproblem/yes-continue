package org.ao3reader.ui.reader

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import org.ao3reader.core.model.HighlightAnchorLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Table-driven checks for the unified selection index port. Semantics must match Android
 * `BodySelectionIndex.drag`.
 */
class ReaderSelectionIndexTest {

    private val identityBoundaries: (String, String?) -> IntArray = { text, _ ->
        IntArray(text.length + 1) { it }
    }

    private fun block(
        key: String,
        paragraph: Int,
        text: String,
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        offset: Int = 0,
        translationKey: String? = "$paragraph:$paragraph",
    ) = ReaderItem.TextBlock(
        key = key,
        paragraphIndex = paragraph,
        paragraphOffset = offset,
        translationKey = translationKey,
        text = text,
        annotated = AnnotatedString(text),
        style = TextStyle(),
        links = emptyList(),
        layer = layer,
        selectable = true,
    )

    private fun selection(
        paragraph: Int,
        start: Int,
        end: Int,
        text: String,
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        translationKey: String = "$paragraph:$paragraph",
    ): ReaderSelection = ReaderSelection.of(
        listOf(
            SelectionSegment(
                paragraphIndex = paragraph,
                startOffset = start,
                endOffset = end,
                quote = text.substring(start, end),
                displayLength = text.length,
                layer = layer,
                translationKey = translationKey,
                beforeText = ReaderWordResolver.surroundingContext(text, start, end).first,
                afterText = ReaderWordResolver.surroundingContext(text, start, end).second,
            ),
        ),
    )!!

    @Test
    fun dragEndAcrossLayersBuildsOriginalThenTranslationPieces() {
        val original = block("o0", 0, "Hello world")
        val translation = block(
            "t0", 0, "你好世界",
            layer = HighlightAnchorLayer.TRANSLATION,
            translationKey = "0:0",
        )
        val next = block("o1", 1, "Second", translationKey = "1:1")
        val index = ReaderSelectionIndex(listOf(original, translation, next), "p", identityBoundaries)
        val active = selection(0, 6, 11, "Hello world")

        val outcome = index.drag(active, DragRole.End, "t0", 2, allowCollapse = false)

        assertTrue(outcome is DragOutcome.Move)
        val move = outcome as DragOutcome.Move
        assertEquals(DragRole.End, move.role)
        assertEquals(2, move.selection.segments.size)
        val first = move.selection.segments[0]
        assertEquals(HighlightAnchorLayer.ORIGINAL, first.layer)
        assertEquals(6, first.startOffset)
        assertEquals(11, first.endOffset)
        assertEquals("world", first.quote)
        val second = move.selection.segments[1]
        assertEquals(HighlightAnchorLayer.TRANSLATION, second.layer)
        assertEquals(0, second.startOffset)
        assertEquals(2, second.endOffset)
        assertEquals("你好", second.quote)
        assertEquals("0:0", second.translationKey)
        assertEquals("p", second.translationProfile)
    }

    @Test
    fun dragBackwardFlipsRoleToStart() {
        val original = block("o0", 0, "Hello world")
        val next = block("o1", 1, "Second para", translationKey = "1:1")
        val index = ReaderSelectionIndex(listOf(original, next), "p", identityBoundaries)
        val active = selection(1, 7, 11, "Second para") // "para"

        val outcome = index.drag(active, DragRole.End, "o0", 2, allowCollapse = false)

        assertTrue(outcome is DragOutcome.Move)
        val move = outcome as DragOutcome.Move
        assertEquals(DragRole.Start, move.role)
        assertEquals(2, move.selection.segments.size)
        assertEquals(2, move.selection.segments[0].startOffset)
        assertEquals(11, move.selection.segments[0].endOffset)
        assertEquals(0, move.selection.segments[1].startOffset)
        assertEquals(7, move.selection.segments[1].endOffset)
    }

    @Test
    fun dragToSamePlaceIsUnchanged() {
        val original = block("o0", 0, "Hello world")
        val index = ReaderSelectionIndex(listOf(original), "p", identityBoundaries)
        val active = selection(0, 6, 11, "Hello world")

        val outcome = index.drag(active, DragRole.End, "o0", 11, allowCollapse = false)

        assertEquals(DragOutcome.Unchanged, outcome)
    }

    @Test
    fun dragSnapsEndpointsToGraphemeBoundaries() {
        val text = "a\uD83D\uDE00b" // a, emoji (2 UTF-16 units), b
        val original = block("o0", 0, text)
        val boundaries: (String, String?) -> IntArray = { _, _ -> intArrayOf(0, 1, 3, 4) }
        val index = ReaderSelectionIndex(listOf(original), "p", boundaries)
        val active = selection(0, 0, 1, text)

        // End dragged to raw offset 2 (inside the surrogate pair); end snaps forward to boundary 3
        // so the selection covers `a` plus the whole emoji and never splits the pair.
        val outcome = index.drag(active, DragRole.End, "o0", 2, allowCollapse = false)

        assertTrue(outcome is DragOutcome.Move)
        val move = outcome as DragOutcome.Move
        val seg = move.selection.segments.single()
        assertEquals(0, seg.startOffset)
        assertEquals(3, seg.endOffset)
        assertEquals("a\uD83D\uDE00", seg.quote)
    }

    @Test
    fun dragToBlockWithUnknownKeyIsUnchanged() {
        val original = block("o0", 0, "Hello")
        val index = ReaderSelectionIndex(listOf(original), "p", identityBoundaries)
        val active = selection(0, 0, 5, "Hello")

        assertEquals(DragOutcome.Unchanged, index.drag(active, DragRole.End, "missing", 0))
    }

    @Test
    fun displayRangeOnlyMatchesItsOwnTranslationChunk() {
        val chunk1 = block(
            "t0", 0, "你好",
            layer = HighlightAnchorLayer.TRANSLATION,
            translationKey = "0:0@0-10",
        )
        val chunk2 = block(
            "t1", 0, "世界",
            layer = HighlightAnchorLayer.TRANSLATION,
            translationKey = "0:0@10-20",
        )
        val seg = SelectionSegment(
            paragraphIndex = 0,
            startOffset = 0,
            endOffset = 2,
            quote = "世界",
            layer = HighlightAnchorLayer.TRANSLATION,
            translationKey = "0:0@10-20",
        )

        assertNull(selectionSegmentDisplayRange(seg, chunk1))
        assertEquals(0..1, selectionSegmentDisplayRange(seg, chunk2))
    }

    @Test
    fun displayRangeUsesParagraphOffsetForOriginalBlocks() {
        val chunk = block("o0", 3, "abcdef", offset = 10, translationKey = "ch:3@10-16")
        val seg = SelectionSegment(
            paragraphIndex = 3,
            startOffset = 12,
            endOffset = 15,
            quote = "cde",
            layer = HighlightAnchorLayer.ORIGINAL,
            translationKey = "ch:3@10-16",
        )

        val range = selectionSegmentDisplayRange(seg, chunk)
        assertNotNull(range)
        assertEquals(2..4, range)
    }

    @Test
    fun displayRangeRejectsNoteSurfaceItems() {
        val note = block("n0", 0, "note").copy(isNoteSurface = true)
        val seg = SelectionSegment(0, 0, 4, "note", layer = HighlightAnchorLayer.ORIGINAL)
        assertNull(selectionSegmentDisplayRange(seg, note))
    }

    @Test
    fun fixedSegmentDoesNotRelocateToRepeatedQuoteInAnotherChunk() {
        // Fixed segment points to chunk 1, but its quote text happens to repeat in chunk 2 too.
        // Android `range()` rejects it strictly (chunk id + exact offset quote), so drag is Unchanged.
        val c0 = block("o-c0", 3, "abcdef", offset = 0, translationKey = "0:3@0-6")
        val c1 = block("o-c1", 3, "zzabab", offset = 10, translationKey = "0:3@10-16")
        val index = ReaderSelectionIndex(listOf(c0, c1), "p", identityBoundaries)
        // seg claims chunk @10-16 but startOffset belongs to paragraph offset 0..6 -> invalid in c1
        val bad = SelectionSegment(
            paragraphIndex = 3,
            startOffset = 0,
            endOffset = 2,
            quote = "ab",
            layer = HighlightAnchorLayer.ORIGINAL,
            translationKey = "0:3@10-16",
        )
        val active = ReaderSelection.of(listOf(bad))!!

        assertEquals(DragOutcome.Unchanged, index.drag(active, DragRole.End, "o-c0", 4))
    }

    @Test
    fun fixedChunkBeforeViewportIsPreservedUsingTranslationKeyChunkStart() {
        // Only chunk [20,30) is visible in `blocks`; the fixed segment belongs to chunk [0,10) above it.
        // `block.key` has NO '@' suffix, so chunk comparison must read `translationKey`.
        val visibleChunk = block("p-0-3-20", 3, "JKLM", offset = 20, translationKey = "0:3@20-30")
        val index = ReaderSelectionIndex(listOf(visibleChunk), "p", identityBoundaries)
        val beforeSeg = SelectionSegment(
            paragraphIndex = 3,
            startOffset = 0,
            endOffset = 2,
            quote = "AB",
            layer = HighlightAnchorLayer.ORIGINAL,
            translationKey = "0:3@0-10",
        )
        val active = ReaderSelection.of(listOf(beforeSeg))!!

        val outcome = index.drag(active, DragRole.End, "p-0-3-20", 1, allowCollapse = false)

        assertTrue(outcome is DragOutcome.Move)
        val segments = (outcome as DragOutcome.Move).selection.segments
        assertEquals(2, segments.size)
        assertEquals("AB", segments[0].quote)
        assertEquals("J", segments[1].quote)
        assertEquals(20, segments[1].startOffset)
    }

    @Test
    fun duplicateSliceItemsForSameBlockAreCountedOnce() {
        // A long block split into multiple PageSlices on the SAME page yields repeated `item` refs
        // in PagedReader; index must count its text once in `flat` and emit at most one segment.
        val item = block("o0", 0, "Hello world")
        val index = ReaderSelectionIndex(listOf(item, item), "p", identityBoundaries)
        val active = selection(0, 0, 2, "Hello world")

        val outcome = index.drag(active, DragRole.End, "o0", 11, allowCollapse = false)

        assertTrue(outcome is DragOutcome.Move)
        val segments = (outcome as DragOutcome.Move).selection.segments
        assertEquals(1, segments.size)
        assertEquals("Hello world", segments[0].quote)
    }
}
