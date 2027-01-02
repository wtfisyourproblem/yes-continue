package org.ao3reader.core.model

data class HighlightPiece(
    val paragraphDelta: Int,
    val layer: HighlightAnchorLayer,
    val chunk: String,
    val startOffset: Int,
    val endOffset: Int,
    val quote: String,
    val profile: String,
    val beforeText: String,
    val afterText: String,
)

fun List<HighlightPiece>.excerpt(): String = buildString {
    var previous: HighlightPiece? = null
    for (piece in this@excerpt) {
        val last = previous
        if (last != null && (last.paragraphDelta != piece.paragraphDelta || last.layer != piece.layer)) {
            append('\n')
        }
        append(piece.quote)
        previous = piece
    }
}

fun List<HighlightPiece>.sameSelection(other: List<HighlightPiece>): Boolean =
    size == other.size && indices.all { i ->
        val a = this[i]
        val b = other[i]
        a.paragraphDelta == b.paragraphDelta && a.layer == b.layer && a.chunk == b.chunk &&
            a.startOffset == b.startOffset && a.endOffset == b.endOffset && a.profile == b.profile &&
            a.quote == b.quote
    }
