package org.ao3reader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import org.ao3reader.core.model.HighlightAnchorLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-safe coverage for iOS/shared reader lookup candidate rules and Android-parity menu geometry.
 * Uses Latin fixtures so word extraction stays on pure `latinWord` (no platform BreakIterator stub).
 */
class SelectionLookupAndMenuTest {

    private fun block(
        key: String,
        paragraph: Int,
        text: String,
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        offset: Int = 0,
        translationKey: String? = "$paragraph:0",
        languageTag: String? = "en",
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
        languageTag = languageTag,
    )

    private fun seg(
        paragraph: Int,
        start: Int,
        end: Int,
        quote: String,
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        key: String = "$paragraph:0",
    ) = SelectionSegment(
        paragraphIndex = paragraph,
        startOffset = start,
        endOffset = end,
        quote = quote,
        layer = layer,
        translationKey = key,
    )

    @Test
    fun displayRangeRejectsDriftedQuoteAndWrongChunkIdentity() {
        val item = block("o", 0, "hello world", translationKey = "0:0")
        assertNull(selectionSegmentDisplayRange(seg(0, 0, 5, "worl"), item))
        assertNull(selectionSegmentDisplayRange(seg(0, 0, 4, "hello"), item))
        assertNull(selectionSegmentDisplayRange(seg(0, 0, 5, "hello", key = "0:0@10-20"), item))
        // Unpinned original segment must not attach to a later 60k slice.
        val later = block("o2", 0, "hello world", offset = 10, translationKey = "0:0@10-21")
        assertNull(selectionSegmentDisplayRange(seg(0, 10, 15, "hello", key = ""), later))
        val first = block("o1", 0, "hello world", offset = 0, translationKey = "0:0")
        assertEquals(0 until 5, selectionSegmentDisplayRange(seg(0, 0, 5, "hello", key = ""), first))
    }

    @Test
    fun activeLookupCandidatesFollowTouchLayerOnly() {
        val original = block("o", 0, "apple banana", layer = HighlightAnchorLayer.ORIGINAL, translationKey = "0:0")
        val translated = block("t", 0, "gamma delta", layer = HighlightAnchorLayer.TRANSLATION, translationKey = "0:0", languageTag = "fr")
        val items = listOf(original, translated)
        val sel = ReaderSelection(
            startParagraph = 0,
            startOffset = 0,
            endParagraph = 0,
            endOffset = 11,
            segments = listOf(
                seg(0, 0, 5, "apple", HighlightAnchorLayer.ORIGINAL, "0:0"),
                seg(0, 0, 11, "gamma delta", HighlightAnchorLayer.TRANSLATION, "0:0"),
            ),
        )

        val trLookup = buildSelectionLookup(sel, items, touchLayer = HighlightAnchorLayer.TRANSLATION, touchWord = "gamma")
        assertNotNull(trLookup)
        assertEquals(HighlightAnchorLayer.TRANSLATION, trLookup!!.layer)
        assertEquals(listOf("gamma", "delta"), trLookup.candidates)
        assertEquals("gamma", trLookup.word)

        val origLookup = buildSelectionLookup(sel, items, touchLayer = HighlightAnchorLayer.ORIGINAL, touchWord = "apple")
        assertNotNull(origLookup)
        assertEquals(HighlightAnchorLayer.ORIGINAL, origLookup!!.layer)
        assertEquals(listOf("apple"), origLookup.candidates)

        // Unknown touchLayer falls back to first segment's layer like Android `layerAtTouch`.
        val fallback = buildSelectionLookup(sel, items, touchLayer = null, touchWord = null)
        assertEquals(HighlightAnchorLayer.ORIGINAL, fallback!!.layer)
        assertEquals(listOf("apple"), fallback.candidates)
    }

    @Test
    fun explicitTouchLayerWinsWhenSameWordAppearsInBothLayers() {
        // "bank" appears in BOTH original and translation segments; string matching would wrongly pick ORIGINAL
        // when touch was actually on the TRANSLATION segment.
        val original = block("o", 0, "bank street", layer = HighlightAnchorLayer.ORIGINAL, translationKey = "0:0")
        val translated = block("t", 0, "bank river", layer = HighlightAnchorLayer.TRANSLATION, translationKey = "0:0", languageTag = "en")
        val items = listOf(original, translated)
        val sel = ReaderSelection(
            0, 0, 0, 10,
            listOf(
                seg(0, 0, 10, "bank street", HighlightAnchorLayer.ORIGINAL, "0:0"),
                seg(0, 0, 9, "bank river", HighlightAnchorLayer.TRANSLATION, "0:0"),
            ),
        )
        val lookup = buildSelectionLookup(sel, items, touchLayer = HighlightAnchorLayer.TRANSLATION, touchWord = "bank")!!
        assertEquals(HighlightAnchorLayer.TRANSLATION, lookup.layer)
        assertEquals(listOf("bank", "river"), lookup.candidates)
        assertEquals("bank", lookup.word)

        // If handle drag moved the selection off the touch layer entirely, fall back to first segment's layer
        // rather than returning empty candidates.
        val onlyOriginalSel = ReaderSelection(0, 0, 0, 10, listOf(sel.segments.first()))
        val draggedAway = buildSelectionLookup(onlyOriginalSel, items, touchLayer = HighlightAnchorLayer.TRANSLATION, touchWord = "bank")!!
        assertEquals(HighlightAnchorLayer.ORIGINAL, draggedAway.layer)
        assertEquals(listOf("bank", "street"), draggedAway.candidates)
    }

