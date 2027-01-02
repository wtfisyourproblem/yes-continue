package org.ao3reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks `readerImageBox` mirrors Android `ReaderTextComposer.imageBlockSize`. */
class ReaderImageBoxTest {

    @Test
    fun missingImageUsesDefaultRatioAcrossContentWidth() {
        val box = readerImageBox(null, contentWidthPx = 1000, contentHeightPx = 2000)
        assertEquals(1000, box.widthPx)
        assertEquals(750, box.heightPx)
        assertFalse(box.clamped)
    }

    @Test
    fun landscapeImageKeepsAspectRatio() {
        val img = ChapterImage(path = "/tmp/a.jpg", width = 1000, height = 500)
        val box = readerImageBox(img, contentWidthPx = 800, contentHeightPx = 2000)
        assertEquals(800, box.widthPx)
        assertEquals(400, box.heightPx)
        assertFalse(box.clamped)
    }

    @Test
    fun tallImageIsClampedToNinetyPercentViewportAndNarrowedProportionally() {
        val img = ChapterImage(path = "/tmp/tall.jpg", width = 500, height = 1000)
        val box = readerImageBox(img, contentWidthPx = 1000, contentHeightPx = 2000)
        // Native height would be 2000px; clamp to 0.9 * 2000 = 1800, width shrinks to 900.
        assertTrue(box.clamped)
        assertEquals(1800, box.heightPx)
        assertEquals(900, box.widthPx)
    }

    @Test
    fun invalidDimensionsFallBackToDefaultRatio() {
        val img = ChapterImage(path = "/tmp/bad.jpg", width = 0, height = 0)
        val box = readerImageBox(img, contentWidthPx = 600, contentHeightPx = 1000)
        assertEquals(600, box.widthPx)
        assertEquals(450, box.heightPx)
        assertFalse(box.clamped)
    }

    @Test
    fun tinyViewportStillProducesPositiveSize() {
        val box = readerImageBox(null, contentWidthPx = 0, contentHeightPx = 0)
        assertTrue(box.widthPx >= 1)
        assertTrue(box.heightPx >= 1)
    }
}
