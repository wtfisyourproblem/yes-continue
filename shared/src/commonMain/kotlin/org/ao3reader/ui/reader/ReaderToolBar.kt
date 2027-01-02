package org.ao3reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.data.db.ReaderBookmark
import org.ao3reader.core.model.Chapter
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.SwipeIconAction
import org.ao3reader.platform.IosBackDispatcher
import org.ao3reader.platform.PlatformBackHandler
import org.ao3reader.platform.formatEpochMediumDate
import org.ao3reader.platform.iosEdgeSwipeBack
import org.ao3reader.ui.common.SwipeRevealRow

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolButton(
    label: String,
    click: () -> Unit,
    enabled: Boolean = true,
    longClick: (() -> Unit)? = null,
    content: @Composable (Color) -> Unit,
) {
    Box(
        Modifier.size(48.dp).alpha(if (enabled) 1f else 0.38f)
            .semantics { contentDescription = label }
            .combinedClickable(
                enabled = enabled, role = Role.Button, onClick = click,
                onLongClickLabel = if (longClick == null) null else "查看书签列表",
                onLongClick = longClick,
            ),
        contentAlignment = Alignment.Center,
    ) { content(MaterialTheme.colorScheme.primary) }
}

@Composable
internal fun ReaderToolBar(
    find: ReaderFindState,
    bookmarked: Boolean,
    readable: Boolean,
    onBack: () -> Unit,
    onAudio: (() -> Unit)?,
    onSearch: () -> Unit,
    onBookmark: () -> Unit,
    onList: () -> Unit,
    onProgress: () -> Unit,
    onMatch: (Int) -> Unit,
    onExit: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (find.active) {
            val focus = remember { FocusRequester() }
            val manager = LocalFocusManager.current
            val total = find.matches?.hits?.size ?: 0
            val current = find.selected
            LaunchedEffect(Unit) { focus.requestFocus() }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                BasicTextField(
                    value = find.query, onValueChange = {
                        if (it != find.query) {
                            find.resetResults()
                            find.query = it
                        }
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }),
                    decorationBox = { field ->
                        Box {
                            if (find.query.isEmpty()) Text("搜索正文", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            field()
                        }
                    },
                )
                HorizontalDivider()
                val results = find.matches
                val hint = when {
                    find.failed -> "搜索失败，请重试"
                    results != null && results.scanned < results.total -> "已搜 ${results.scanned}/${results.total} 章"
                    results != null && total == 0 -> "未找到匹配"
                    else -> null
                }
                if (hint != null) Text(hint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            ToolButton("上一处", { manager.clearFocus(); onMatch(current - 1) }, current > 0) {
                AppGlyph(AppGlyphKind.ChevronDown, Modifier.rotate(90f), tint = it)
            }
            TextButton(
                onClick = { manager.clearFocus(); find.showList = true },
                enabled = total > 0, contentPadding = PaddingValues(horizontal = 2.dp),
                modifier = Modifier.widthIn(max = 100.dp),
            ) {
                Text(
                    if (find.query.isNotBlank() && find.matches == null && !find.failed) "搜索中" else "${current + 1} / $total",
                    maxLines = 1,
                )
            }
            ToolButton("下一处", { manager.clearFocus(); onMatch(current + 1) }, current + 1 < total) {
                AppGlyph(AppGlyphKind.ChevronDown, Modifier.rotate(-90f), tint = it)
            }
            ToolButton("关闭搜索", onExit) { AppGlyph(AppGlyphKind.Close, tint = it) }
        } else {
            ToolButton("返回", onBack) { color ->
                Canvas(Modifier.size(22.dp)) {
                    val u = size.width / 24
                    val tip = Offset(4*u, center.y)
                    drawLine(color, tip, Offset(20*u, center.y), 1.8f*u, StrokeCap.Round)
                    drawLine(color, tip, Offset(11*u, 5*u), 1.8f*u, StrokeCap.Round)
                    drawLine(color, tip, Offset(11*u, 19*u), 1.8f*u, StrokeCap.Round)
                }
            }
            if (onAudio != null) ToolButton("歌曲播放进度", onAudio) { AppGlyph(AppGlyphKind.Music, tint = it) }
            Spacer(Modifier.weight(1f))
            ToolButton("搜索正文", onSearch) { AppGlyph(AppGlyphKind.Search, tint = it) }
            ToolButton(
                if (!readable) "查看书签" else if (bookmarked) "移除书签" else "添加书签",
                if (readable) onBookmark else onList, longClick = onList,
            ) { color ->
                Canvas(Modifier.size(22.dp)) {
                    val u = size.width / 24
                    val path = Path().apply {
                        moveTo(5*u, 3*u)
                        lineTo(19*u, 3*u)
                        lineTo(19*u, 21*u)
                        lineTo(12*u, 16*u)
                        lineTo(5*u, 21*u)
                        close()
                    }
                    drawPath(path, color, style = if (bookmarked) Fill else Stroke(1.8f*u))
                }
            }
            ToolButton("阅读进度", onProgress, readable) { color ->
                Canvas(Modifier.size(22.dp)) {
                    val u = size.width / 24
                    drawLine(color, Offset(2*u, center.y), Offset(8*u, center.y), 1.8f*u)
                    drawLine(color, Offset(16*u, center.y), Offset(22*u, center.y), 1.8f*u)
                    drawCircle(color, 4*u, style = Stroke(1.8f*u))
                }
            }
        }
    }
}

