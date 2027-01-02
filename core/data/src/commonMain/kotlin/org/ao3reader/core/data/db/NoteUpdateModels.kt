package org.ao3reader.core.data.db

enum class OutlineNotePolicy {
    CLEAR_REMOVED,
    RETAIN,
}

/** 事务内对一条笔记的最终归属、锚点与来源记录。 */
data class NoteRelocationUpdate(
    val noteId: Long,
    val chapterIndex: Int?,
    val paragraphIndex: Int?,
    val startOffset: Int?,
    val endParagraphIndex: Int?,
    val endOffset: Int?,
    val anchorState: String,
    val originChapterIndex: Int?,
    val originChapterTitle: String,
    val originChapterId: String,
    val originVersion: Long,
)
