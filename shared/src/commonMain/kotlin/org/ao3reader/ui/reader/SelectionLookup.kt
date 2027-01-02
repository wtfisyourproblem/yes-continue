package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer

data class SelectionLookup(
    val text: String,
    val word: String,
    val candidates: List<String>,
    val paragraphIndex: Int,
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
)

internal object SelectionClassifier {
    private const val MAX_WORD_CHARS = 40
    private const val EDGE_PUNCTUATION = "\"'“”‘’「」『』()（）[]【】<>《》.,!?;:，。！？；：、…-"
    private const val SENTENCE_PUNCTUATION = "。！？!?；;，,、\n\r"

    fun isSingleWord(text: String, candidates: List<String>): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it == '\n' || it == '\r' }) return false
        val core = trimmed.trim { it.isWhitespace() || it in EDGE_PUNCTUATION }
        if (core.isEmpty() || core.length > MAX_WORD_CHARS) return false
        if (core.any { it.isWhitespace() }) return false
        if (core.any { it in SENTENCE_PUNCTUATION }) return false
        if (candidates.isEmpty()) return false
        val possessiveStripped = core.removeSuffix("'s").removeSuffix("’s")
        return candidates.any { candidate ->
            candidate.equals(core, ignoreCase = true) ||
                (possessiveStripped != core && candidate.equals(possessiveStripped, ignoreCase = true))
        }
    }
}
