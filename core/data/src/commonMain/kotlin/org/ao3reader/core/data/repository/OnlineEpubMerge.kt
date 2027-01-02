package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.model.ChapterFormatCodec
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.ReaderBlockAlign

internal data class MergedChapterRow(
    val row: ChapterEntity,
    val filled: ParsedChapter?,
)

fun mergeParsedChapters(
    existing: List<ChapterEntity>,
    parsed: List<ParsedChapter>,
    summary: String = "",
): List<ChapterEntity> = mergeParsedChapterRows(existing, parsed, summary).map { it.row }

internal fun mergeParsedChapterRows(
    existing: List<ChapterEntity>,
    parsed: List<ParsedChapter>,
    summary: String = "",
): List<MergedChapterRow> {
    if (existing.isEmpty() || parsed.isEmpty()) return existing.map { MergedChapterRow(it, null) }

    val byRemoteId = parsed
        .mapNotNull { chapter -> chapter.remoteChapterId?.takeIf { it.isNotBlank() }?.let { it to chapter } }
        .toMap()

    return existing.mapIndexed { position, row ->
        val candidate = row.remoteChapterId
            ?.takeIf { it.isNotBlank() }
            ?.let(byRemoteId::get)
            ?: parsed.getOrNull(position)
        if (hasBody(row.body, summary)) {
            if (candidate == null) return@mapIndexed MergedChapterRow(row, null)
            val fillSummary = row.chapterSummary == null && candidate.chapterSummary.isNotBlank()
            val fillAfterword = row.afterword.isBlank() && candidate.afterword.isNotBlank()
            if (!fillSummary && !fillAfterword) return@mapIndexed MergedChapterRow(row, null)
            val decoded = ChapterFormatCodec.decodePresentation(row.formattingData)
            return@mapIndexed MergedChapterRow(
                row.copy(
                    chapterSummary = if (fillSummary) candidate.chapterSummary else row.chapterSummary,
                    afterword = if (fillAfterword) candidate.afterword else row.afterword,
                    formattingData = ChapterFormatCodec.encode(
                        decoded.paragraphs,
                        decoded.titleAlignment,
                        decoded.noteLinks,
                        decoded.endNoteLinks,
                        if (fillSummary) candidate.summaryLinks else decoded.summaryLinks,
                        if (fillAfterword) candidate.afterwordLinks else decoded.afterwordLinks,
                        decoded.titleLanguageTag,
                        decoded.noteFormatting,
                        decoded.endNoteFormatting,
                        if (fillSummary) candidate.summaryFormatting else decoded.summaryFormatting,
                        if (fillAfterword) candidate.afterwordFormatting else decoded.afterwordFormatting,
                    ),
                ),
                null,
            )
        }
        if (candidate == null || candidate.body.isBlank()) {
            return@mapIndexed MergedChapterRow(row, null)
        }
        val merged = row.copy(
            body = candidate.body,
            audioData = org.ao3reader.core.model.AudioCodec.encode(candidate.audios),
            formattingData = ChapterFormatCodec.encode(
                candidate.formatting,
                if (row.title.trim() == candidate.title.trim()) {
                    candidate.titleAlignment
                } else {
                    ReaderBlockAlign.DEFAULT
                },
                candidate.noteLinks,
                candidate.endNoteLinks,
                candidate.summaryLinks,
                candidate.afterwordLinks,
                if (row.title.trim() == candidate.title.trim()) candidate.titleLanguageTag else null,
                candidate.noteFormatting,
                candidate.endNoteFormatting,
                candidate.summaryFormatting,
                candidate.afterwordFormatting,
            ),
            notes = candidate.notes,
            endNotes = candidate.endNotes,
            afterword = candidate.afterword,
            chapterSummary = candidate.chapterSummary,
        )
        MergedChapterRow(merged, candidate)
    }
}

private fun hasBody(body: String, summary: String): Boolean {
    if (body.isBlank()) return false
    val trimmed = body.trim()
    return summary.isBlank() || trimmed != summary.trim()
}
