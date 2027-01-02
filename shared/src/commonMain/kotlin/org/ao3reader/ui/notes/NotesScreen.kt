package org.ao3reader.ui.notes

import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.PlatformBackHandler
import org.ao3reader.platform.formatEpochYmd
import org.ao3reader.platform.isIosPlatform
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ao3reader.AppContainer
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.core.model.ChapterNotes
import org.ao3reader.core.model.NoteBookSummary
import org.ao3reader.core.model.NoteFilter
import org.ao3reader.core.model.NoteLine
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.WorkLanguagePolicy
import org.ao3reader.core.model.effectiveReaderBackground
import org.ao3reader.core.model.filterBy
import org.ao3reader.core.model.toLines
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppGlyph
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
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.rememberLazyFlipController
import org.ao3reader.ui.reader.RetainedReaderOverlay
import org.ao3reader.ui.reader.rememberReaderFonts
import org.ao3reader.ui.reader.toJumpAnchor

@Composable
fun NotesScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (
        workId: Long,
        chapter: Int,
        paragraph: Int?,
        offset: Int?,
        anchor: org.ao3reader.ui.reader.ReaderJumpAnchor?,
    ) -> Unit,
    onMessage: (String) -> Unit,
) {
    val vm: NotesViewModel = viewModel(factory = SimpleFactory { NotesViewModel(container.notes) })
    val state by vm.state.collectAsStateWithLifecycle()
    val books by vm.books.collectAsStateWithLifecycle()
    val chapterNotes by vm.chapterNotes.collectAsStateWithLifecycle()
    val pending by vm.pendingExport.collectAsStateWithLifecycle()
    val retainedPreview by vm.retainedPreview.collectAsStateWithLifecycle()
    val readerSettings by container.settings.readerSettings.collectAsStateWithLifecycle(
        initialValue = ReaderSettings(),
    )
    val translationSettings by container.settings.translationSettings.collectAsStateWithLifecycle(
        initialValue = TranslationSettings(),
    )
    val appearance by container.settings.appearance.collectAsStateWithLifecycle(
        initialValue = AppearanceSettings(),
    )
    var retainedLanguage by remember(retainedPreview?.workId) { mutableStateOf<String?>(null) }
    LaunchedEffect(retainedPreview?.workId) {
        retainedLanguage = retainedPreview?.let { container.library.work(it.workId)?.language }
    }
    val retainedLanguageTag = WorkLanguagePolicy.layoutTag(retainedLanguage)
    val context = LocalPlatformContext.current

    LaunchedEffect(pending) {
        if (pending != null) {
            vm.writeExport(context)
        }
    }

    LaunchedEffect(state.message) {
        val text = state.message ?: return@LaunchedEffect
        onMessage(text)
        vm.clearMessage()
    }

    val openBook = state.openBookId
    val book: NoteBookSummary? = openBook?.let { id -> books.firstOrNull { it.workId == id } }

    PlatformBackHandler {
        when {
            state.selectionMode -> vm.exitSelection()
            openBook != null -> vm.closeBook()
            else -> onBack()
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        if (openBook == null) {
            NotesHeader(
                title = "笔记",
                subtitle = if (books.isEmpty()) {
                    null
                } else {
                    "${books.size} 本 · ${books.sumOf { it.noteCount }} 条"
                },
                primary = true,
                onBack = if (isIosPlatform && !state.selectionMode) onBack else null,
                trailing = if (books.isEmpty()) {
                    null
                } else {
                    {
                        // 与书库 / 在线列表同一个图形、同一个位置：空心圆进入管理，实心圆退出。
                        IconAction(
                            kind = if (state.selectionMode) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                            tint = MaterialTheme.colorScheme.primary,
                            onClick = {
                                if (state.selectionMode) vm.exitSelection() else vm.enterSelection()
                            },
                            contentDescription = if (state.selectionMode) "完成管理" else "管理笔记",
                        )
                    }
                },
            )
            if (books.isEmpty()) {
                EmptyHint(
                    "还没有笔记。阅读时长按正文可以划线，笔记面板底部可以记一条感想。",
                    Modifier.weight(1f),
                )
            } else {
                BookList(
                    books = books,
                    selectionMode = state.selectionMode,
                    selected = state.selectedBooks,
                    onOpen = vm::openBook,
                    onToggle = vm::toggleBook,
                    onLongPress = { vm.enterSelection(it) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (state.selectionMode) {
                val allSelected = books.isNotEmpty() && state.selectedBooks.size == books.size
                SelectionBar(
                    allSelected = allSelected,
                    onToggleAll = { vm.selectAllBooks(books.map { it.workId }) },
                    allEnabled = books.isNotEmpty(),
                ) {
                    TopTextAction(
                        label = "导出",
                        onClick = { vm.exportBooks(state.selectedBooks.toList()) },
                        enabled = state.selectedBooks.isNotEmpty() && !state.exporting,
                        trailing = true,
                    )
                    TopTextAction(
                        label = "删除",
                        onClick = vm::requestDeleteBooks,
                        modifier = Modifier.padding(start = 6.dp),
                        enabled = state.selectedBooks.isNotEmpty(),
                        trailing = true,
                    )
                }
            }
        } else {
            BookNotes(
                book = book,
                notes = chapterNotes,
                filter = state.filter,
                onFilter = vm::setFilter,
                selectionMode = state.selectionMode,
                selectedNotes = state.selectedNotes,
                onToggleNote = vm::toggleNote,
                onToggleChapter = vm::toggleChapter,
                onToggleSelection = {
                    if (state.selectionMode) vm.exitSelection() else vm.enterSelection()
                },
                onBack = if (isIosPlatform && !state.selectionMode) vm::closeBook else null,
                onJump = { note, chapterIndex ->
                    val retained = note.retainedJumpIndex
                    if (retained != null) {
                        vm.openRetainedChapter(openBook, retained)
                    } else if (!note.jumpDisabled && chapterIndex < org.ao3reader.core.model.DETACHED_CHAPTER_BASE) {
                        onOpenReader(
                            openBook,
                            chapterIndex,
                            if (note.hasAnchor) note.paragraphIndex else null,
                            if (note.hasAnchor) note.startOffset else null,
                            if (note.hasAnchor) note.toJumpAnchor() else null,
                        )
                    }
                },
                onDeleteOne = vm::deleteOne,
                modifier = Modifier.weight(1f),
            )
            if (state.selectionMode) {
                val filtered = remember(chapterNotes, state.filter) { chapterNotes.filterBy(state.filter) }
                val visible = remember(filtered) { filtered.flatten().toLines().map { it.id } }
                val allSelected = visible.isNotEmpty() && visible.all { it in state.selectedNotes }
                SelectionBar(
                    allSelected = allSelected,
                    onToggleAll = { vm.selectAllNotes(visible) },
                    allEnabled = visible.isNotEmpty(),
                ) {
                    TopTextAction(
                        label = "导出",
                        onClick = { vm.exportNotes(openBook, state.selectedNotes) },
                        enabled = state.selectedNotes.isNotEmpty() && !state.exporting,
                        trailing = true,
                    )
                    TopTextAction(
                        label = "删除",
                        onClick = vm::requestDeleteNotes,
                        modifier = Modifier.padding(start = 6.dp),
                        enabled = state.selectedNotes.isNotEmpty(),
                        trailing = true,
                    )
                    TopTextAction(
                        label = "取消",
                        onClick = vm::exitSelection,
                        modifier = Modifier.padding(start = 6.dp),
                        trailing = true,
                    )
                }
            }
        }
    }

    retainedPreview?.let { chapter ->
        RetainedReaderOverlay(
            chapter = chapter,
            bodyFonts = rememberReaderFonts(readerSettings),
            settings = readerSettings.copy(background = appearance.effectiveReaderBackground(readerSettings.background)),
            translationSettings = translationSettings,
            translationEnabled = true,
            isChinese = retainedLanguageTag?.substringBefore('-') == "zh",
            documentLanguageTag = retainedLanguageTag,
            library = container.library,
            translation = container.translation,
            dictionary = container.dictionary,
            onClose = vm::closeRetainedPreview,
            onMessage = onMessage,
        )
    }

    state.deleteRequest?.let { request ->
        AppConfirmDialog(
            title = "删除笔记？",
            message = if (request.workIds.isNotEmpty()) {
                "将删除 ${request.bookCount} 本书的 ${request.noteCount} 条笔记，无法恢复。"
            } else {
                "将删除 ${request.noteCount} 条笔记，无法恢复。"
            },
            confirmLabel = "删除",
            onConfirm = vm::confirmDelete,
            onDismiss = vm::cancelDelete,
        )
    }
}

@Composable
private fun NotesHeader(
    title: String,
    subtitle: String?,
    primary: Boolean,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (isIosPlatform) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = if (subtitle == null) 10.dp else 0.dp)
                .heightIn(min = 40.dp),
        ) {
            if (onBack != null) {
                Text(
                    "‹ 返回",
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 20.dp)
                        .clickable(onClick = onBack)
                        .padding(vertical = 4.dp),
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            Text(
                title,
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 76.dp),
                style = MaterialTheme.typography.headlineMedium,
                color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailing != null) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)) {
                    trailing()
                }
            }
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = if (subtitle == null) 10.dp else 0.dp)
                .heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Text(
                    "‹ 返回",
                    Modifier
                        .clickable(onClick = onBack)
                        .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
                color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            trailing?.invoke()
        }
    }
    if (subtitle != null) {
        Text(
            subtitle,
            Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 2.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 11.5.sp,
                fontFeatureSettings = "tnum",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (isIosPlatform) TextAlign.Center else TextAlign.Start,
            maxLines = 1,
        )
    }
    HorizontalDivider(Modifier.padding(horizontal = Inset.Page), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().padding(horizontal = Inset.Page),
        contentAlignment = Alignment.Center,
    ) {
        Muted(text, maxLines = 4)
    }
}

