package org.ao3reader.ui.reader

internal enum class Weight { Regular, SemiBold, Bold }

/** 根据源标签确定段落结构。 */
enum class BlockKind {
    ChapterTitle,

    SectionLabel,

    NoteHeading,

    Body,
    Heading1, Heading2, Heading3, Heading4, Heading5, Heading6,
    ;

    val headingLike: Boolean get() = this != Body
}

internal object ReaderType {
    const val CHAPTER_TITLE = 1.60f

    const val SECTION_LABEL = 0.94f

    const val MUTED = 0.92f

    const val BODY = 1f

    private const val HEADING_LINE_RATIO = 1.26f

    fun scaleOf(kind: BlockKind): Float = when (kind) {
        BlockKind.ChapterTitle -> CHAPTER_TITLE
        BlockKind.SectionLabel -> SECTION_LABEL
        BlockKind.NoteHeading -> 1.06f
        BlockKind.Body -> BODY
        BlockKind.Heading1 -> 1.50f
        BlockKind.Heading2 -> 1.36f
        BlockKind.Heading3 -> 1.23f
        BlockKind.Heading4 -> 1.13f
        BlockKind.Heading5 -> 1.05f
        BlockKind.Heading6 -> 1.00f
    }

    fun weightOf(kind: BlockKind): Weight = when (kind) {
        BlockKind.ChapterTitle,
        BlockKind.SectionLabel,
        BlockKind.NoteHeading,
        BlockKind.Heading1, BlockKind.Heading2, BlockKind.Heading3,
        BlockKind.Heading4, BlockKind.Heading5, BlockKind.Heading6,
        -> Weight.Bold

        BlockKind.Body -> Weight.SemiBold
    }

    fun lineHeightOf(kind: BlockKind, fontPx: Float, bodyLineHeightPx: Float): Float {
        if (!kind.headingLike || fontPx <= 0f) return bodyLineHeightPx
        val own = fontPx * scaleOf(kind) * HEADING_LINE_RATIO
        return if (own > bodyLineHeightPx) own else bodyLineHeightPx
    }
}
