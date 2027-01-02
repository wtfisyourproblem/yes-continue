package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.HighlightPiece
import org.ao3reader.core.model.ReaderNote

sealed interface ReaderDestination {
    data object ChapterStart : ReaderDestination
    data object ChapterEnd : ReaderDestination

    data class SourcePosition(
        val paragraph: Int,
        val offset: Int,
        val leadLines: Int = 0,
        val anchor: ReaderJumpAnchor = ReaderJumpAnchor(),
    ) : ReaderDestination
}

data class ReaderJumpAnchor(
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationOffset: Int? = null,
    val translationProfile: String = "",
    val noteId: Long? = null,
    val translatedPiece: HighlightPiece? = null,
)

internal fun ReaderNote.toJumpAnchor(): ReaderJumpAnchor {
    val firstChunk = pieces.firstOrNull()?.chunk
    val translation = pieces.firstOrNull {
        it.paragraphDelta == 0 && it.chunk == firstChunk && it.layer == HighlightAnchorLayer.TRANSLATION
    }
    if (!isTranslationAnchor && translation == null) return ReaderJumpAnchor()
    return ReaderJumpAnchor(
        layer = anchorLayer,
        translationOffset = translation?.startOffset ?: translationStartOffset,
        translationProfile = translation?.profile ?: translationProfile,
        noteId = id.takeIf { it > 0 },
        translatedPiece = translation,
    )
}

internal fun ReaderNavigationRequest.withNoteExcerpt(notes: List<ReaderNote>): ReaderNavigationRequest {
    val position = destination as? ReaderDestination.SourcePosition ?: return this
    val anchor = position.anchor
    if (anchor.noteId == null || anchor.translatedPiece != null) return this
    val note = notes.firstOrNull {
        it.id == anchor.noteId && it.chapterIndex == chapterIndex && it.paragraphIndex == position.paragraph &&
            it.startOffset == position.offset && !it.jumpDisabled
    } ?: return this
    return copy(destination = position.copy(anchor = note.toJumpAnchor()))
}

internal const val JUMP_LEAD_LINES = 2

data class ReaderNavigationRequest(
    val id: Long,
    val chapterIndex: Int,
    val destination: ReaderDestination,
    val pendingCharacter: Int? = null,
)
