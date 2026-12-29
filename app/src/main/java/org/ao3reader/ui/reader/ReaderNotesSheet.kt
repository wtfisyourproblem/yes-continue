package org.ao3reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import org.ao3reader.ui.common.SwipeIconAction
import org.ao3reader.ui.common.SwipeRevealRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.NoteLine
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.sortInChapter
import org.ao3reader.core.model.toLines
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.IconAction
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.NoteCountFilter
import org.ao3reader.ui.common.NoteDeleteDialog
import org.ao3reader.ui.common.NoteGroupHeader
import org.ao3reader.ui.common.NoteGroupItem
import org.ao3reader.ui.common.NoteRow
import org.ao3reader.ui.common.SelectionBar
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.rememberLazyFlipController

private enum class NoteFilter { All, Highlights, Thoughts }

private fun filterLabel(filter: NoteFilter): String = when (filter) {
    NoteFilter.All -> "全部"
    NoteFilter.Highlights -> "划线"
    NoteFilter.Thoughts -> "感想"
}

private fun emptyHint(filter: NoteFilter): String = when (filter) {
    NoteFilter.All -> "还没有笔记。长按正文里的任一句可以划线，底部也能直接记一条本章感想。"
    NoteFilter.Highlights -> "还没有划线。长按正文里的任一句，底栏会变成「划线 / 感想 / 复制 / 取消」。"
    NoteFilter.Thoughts -> "还没有感想。章节感想可以在下方输入框直接写，划线附感想则在正文里长按选句。"
}

