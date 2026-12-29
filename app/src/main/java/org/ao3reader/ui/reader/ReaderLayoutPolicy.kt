package org.ao3reader.ui.reader

import org.ao3reader.core.model.ReaderBlockAlign

internal fun ReaderBlockAlign.isEnglishBodySupported(): Boolean = when (this) {
    ReaderBlockAlign.DEFAULT,
    ReaderBlockAlign.LEFT,
    ReaderBlockAlign.JUSTIFY,
    ReaderBlockAlign.CENTER,
    ReaderBlockAlign.RIGHT,
    -> true
}

internal fun ReaderBlockAlign.allowsEnglishJustification(): Boolean =
    this == ReaderBlockAlign.DEFAULT ||
        this == ReaderBlockAlign.JUSTIFY ||
        this == ReaderBlockAlign.LEFT

internal fun ReaderBlockAlign.allowsEnglishLineEndHyphenation(): Boolean = when (this) {
    ReaderBlockAlign.DEFAULT,
    ReaderBlockAlign.JUSTIFY,
    ReaderBlockAlign.LEFT,
    -> true

    ReaderBlockAlign.CENTER,
    ReaderBlockAlign.RIGHT,
    -> false
}
