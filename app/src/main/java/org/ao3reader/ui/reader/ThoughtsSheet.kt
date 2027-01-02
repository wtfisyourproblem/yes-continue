package org.ao3reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.SwipeIconAction
import org.ao3reader.ui.common.SwipeRevealRow
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.relativeTime

@Composable
fun ThoughtsSheet(
    note: ReaderNote,
    startCreating: Boolean = false,
    onAdd: (String) -> Unit,
    onUpdate: (Long, String) -> Unit,
    onDeleteThought: (Long) -> Unit,
    onDeleteHighlight: () -> Unit,
    onUpdateNoteText: (Long, String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        ThoughtsSheetContent(
            note = note, startCreating = startCreating, onAdd = onAdd, onUpdate = onUpdate,
            onDeleteThought = onDeleteThought, onDeleteHighlight = onDeleteHighlight,
            onUpdateNoteText = onUpdateNoteText, onBack = onDismiss,
        )
        }
    }
}

@Composable
fun ThoughtsSheetContent(
    note: ReaderNote,
    startCreating: Boolean = false,
    onAdd: (String) -> Unit,
    onUpdate: (Long, String) -> Unit,
    onDeleteThought: (Long) -> Unit,
    onDeleteHighlight: () -> Unit,
    onUpdateNoteText: (Long, String) -> Unit = { _, _ -> },
    onBack: () -> Unit,
    compact: Boolean = false,
) {
    val wine = if (compact) ThoughtWine else MaterialTheme.colorScheme.primary
    val line = if (compact) androidx.compose.ui.graphics.Color(0xFFDDDDDD) else MaterialTheme.colorScheme.outlineVariant
    val muted = if (compact) androidx.compose.ui.graphics.Color(0xFF777777) else MaterialTheme.colorScheme.onSurfaceVariant
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    val plain = !note.isHighlight

    // 面板在同一个组合位置上会复用到下一条划线：状态必须跟着 note.id 重置。
    var editingId by remember(note.id) { mutableStateOf<Long?>(null) }
    var creating by remember(note.id) { mutableStateOf(startCreating) }
    var draft by remember(note.id) { mutableStateOf(if (plain) note.text else "") }
    var pendingDeleteThought by remember { mutableStateOf<Long?>(null) }
    var confirmDeleteHighlight by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    val editing = plain || creating || editingId != null
    fun closeEditor() {
        if (compact) keyboard?.hide()
        if (plain) {
            onBack()
            return
        }
        editingId = null
        creating = false
        draft = ""
    }

    fun submit() {
        val text = draft.trim()
        when {
            plain -> if (text.isBlank()) onDeleteHighlight() else onUpdateNoteText(note.id, text)
            creating -> if (text.isNotBlank()) onAdd(text)
            editingId != null -> if (text.isBlank()) onDeleteThought(editingId!!) else onUpdate(editingId!!, text)
        }
        closeEditor()
    }

    BackHandler(enabled = !compact) {
        if (editing && !plain) closeEditor() else onBack()
    }

    Column(if (compact) Modifier.fillMaxWidth() else Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                .heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    creating -> "写感想"
                    editing -> "编辑感想"
                    else -> "感想"
                },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                color = wine,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!editing) {
                TopTextAction(
                    label = "删除划线",
                    onClick = { confirmDeleteHighlight = true },
                    color = wine,
                    innerInset = 6.dp,
                )
                TopTextAction(
                    label = "关闭",
                    onClick = onBack,
                    trailing = true,
                    color = wine,
                )
            } else {
                TopTextAction(
                    label = if (compact) "关闭" else "完成",
                    onClick = { if (compact) onBack() else submit() },
                    trailing = true,
                    color = wine,
                )
            }
        }

        HorizontalDivider(color = line)

        val quoteText = note.displayQuote.orEmpty()
        var quoteExpanded by remember(note.id) { mutableStateOf(false) }
        var quoteClipped by remember(note.id) { mutableStateOf(false) }
        val quoteStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp)

        if (editing && !plain) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Inset.Page, end = Inset.Page, top = 6.dp),
            ) {
                Text(
                    quoteText,
                    Modifier.fillMaxWidth().clickable(enabled = quoteClipped) { quoteExpanded = !quoteExpanded },
                    style = quoteStyle,
                    color = muted,
                    maxLines = if (quoteExpanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { result ->
                        if (quoteClipped != result.hasVisualOverflow) {
                            quoteClipped = result.hasVisualOverflow
                        }
                    },
                )
                if (quoteClipped || quoteExpanded) {
                    Box(Modifier.fillMaxWidth().padding(top = 2.dp), contentAlignment = Alignment.CenterEnd) {
                        Box(
                            Modifier.size(width = 40.dp, height = 22.dp)
                                .clickable { quoteExpanded = !quoteExpanded },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppGlyph(
                                kind = AppGlyphKind.ChevronDown,
                                modifier = Modifier.rotate(if (quoteExpanded) 180f else 0f),
                                size = 16.dp,
                                tint = muted,
                            )
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 6.dp), color = line)
            }
        }

        if (editing) {
            if (compact) {
                ThoughtInputRow(value = draft, onValueChange = { draft = it },
                    allowBlank = !creating, onSave = { submit() })
            } else {
                Box(Modifier.weight(1f).fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 12.dp)) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp)
                            .focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 24.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(wine),
                        decorationBox = { inner ->
                            Box {
                                if (draft.isEmpty()) {
                                    Text(
                                        "写一句读到这里时的想法…",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = 15.sp,
                                            lineHeight = 24.sp,
                                        ),
                                        color = muted,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = line)
                Text(
                    if (draft.isBlank()) {
                        if (creating) "空着点「完成」不会保存。" else "清空后点「完成」会删除这条感想。"
                    } else {
                        "点「完成」保存。"
                    },
                    Modifier.fillMaxWidth()
                        .padding(start = Inset.Page, end = Inset.Page, top = 8.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = muted,
                )
            }
        } else {
            LazyColumn((if (compact) Modifier.heightIn(max = 240.dp) else Modifier.weight(1f)).fillMaxWidth()) {
                if (quoteText.isNotBlank()) {
                    item("quote") {
                        Text(
                            quoteText,
                            Modifier.fillMaxWidth()
                                .padding(start = Inset.Page, end = Inset.Page, top = 14.dp, bottom = 6.dp),
                            style = quoteStyle,
                            color = muted,
                        )
                    }
                }
                if (note.thoughts.isEmpty()) {
                    item("empty") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("还没有感想", color = muted, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    items(note.thoughts, key = { it.id }) { thought ->
                        SwipeRevealRow(
                            enabled = true,
                            // 64dp = 12 + 40 + 12：删除图标左右各留 12dp。
                            actionWidth = 64.dp,
                            actionsArrangement = Arrangement.Center,
                            actions = {
                                SwipeIconAction(
                                    AppGlyphKind.Trash,
                                    "删除",
                                    onClick = { pendingDeleteThought = thought.id },
                                )
                            },
                        ) { dragModifier ->
                            Box(dragModifier) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min)
                                        .clickable {
                                            draft = thought.text
                                            editingId = thought.id
                                        }
                                        .padding(start = Inset.Page, end = Inset.Page, top = 12.dp, bottom = 4.dp),
                                ) {
                                    // 深红短竖线：每条感想各自一段，与笔记面板的行内竖线同一语言。
                                    Box(
                                        Modifier
                                            .width(2.dp)
                                            .fillMaxHeight()
                                            .background(wine),
                                    )
                                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                        Text(
                                            thought.text,
                                            Modifier.fillMaxWidth(),
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontSize = 15.sp,
                                                lineHeight = 24.sp,
                                            ),
                                        )
                                        Text(
                                            relativeTime(thought.updatedAt),
                                            Modifier.fillMaxWidth().padding(top = 3.dp),
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = muted,
                                            textAlign = TextAlign.End,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(
                            Modifier.padding(horizontal = Inset.Page),
                            color = line,
                        )
                    }
                }
            }

            HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = line)
            TextButton(
                onClick = {
                    draft = ""
                    creating = true
                },
                Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp),
            ) { Text("写一条感想", color = wine, fontSize = 14.sp) }
        }
    }

    if (editing && !compact) {
        LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    }

    pendingDeleteThought?.let { id ->
        AppConfirmDialog(
            title = "删除这条感想？",
            message = "划线会保留。",
            confirmLabel = "删除",
            onConfirm = {
                onDeleteThought(id)
                pendingDeleteThought = null
            },
            onDismiss = { pendingDeleteThought = null },
        )
    }

    if (confirmDeleteHighlight) {
        AppConfirmDialog(
            title = "删除这条划线？",
            message = if (note.thoughtCount > 0) {
                "这条划线和它下面的 ${note.thoughtCount} 条感想都会删除。"
            } else {
                "删除后无法恢复。"
            },
            confirmLabel = "删除",
            onConfirm = {
                confirmDeleteHighlight = false
                onDeleteHighlight()
            },
            onDismiss = { confirmDeleteHighlight = false },
        )
    }
}
