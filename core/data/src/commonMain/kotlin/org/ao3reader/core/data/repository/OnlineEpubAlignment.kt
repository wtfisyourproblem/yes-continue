package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.platform.sha256Hex
import org.ao3reader.core.model.DownloadTitleIssue
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.parsing.ao3ChapterTitleKey

internal fun alignEpubChapters(
    chapters: List<ParsedChapter>,
    outlineTitles: List<String>,
): List<ParsedChapter>? {
    if (chapters.isEmpty() || chapters.size != outlineTitles.size) return null
    val ordered = chapters.sortedBy { it.index }
    fun same(epubTitle: String, indexTitle: String, index: Int): Boolean {
        val a = ao3ChapterTitleKey(epubTitle, index)
        val b = ao3ChapterTitleKey(indexTitle, index)
        return a.isBlank() || b.isBlank() || a.contains(b) || b.contains(a)
    }
    val aligned = same(ordered.first().title, outlineTitles.first(), 0) &&
        same(ordered.last().title, outlineTitles.last(), ordered.lastIndex)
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

/** 章节已按文件顺序排列。缺章、空章和 ID 冲突不可放行，只有标题问题可以交给用户核对。 */
internal fun checkDownloadedChapters(
    chapters: List<ParsedChapter>,
    planRows: List<ChapterEntity>,
    expected: Int,
    summary: String,
): List<DownloadTitleIssue> {
    if (chapters.isEmpty()) {
        throw CachedWorkService.CommitRejectedException(
            "下载文件没有可用章节，未替换本地内容。",
            allowForceUpdate = false,
        )
    }
    if (chapters.size != planRows.size || chapters.size != expected) {
        throw CachedWorkService.CommitRejectedException(
            "下载章数不符（文件 ${chapters.size} 章 / 目录 ${planRows.size} 章 / 预期 $expected 章），未替换本地内容。",
        )
    }
    val outlineKeys = planRows.mapIndexed { i, row -> ao3ChapterTitleKey(row.title, i) }
    val counts = outlineKeys.groupingBy { it }.eachCount()
    return chapters.mapIndexedNotNull { i, chapter ->
        val row = planRows.getOrNull(i)
        val rid = row?.remoteChapterId?.takeIf { it.isNotBlank() }
        val pid = chapter.remoteChapterId?.takeIf { it.isNotBlank() }
        if (rid != null && pid != null && rid != pid) {
            throw CachedWorkService.CommitRejectedException("第 ${i + 1} 章的章节 ID 与目录不符，未替换本地内容。")
        }
        val body = chapter.body
        if (body.isBlank() || body.trim() == summary.trim()) {
            throw CachedWorkService.CommitRejectedException(
                "第 ${i + 1} 章为空或只有简介，未替换本地内容。",
                allowForceUpdate = false,
            )
        }
        if (row == null) return@mapIndexedNotNull null
        val key = ao3ChapterTitleKey(chapter.title, i)
        val matches = key.isNotBlank() && key == outlineKeys[i]
        val duplicate = matches && (pid == null || rid == null) && counts[key] != 1
        if (matches && !duplicate) null
        else DownloadTitleIssue(i, row.title, chapter.title, duplicate, sha256Hex(body.encodeToByteArray()))
    }
}
