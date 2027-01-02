package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.isImageParagraph

internal data class ReaderTranslationItem(
    val key: String,
    val field: String,
    val index: Int,
    val text: String,
    val paragraphIndex: Int = index,
)

internal fun chapterTranslationItems(chapter: Chapter): List<ReaderTranslationItem> = buildList {
    fun addText(key: String, field: String, index: Int, text: String) {
        // 图片占位段与音频行（♫ 开头）不送翻译；正文音频按段号排除，注释音频无段号对应，按前缀排除。
        if (text.isNotBlank() && !text.isImageParagraph() && !(field != "paragraph" && text.startsWith("♫"))) {
            add(ReaderTranslationItem("${chapter.index}:$key", field, index, text))
        }
    }
    chapter.paragraphs.forEachIndexed { i, text ->
        if (chapter.audios.any { it.paragraphIndex == i }) return@forEachIndexed
        if (text.length > CHAPTER_SLICE_TARGET_CHARS) {
            ChapterSlicer.paragraphChunks(text).forEachIndexed { chunkIndex, chunk ->
                val piece = text.substring(chunk.start, chunk.endExclusive)
                if (piece.isNotBlank()) {
                    add(
                        ReaderTranslationItem(
                            key = "${chapter.index}:$i@${chunk.start}-${chunk.endExclusive}",
                            field = "paragraph",
                            index = chunkCacheIndex(i, chunkIndex),
                            text = piece,
                            paragraphIndex = i,
                        ),
                    )
                }
            }
        } else {
            addText(i.toString(), "paragraph", i, text)
        }
    }
    addText("title", "chapter_title", -1, chapter.title)
    chapter.summaryParagraphs.forEachIndexed { i, text -> addText("summary:$i", "chapter_summary", i, text) }
    chapter.notesParagraphs.forEachIndexed { i, text -> addText("note:$i", "chapter_notes", i, text) }
    chapter.endNotesParagraphs.forEachIndexed { i, text -> addText("endnote:$i", "chapter_end_notes", i, text) }
    chapter.afterwordParagraphs.forEachIndexed { i, text -> addText("afterword:$i", "chapter_afterword", i, text) }
}
