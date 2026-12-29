package org.ao3reader.core.data.repository

import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.data.db.ChapterEntity

internal fun alignEpubChapters(
    chapters: List<ParsedChapter>,
    outlineTitles: List<String>,
): List<ParsedChapter>? {
    if (chapters.isEmpty() || chapters.size != outlineTitles.size) return null
    val ordered = chapters.sortedBy { it.index }
    fun same(epubTitle: String, indexTitle: String): Boolean {
        val a = normalizeChapterTitle(epubTitle)
        val b = normalizeChapterTitle(indexTitle)
        return a.isBlank() || b.isBlank() || a.contains(b) || b.contains(a)
    }
    val aligned = same(ordered.first().title, outlineTitles.first()) &&
        same(ordered.last().title, outlineTitles.last())
    return ordered.takeIf { aligned }
}

internal fun alignCachedUpdateChapters(
    chapters: List<ParsedChapter>,
    outlineTitles: List<String>,
): List<ParsedChapter>? {
    alignEpubChapters(chapters, outlineTitles)?.let { return it }
    if (chapters.isEmpty() || chapters.size != outlineTitles.size) return null
    val ordered = chapters.sortedBy { it.index }
    val complete = ordered.all { chapter ->
        chapter.body.isNotBlank() || chapter.paragraphs.any { it.isImageParagraph() }
    }
    return ordered.takeIf { complete }
}

/** 仅在章节数、远端 ID 和标题全部匹配时提交，否则保留旧版本。 */
internal fun alignDownloadedChaptersStrict(
    chapters: List<ParsedChapter>,
    planRows: List<ChapterEntity>,
): List<ParsedChapter>? {
    if (chapters.isEmpty() || chapters.size != planRows.size) return null
    val ordered = chapters.sortedBy { it.index }
    fun sameTitle(a: String, b: String): Boolean {
        val rawA = a.trim().lowercase()
        val rawB = b.trim().lowercase()
        if (rawA.isBlank() || rawB.isBlank()) return false
        val x = normalizeChapterTitle(a)
        val y = normalizeChapterTitle(b)
        // 标题只剩「第 N 章」这类序号时规范化后会为空：两边原文一致仍视为同一标题。
        if (x.isBlank() || y.isBlank()) return rawA == rawB
        return x == y
    }
    for (position in ordered.indices) {
        val parsed = ordered[position]
        val planned = planRows[position]
        val rid = planned.remoteChapterId?.takeIf { it.isNotBlank() }
        val pid = parsed.remoteChapterId?.takeIf { it.isNotBlank() }
        if (rid != null && pid != null && rid != pid) return null
        if (!sameTitle(parsed.title, planned.title)) return null
        if ((pid == null || rid == null) && planRows.count { sameTitle(parsed.title, it.title) } != 1) return null
        val hasBody = parsed.body.isNotBlank() || parsed.paragraphs.any { it.isImageParagraph() }
        if (!hasBody) return null
    }
    return ordered
}

private fun normalizeChapterTitle(raw: String): String = raw
    .trim()
    .lowercase()
    .replace(Regex("^\\d+\\s*[.、)]\\s*"), "")
    .replace(Regex("^chapter\\s*\\d+\\s*[:：.、-]?\\s*"), "")
    .replace(Regex("^第\\s*[0-9一二三四五六七八九十百千]+\\s*章\\s*[:：.、-]?\\s*"), "")
    .replace(Regex("\\s+"), "")
