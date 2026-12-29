package org.ao3reader.ui.reader

import org.ao3reader.core.model.TranslationDisplayMode

/** Durable cache results are offered here and shown as soon as a section is complete. */
data class ReaderTranslationPresentation(
    val chapterIndex: Int,
    val contentRevision: Int,
    val token: Long,
    val displayMode: TranslationDisplayMode,
    val available: Map<String, ParagraphTranslation>? = null,
    val translations: Map<String, ParagraphTranslation>? = null,
    val ready: Boolean = false,
    val layoutNowToken: Long = 0L,
) {
    val canStartLayout: Boolean get() = translations == null || ready

    fun offer(snapshot: Map<String, ParagraphTranslation>): ReaderTranslationPresentation =
        if (available == snapshot) this else copy(available = snapshot.toMap())

    fun commit(
        scope: ReaderTranslationScope,
        mode: TranslationDisplayMode,
        nextToken: Long,
        displayedKeys: Set<String>,
        immediate: Boolean = false,
    ): ReaderTranslationPresentation {
        if (scope.navigationInProgress ||
            scope.chapterIndex != chapterIndex || scope.contentRevision != contentRevision ||
            available == null) return this
        if (displayedKeys.isEmpty()) return this
        val displayed = available.filterKeys { it in displayedKeys }
        if (displayed.isEmpty() || (translations == displayed && displayMode == mode)) return this
        return copy(
            translations = displayed,
            displayMode = mode,
            token = nextToken,
            ready = false,
            layoutNowToken = if (immediate) nextToken else layoutNowToken,
        )
    }
}

