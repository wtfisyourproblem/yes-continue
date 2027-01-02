package org.ao3reader.ui.reader

import org.ao3reader.platform.IosBackDispatcher
import org.ao3reader.platform.PlatformBackHandler
import org.ao3reader.platform.iosEdgeSwipeBack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.data.repository.ChapterChange
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.Inset

@Composable
internal fun TocDialog(
    marks: List<org.ao3reader.core.data.db.ReaderBookmark>,
    actions: BookmarkActions,
    startWithBookmarks: Boolean,
    onBookmark: (org.ao3reader.core.data.db.ReaderBookmark) -> Unit,
    rows: List<TocRow>,
    currentRow: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    expanded: androidx.compose.runtime.snapshots.SnapshotStateMap<Int, Boolean>,
    scrollAnchor: androidx.compose.runtime.MutableState<Boolean>,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
    onSelectRetained: (Int) -> Unit,
    /** 当前章内的片下标（0 起）；目录打开时自动滚到这一章并高亮对应片。 */
    currentSlice: Int = 0,
    sliceCounts: Map<Int, Int> = emptyMap(),
    changes: Map<String, ChapterChange> = emptyMap(),
    onSelectSlice: (chapterIndex: Int, sliceIndex: Int) -> Unit = { index, _ -> onSelect(index) },
) {
    var showingBookmarks by remember { mutableStateOf(startWithBookmarks) }
    val counts = remember(marks) { marks.groupingBy { it.chapterKey }.eachCount() }
    LaunchedEffect(currentRow, rows.size, showingBookmarks) {
        if (showingBookmarks) return@LaunchedEffect
        if (!scrollAnchor.value && currentRow in rows.indices) {
            scrollAnchor.value = true
            expanded[currentRow] = true
            listState.scrollToItem(currentRow)
        }
    }
    PlatformBackHandler(enabled = true, onBack = onDismiss)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize().iosEdgeSwipeBack { IosBackDispatcher.dispatchTop() },
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("目录", "书签").forEachIndexed { index, label ->
                        val selected = showingBookmarks == (index == 1)
                        Text(
                            label,
                            Modifier.clickable { showingBookmarks = index == 1 }.padding(end = 22.dp, top = 6.dp, bottom = 6.dp),
                            style = if (selected) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) { Text("关闭") }
                }
                HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = MaterialTheme.colorScheme.outlineVariant)
                if (showingBookmarks) {
                    BookmarkList(marks, actions, onBookmark)
                } else LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    itemsIndexed(rows, key = { _, row -> row.key }) { rowIndex, row ->
                        when (row) {
                            is TocRow.Group -> Text(
                                row.label,
                                Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 12.dp)
                                    .heightIn(min = 48.dp),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            is TocRow.Retained -> {
                                val readable = row.readable
                                val status = row.statusText()
                                val label = buildString {
                                    append(row.displayTitle())
                                    append('，')
                                    append(status)
                                    if (!readable) append("，不可点击")
                                }
                                Column(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 2.dp)
                                        .heightIn(min = 48.dp)
                                        .clickable(enabled = readable) {
                                            onSelectRetained(row.entry.detachedIndex)
                                        }
                                        .semantics {
                                            contentDescription = label
                                            if (!readable) disabled()
                                        }
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        row.displayTitle(),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                    )
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(
                                            status.substringBefore(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            status.substringAfter(" · ", ""),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            is TocRow.Normal -> {
                                val chapterIndex = row.chapterIndex
                                val chapter = row.chapter
                                val selected = rowIndex == currentRow
                                val sliceCount = sliceCounts[chapterIndex] ?: 1
                                val isExpanded = expanded[rowIndex] ?: selected
                                Column {
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 2.dp)
                                            .background(
                                                if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                            )
                                            .heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            Modifier.weight(1f).clickable { onSelect(chapterIndex) }
                                                .padding(horizontal = 8.dp, vertical = 11.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                chapter.title.takeIf(String::isNotBlank) ?: "第 ${chapterIndex + 1} 章",
                                                Modifier.weight(1f),
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                            )
                                            counts[chapter.bookmarkKey]?.let {
                                                Text("$it 枚书签", style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary)
                                            }
                                            val id = chapter.remoteChapterId?.takeIf { it.isNotBlank() } ?: "#$chapterIndex"
                                            changes[id]?.let { change ->
                                                Text(
                                                    if (change == ChapterChange.ADDED) "新增" else "已修改",
                                                    modifier = Modifier.padding(start = 8.dp),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                        if (sliceCount > 1) {
                                            TextButton(onClick = { expanded[rowIndex] = !isExpanded }) {
                                                Text(if (isExpanded) "收起" else "展开")
                                            }
                                        }
                                    }
                                    if (sliceCount > 1 && isExpanded) {
                                        for (slice in 0 until sliceCount) {
                                            val sliceSelected = selected && slice == currentSlice
                                            Row(
                                                Modifier.fillMaxWidth().padding(start = 52.dp, end = 12.dp)
                                                    .background(
                                                        if (sliceSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                                        else Color.Transparent,
                                                    )
                                                    .clickable { onSelectSlice(chapterIndex, slice) }
                                                    .heightIn(min = 48.dp)
                                                    .padding(horizontal = 8.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    "第 ${slice + 1} 部分",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontWeight = if (sliceSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (sliceSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

data class ChapterLinkEntry(
    val paragraphIndex: Int,
    val snippet: String,
    val target: String,
    val kind: org.ao3reader.core.model.LinkKind,
)

@Composable
fun ExternalLinkDialog(url: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        title = "打开外部链接",
        onDismiss = onDismiss,
        confirmLabel = "打开",
        onConfirm = onOpen,
    ) {
        Text(
            ReaderLinks.hostOf(url),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun ChapterLinksDialog(
    entries: List<ChapterLinkEntry>,
    onDismiss: () -> Unit,
    onOpen: (ChapterLinkEntry) -> Unit,
) {
    PlatformBackHandler(enabled = true, onBack = onDismiss)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize().iosEdgeSwipeBack { IosBackDispatcher.dispatchTop() },
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "原文链接",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) { Text("关闭") }
                }
                Text(
                    "以下是选中的原文段落里的链接，链接文字取自原文。",
                    Modifier.padding(horizontal = Inset.Page, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(entries) { _, entry ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable { onOpen(entry) }
                                .padding(horizontal = Inset.Page, vertical = 10.dp),
                        ) {
                            Text(
                                entry.snippet,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                if (entry.kind == org.ao3reader.core.model.LinkKind.BOOK) "书内跳转"
                                else ReaderLinks.hostOf(entry.target),
                                Modifier.padding(top = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}