@Composable
fun ReaderNotesSheet(
    notes: List<ReaderNote>,
    chapters: List<Chapter>,
    detachedTitles: Map<Int, String>,
    currentChapter: Int,
    onAdd: (String) -> Unit,
    /** 行 id：负数 = 删裸划线（级联删感想），正数 = 只删这一条感想。 */
    onDeleteLine: (Long) -> Unit,
    onDeleteSelected: (Set<Long>) -> Unit,
    onExport: (Set<Long>) -> Unit,
    onAddThought: (Long, String) -> Unit,
    onUpdateThought: (Long, String) -> Unit,
    onDeleteThought: (Long) -> Unit,
    onDeleteHighlight: (Long) -> Unit,
    onUpdateNoteText: (Long, String) -> Unit,
    onJump: (chapterIndex: Int, paragraphIndex: Int?, startOffset: Int?, anchor: ReaderJumpAnchor?) -> Unit,
    onDismiss: () -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    var draft by remember { mutableStateOf("") }
    var confirmLine by remember { mutableStateOf<NoteLine?>(null) }
    var filter by remember { mutableStateOf(NoteFilter.All) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedNotes by remember(filter) { mutableStateOf<Set<Long>>(emptySet()) }
    var batchRequest by remember(filter) { mutableStateOf<Int?>(null) }
    var openNoteId by remember { mutableStateOf<Long?>(null) }

    BackHandler {
        if (selectionMode) {
            selectionMode = false
            selectedNotes = emptySet()
        } else {
            onDismiss()
        }
    }

    val highlightCount = notes.count { it.isHighlight }
    val thoughtCount = notes.sumOf { note ->
        when {
            note.thoughts.isNotEmpty() -> note.thoughts.size
            note.hasThought -> 1
            else -> 0
        }
    }
    val visible = when (filter) {
        NoteFilter.All -> notes
        NoteFilter.Highlights -> notes.filter { it.isHighlight }
        NoteFilter.Thoughts -> notes.filter { !it.isHighlight || it.hasThought }
    }
    val visibleLines = visible.toLines()

    val chapterGroups: Map<Int, List<ReaderNote>> = visible.filter { it.chapterIndex != null }
        .groupBy { it.chapterIndex!! }
        .toSortedMap()
        .mapValues { sortInChapter(it.value) }
    val bookNotes = visible.filter { it.chapterIndex == null }
    val currentTitle = chapters.getOrNull(currentChapter)?.title?.ifBlank { "第 ${currentChapter + 1} 章" }
        ?: "本章"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val openNote = openNoteId?.let { id -> notes.firstOrNull { it.id == id } }
            if (openNote != null) {
                ThoughtsSheetContent(
                    note = openNote,
                    onAdd = { text -> onAddThought(openNote.id, text) },
                    onUpdate = onUpdateThought,
                    onDeleteThought = onDeleteThought,
                    onDeleteHighlight = { onDeleteHighlight(openNote.id) },
                    onUpdateNoteText = onUpdateNoteText,
                    onBack = { openNoteId = null },
                )
            } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "笔记",
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        color = wine,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    // 批量删除入口：与书库 / 笔记中心同一个图形、同一个位置，空心圆进入、实心圆退出。
                    IconAction(
                        kind = if (selectionMode) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            if (selectionMode) {
                                selectionMode = false
                                selectedNotes = emptySet()
                            } else {
                                selectionMode = true
                            }
                        },
                    )
                    TopTextAction(
                        label = "完成",
                        onClick = onDismiss,
                        trailing = true,
                    )
                }

                HorizontalDivider(color = line)

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Inset.Page),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NoteCountFilter(
                        label = filterLabel(NoteFilter.All),
                        count = visibleLines.size,
                        selected = filter == NoteFilter.All,
                        align = TextAlign.Start,
                        modifier = Modifier.weight(1f),
                        onClick = { filter = NoteFilter.All },
                    )
                    NoteCountFilter(
                        label = filterLabel(NoteFilter.Highlights),
                        count = highlightCount,
                        selected = filter == NoteFilter.Highlights,
                        align = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                        onClick = { filter = NoteFilter.Highlights },
                    )
                    NoteCountFilter(
                        label = filterLabel(NoteFilter.Thoughts),
                        count = thoughtCount,
                        selected = filter == NoteFilter.Thoughts,
                        align = TextAlign.End,
                        modifier = Modifier.weight(1f),
                        onClick = { filter = NoteFilter.Thoughts },
                    )
                }

                if (visibleLines.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().weight(1f).padding(horizontal = Inset.Page),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Muted(emptyHint(filter), maxLines = 4)
                    }
                } else {
                    val notesListState = rememberLazyListState()
                    val notesFlip = rememberLazyFlipController(
                        notesListState,
                        signature = filter to notes.map { it.id },
                    )
                    EinkFlipFrame(notesFlip, Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize(), state = notesListState) {
                        if (bookNotes.isNotEmpty()) {
                            item("group-book") {
                                NoteGroupHeader("全书", "无原文锚点", bookNotes.sumOf { it.toLines().size })
                            }
                            items(bookNotes.size, key = { "book-${bookNotes[it].id}" }) { index ->
                                NoteGroupItem(
                                    note = bookNotes[index],
                                    canJump = false,
                                    selectionMode = selectionMode,
                                    selected = selectedNotes,
                                    onToggleSelect = { id ->
                                        selectedNotes = if (id in selectedNotes) selectedNotes - id else selectedNotes + id
                                    },
                                    onToggleThoughts = { ids ->
                                        val set = ids.toSet()
                                        selectedNotes = if (set.all { it in selectedNotes }) {
                                            selectedNotes - set
                                        } else {
                                            selectedNotes + set
                                        }
                                    },
                                    onTapLine = { _ -> },
                                    onLongPressNote = { note -> openNoteId = note.id },
                                    onAskDelete = { confirmLine = it },
                                )
                            }
                        }
                        chapterGroups.forEach { (chapterIndex, group) ->
                            item("group-$chapterIndex") {
                                val activeTitle = chapters.getOrNull(chapterIndex)?.title
                                    ?.ifBlank { "第 ${chapterIndex + 1} 章" }
                                NoteGroupHeader(
                                    title = activeTitle
                                        ?: detachedTitles[chapterIndex]
                                        ?: "第 ${chapterIndex + 1} 章",
                                    subtitle = if (chapterIndex in chapters.indices) {
                                        "第 ${chapterIndex + 1} 章"
                                    } else {
                                        null
                                    },
                                    count = group.sumOf { it.toLines().size },
                                )
                            }
                            items(group.size, key = { "note-${group[it].id}" }) { index ->
                                NoteGroupItem(
                                    note = group[index],
                                    canJump = !group[index].jumpDisabled &&
                                        (chapterIndex in chapters.indices || group[index].retainedJumpIndex != null),
                                    selectionMode = selectionMode,
                                    selected = selectedNotes,
                                    onToggleSelect = { id ->
                                        selectedNotes = if (id in selectedNotes) selectedNotes - id else selectedNotes + id
                                    },
                                    onToggleThoughts = { ids ->
                                        val set = ids.toSet()
                                        selectedNotes = if (set.all { it in selectedNotes }) {
                                            selectedNotes - set
                                        } else {
                                            selectedNotes + set
                                        }
                                    },
                                    onTapLine = { line ->
                                        if (!line.note.jumpDisabled &&
                                            (chapterIndex in chapters.indices || line.note.retainedJumpIndex != null)
                                        ) {
                                            onJump(
                                                chapterIndex,
                                                if (line.note.hasAnchor) line.note.paragraphIndex else null,
                                                if (line.note.hasAnchor) line.note.startOffset else null,
                                                if (line.note.hasAnchor) line.note.toJumpAnchor() else null,
                                            )
                                        }
                                    },
                                    onLongPressNote = { note -> openNoteId = note.id },
                                    onAskDelete = { confirmLine = it },
                                )
                            }
                        }
                        item("tail-gap") { Spacer(Modifier.height(12.dp)) }
                    }
                    }
                }

                HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = line)
            if (selectionMode) {
                SelectionBar(
                    allSelected = visibleLines.isNotEmpty() && visibleLines.all { it.id in selectedNotes },
                    onToggleAll = {
                        val ids = visibleLines.map { it.id }.toSet()
                        val all = ids.isNotEmpty() && ids.all { it in selectedNotes }
                        selectedNotes = if (all) selectedNotes - ids else selectedNotes + ids
                    },
                    allEnabled = visibleLines.isNotEmpty(),
                ) {
                    TopTextAction(
                        label = "导出",
                        onClick = {
                            val ids = selectedNotes
                            selectionMode = false
                            selectedNotes = emptySet()
                            onExport(ids)
                        },
                        enabled = selectedNotes.isNotEmpty(),
                        trailing = true,
                    )
                    TopTextAction(
                        label = "删除",
                        onClick = { batchRequest = selectedNotes.size },
                        // 6dp + 组件自身 12dp 热区空白 = 18dp 视觉间隙，与「取消」一致。
                        modifier = Modifier.padding(start = 6.dp),
                        enabled = selectedNotes.isNotEmpty(),
                        trailing = true,
                    )
                    TopTextAction(
                        label = "取消",
                        onClick = {
                            selectionMode = false
                            selectedNotes = emptySet()
                        },
                        modifier = Modifier.padding(start = 6.dp),
                        trailing = true,
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "记在「$currentTitle」",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(wine),
                            maxLines = 3,
                            decorationBox = { inner ->
                                Box {
                                    if (draft.isEmpty()) {
                                        Text(
                                            "写一条想法…",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.height(3.dp))
                        HorizontalDivider(color = line)
                    }
                    TextButton(
                        onClick = {
                            if (draft.isNotBlank()) {
                                onAdd(draft)
                                draft = ""
                            }
                        },
                        enabled = draft.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            "添加",
                            Modifier.alpha(if (draft.isNotBlank()) 1f else 0.38f),
                        )
                    }
                }
            }
            }
            }
        }
    }

    batchRequest?.let { count ->
        AppConfirmDialog(
            title = "删除笔记？",
            message = "将删除 $count 条笔记，无法恢复。",
            confirmLabel = "删除",
            onConfirm = {
                batchRequest = null
                val ids = selectedNotes
                selectedNotes = emptySet()
                selectionMode = false
                onDeleteSelected(ids)
            },
            onDismiss = { batchRequest = null },
        )
    }

    confirmLine?.let { line ->
        NoteDeleteDialog(
            line = line,
            onConfirm = {
                confirmLine = null
                onDeleteLine(line.id)
            },
            onDismiss = { confirmLine = null },
        )
    }
}