    @Test
    fun lookupResolvesCorrectSixtyKChunkBlock() {
        val chunk0 = block("o0", 0, "alpha beta", offset = 0, translationKey = "0:5@0-10")
        val chunk1 = block("o1", 0, "gamma delta", offset = 10, translationKey = "0:5@10-20")
        val items = listOf(chunk0, chunk1)
        // Segment on second chunk: original offsets are global paragraph offsets (10..20), base subtracts chunk start.
        val segChunk1 = seg(0, 10, 20, "gamma delta", HighlightAnchorLayer.ORIGINAL, "0:5@10-20")
        val sel = ReaderSelection(0, 10, 0, 20, listOf(segChunk1))
        val lookup = buildSelectionLookup(sel, items, touchLayer = HighlightAnchorLayer.ORIGINAL)!!
        assertEquals(listOf("gamma", "delta"), lookup.candidates)

        // Unpinned legacy empty-key segment maps to chunk-0 block only, never chunk 1.
        val legacySeg = seg(0, 0, 5, "alpha", HighlightAnchorLayer.ORIGINAL, key = "")
        val legacyLookup = buildSelectionLookup(ReaderSelection(0, 0, 0, 5, listOf(legacySeg)), items, touchLayer = HighlightAnchorLayer.ORIGINAL)!!
        assertEquals(listOf("alpha"), legacyLookup.candidates)
    }

    @Test
    fun activeLookupDefaultWordAndEmptyCandidatesMatchAndroid() {
        val item = block("o", 3, "hello world", translationKey = "3:0")
        val seg = seg(3, 0, 11, "hello world", key = "3:0")
        val sel = ReaderSelection(3, 0, 3, 11, listOf(seg))

        val touch = buildSelectionLookup(sel, listOf(item), touchWord = "world")!!
        assertEquals(listOf("hello", "world"), touch.candidates)
        assertEquals("world", touch.word)
        assertEquals(3, touch.paragraphIndex)

        val miss = buildSelectionLookup(sel, listOf(item), touchWord = "absent")!!
        assertEquals("hello", miss.word)

        // Punctuation-only selection: Android returns empty candidates (not `listOf(text)`), so `isSingleWord` is false.
        val punctBlock = block("p", 0, "—", translationKey = "0:0")
        val punctSeg = seg(0, 0, 1, "—", key = "0:0")
        val punctSel = ReaderSelection(0, 0, 0, 1, listOf(punctSeg))
        val punctLookup = buildSelectionLookup(punctSel, listOf(punctBlock))!!
        assertTrue(punctLookup.candidates.isEmpty())
        assertEquals("—", punctLookup.word)
        assertTrue(!SelectionClassifier.isSingleWord(punctLookup.text, punctLookup.candidates))
    }

    @Test
    fun savedLookupUsesCurrentResolvedRangeOnBlock() {
        val blockItem = block("o", 2, "alpha beta gamma delta", translationKey = "2:2")
        // Stale offsets [0,10) do not match quote "gamma delta"; resolveHighlightDisplayRange relocates to [11,22).
        val span = HighlightSpan(
            id = 7L,
            paragraphIndex = 2,
            startOffset = 0,
            endOffset = 10,
            quote = "gamma delta",
            layer = HighlightAnchorLayer.ORIGINAL,
            translationKey = "2:2",
        )
        val lookup = buildSavedHighlightsLookup(listOf(span), listOf(blockItem), currentProfile = "p", touchWord = "delta")
        assertNotNull(lookup)
        assertEquals(listOf("gamma", "delta"), lookup!!.candidates)
        assertEquals("delta", lookup.word)
        assertEquals("gamma delta", lookup.text)
        assertEquals(2, lookup.paragraphIndex)
    }

