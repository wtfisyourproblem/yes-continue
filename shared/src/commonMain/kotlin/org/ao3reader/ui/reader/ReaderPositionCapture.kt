package org.ao3reader.ui.reader

/** Captures the native reader's position synchronously when translation is enabled. */
class ReaderPositionCapture {
    var read: (() -> ReaderTranslationScope?)? = null
}