@Composable
internal fun ReaderResults(find: ReaderFindState, chapters: List<Chapter>, onMatch: (Int) -> Unit) {
    val results = find.matches ?: return
    val close = { find.showList = false }
    PlatformBackHandler(enabled = true, onBack = close)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().iosEdgeSwipeBack { IosBackDispatcher.dispatchTop() }) {
            Column(Modifier.systemBarsPadding().padding(horizontal = 20.dp)) {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索结果", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.headlineMedium)
                    TextButton(onClick = close) { Text("关闭") }
                }
                Text("共 ${results.hits.size} 处 · 已搜索 ${results.scanned} / ${results.total} 章",
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(state = androidx.compose.foundation.lazy.rememberLazyListState(find.selected.coerceAtLeast(0))) {
                    itemsIndexed(results.hits) { index, match ->
                        HorizontalDivider()
                        Column(Modifier.fillMaxWidth().clickable { close(); onMatch(index) }.padding(vertical = 12.dp)) {
                            val chapter = match.point.chapter
                            Text("${index + 1}　" + (chapters.getOrNull(chapter)?.title ?: "第 ${chapter + 1} 章"),
                                color = if (index == find.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            val snippet = androidx.compose.ui.text.buildAnnotatedString {
                                append(match.excerpt)
                                val at = minOf(24, match.point.offset).coerceIn(0, match.excerpt.length)
                                val end = (at + match.length).coerceIn(at, match.excerpt.length)
                                if (end > at) {
                                    addStyle(androidx.compose.ui.text.SpanStyle(
                                        background = MaterialTheme.colorScheme.primaryContainer,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    ), at, end)
                                }
                            }
                            Text(snippet, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookmarkList(
    marks: List<ReaderBookmark>,
    actions: BookmarkActions,
    onJump: (ReaderBookmark) -> Unit,
) {
    val removed = actions.undoRemoval
    if (removed != null) {
        LaunchedEffect(removed) {
            kotlinx.coroutines.delay(5000)
            actions.undoRemoval = null
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            // 始终预留撤销提示的位置，避免提示出现时列表跳动或遮住最后一条书签。
            contentPadding = PaddingValues(top = 4.dp, bottom = 88.dp),
        ) {
            if (marks.isEmpty()) {
                item {
                    Text(
                        "还没有书签。轻点阅读页右上角的书签图标即可添加。",
                        Modifier.padding(Inset.Page),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            itemsIndexed(
                marks,
                key = { _, mark -> "${mark.workId}:${mark.chapterKey}:${mark.paragraph}:${mark.offset}" },
            ) { _, mark ->
                SwipeRevealRow(
                    enabled = true,
                    actionWidth = 64.dp,
                    actionsArrangement = Arrangement.Center,
                    actions = {
                        Box(Modifier.semantics(mergeDescendants = true) { contentDescription = "移除书签" }) {
                            SwipeIconAction(AppGlyphKind.Trash, "移除书签") {
                                actions.change(mark, add = false, inDialog = true)
                            }
                        }
                    },
                ) { dragModifier ->
                    Column(dragModifier.clickable { onJump(mark) }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 16.dp)) {
                            Text(
                                mark.chapterTitle,
                                Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                mark.excerpt,
                                Modifier.fillMaxWidth().padding(top = 6.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Justify,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formatEpochMediumDate(mark.createdAt),
                                Modifier.fillMaxWidth().padding(top = 6.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                            )
                        }
                        HorizontalDivider(
                            Modifier.padding(horizontal = Inset.Page),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
        }
        if (removed != null) {
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = Inset.Page, vertical = 8.dp),
                shape = MaterialTheme.shapes.small,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                action = {
                    TextButton(onClick = { actions.change(removed, add = true, inDialog = true) }) {
                        Text("撤销")
                    }
                },
            ) {
                Text("已移除书签", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
