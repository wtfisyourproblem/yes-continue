package org.ao3reader.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.WorkUpdateDiff

@Composable
internal fun UpdateReviewContent(diff: WorkUpdateDiff, modifier: Modifier) {
    val sections = remember(diff) { diff.reviewSections() }
    var expanded by remember(diff) {
        mutableStateOf(sections.filter { it.initiallyExpanded }.map { it.title }.toSet())
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val noticeLimit = maxHeight * 0.5f
        Column {
            LazyColumn(Modifier.weight(1f, fill = false)) {
                sections.forEach { section ->
                    val open = section.title in expanded
                    item(key = section.title) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ReviewHeader(section, open) {
                            expanded = if (open) expanded - section.title else expanded + section.title
                        }
                    }
                    if (open) {
                        items(section.lines.size, key = { "${section.title}-$it" }) { index ->
                            Text(
                                section.lines[index],
                                modifier = Modifier.padding(horizontal = 8.dp)
                                    .padding(bottom = if (index == section.lines.lastIndex) 12.dp else 4.dp),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 21.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
            }
            ReviewNotices(diff, Modifier.heightIn(max = noticeLimit).verticalScroll(rememberScrollState()))
        }
    }
}

@Composable
internal fun ReviewHeader(section: UpdateReviewSection, open: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        section.risk -> colors.error
        open -> colors.primary
        else -> colors.onSurface
    }
    val action = if (section.lines.isEmpty()) Modifier else Modifier
        .semantics { stateDescription = if (open) "已展开" else "已折叠" }
        .clickable(role = Role.Button, onClick = toggle)
    Row(
        Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = tint)
        Text(
            section.summary,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 20.sp),
            color = if (section.risk) colors.error else colors.onSurfaceVariant,
        )
        if (section.lines.isNotEmpty()) {
            AppGlyph(AppGlyphKind.ChevronDown, Modifier.rotate(if (open) 180f else 0f), size = 18.dp, tint = tint)
        }
    }
}

@Composable
private fun ReviewNotices(diff: WorkUpdateDiff, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp, color = colors.onSurfaceVariant)
    val reviewTitles = diff.downloadTitleIssues.isNotEmpty()
    val revisionNotice = !reviewTitles && diff.isSignificant && !diff.identityUncertain && diff.bodyRevisions.isEmpty()
    if (!reviewTitles && diff.removedCount == 0 && !diff.identityUncertain && !revisionNotice && !diff.isDateOnly) return
    Column(modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (reviewTitles) {
            Text(DOWNLOAD_TITLE_NOTICE, style = style, color = colors.error)
        }
        if (diff.removedCount > 0) {
            Text("更新后，本地将移除这些章节的正文。划线摘录和感想会保留，但无法再跳转到原文。", style = style, color = colors.error)
        }
        if (diff.identityUncertain) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.error, fontWeight = FontWeight.SemiBold)) {
                        append("确认后将替换旧版正文。")
                    }
                    append("划线摘录和感想会保留，但部分可能无法在新版中定位。")
                },
                style = style,
            )
            if (diff.identityUncertainOldIndexes.isNotEmpty()) {
                Text("若无法迁移阅读位置，将从新版第一章开始。", style = style)
            }
        }
        if (revisionNotice) Text("旧章如有修订，将一并更新。", style = style)
        if (diff.isDateOnly) Text("仅更新日期有变化，未发现内容差异。", style = style)
    }
}
