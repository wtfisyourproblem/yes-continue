package org.ao3reader.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.UpdateCheck
import org.ao3reader.core.model.WorkUpdateDiff

@Composable
fun UpdateConfirmDialog(
    check: UpdateCheck,
    confirmLabel: String = "确认更新",
    onConfirm: () -> Unit,
    onDefer: () -> Unit,
    /** 仅关闭弹窗（点外部 / 返回键），不代表用户选择「暂不更新」。 */
    onClose: () -> Unit = onDefer,
) {
    val diff = check.diff ?: return
    val reviewTitles = diff.downloadTitleIssues.isNotEmpty()
    AppDialog(
        title = if (reviewTitles) "核对下载章节" else "发现更新",
        onDismiss = onDefer,
        onClose = onClose,
        confirmLabel = if (reviewTitles) "确认更新并下载" else confirmLabel,
        onConfirm = onConfirm,
        dismissLabel = "暂不更新",
        confirmEnabled = check.confirmKey != null,
    ) {
        key(check.confirmKey) {
            UpdateReviewContent(diff, Modifier.weight(1f, fill = false))
        }
    }
}

@Composable
fun UpdateDiffSummary(
    diff: WorkUpdateDiff,
    modifier: Modifier = Modifier,
    showRevisionNotice: Boolean = true,
) {
    Column(modifier) {
        diff.downloadTitleSection()?.let { section ->
            Text(section.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
            section.lines.forEach { Text(it, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall) }
            Text(DOWNLOAD_TITLE_NOTICE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (diff.removedChapters.isNotEmpty()) {
            DiffBlock(
                "删除章节",
                diff.removedChapters.map { chapter ->
                    val position = chapter.oldIndex?.let { "原第 ${it + 1} 章 " }.orEmpty()
                    position + chapter.title.ifBlank { "未命名章节" }
                },
            )
        }
        if (diff.addedChapters.isNotEmpty()) {
            DiffBlock("新增章节", diff.addedChapters.map { it.title })
        }
        if (diff.renamedChapters.isNotEmpty()) {
            DiffBlock(
                "改名章节",
                diff.renamedChapters.map { "${it.oldTitle} → ${it.newTitle}" },
            )
        }
        if (diff.reordered) {
            DiffBlock("章节调序", listOf("章节顺序有调整"))
        }
        if (diff.bodyRevisions.isNotEmpty()) {
            DiffBlock("正文修订 · ${diff.bodyRevisions.size} 章", emptyList())
        } else if (diff.wordCountChanged && diff.addedChapters.isEmpty() && diff.removedChapters.isEmpty()) {
            DiffBlock(
                "正文修订",
                listOf("总字数 ${diff.wordCountBefore} → ${diff.wordCountAfter}"),
            )
        }
        if (diff.detailsChanged) {
            DiffBlock("作品详情", diff.detailsChangedFields.map(::updateFieldLabel).distinct())
        }
        if (showRevisionNotice && diff.isSignificant && !diff.identityUncertain &&
            diff.bodyRevisions.isEmpty() && diff.downloadTitleIssues.isEmpty()
        ) {
            Text(
                "旧章如有修订，将一并更新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (diff.identityUncertain) {
            DiffBlock("章节对应", listOf(identityUncertainDescription(diff)))
            val verified = buildList {
                val before = diff.publishedBefore ?: 0
                val after = diff.publishedAfter ?: 0
                if (diff.publishedBefore != null && diff.publishedAfter != null && before != after) {
                    add("已发布章数 $before → $after")
                }
                if (diff.wordCountBefore != diff.wordCountAfter) {
                    add("总字数 ${diff.wordCountBefore} → ${diff.wordCountAfter}")
                }
            }
            if (verified.isNotEmpty()) {
                DiffBlock("可核对的变化", verified)
            }
            Text(
                "确认更新后将替换旧版正文。划线摘录和感想会保留，但部分可能无法在新版中定位。",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            if (diff.identityUncertainOldIndexes.isNotEmpty()) {
                Text(
                    "阅读位置无法迁移时，将从新版第一章开始。",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
        if (diff.isDateOnly) {
            Text(
                "仅更新日期有变化，未发现内容差异。",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (diff.removedChapters.isNotEmpty()) {
            Text(
                buildString {
                    append("更新后，作者删除章节的正文将从本地移除；")
                    append("该章的划线摘录和感想会保留，但无法再跳转到正文")
                },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
            )
        }
    }
}

internal fun identityUncertainDescription(diff: WorkUpdateDiff): String {
    val chapters = diff.identityUncertainOldIndexes.distinct().sorted().map { "原第 ${it + 1} 章" }
    return when {
        chapters.isEmpty() -> "无法确认部分旧章与新版章节的对应关系"
        chapters.size <= 3 -> "无法确认${chapters.joinToString("、")}与新版章节的对应关系"
        else -> "无法确认${chapters.take(3).joinToString("、")}等 ${chapters.size} 章与新版章节的对应关系"
    }
}

internal fun updateFieldLabel(field: String): String = when (field) {
    "title" -> "作品标题"
    "author" -> "作者"
    "rating" -> "分级"
    "warnings" -> "内容警告"
    "category" -> "作品分类"
    "fandoms" -> "原作"
    "relationships" -> "关系标签"
    "characters" -> "角色"
    "additionalTags" -> "其他标签"
    "language" -> "语言"
    "completion" -> "完结状态"
    "summary" -> "作品简介"
    "summaryLinks" -> "简介链接"
    "sourceUrl" -> "作品来源"
    else -> "其他作品信息"
}

@Composable
private fun DiffBlock(label: String, items: List<String>) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (items.isNotEmpty()) {
            Text(
                items.take(5).joinToString("；"),
                Modifier.padding(top = 1.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.size > 5) {
                Text(
                    "…等共 ${items.size} 项",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