    @Test
    fun menuAnchorHidesOnPartialEndLineClippingAndPicksLastVisibleRange() {
        val viewport = Rect(20f, 100f, 380f, 700f)
        assertNull(
            computeSelectionMenuAnchor(
                listOf(MenuAnchorCandidate(0, 0, 10, 0, 100, 690f, 722f, 200f)),
                viewport,
            ),
        )
        assertNull(
            computeSelectionMenuAnchor(
                listOf(MenuAnchorCandidate(0, 0, 10, 0, 100, 90f, 122f, 200f)),
                viewport,
            ),
        )
        // Ranges outside visible char window are ignored (Android `it.to > first && it.from < last`).
        val outOfVisible = MenuAnchorCandidate(9, 150, 160, 0, 100, 200f, 232f, 250f)
        val lastVisible = MenuAnchorCandidate(2, 0, 8, 0, 100, 500f, 532f, 180f)
        val earlier = MenuAnchorCandidate(1, 0, 30, 0, 100, 300f, 332f, 120f)
        assertEquals(Rect(180f, 300f, 180f, 532f), computeSelectionMenuAnchor(listOf(earlier, lastVisible, outOfVisible), viewport))
    }

    @Test
    fun menuPlacementMatchesAndroidCenterYAnd16dpTouchExpansion() {
        val density = 2f
        val marginPx = 40f
        val topPad = 120f
        val bottomPad = 60f

        val aboveAnchor = Rect(500f, 500f, 500f, 540f)
        val above = placeSelectionToolbar(aboveAnchor, 4, 1000f, 1600f, marginPx, topPad, bottomPad, density)!!
        assertEquals(38.4f * density * 4, above.widthPx, 0.001f)
        assertEquals(38.4f * density, above.heightPx, 0.001f)
        assertEquals(aboveAnchor.top - 10f * density - 38.4f * density, above.topLeft.y, 0.001f)
        assertEquals(500f - above.widthPx / 2f, above.topLeft.x, 0.001f)
        assertEquals(above.topLeft.y - 16f * density, above.touchTopPx, 0.001f)
        assertEquals(above.heightPx + 16f * density, above.touchHeightPx, 0.001f)

        val nearTop = placeSelectionToolbar(Rect(500f, 130f, 500f, 170f), 1, 1000f, 1600f, marginPx, topPad, bottomPad, density)!!
        assertEquals(170f + 10f * density, nearTop.topLeft.y, 0.001f)
        assertEquals(nearTop.topLeft.y, nearTop.touchTopPx, 0.001f)
        assertEquals(nearTop.heightPx, nearTop.touchHeightPx, 0.001f)

        val many = placeSelectionToolbar(Rect(0f, 500f, 0f, 540f), 20, 300f, 1600f, marginPx, topPad, bottomPad, density)!!
        assertEquals((300f - marginPx * 2), many.widthPx, 0.001f)
        assertEquals(marginPx, many.topLeft.x, 0.001f)
    }

    @Test
    fun toolbarRespondsAcrossFullTouchBounds() {
        val w = 4 * 76.8f
        val h = 76.8f
        assertEquals(0, toolbarCellIndexAt(Offset(10f, 30f), w, h, 0f, h, 4))
        assertEquals(3, toolbarCellIndexAt(Offset(w - 1f, h - 1f), w, h, 0f, h, 4))
        assertEquals(-1, toolbarCellIndexAt(Offset(-1f, 30f), w, h, 0f, h, 4))
        assertEquals(-1, toolbarCellIndexAt(Offset(w, 30f), w, h, 0f, h, 4))
        assertEquals(-1, toolbarCellIndexAt(Offset(50f, -0.5f), w, h, 0f, h, 4))
        assertEquals(-1, toolbarCellIndexAt(Offset(50f, h), w, h, 0f, h, 4))
        // 上方 16dp 触摸扩展带应同样命中对应按钮列。
        assertEquals(0, toolbarCellIndexAt(Offset(50f, 10f), w, h + 32f, 32f, h, 4))
        assertEquals(0, toolbarCellIndexAt(Offset(50f, 40f), w, h + 32f, 32f, h, 4))
    }

    @Test
    fun extendedLatinCharactersUseLatinWordPathWithoutPlatformSegmenter() {
        // IPA Extensions: ʃ (0283), ɑ (0251) — must be treated as Latin by isLatinLike (pure JVM latinWord).
        val ipa = "\u0283\u0251n"
        assertEquals(WordSpan(0, 3), ReaderWordResolver.wordAt(ipa, 1))
        // Fullwidth Latin letters.
        val fullwidth = "\uFF21\uFF22\uFF23"
        assertEquals(WordSpan(0, 3), ReaderWordResolver.wordAt(fullwidth, 2))
        // Latin Extended-C/D sample U+2C60.
        val extC = "\u2C60abc"
        assertEquals(WordSpan(0, 4), ReaderWordResolver.wordAt(extC, 2))
    }
}