@Composable
private fun BookList(
    books: List<NoteBookSummary>,
    selectionMode: Boolean,
    selected: Set<Long>,
    onOpen: (Long) -> Unit,
    onToggle: (Long) -> Unit,
    onLongPress: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val flip = rememberLazyFlipController(listState, signature = books.map { it.workId })
    EinkFlipFrame(flip, modifier) {
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(books.size, key = { books[it].workId }) { index ->
            val book = books[index]
            BookRow(
                book = book,
                selectionMode = selectionMode,
                selected = book.workId in selected,
                onClick = { if (selectionMode) onToggle(book.workId) else onOpen(book.workId) },
                onLongClick = { if (!selectionMode) onLongPress(book.workId) },
            )
        }
        item("tail") { Spacer(Modifier.height(12.dp)) }
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(
    book: NoteBookSummary,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interaction = remember(book.workId) { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fade = if (pressed) 0.45f else 1f
    val meta = remember(book.author, book.chapterCount, book.lastEditedAt) { metaOf(book) }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(start = Inset.Page, end = Inset.Page, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                book.title,
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.5.sp, lineHeight = 21.sp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = fade),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                meta,
                Modifier.fillMaxWidth().padding(top = 3.dp),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (selectionMode) {
            AppGlyph(
                if (selected) AppGlyphKind.CircleCheck else AppGlyphKind.Circle,
                size = 18.dp,
                tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        } else {
            Text(
                "${book.noteCount}",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun metaOf(book: NoteBookSummary): String {
    val parts = buildList {
        if (book.author.isNotBlank()) add(book.author)
        if (book.chapterCount > 0) add("${book.chapterCount} 章有笔记")
        add(formatEpochYmd(book.lastEditedAt).substring(5))
    }
    return parts.joinToString(" · ")
}

@Composable
private fun BookNotes(
    book: NoteBookSummary?,
    notes: ChapterNotes,
    filter: NoteFilter,
    onFilter: (NoteFilter) -> Unit,
    selectionMode: Boolean,
    selectedNotes: Set<Long>,
    onToggleNote: (Long) -> Unit,
    onToggleChapter: (List<Long>) -> Unit,
    onToggleSelection: () -> Unit,
    onBack: (() -> Unit)? = null,
    onJump: (ReaderNote, Int) -> Unit,
    onDeleteOne: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtered = remember(notes, filter) { notes.filterBy(filter) }
    var confirmLine by remember { mutableStateOf<NoteLine?>(null) }

    Column(modifier.fillMaxSize()) {
        NotesHeader(
            title = book?.title ?: "笔记",
            subtitle = "${notes.lineCount} 条 · ${notes.groups.size} 章有笔记",
            primary = false,
            onBack = onBack,
            trailing = {
                IconAction(
                    kind = if (selectionMode) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onToggleSelection,
                    contentDescription = if (selectionMode) "完成管理" else "管理笔记",
                )
            },
        )

        Row(
            Modifier.fillMaxWidth().padding(horizontal = Inset.Page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NoteCountFilter(
                label = "全部",
                count = notes.lineCount,
                selected = filter == NoteFilter.All,
                align = TextAlign.Start,
                modifier = Modifier.weight(1f),
                onClick = { onFilter(NoteFilter.All) },
            )
            NoteCountFilter(
                label = "划线",
                count = notes.highlightCount,
                selected = filter == NoteFilter.Highlights,
                align = TextAlign.Center,
                modifier = Modifier.weight(1f),
                onClick = { onFilter(NoteFilter.Highlights) },
            )
            NoteCountFilter(
                label = "感想",
                count = notes.thoughtCount,
                selected = filter == NoteFilter.Thoughts,
                align = TextAlign.End,
                modifier = Modifier.weight(1f),
                onClick = { onFilter(NoteFilter.Thoughts) },
            )
        }

        if (filtered.isEmpty) {
            EmptyHint(emptyText(filter), Modifier.weight(1f))
        } else {
            val bookNotes = filtered.bookNotes
            val groups = filtered.groups
            val listState = rememberLazyListState()
            val flip = rememberLazyFlipController(
                listState,
                signature = listOf(
                    book?.workId,
                    filter,
                    bookNotes.map { it.id } + groups.flatMap { group -> group.notes.map { it.id } },
                ),
            )
            EinkFlipFrame(flip, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                if (bookNotes.isNotEmpty()) {
                    val bookIds = bookNotes.toLines().map { it.id }
                    item("group-book") {
                        ChapterHeader(
                            title = "全书",
                            subtitle = "无原文锚点",
                            count = bookIds.size,
                            selectionMode = selectionMode,
                            allSelected = bookIds.all { it in selectedNotes },
                            onToggle = { onToggleChapter(bookIds) },
                        )
                    }
                    items(bookNotes.size, key = { "book-${bookNotes[it].id}" }) { index ->
                        NoteGroupItem(
                            note = bookNotes[index],
                            canJump = false,
                            selectionMode = selectionMode,
                            selected = selectedNotes,
                            onToggleSelect = onToggleNote,
                            onToggleThoughts = onToggleChapter,
                            onTapLine = { _ -> },
                            onAskDelete = { confirmLine = it },
                        )
                    }
                }
                groups.forEach { group ->
                    val lineIds = group.notes.toLines().map { it.id }
                    item("group-${group.chapterIndex}") {
                        ChapterHeader(
                            title = group.title,
                            subtitle = null,
                            count = lineIds.size,
                            selectionMode = selectionMode,
                            allSelected = lineIds.all { it in selectedNotes },
                            onToggle = { onToggleChapter(lineIds) },
                        )
                    }
                    items(group.notes.size, key = { "note-${group.notes[it].id}" }) { index ->
                        NoteGroupItem(
                            note = group.notes[index],
                            canJump = !group.notes[index].jumpDisabled &&
                                (!group.detached ||
                                    group.chapterIndex >= org.ao3reader.core.model.DETACHED_CHAPTER_BASE),
                            selectionMode = selectionMode,
                            selected = selectedNotes,
                            onToggleSelect = onToggleNote,
                            onToggleThoughts = onToggleChapter,
                            onTapLine = { line -> onJump(line.note, group.chapterIndex) },
                            onAskDelete = { confirmLine = it },
                        )
                    }
                }
                item("tail") { Spacer(Modifier.height(12.dp)) }
            }
            }
        }
    }

    confirmLine?.let { line ->
        NoteDeleteDialog(
            line = line,
            onConfirm = {
                confirmLine = null
                onDeleteOne(line.id)
            },
            onDismiss = { confirmLine = null },
        )
    }
}

private fun emptyText(filter: NoteFilter): String = when (filter) {
    NoteFilter.All -> "这本书还没有笔记。"
    NoteFilter.Highlights -> "这本书还没有划线。"
    NoteFilter.Thoughts -> "这本书还没有感想。"
}

@Composable
private fun ChapterHeader(
    title: String,
    subtitle: String?,
    count: Int,
    selectionMode: Boolean,
    allSelected: Boolean,
    onToggle: () -> Unit,
) {
    if (!selectionMode) {
        NoteGroupHeader(title, subtitle, count)
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 8.dp, end = 20.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            AppGlyph(
                if (allSelected) AppGlyphKind.CircleCheck else AppGlyphKind.Circle,
                size = 17.dp,
                tint = if (allSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "$count",
            Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.sp,
                fontFeatureSettings = "tnum",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
