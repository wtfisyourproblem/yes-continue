package org.ao3reader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import org.ao3reader.core.model.HighlightAnchorLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionDragResolverTest {

    private val identityBoundaries: (String, String?) -> IntArray = { text, _ ->
        IntArray(text.length + 1) { it }
    }

    private fun block(
        key: String,
        paragraph: Int,
        text: String,
        layer: HighlightAnchorLayer,
        translationKey: String? = "$paragraph:$paragraph",
    ) = ReaderItem.TextBlock(
        key = key,
        paragraphIndex = paragraph,
        paragraphOffset = 0,
        translationKey = translationKey,
        text = text,
        annotated = AnnotatedString(text),
        style = TextStyle(),
        links = emptyList(),
        layer = layer,
        selectable = true,
    )

    @Test
    fun nearestHandleHitUsesCircularRadiusAndPicksClosest() {
        val handles = listOf(
            HandleHitCandidate(DragRole.Start, HighlightAnchorLayer.ORIGINAL, Offset(100f, 50f)),
            HandleHitCandidate(DragRole.End, HighlightAnchorLayer.ORIGINAL, Offset(120f, 50f)),
        )
        assertEquals(DragRole.Start, findNearestHandleHit(Offset(106f, 52f), handles, 18f)?.role)
        assertEquals(DragRole.End, findNearestHandleHit(Offset(115f, 50f), handles, 18f)?.role)
        assertNull(findNearestHandleHit(Offset(100f, 69f), handles, 18f))
    }

    @Test
    fun clampHandleYForViewportClampsInsideAndCullsBeyondMargin() {
        assertEquals(100f, clampHandleYForViewport(80f, 100f, 500f, 28f))
        assertEquals(500f, clampHandleYForViewport(520f, 100f, 500f, 28f))
        assertEquals(250f, clampHandleYForViewport(250f, 100f, 500f, 28f))
        assertNull(clampHandleYForViewport(71f, 100f, 500f, 28f))
        assertNull(clampHandleYForViewport(529f, 100f, 500f, 28f))
    }

    @Test
    fun selectionIndexEdgeAndEntryMatchAndroidSemantics() {
        val b0 = block("o0", 0, "hello", HighlightAnchorLayer.ORIGINAL, "0:0")
        val b1 = block("t0", 0, "你好世界", HighlightAnchorLayer.TRANSLATION, "0:0")
        val index = ReaderSelectionIndex(listOf(b0, b1), "p", identityBoundaries)

        assertEquals("t0" to 4, index.edge(forward = true))
        assertEquals("o0" to 0, index.edge(forward = false))
        assertEquals("o0" to 1, index.entry(forward = true))
        assertEquals("t0" to 3, index.entry(forward = false))
    }
}
