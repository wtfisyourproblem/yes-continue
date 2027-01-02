package org.ao3reader.ui.download

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.DialogCheckRow
import org.ao3reader.ui.common.UpdateDiffSummary

@Composable
internal fun BatchUpdateDialog(
    review: List<BatchReviewEntry>,
    onDismiss: () -> Unit,
    onConfirm: (skipRemovals: Boolean) -> Unit,
) {
    val groups = remember(review) { review.groupBy { it.group } }
    val removals = groups[ReviewGroup.REMOVAL].orEmpty()
    val unavailable = groups[ReviewGroup.UNAVAILABLE].orEmpty().size
    var skip by rememberSaveable { mutableStateOf(false) }
    var collapsed by rememberSaveable {
        mutableStateOf(listOf(ReviewGroup.ADDITION.name, ReviewGroup.REVISION.name, ReviewGroup.OTHER.name))
    }
    val selectedBooks = review.selectedForDownload(skip)
    val selected = selectedBooks.size
    AppDialog(
        title = if (review.isEmpty()) "正在核对更新…" else "批量更新 · ${review.size} 部",
        confirmLabel = if (selected > 0) "确认下载 $selected 部" else "确认下载",
        confirmEnabled = selected > 0,
        dismissLabel = "返回",
        onDismiss = onDismiss,
        onConfirm = { if (selected > 0) onConfirm(skip) },
    ) {
        if (review.isEmpty()) {
            Text("正在统计章节变化和受影响的笔记。")
            return@AppDialog
        }
        if (selectedBooks.any { it.diff?.bodyRevisions?.isEmpty() == true }) {
            Text("旧章如有修订，将一并更新。", style = MaterialTheme.typography.bodySmall)
        }
        if (unavailable > 0) {
            Text("有 $unavailable 部无法核对，已排除。", style = MaterialTheme.typography.bodyMedium)
        }
        if (skip && removals.isNotEmpty()) {
            Text("已跳过的作品仍可在任务页单独确认。", style = MaterialTheme.typography.bodyMedium)
        } else if (removals.isNotEmpty()) {
            val chapters = removals.sumOf { requireNotNull(it.diff).removedCount }
            val notes = removals.sumOf { it.noteCount }
            Text(
                "涉及删章 ${removals.size} 部 · 共 $chapters 章 · 涉及 $notes 条笔记",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
        }
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 400.dp)) {
            ReviewGroup.entries.forEach { group ->
                val entries = groups[group] ?: return@forEach
                val expanded = group.name !in collapsed
                val skipped = group == ReviewGroup.REMOVAL && skip
                item(key = group.name) {
                    HorizontalDivider(Modifier.padding(top = 6.dp))
                    Row(
                        Modifier.fillMaxWidth()
                            .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                            .clickable(role = Role.Button) {
                                collapsed = if (expanded) collapsed + group.name else collapsed - group.name
                            }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${group.label}（${entries.size}）" + if (skipped) " · 已跳过" else "",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (group == ReviewGroup.REMOVAL && !skipped) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurface,
                        )
                        AppGlyph(AppGlyphKind.ChevronDown, Modifier.rotate(if (expanded) 180f else 0f), size = 18.dp)
                    }
                }
                if (expanded) items(entries, key = { it.workId }) { entry ->
                    ReviewWorkRow(entry)
                }
            }
        }
        if (removals.isNotEmpty()) {
            DialogCheckRow(
                label = "本次跳过涉及删章的 ${removals.size} 部作品",
                checked = skip,
                onCheckedChange = { skip = it },
            )
        }
    }
}

@Composable
private fun ReviewWorkRow(entry: BatchReviewEntry) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val diff = entry.diff
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp)) {
        if (entry.problem != null || diff == null) {
            Text(entry.title, style = MaterialTheme.typography.bodyMedium)
            Text(entry.problem.orEmpty(), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(entry.title, style = MaterialTheme.typography.bodyMedium)
                val summary = if (diff.removedCount > 0) {
                    "删除 ${diff.removedCount} 章 · 涉及 ${entry.noteCount} 条笔记"
                } else diff.summaryText()
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (expanded) "收起" else "查看详情", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
        }
        if (expanded) UpdateDiffSummary(diff, Modifier.padding(top = 6.dp), showRevisionNotice = false)
    }
}
