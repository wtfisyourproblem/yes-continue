package org.ao3reader.ui.reader

import org.ao3reader.core.model.PageMode
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationTextColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Checks the layout signature only tracks layout-relevant preferences (R20). */
class ReaderLayoutSignatureTest {

    @Test
    fun nonLayoutPreferencesDoNotChangeSignature() {
        val base = ReaderSettings()
        val changed = base.copy(
            brightness = 0.4f,
            pageMode = PageMode.SCROLL,
            pageTurnEffect = PageTurnEffect.PARALLEL,
            autoPageEnabled = true,
            autoPageIntervalSeconds = 30,
            // R20 steps 2 & 3: ink and body text color are draw-time only and must not reflow.
            ink = ReaderInk.HEAVY,
            bodyTextColor = TranslationTextColor.DARK_RED,
        )
        assertEquals(base.layoutSignature(), changed.layoutSignature())
    }

    @Test
    fun layoutPreferencesChangeSignature() {
        val base = ReaderSettings()
        assertNotEquals(base.layoutSignature(), base.copy(fontSizeSp = base.fontSizeSp + 1f).layoutSignature())
        assertNotEquals(base.layoutSignature(), base.copy(lineHeight = base.lineHeight + 0.1f).layoutSignature())
        assertNotEquals(base.layoutSignature(), base.copy(marginDp = base.marginDp + 4).layoutSignature())
        assertNotEquals(base.layoutSignature(), base.copy(preserveStyles = !base.preserveStyles).layoutSignature())
        assertNotEquals(base.layoutSignature(), base.copy(paragraphIndent = !base.paragraphIndent).layoutSignature())
    }
}
