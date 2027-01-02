package org.ao3reader.ui.common

import java.text.NumberFormat
import java.util.Locale
import org.ao3reader.core.model.WorkUpdateDiff

internal data class UpdateReviewSection(
    val title: String,
    val summary: String,
    val lines: List<String> = emptyList(),
    val risk: Boolean = false,
    val initiallyExpanded: Boolean = false,
)

internal const val DOWNLOAD_TITLE_NOTICE =
    "文件与目录章数相同。确认后将按文件顺序更新正文，保留目录标题。若顺序有误，笔记和阅读位置可能错位。"

internal fun WorkUpdateDiff.downloadTitleSection(): UpdateReviewSection? {
    if (downloadTitleIssues.isEmpty()) return null
    val lines = downloadTitleIssues.map { issue ->
        val reason = if (issue.duplicate) "同名章节，缺少章节 ID" else "标题不一致"
        "第 ${issue.index + 1} 章 · $reason\n" +
            "目录　${issue.outlineTitle.ifBlank { "未命名" }}\n" +
            "文件　${issue.fileTitle.ifBlank { "未命名" }}"
    }
    return UpdateReviewSection("章节标题", "${lines.size} 章待核对", lines, risk = true, initiallyExpanded = true)
}

internal fun WorkUpdateDiff.reviewSections(): List<UpdateReviewSection> = buildList {
    downloadTitleSection()?.let { add(it) }
    if (removedChapters.isNotEmpty()) {
        val lines = removedChapters.map { chapter ->
            val position = chapter.oldIndex?.let { "原第 ${it + 1} 章 " }.orEmpty()
            position + chapter.title.ifBlank { "未命名章节" }
        }
        add(UpdateReviewSection("删除章节", "$removedCount 章", lines, risk = true))
    }
    if (addedChapters.isNotEmpty()) {
        val lines = addedChapters.map { it.title.ifBlank { "未命名章节" } }
        add(UpdateReviewSection("新增章节", "$addedCount 章", lines))
    }
    if (renamedChapters.isNotEmpty()) {
        val lines = renamedChapters.map { "${it.oldTitle} → ${it.newTitle}" }
        add(UpdateReviewSection("改名章节", "${lines.size} 章", lines))
    }
    if (reordered) add(UpdateReviewSection("章节调序", "顺序有调整"))

    val words = if (wordCountChanged) {
        val format = NumberFormat.getIntegerInstance(Locale.US)
        "总字数　${format.format(wordCountBefore)} → ${format.format(wordCountAfter)}"
    } else null
    if (bodyRevisions.isNotEmpty()) {
        val lines = revisionTitles.filter { it.isNotBlank() } + listOfNotNull(words)
        add(UpdateReviewSection("正文修订", "${bodyRevisions.size} 章", lines))
    } else if (words != null && !identityUncertain && addedCount == 0 && removedCount == 0) {
        val delta = wordCountAfter - wordCountBefore
        val sign = if (delta > 0) "+" else ""
        add(UpdateReviewSection("总字数变化", "$sign$delta 字", listOf(words)))
    }
    if (detailsChanged) {
        val fields = detailsChangedFields.map(::updateFieldLabel).distinct()
        val summary = if (fields.isEmpty()) "有变化" else "${fields.size} 项"
        val lines = if (fields.isEmpty()) emptyList() else listOf(fields.joinToString("、"))
        add(UpdateReviewSection("作品详情", summary, lines))
    }
    if (identityUncertain) {
        val indexes = identityUncertainOldIndexes.distinct().sorted()
        val summary = if (indexes.isEmpty()) "待核对" else "${indexes.size} 章待核对"
        val lines = if (indexes.isEmpty()) {
            listOf("无法确认部分旧章与新版章节的对应关系。")
        } else {
            listOf("以下旧章无法与新版可靠匹配") +
                indexes.chunked(3).map { group -> group.joinToString("、") { "原第 ${it + 1} 章" } }
        }
        add(UpdateReviewSection("章节对应", summary, lines, risk = true))
        val verified = buildList {
            if (publishedBefore != null && publishedAfter != null && publishedBefore != publishedAfter) {
                add("已发布章数　$publishedBefore → $publishedAfter")
            }
            if (words != null && bodyRevisions.isEmpty()) add(words)
        }
        if (verified.isNotEmpty()) {
            add(UpdateReviewSection("可核对的变化", "${verified.size} 项", verified))
        }
    }
}
