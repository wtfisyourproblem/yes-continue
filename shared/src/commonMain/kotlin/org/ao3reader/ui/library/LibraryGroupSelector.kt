package org.ao3reader.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.Sizes

@Composable
fun LibraryGroupSelector(
    groups: List<LibraryGroup>,
    activeGroup: Long?,
    textStyle: TextStyle,
    onSelect: (Long) -> Unit,
    onCreate: (String, Boolean) -> Unit,
    onRename: (Long, String) -> Unit,
    onDelete: (Long) -> Unit,
    onDeleteMany: (List<Long>) -> Unit = {},
    /** 长按拖动松手后回写顺序：`(新顺序的 id 列表, 被拖动的 id)`。 */
    onReorder: (List<Long>, Long) -> Unit = { _, _ -> },
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val wine = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val activeName = groups.firstOrNull { it.id == activeGroup }?.name
    val label = if (activeName != null) "文件夹 · $activeName" else "文件夹"

    var expanded by remember { mutableStateOf(false) }
    var rowHeight by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var pinNew by remember { mutableStateOf(false) }
    var actionId by remember { mutableStateOf<Long?>(null) }
    var renamingId by remember { mutableStateOf<Long?>(null) }
    var renameText by remember { mutableStateOf("") }
    var confirmingId by remember { mutableStateOf<Long?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    var confirmingBatch by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val displayGroups = remember { mutableStateListOf<LibraryGroup>().apply { addAll(groups) } }
    var pendingOrder by remember { mutableStateOf<List<Long>?>(null) }
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragCenterY by remember { mutableFloatStateOf(0f) }

    val closeAll: () -> Unit = {
        expanded = false
        creating = false
        draft = ""
        pinNew = false
        actionId = null
        renamingId = null
        confirmingId = null
        selecting = false
        selectedIds = emptySet()
        confirmingBatch = false
        draggingId = null
        draggingIndex = -1
        dragOffset = 0f
        dragCenterY = 0f
        pendingOrder = null
    }

    LaunchedEffect(enabled) { if (!enabled) closeAll() }

    LaunchedEffect(groups, draggingId) {
        if (draggingId != null) return@LaunchedEffect
        val pending = pendingOrder
        if (pending != null) {
            if (groups.map { it.id } != pending) return@LaunchedEffect
            pendingOrder = null
        }
        if (displayGroups.size != groups.size || displayGroups.indices.any { displayGroups[it] != groups[it] }) {
            displayGroups.clear()
            displayGroups.addAll(groups)
        }
    }

    LaunchedEffect(pendingOrder) {
        val pending = pendingOrder ?: return@LaunchedEffect
        delay(3_000)
        if (pendingOrder == pending) {
            pendingOrder = null
            displayGroups.clear()
            displayGroups.addAll(groups)
        }
    }

    fun beginDrag(groupId: Long) {
        val index = displayGroups.indexOfFirst { it.id == groupId }
        if (index < 0) return
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == groupId }
        actionId = null
        draggingId = groupId
        draggingIndex = index
        dragOffset = 0f
        dragCenterY = ((info?.offset ?: 0) + (info?.size ?: 0) / 2f)
    }

    fun updateDragTarget() {
        val id = draggingId ?: return
        val from = draggingIndex
        if (from < 0) return
        val layout = listState.layoutInfo
        val visible = layout.visibleItemsInfo
        if (visible.isEmpty()) return
        val dragged = visible.firstOrNull { it.key == id } ?: return
        dragOffset = dragCenterY - (dragged.offset + dragged.size / 2f)
        if (dragged.index != draggingIndex) return
        val center = dragCenterY
        val target = visible.firstOrNull {
            it.key != id && center >= it.offset && center <= it.offset + it.size
        } ?: when {
            center < visible.first().offset -> visible.first().takeIf { it.key != id }
            center > visible.last().offset + visible.last().size -> visible.last().takeIf { it.key != id }
            else -> null
        } ?: return
        if (target.index == draggingIndex) return
        val anchorIndex = listState.firstVisibleItemIndex
        val anchorOffset = listState.firstVisibleItemScrollOffset
        val moved = displayGroups.removeAt(from)
        displayGroups.add(target.index, moved)
        listState.requestScrollToItem(anchorIndex, anchorOffset)
        draggingIndex = target.index
        dragOffset = dragCenterY - (target.offset + target.size / 2f)
    }

    fun syncDragOffset() {
        val id = draggingId ?: return
        val dragged = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        dragOffset = dragCenterY - (dragged.offset + dragged.size / 2f)
    }

    fun moveDragged(deltaY: Float) {
        if (draggingId == null) return
        dragCenterY += deltaY
        updateDragTarget()
    }

    fun commitDrag() {
        val id = draggingId ?: return
        updateDragTarget()
        draggingId = null
        draggingIndex = -1
        dragOffset = 0f
        dragCenterY = 0f
        val order = displayGroups.map { it.id }
        val finalIndex = order.indexOf(id)
        if (finalIndex >= 0) listState.requestScrollToItem(finalIndex)
        pendingOrder = order
        onReorder(order, id)
    }

    fun cancelDrag() {
        draggingId = null
        draggingIndex = -1
        dragOffset = 0f
        dragCenterY = 0f
        displayGroups.clear()
        displayGroups.addAll(groups)
    }

    val density = LocalDensity.current
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        val step = with(density) { 6.dp.toPx() }
        val edge = with(density) { 24.dp.toPx() }
        while (true) {
            withFrameNanos { }
            syncDragOffset()
            val layout = listState.layoutInfo
            when {
                // 必须同时判断 canScrollXxx：列表已经在顶部/底部时 scrollBy 仍会消耗 overscroll 回弹，第一行中心离顶部只有 22dp，正好落在 24dp 触发区。
                dragCenterY < layout.viewportStartOffset + edge && listState.canScrollBackward -> {
                    listState.scrollBy(-step)
                }
                dragCenterY > layout.viewportEndOffset - edge && listState.canScrollForward -> {
                    listState.scrollBy(step)
                }
            }
        }
    }

    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .onSizeChanged { rowHeight = it.height }
                .clickable(enabled = enabled) { expanded = true }
                .wrapContentHeight(Alignment.CenterVertically)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f, fill = false),
                style = textStyle,
                fontWeight = FontWeight.Medium,
                color = if (activeGroup != null) {
                    wine.copy(alpha = if (enabled) 1f else 0.45f)
                } else {
                    muted.copy(alpha = if (enabled) 1f else 0.45f)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "▾",
                modifier = Modifier.padding(start = 4.dp),
                style = textStyle.copy(fontSize = 12.sp),
                color = muted.copy(alpha = if (enabled) 1f else 0.45f),
                maxLines = 1,
            )
        }

        if (expanded) {
            val screenWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
            val popupWidth = minOf(280.dp, screenWidth - 80.dp).coerceAtLeast(200.dp)
            val gap = with(LocalDensity.current) { 4.dp.roundToPx() }

            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, rowHeight + gap),
                onDismissRequest = closeAll,
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.medium,
                    shadowElevation = 4.dp,
                ) {
                    Column(Modifier.width(popupWidth)) {
                        if (selecting) {
                            val allSelected = groups.isNotEmpty() && groups.all { it.id in selectedIds }
                            BatchDeleteHeader(
                                count = selectedIds.size,
                                allSelected = allSelected,
                                onToggleAll = {
                                    selectedIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        groups.mapTo(mutableSetOf()) { it.id }
                                    }
                                },
                                onDelete = { confirmingBatch = true },
                                onCancel = {
                                    selecting = false
                                    selectedIds = emptySet()
                                    confirmingBatch = false
                                },
                            )
                        } else {
                        CreateGroupArea(
                            creating = creating,
                            draft = draft,
                            pinNew = pinNew,
                            onStart = {
                                creating = true
                                actionId = null
                                renamingId = null
                                confirmingId = null
                            },
                            onDraftChange = { draft = it },
                            onTogglePin = { pinNew = !pinNew },
                            onCancel = {
                                creating = false
                                draft = ""
                                pinNew = false
                            },
                            onCreate = {
                                val name = draft.trim()
                                if (name.isNotEmpty()) {
                                    onCreate(name, pinNew)
                                    closeAll()
                                }
                            },
                            trailing = if (groups.isEmpty()) {
                                null
                            } else {
                                {
                                    Box(
                                        Modifier
                                            .size(40.dp)
                                            .clickable { selecting = true; confirmingBatch = false },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AppGlyph(
                                            AppGlyphKind.Circle,
                                            size = 18.dp,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            },
                        )
                        }

                        if (confirmingBatch) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            DeleteManyRow(
                                count = selectedIds.size,
                                onCancel = { confirmingBatch = false },
                                onConfirm = {
                                    onDeleteMany(selectedIds.toList())
                                    closeAll()
                                },
                            )
                        }

                        if (groups.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            LazyColumn(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp),
                                state = listState,
                            ) {
                                itemsIndexed(displayGroups, key = { _, group -> group.id }) { index, group ->
                                    val showActions = actionId == group.id && !selecting
                                    val canDrag = !selecting &&
                                        renamingId == null && confirmingId == null &&
                                        displayGroups.size > 1
                                    when {
                                        renamingId == group.id -> RenameGroupRow(
                                            value = renameText,
                                            onChange = { renameText = it },
                                            onCancel = {
                                                renamingId = null
                                                renameText = ""
                                            },
                                            onConfirm = {
                                                val name = renameText.trim()
                                                if (name.isNotEmpty()) {
                                                    onRename(group.id, name)
                                                    renamingId = null
                                                    renameText = ""
                                                }
                                            },
                                        )

                                        confirmingId == group.id -> DeleteGroupRow(
                                            name = group.name,
                                            onCancel = { confirmingId = null },
                                            onConfirm = {
                                                confirmingId = null
                                                actionId = null
                                                onDelete(group.id)
                                            },
                                        )

                                        else -> GroupRow(
                                            group = group,
                                            selected = group.id == activeGroup,
                                            showActions = showActions,
                                            selecting = selecting,
                                            checked = group.id in selectedIds,
                                            dragging = draggingId == group.id,
                                            dragEnabled = canDrag,
                                            onSelect = {
                                                if (selecting) {
                                                    selectedIds = if (group.id in selectedIds) {
                                                        selectedIds - group.id
                                                    } else {
                                                        selectedIds + group.id
                                                    }
                                                } else {
                                                    onSelect(group.id)
                                                    closeAll()
                                                }
                                            },
                                            onLongPress = {
                                                actionId = group.id
                                                renamingId = null
                                                confirmingId = null
                                            },
                                            onRename = {
                                                actionId = null
                                                renameText = group.name
                                                renamingId = group.id
                                            },
                                            onDelete = {
                                                actionId = null
                                                confirmingId = group.id
                                            },
                                            onDismissActions = { actionId = null },
                                            onDragStart = { beginDrag(group.id) },
                                            onDragDelta = { moveDragged(it) },
                                            onDragFinish = { commitDrag() },
                                            onDragCancel = { cancelDrag() },
                                            modifier = Modifier
                                                .zIndex(if (draggingId == group.id) 1f else 0f)
                                                .graphicsLayer {
                                                    translationY = if (draggingId == group.id) dragOffset else 0f
                                                },
                                        )
                                    }
                                    if (index < displayGroups.lastIndex) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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

@Composable
private fun CreateGroupArea(
    creating: Boolean,
    draft: String,
    pinNew: Boolean,
    onStart: () -> Unit,
    onDraftChange: (String) -> Unit,
    onTogglePin: () -> Unit,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val wine = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(creating) {
        if (creating) {
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
        }
    }

    if (!creating) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Sizes.TouchTarget)
                .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clickable(onClick = onStart)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppGlyph(AppGlyphKind.Plus, size = 14.dp, tint = wine)
                Text(
                    text = "新建分组",
                    modifier = Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = wine,
                )
            }
            trailing?.invoke()
        }
    } else {
        Column(
            Modifier.fillMaxWidth().padding(
                start = 16.dp,
                end = 16.dp,
                top = 10.dp,
                bottom = 0.dp,
            ),
        ) {
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(wine),
                decorationBox = { inner ->
                    Box {
                        if (draft.isEmpty()) {
                            Text(
                                text = "新分组名称",
                                style = MaterialTheme.typography.bodyMedium,
                                color = muted,
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
            )
            HorizontalDivider(
                Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.outline,
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .heightIn(min = Sizes.TouchTarget)
                        .clickable(onClick = onTogglePin)
                        .padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppGlyph(
                        if (pinNew) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                        size = 15.dp,
                        tint = if (pinNew) wine else muted,
                    )
                    Text(
                        text = "置顶",
                        modifier = Modifier.padding(start = 6.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (pinNew) wine else muted,
                    )
                }
                Spacer(Modifier.weight(1f))
                TopTextAction(
                    label = "取消",
                    onClick = onCancel,
                )
                TopTextAction(
                    label = "创建",
                    onClick = onCreate,
                    enabled = draft.isNotBlank(),
                    trailing = true,
                    modifier = Modifier.widthIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun GroupRow(
    group: LibraryGroup,
    selected: Boolean,
    showActions: Boolean,
    selecting: Boolean = false,
    checked: Boolean = false,
    dragging: Boolean = false,
    dragEnabled: Boolean = false,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismissActions: () -> Unit,
    onDragStart: () -> Unit = {},
    onDragDelta: (Float) -> Unit = {},
    onDragFinish: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val wine = MaterialTheme.colorScheme.primary

    val currentSelect by rememberUpdatedState(onSelect)
    val currentLongPress by rememberUpdatedState(onLongPress)
    val currentDismiss by rememberUpdatedState(onDismissActions)
    val currentDragStart by rememberUpdatedState(onDragStart)
    val currentDragDelta by rememberUpdatedState(onDragDelta)
    val currentDragFinish by rememberUpdatedState(onDragFinish)
    val currentDragCancel by rememberUpdatedState(onDragCancel)
    val currentShowActions by rememberUpdatedState(showActions)
    val currentDragEnabled by rememberUpdatedState(dragEnabled)
    val currentSelecting by rememberUpdatedState(selecting)

    Row(
        modifier
            .fillMaxWidth()
            .background(if (dragging) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .semantics {
                onClick(
                    label = if (showActions) "收起操作" else "打开分组",
                ) {
                    if (currentShowActions) currentDismiss() else currentSelect()
                    true
                }
                onLongClick(label = "重命名或删除") {
                    currentLongPress()
                    true
                }
            }
            .pointerInput(group.id) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitLongPressOrCancellation(down.id)
                    if (longPress == null) {
                        val change = currentEvent.changes.firstOrNull { it.id == down.id }
                        val ended = change != null && !change.pressed
                        val consumed = currentEvent.changes.any { it.isConsumed }
                        if (ended && !consumed && (change.position - down.position).getDistance() <= slop) {
                            if (currentShowActions) currentDismiss() else currentSelect()
                        }
                        return@awaitEachGesture
                    }
                    if (!currentDragEnabled) {
                        if (!currentSelecting) currentLongPress()
                        return@awaitEachGesture
                    }

                    currentLongPress()

                    var total = Offset.Zero
                    var draggingStarted = false
                    var completed = false
                    var pointerId = longPress.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            change.consume()
                            completed = true
                            break
                        }
                        val delta = change.position - change.previousPosition
                        total += delta
                        change.consume()
                        if (!draggingStarted && total.getDistance() > slop) {
                            draggingStarted = true
                            currentDragStart()
                            currentDragDelta(total.y)
                        } else if (draggingStarted) {
                            currentDragDelta(delta.y)
                        }
                        pointerId = change.id
                    }
                    when {
                        !completed -> if (draggingStarted) currentDragCancel()
                        draggingStarted -> currentDragFinish()
                    }
                }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            AppGlyph(
                if (checked) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                size = 14.dp,
                tint = if (checked) wine else MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(end = 10.dp),
            )
        }
        Text(
            text = group.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) wine else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showActions) {
            Text(
                text = "重命名",
                modifier = Modifier
                    .clickable(onClick = onRename)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = wine,
                maxLines = 1,
            )
            Text(
                text = "删除",
                modifier = Modifier
                    .clickable(onClick = onDelete)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        } else {
            if (group.pinned) {
                Text(
                    text = "置顶",
                    modifier = Modifier.padding(end = 6.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = wine,
                )
            }
            if (selected) {
                AppGlyph(AppGlyphKind.Check, size = 14.dp, tint = wine)
            }
        }
    }
}

@Composable
private fun RenameGroupRow(
    value: String,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            singleLine = true,
            textStyle = MaterialTheme.typography.titleSmall.copy(
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(wine),
        )
        HorizontalDivider(
            Modifier.padding(top = 6.dp),
            color = MaterialTheme.colorScheme.outline,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCancel) { Text("取消") }
            TextButton(
                onClick = onConfirm,
                enabled = value.isNotBlank(),
            ) { Text("确定") }
        }
    }
}

@Composable
private fun DeleteGroupRow(
    name: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = "删除「$name」？",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCancel) { Text("取消") }
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun BatchDeleteHeader(
    count: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopTextAction(
            label = if (allSelected) "取消全选" else "全选",
            onClick = onToggleAll,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.weight(1f))
        TopTextAction(
            label = "删除",
            onClick = onDelete,
            enabled = count > 0,
            trailing = true,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        )
        TopTextAction(
            label = "取消",
            onClick = onCancel,
            // 12dp + 6dp = 18dp；右缘仍是 0 内边距，贴住 16dp 内容线。
            modifier = Modifier.padding(start = 6.dp),
            trailing = true,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        )
    }
}

@Composable
private fun DeleteManyRow(count: Int, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = "删除 $count 个文件夹？",
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "只删除文件夹本身，里面的作品仍留在书库。",
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            Text(
                text = "取消",
                modifier = Modifier.clickable(onClick = onCancel).padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "删除",
                modifier = Modifier.clickable(onClick = onConfirm).padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
