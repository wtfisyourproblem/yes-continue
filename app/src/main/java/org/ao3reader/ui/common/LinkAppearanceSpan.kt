package org.ao3reader.ui.common

import android.text.TextPaint
import android.text.style.CharacterStyle

internal class LinkAppearanceSpan(private val color: Int) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        tp.color = color
        tp.isUnderlineText = true
    }
}
