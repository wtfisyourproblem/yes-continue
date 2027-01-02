package org.ao3reader.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import org.ao3reader.core.model.HighlightAnchorLayer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies draw-time base color rules mirror `buildChapterItems` (R20 step 3). */
class ReaderDrawTimeColorTest {

    private val body = Color(0xFF112233)
    private val trans = Color(0xFF556677)

    private fun item(
        layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
        color: Color = body,
        isHeading: Boolean = false,
        isNoteSurface: Boolean = false,
        isAudioBlock: Boolean = false,
        sourceLength: Int? = null,
        surfaceColor: Color = Color.White,
    ) = ReaderItem.TextBlock(
        key = "k",
        paragraphIndex = if (isHeading) -1 else 0,
        translationKey = "0:0",
        text = "sample",
        annotated = AnnotatedString("sample"),
        style = TextStyle(color = color),
        links = emptyList(),
        layer = layer,
        selectable = !isHeading,
        isNoteSurface = isNoteSurface,
        isHeading = isHeading,
        isAudioBlock = isAudioBlock,
        sourceLength = sourceLength,
        surfaceColor = surfaceColor,
    )

    @Test
    fun originalBodyFollowsBodyColor() {
        assertEquals(body, readerDrawTimeBaseColor(item(color = Color.Magenta), body, trans))
    }

    @Test
    fun bilingualTranslationFollowsTranslationColor() {
        assertEquals(
            trans,
            readerDrawTimeBaseColor(
                item(layer = HighlightAnchorLayer.TRANSLATION, color = Color.Gray),
                body,
                trans,
            ),
        )
    }

    @Test
    fun replaceModeTranslationFollowsBodyColorNotTranslationColor() {
        val replaceTr = item(
            layer = HighlightAnchorLayer.TRANSLATION,
            color = body,
            sourceLength = 120,
        )
        assertEquals(body, readerDrawTimeBaseColor(replaceTr, body, trans))
    }

    @Test
    fun headingsKeepBakedExplicitColorAndDoNotFollowBodyColor() {
        val lightHeading = item(isHeading = true, color = Color.Black)
        assertEquals(Color.Black, readerDrawTimeBaseColor(lightHeading, body, trans))

        val darkHeading = item(isHeading = true, color = Color.Black, surfaceColor = Color(0xFF141414))
        assertEquals(Color.Black, readerDrawTimeBaseColor(darkHeading, body, trans))

        val replaceHeadingTr = item(
            layer = HighlightAnchorLayer.TRANSLATION,
            isHeading = true,
            color = Color.Black,
            sourceLength = 120,
        )
        assertEquals(Color.Black, readerDrawTimeBaseColor(replaceHeadingTr, body, trans))
    }

    @Test
    fun bilingualTitleTranslationUsesTranslationColor() {
        val bilingualTitleTr = item(
            layer = HighlightAnchorLayer.TRANSLATION,
            color = trans,
            isHeading = true,
            sourceLength = null,
        )
        assertEquals(trans, readerDrawTimeBaseColor(bilingualTitleTr, body, trans))
    }

    @Test
    fun audioBlockKeepsItsOwnAccentColor() {
        val accent = Color(0xFF801F2D)
        val audio = item(isAudioBlock = true, color = accent)
        assertEquals(accent, readerDrawTimeBaseColor(audio, body, trans))
    }

    @Test
    fun noteSurfaceKeepsBakedColorOnLightAndFollowsBodyOnDark() {
        val noteGray = Color(0xFF444444)
        val lightNote = item(color = noteGray, isNoteSurface = true, surfaceColor = Color.White)
        assertEquals(noteGray, readerDrawTimeBaseColor(lightNote, body, trans))

        val darkNote = item(color = noteGray, isNoteSurface = true, surfaceColor = Color(0xFF141414))
        assertEquals(body, readerDrawTimeBaseColor(darkNote, body, trans))

        val bilingualNoteTr = item(
            layer = HighlightAnchorLayer.TRANSLATION,
            color = trans,
            isNoteSurface = true,
            sourceLength = null,
            surfaceColor = Color.White,
        )
        assertEquals(trans, readerDrawTimeBaseColor(bilingualNoteTr, body, trans))
    }
}
