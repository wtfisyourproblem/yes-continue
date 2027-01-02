package org.ao3reader.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.DialogText
import org.ao3reader.ui.common.Inset

@Composable
fun BatchCacheDialog(
    plan: CachePlan,
    onDismiss: () -> Unit,
    onConfirm: (withTranslation: Boolean) -> Unit,
) {
    AppDialog(
        title = "下载 ${plan.eligibleIds.size} 部作品",
        onDismiss = onDismiss,
        confirmLabel = "取消",
        onConfirm = onDismiss,
        dismissLabel = null,
    ) {
        BatchCacheOption("下载作品", Modifier.padding(top = 16.dp)) { onConfirm(false) }
        BatchCacheOption("下载作品和翻译", Modifier.padding(top = 8.dp)) { onConfirm(true) }
    }
}

@Composable
private fun BatchCacheOption(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(bottom = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun GroupMembershipDialog(
    groups: List<LibraryGroup>,
    membership: Map<Long, Boolean?>,
    onDismiss: () -> Unit,
    onToggle: (groupId: Long, join: Boolean) -> Unit,
) {
    LibraryDialogShell(onDismiss = onDismiss) {
        DialogTitle("分组")
        Spacer(Modifier.height(10.dp))
        if (groups.isEmpty()) {
            Text(
                text = "还没有分组",
                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val screenHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = minOf(360.dp, screenHeight * 0.45f))
                    .verticalScroll(rememberScrollState()),
            ) {
                groups.forEachIndexed { index, group ->
                    val state = membership[group.id] ?: false
                    GroupPickRow(
                        group = group,
                        state = state,
                        onClick = { onToggle(group.id, state != true) },
                    )
                    if (index < groups.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
        DialogFooter(onDismiss, label = "完成")
    }
}

@Composable
fun DeleteDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AppDialog(
        title = "移除 $count 部作品",
        onDismiss = onDismiss,
        confirmLabel = "确认移除",
        onConfirm = onConfirm,
    ) {
        DialogText(
            "阅读进度、离线正文、译文记录，以及手写的笔记、划线和感想都会一并清除，" +
                "无法恢复；在线作品之后仍可从在线页重新入库。",
        )
    }
}

@Composable
private fun LibraryDialogShell(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val screenWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val dialogWidth = minOf(screenWidth * 0.92f, 400.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .width(dialogWidth)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        MaterialTheme.shapes.extraLarge,
                    )
                    .pointerInput(Unit) { detectTapGestures { } },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp,
            ) {
                Column(
                    Modifier.padding(start = Inset.Page, end = Inset.Page, top = 18.dp, bottom = 12.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun DialogTitle(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .width(3.dp)
                .height(18.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
        Text(
            text = text,
            modifier = Modifier.padding(start = 10.dp),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun DialogFooter(onDismiss: () -> Unit, label: String = "取消") {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = onDismiss) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun GroupPickRow(group: LibraryGroup, state: Boolean?, onClick: () -> Unit) {
    val glyph = when (state) {
        true -> AppGlyphKind.Check
        null -> AppGlyphKind.Minus
        false -> AppGlyphKind.Circle
    }
    val tint = if (state == true) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = group.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (group.pinned) {
            Text(
                text = "置顶",
                modifier = Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        AppGlyph(
            kind = glyph,
            modifier = Modifier.padding(start = 8.dp),
            size = 13.dp,
            tint = tint,
        )
    }
}
