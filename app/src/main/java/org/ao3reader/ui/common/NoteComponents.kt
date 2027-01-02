package org.ao3reader.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.NoteLine
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.originChapterLabel
import org.ao3reader.core.model.toLines
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun noteTimeLabel(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

fun noteStatusLabel(anchorState: String): String = when (anchorState) {
    org.ao3reader.core.model.NOTE_JUMP_STATE_INACCESSIBLE -> "作品暂不可见，无法跳转"
    org.ao3reader.core.model.NOTE_JUMP_STATE_CHAPTER_REMOVED -> "章节已移除，定位失效"
    org.ao3reader.core.model.NOTE_JUMP_STATE_LOCAL_RETAINED -> "本地保留章，正文已删除"
    org.ao3reader.core.model.NOTE_JUMP_STATE_IDENTITY_UNCERTAIN -> "暂时无法定位"
    else -> "原文已变更，定位失效"
}

@Composable
fun NoteGroupHeader(title: String, subtitle: String?, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 16.dp, bottom = 6.dp),
    ) {
        Text(
            title,
            Modifier.weight(1f).alignByBaseline(),
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null && subtitle != title) {
            Text(
                subtitle,
                Modifier.padding(end = 8.dp).alignByBaseline(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Text(
            "$count",
            Modifier.alignByBaseline(),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.sp,
                fontFeatureSettings = "tnum",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun NoteCountFilter(
    label: String,
    count: Int?,
    selected: Boolean,
    align: TextAlign,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val style = MaterialTheme.typography.labelLarge.copy(
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )
    val tint = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val text = remember(label, count) {
        if (count == null) label else "$label  $count"
    }
    Box(
        modifier.heightIn(min = Sizes.TouchTarget).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            Modifier.fillMaxWidth(),
            style = style,
            color = tint,
            textAlign = align,
            maxLines = 1,
        )
    }
}

@Composable
fun NoteRow(
    note: ReaderNote,
    canJump: Boolean,
    onJump: () -> Unit,
    onAskDelete: () -> Unit,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onToggleSelect: (() -> Unit)? = null,
    text: String? = null,
    /** 感想行的时间；null 时回落到划线自己的时间。 */
    time: Long? = null,
    /** 同一划线的多条感想只在首行显示引文，其余行传 false。 */
    showQuote: Boolean = true,
    onLongPress: (() -> Unit)? = null,
    showBar: Boolean = true,
    showDeleteAction: Boolean = true,
    contentStartInset: Boolean = false,
    onToggleGroup: (() -> Unit)? = null,
    groupSelected: Boolean = false,
) {
    val lineText = text ?: note.text

    val selectable = selectionMode && onToggleSelect != null
    val hasLongPress = onLongPress != null && !selectable
    val rowClick: () -> Unit = {
        if (selectable) onToggleSelect.invoke() else if (canJump) onJump()
    }
    var quoteHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val rowModifier = if (hasLongPress) {
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .combinedClickable(
                enabled = canJump || hasLongPress,
                onLongClick = { onLongPress() },
                onClick = rowClick,
            )
    } else {
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clickable(
                enabled = if (selectable) true else canJump,
                onClick = rowClick,
            )
    }
    Row(
        rowModifier.padding(
            start = if (contentStartInset) 0.dp else 20.dp,
            end = 6.dp,
            top = 6.dp,
            bottom = 6.dp,
        ),
        verticalAlignment = Alignment.Top,
    ) {
        if (showBar) {
            val barColor = when {
                !note.isHighlight -> MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                lineText.isNotBlank() || note.hasThought -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            }
            Box(
                Modifier
                    .width(if (note.isHighlight) 2.dp else 1.dp)
                    .fillMaxHeight()
                    .background(barColor),
            )
        }
        val contentEnd = if (selectable || showDeleteAction) 0.dp else Inset.Page - 6.dp
        Column(Modifier.weight(1f).padding(start = 10.dp, end = contentEnd)) {
            val originChapter = if (showQuote) note.originChapterLabel else null
            if (originChapter != null) {
                Text(
                    originChapter,
                    Modifier.fillMaxWidth().padding(bottom = 3.dp),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val quote = note.displayQuote
            if (showQuote && note.isHighlight && !quote.isNullOrBlank()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { quoteHeightPx = it.height },
                ) {
                    Text(
                        when {
                            note.isMixedHighlight -> "双语 · "
                            note.anchorLayer == HighlightAnchorLayer.TRANSLATION -> "译文 · "
                            else -> ""
                        } + quote.replace('\n', ' '),
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (lineText.isNotBlank()) {
                Text(
                    lineText,
                    Modifier
                        .fillMaxWidth()
                        .padding(top = if (showQuote && note.isHighlight && !quote.isNullOrBlank()) 3.dp else 0.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val metaStyle = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.5.sp,
                fontFeatureSettings = "tnum",
            )
            val metaColor = MaterialTheme.colorScheme.onSurfaceVariant
            Row(
                Modifier.fillMaxWidth().padding(top = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (note.jumpDisabled) {
                    Text(
                        noteStatusLabel(note.anchorState),
                        Modifier.weight(1f).padding(end = 8.dp),
                        style = metaStyle,
                        fontWeight = FontWeight.Normal,
                        color = metaColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Text(
                    noteTimeLabel(time ?: note.createdAt),
                    style = metaStyle,
                    fontWeight = FontWeight.Normal,
                    color = metaColor,
                    maxLines = 1,
                )
            }
        }
        if (selectable && onToggleGroup != null) {
            val quoteCenterOffset = if (quoteHeightPx > 0) {
                with(density) { (quoteHeightPx.toDp() - 40.dp) / 2 }
            } else {
                0.dp
            }
            Column(Modifier.width(40.dp)) {
                SelectionCircle(
                    selected = groupSelected,
                    modifier = Modifier.offset(y = quoteCenterOffset),
                    onClick = { onToggleGroup() },
                )
                SelectionCircle(
                    selected = selected,
                    onClick = { onToggleSelect() },
                )
            }
        } else if (selectable) {
            SelectionCircle(
                selected = selected,
                modifier = Modifier.align(Alignment.CenterVertically),
                onClick = { onToggleSelect() },
            )
        } else if (showDeleteAction) {
            NoteDeleteAction(onClick = onAskDelete)
        }
    }
}

@Composable
private fun SelectionCircle(
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .width(40.dp)
            .heightIn(min = 40.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            if (selected) AppGlyphKind.CircleCheck else AppGlyphKind.Circle,
            size = 17.dp,
            tint = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
fun NoteDeleteAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .width(40.dp)
            .heightIn(min = 40.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            AppGlyphKind.Trash,
            modifier = Modifier.alpha(if (pressed) 0.45f else 1f),
            size = 18.dp,
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun NoteDeleteDialog(
    line: NoteLine?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (line == null) return
    val title = if (line.thought != null || !line.note.isHighlight) "删除这条感想？" else "删除这条划线？"
    AppConfirmDialog(
        title = title,
        message = when {
            line.thought != null -> "划线会保留。"
            line.note.isHighlight -> "将同时删除 ${line.note.thoughtCount} 条感想。"
            else -> "删除后无法恢复。"
        },
        confirmLabel = "删除",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
fun SwipeRevealRow(
    enabled: Boolean,
    actionWidth: Dp = 64.dp,
    actionsArrangement: Arrangement.Horizontal = Arrangement.spacedBy(16.dp, Alignment.End),
    verticalActions: Boolean = false,
    actions: @Composable () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val actionPx = with(LocalDensity.current) { actionWidth.toPx() }
    var offset by remember { mutableStateOf(0f) }
    val dragModifier = if (enabled) {
        Modifier
            .offset { IntOffset(offset.roundToInt(), 0) }
            .pointerInput(enabled, actionPx) {
                if (!enabled) return@pointerInput
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    var dx = 0f
                    var dy = 0f
                    var dragging = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        val delta = change.position - change.previousPosition
                        if (!dragging) {
                            dx += delta.x
                            dy += delta.y
                            if (abs(dx) > slop && abs(dx) > abs(dy)) {
                                if (dx < 0f || offset < 0f) {
                                    dragging = true
                                    change.consume()
                                    offset = (offset + dx).coerceIn(-actionPx, 0f)
                                } else {
                                    break
                                }
                            } else if (abs(dy) > slop) {
                                break
                            }
                        } else {
                            change.consume()
                            offset = (offset + delta.x).coerceIn(-actionPx, 0f)
                        }
                    }
                    if (dragging) {
                        offset = if (offset < -actionPx / 2) -actionPx else 0f
                    }
                }
            }
    } else {
        Modifier
    }
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            val strip = Modifier
                .width(actionWidth)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary)
            if (verticalActions) {
                Layout(
                    modifier = strip,
                    content = { actions() },
                ) { measurables, constraints ->
                    val width = constraints.maxWidth
                    val height = constraints.maxHeight
                    val placeables = measurables.map { it.measure(Constraints(maxWidth = width)) }
                    layout(width, height) {
                        if (placeables.isEmpty()) return@layout
                        val glyph = 20.dp.roundToPx()
                        val gap = ((height - glyph * placeables.size) / (placeables.size + 1))
                            .coerceAtLeast(0)
                        var glyphTop = gap
                        placeables.forEach { placeable ->
                            placeable.place(
                                x = (width - placeable.width) / 2,
                                y = glyphTop - (placeable.height - glyph) / 2,
                            )
                            glyphTop += glyph + gap
                        }
                    }
                }
            } else {
                Row(
                    strip,
                    horizontalArrangement = actionsArrangement,
                    verticalAlignment = Alignment.CenterVertically,
                ) { actions() }
            }
        }
        content(dragModifier.fillMaxWidth().background(MaterialTheme.colorScheme.background))
    }
}

@Composable
fun SwipeIconAction(kind: AppGlyphKind, description: String?, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            kind,
            size = 20.dp,
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
fun NoteGroupItem(
    note: ReaderNote,
    canJump: Boolean,
    selectionMode: Boolean,
    selected: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    onTapLine: (NoteLine) -> Unit,
    onLongPressNote: ((ReaderNote) -> Unit)? = null,
    onAskDelete: (NoteLine) -> Unit,
    /** 引文行右侧的整组勾选：一次切换这一划线下全部感想。 只在选择态、且该划线有 2 条以上感想时渲染（1 条时与行尾圆圈重复）。 */
    onToggleThoughts: ((List<Long>) -> Unit)? = null,
    groupGap: Dp = 4.dp,
) {
    val lines = note.toLines()
    val thoughtIds = lines.map { it.id }
    val showGroupToggle = selectionMode && onToggleThoughts != null && note.thoughts.size >= 2
    val groupSelected = showGroupToggle && thoughtIds.all { it in selected }
    val barColor = when {
        !note.isHighlight -> MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
        note.hasThought -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = groupGap)
            .height(IntrinsicSize.Min),
    ) {
        Spacer(Modifier.width(20.dp))
        Box(
            Modifier
                .width(if (note.isHighlight) 2.dp else 1.dp)
                .fillMaxHeight()
                .background(barColor),
        )
        Column(Modifier.weight(1f)) {
            lines.forEach { line ->
                SwipeRevealRow(
                    enabled = !selectionMode,
                    // 64dp = 12 + 40 + 12：左滑后删除图标左右各留 12dp。
                    actionWidth = 64.dp,
                    actionsArrangement = Arrangement.Center,
                    actions = {
                        SwipeIconAction(AppGlyphKind.Trash, "删除", onClick = { onAskDelete(line) })
                    },
                ) { dragModifier ->
                    Box(dragModifier) {
                        NoteRow(
                            note = line.note,
                            text = line.text,
                            time = line.updatedAt,
                            showQuote = line.isFirstOfNote,
                            showBar = false,
                            showDeleteAction = false,
                            contentStartInset = true,
                            canJump = canJump && !selectionMode,
                            onJump = { onTapLine(line) },
                            onLongPress = if (selectionMode || onLongPressNote == null) null else {
                                { onLongPressNote(line.note) }
                            },
                            selected = line.id in selected,
                            selectionMode = selectionMode,
                            onToggleSelect = { onToggleSelect(line.id) },
                            onAskDelete = { onAskDelete(line) },
                            onToggleGroup = if (showGroupToggle && line.isFirstOfNote) {
                                { onToggleThoughts(thoughtIds) }
                            } else {
                                null
                            },
                            groupSelected = groupSelected && line.isFirstOfNote,
                        )
                    }
                }
            }
        }
    }
}
