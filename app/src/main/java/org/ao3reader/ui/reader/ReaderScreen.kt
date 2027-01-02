package org.ao3reader.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.ao3reader.AppContainer
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.repository.translationProfileKey
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.PageMode
import org.ao3reader.core.model.NoteExport
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.core.model.WorkLanguagePolicy
import org.ao3reader.core.model.effectiveReaderBackground
import org.ao3reader.core.model.effectiveReaderDisplayMode
import org.ao3reader.core.model.effectiveReaderTextColor
import org.ao3reader.ui.common.AdultConsentDialog
import org.ao3reader.ui.common.BottomObstructionLayer
import org.ao3reader.ui.common.ReportBottomObstruction
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.WineBanner
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.DialogText
import org.ao3reader.ui.common.NoticeDialog
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.UiNotice
import org.ao3reader.ui.online.ChallengeDialog
import org.ao3reader.ui.online.LoginDialog
import org.ao3reader.ui.theme.Ao3ReaderTheme
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.color

private const val CHALLENGE_QUIET_MS = 30_000L

private const val PROGRESS_WRITE_DEBOUNCE_MS = 400L

private class ProgressDebouncer(private val write: (chapter: Int, paragraph: Int, offset: Int) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var chapter = 0
    private var paragraph = 0
    private var offset = 0
    private var hasPending = false
    private val flushTask = Runnable { flush() }

    fun post(chapter: Int, paragraph: Int, offset: Int) {
        this.chapter = chapter
        this.paragraph = paragraph
        this.offset = offset
        hasPending = true
        handler.removeCallbacks(flushTask)
        handler.postDelayed(flushTask, PROGRESS_WRITE_DEBOUNCE_MS)
    }

    fun flush() {
        handler.removeCallbacks(flushTask)
        if (!hasPending) return
        hasPending = false
        write(chapter, paragraph, offset)
    }

    fun dispose() {
        handler.removeCallbacks(flushTask)
        hasPending = false
    }
}

@Composable
fun ReaderScreen(
    container: AppContainer,
    workId: Long,
    initialChapter: Int,
    onBack: () -> Unit,
    onNotice: (UiNotice) -> Unit,
    initialParagraph: Int = -1,
    initialOffset: Int = -1,
    initialAnchor: ReaderJumpAnchor? = null,
) {
    val vm: ReaderViewModel = viewModel(
        factory = SimpleFactory {
            ReaderViewModel(
                workId,
                container.library,
                container.online,
                container.settings,
                container.translation,
                initialChapter,
                initialParagraph,
                initialOffset,
                container.notes,
                onNotice,
                container.readingStats,
                container.chapterSlices,
                initialAnchor = initialAnchor,
                dictionary = container.dictionary,
            )
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val bodyFonts = rememberReaderFonts(state.settings)
    state.updateReview?.let { check ->
        org.ao3reader.ui.common.UpdateConfirmDialog(
            check, confirmLabel = "确认下载",
            onConfirm = { vm.reviewDownload(true) },
            onDefer = { vm.reviewDownload(false) },
            onClose = { vm.closeUpdateReview() },
        )
    }
    val sliceIndex by container.chapterSlices.observeIndex(workId)
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val translationEnabled by vm.translationEnabled.collectAsStateWithLifecycle()
    val translationPresentation by vm.translationPresentation.collectAsStateWithLifecycle()
    val translationError by vm.translationError.collectAsStateWithLifecycle()
    val sectionTranslationPending by vm.sectionTranslationPending.collectAsStateWithLifecycle()
    val sectionProgress by vm.sectionProgress.collectAsStateWithLifecycle()
    val dictionaryState by vm.dictionaryState.collectAsStateWithLifecycle()
    val selectionTranslationState by vm.selectionTranslationState.collectAsStateWithLifecycle()
    val dictionaryOpen = dictionaryState.isOpen || selectionTranslationState.isOpen
    val positionCapture = remember { ReaderPositionCapture() }
    val chrome by vm.chromeVisible.collectAsStateWithLifecycle()
    val appearance by container.settings.appearance.collectAsStateWithLifecycle(
        initialValue = AppearanceSettings(),
    )
    val readingStatsEnabled by container.settings.readingStatsEnabled
        .collectAsStateWithLifecycle(initialValue = true)
    val context = LocalContext.current
    val density = LocalDensity.current
    val systemBarTop = WindowInsets.systemBars.getTop(density)
    val systemBarBottom = WindowInsets.systemBars.getBottom(density)
    val translationFooterHeight = 14.dp * density.fontScale
    val readerBottomInset = systemBarBottom + with(density) { translationFooterHeight.roundToPx() }
    var tocOpen by remember { mutableStateOf(false) }
    var startWithBookmarks by remember { mutableStateOf(false) }
    val find = remember(vm) { ReaderFindState() }
    val toolScope = rememberCoroutineScope()
    val bookmarkActions = remember(vm) { BookmarkActions(container.readerBookmarks, toolScope, onNotice) }
    val bookmarks by remember(workId) { container.readerBookmarks.observe(workId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    fun openToc(bookmarkTab: Boolean) {
        startWithBookmarks = bookmarkTab
        bookmarkActions.undoRemoval = null
        tocOpen = true
    }
    val tocListState = rememberLazyListState()
    val tocExpanded = remember { mutableStateMapOf<Int, Boolean>() }
    val tocDidScroll = remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var notesOpen by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<NoteExport?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri != null && export != null) {
            vm.writeExport(context, uri, export) { ok ->
                onNotice(UiNotice(if (ok) "已导出 ${export.fileName}" else "导出失败"))
            }
        }
    }
    val pageInfo = remember { mutableStateOf(ReaderPageInfo()) }
    var progressOpen by remember(state.currentChapter) { mutableStateOf(false) }
    val audioContext = LocalContext.current
    val audioController = remember { ReaderAudioController(audioContext) }
    var audioProgressOpen by remember { mutableStateOf(false) }
    DisposableEffect(audioController) { onDispose { audioController.stop() } }
    val seekFraction = remember { mutableStateOf<Float?>(null) }
    val seekFlags = remember { BooleanArray(1) }
    var seeking by remember { mutableStateOf(false) }
    /** 评论面板是否打开。单独抽一个派生布尔流：直接订阅整个 comments 状态会让草稿每敲一个字 都把阅读页重组一次（与 [ReaderCommentsHost] 同一个理由）。 */
    val commentsOpen by remember(vm) {
        vm.comments.map { it.open }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val autoChapterSwitch = remember { BooleanArray(1) }
    val autoPageNoticeShown = remember { BooleanArray(1) }
    /** 页面是否处于前台（RESUMED）。自动翻页是「读者正在看」才成立的动作， 切走 / 锁屏 / 被全屏页面盖住时必须停表。 */
    val lifecycleOwner = LocalLifecycleOwner.current
    var readerResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> readerResumed = true
                Lifecycle.Event.ON_PAUSE -> { readerResumed = false; audioController.pause() }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val progressWriter = remember(vm) { ProgressDebouncer(vm::saveProgress) }
    DisposableEffect(Unit) {
        onDispose {
            progressWriter.flush()
            progressWriter.dispose()
            vm.setReadingActive(false)
        }
    }
    LaunchedEffect(state.settings.pageMode) { progressWriter.flush() }
    var loginOpen by remember { mutableStateOf(false) }

    val challenge by vm.challenge.collectAsStateWithLifecycle()
    var challengeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(challenge?.seq, state.challengeRequired) {
        if (state.challengeRequired && challenge != null && vm.manualConfirmAgoMs() >= CHALLENGE_QUIET_MS) {
            challengeOpen = true
        }
    }

    val selectionBody = state.chapters.getOrNull(state.currentChapter)?.body
    var sentence by remember(state.currentChapter, selectionBody) { mutableStateOf<ReaderSelection?>(null) }
    var activeHighlightId by remember(state.currentChapter, selectionBody) { mutableStateOf<Long?>(null) }
    var selectionToken by remember { mutableStateOf(0) }
    var notePanelId by remember { mutableStateOf<Long?>(null) }
    var notePanelCreate by remember { mutableStateOf(false) }
    var freshThoughtOpen by remember { mutableStateOf(false) }
    var freshThoughtText by remember { mutableStateOf("") }
    var freshDraftRevision by remember { mutableStateOf(-1) }
    var freshThoughtNoteId by remember { mutableStateOf<Long?>(null) }
    var confirmMixedDelete by remember { mutableStateOf<Long?>(null) }
    var selectionBusy by remember { mutableStateOf(false) }
    var selectionRevision by remember { mutableStateOf(0) }
    val latestChapter by rememberUpdatedState(state.currentChapter)
    val latestSelectionRevision by rememberUpdatedState(selectionRevision)

    DisposableEffect(state.settings.brightness) {
        val window = context.findActivity()?.window
        val previous = window?.attributes?.screenBrightness ?: -1f
        if (window != null) {
            val params = window.attributes
            params.screenBrightness = state.settings.brightness ?: -1f
            window.attributes = params
        }
        onDispose {
            if (window != null) {
                val params = window.attributes
                params.screenBrightness = previous
                window.attributes = params
            }
        }
    }

    val readerBackground = appearance.effectiveReaderBackground(state.settings.background)

    Ao3ReaderTheme(background = readerBackground) {
        val work = state.work
        val chapter = state.chapters.getOrNull(state.currentChapter)
        LaunchedEffect(state.currentChapter) {
            audioController.stop()
            audioProgressOpen = false
        }
        LaunchedEffect(audioController.error) {
            if (audioController.error && !audioProgressOpen) {
                val failed = audioController.active ?: return@LaunchedEffect
                onNotice(UiNotice("音频播放失败", "重试") {
                    if (audioController.active === failed && audioController.error) audioController.toggle(failed)
                })
            }
        }
        LaunchedEffect(audioProgressOpen, audioController.playing) {
            while (audioProgressOpen && audioController.active != null) {
                audioController.refresh()
                delay(500)
            }
        }
        val documentLanguageTag = remember(work?.language) { WorkLanguagePolicy.layoutTag(work?.language) }
        val isChinese = documentLanguageTag?.substringBefore('-') == "zh"
        val translationLanguageTag = state.translationSettings.targetLanguage.takeIf { it.isNotBlank() }

        LaunchedEffect(state.currentChapter, selectionBody) {
            confirmMixedDelete = null
            sentence = null
            activeHighlightId = null
            freshThoughtOpen = false
            selectionRevision++
        }

        LaunchedEffect(state.settings.pageMode) {
            val scroll = state.settings.pageMode == PageMode.SCROLL
            pageInfo.value = pageInfo.value.copy(scrollMode = scroll)
        }

        LaunchedEffect(state.currentChapter, state.chapterError, state.chapterLoading) {
            if (!state.chapterLoading && state.chapterError == null) {
                autoChapterSwitch[0] = false
            }
        }

        LaunchedEffect(state.currentChapter, chapter?.body?.length) {
            vm.loadImages(state.currentChapter)
        }

        // 记录排版使用的翻译配置，跳转时用来判断译文坐标是否仍可用。
        val liveProfile = translationProfileKey(state.translationSettings)
        val currentTranslationProfile = if (sentence == null) liveProfile else {
            remember(state.currentChapter, selectionBody) { liveProfile }
        }

        val paragraphs = chapter?.paragraphs.orEmpty()
        val hit = find.hit?.takeIf { it.point.chapter == state.currentChapter }
        val chapterHighlights = remember(state.notes, state.currentChapter, activeHighlightId, paragraphs, hit) {
            val out = ArrayList<HighlightSpan>(4)
            state.notes.forEach { note ->
                if (note.chapterIndex != state.currentChapter) return@forEach
                if (!note.isHighlight) return@forEach
                out += note.highlightSpans(paragraphs, note.id == activeHighlightId)
            }
            if (hit != null) out += hit.span()
            out
        }
        val activeNote = remember(state.notes, activeHighlightId) {
            if (activeHighlightId == null) null else state.notes.firstOrNull { it.id == activeHighlightId }
        }

        var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
        var chapterLinksOpen by remember { mutableStateOf(false) }

        fun openExternal(url: String) {
            pendingExternalUrl = null
            val target = org.ao3reader.core.data.online.SiteEndpoint.toTransport(url)
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                onNotice(UiNotice("没有可以打开该链接的应用"))
            } catch (_: SecurityException) {
                onNotice(UiNotice("系统拒绝了打开该链接的请求"))
            }
        }

        fun followLink(target: String, kind: LinkKind) {
            val embeddedAudio = chapter?.audios?.firstOrNull { audio -> audio.sources.any { it.url == target } }
            if (embeddedAudio != null) {
                audioController.toggle(embeddedAudio)
                return
            }
            if (audioProgressOpen) {
                audioProgressOpen = false
                return
            }
            if (progressOpen) {
                seekFraction.value = null
                progressOpen = false
                return
            }
            when (val plan = ReaderLinks.plan(target, kind, state.chapters, work?.remoteId)) {
                is LinkOpen.InBook -> {
                    progressWriter.flush()
                    vm.setChapter(plan.chapterIndex)
                    if (plan.fragment != null) {
                        onNotice(UiNotice("已跳到第 ${plan.chapterIndex + 1} 章；章节内锚点暂不支持精确定位"))
                    }
                }
                is LinkOpen.External -> pendingExternalUrl = plan.url
                is LinkOpen.Unavailable -> onNotice(UiNotice(plan.reason))
            }
        }

        val selectionLinkEntries = remember(sentence, chapter) {
            val active = sentence ?: return@remember emptyList<ChapterLinkEntry>()
            val texts = chapter?.paragraphs.orEmpty()
            val formatting = chapter?.formatting.orEmpty()
            val out = ArrayList<ChapterLinkEntry>(4)
            active.segments.distinctBy { it.paragraphIndex }.forEach { segment ->
                val text = texts.getOrNull(segment.paragraphIndex) ?: return@forEach
                formatting.getOrNull(segment.paragraphIndex)?.links.orEmpty().forEach { link ->
                    val from = link.start.coerceIn(0, text.length)
                    val to = link.end.coerceIn(from, text.length)
                    if (to > from) {
                        out += ChapterLinkEntry(segment.paragraphIndex, text.substring(from, to), link.target, link.kind)
                    }
                }
            }
            out.distinctBy { it.paragraphIndex to it.snippet to it.target }
        }

        fun clearSelection() {
            confirmMixedDelete = null
            freshThoughtText = ""
            freshDraftRevision = -1
            freshThoughtNoteId = null
            selectionRevision++
            freshThoughtOpen = false
            vm.dismissDictionary()
            vm.dismissSelectionTranslation()
            sentence = null
            activeHighlightId = null
            selectionToken++
        }

        fun finishSelection(result: Result<Unit>, token: Int, chapterIndex: Int) {
            selectionBusy = false
            if (result.isSuccess) {
                if (token == latestSelectionRevision && chapterIndex == latestChapter) {
                    freshThoughtOpen = false
                    clearSelection()
                }
            } else onNotice(UiNotice("操作失败，请重试"))
        }
        fun selectionAction(action: SelectionAction) {
            if (selectionBusy) return
            val token = selectionRevision
            val chapterIndex = state.currentChapter
            when (action) {
                SelectionAction.HIGHLIGHT -> sentence?.let { anchor ->
                    selectionBusy = true
                    vm.saveSelection(anchor) { finishSelection(it, token, chapterIndex) }
                }
                SelectionAction.THOUGHT -> {
                    val note = activeNote
                    if (note != null && note.hasThought) {
                        freshThoughtOpen = false
                        notePanelCreate = false
                        notePanelId = note.id
                    } else {
                        val noteId = note?.id
                        if (noteId != null || sentence != null) {
                            if (freshDraftRevision != selectionRevision) freshThoughtText = ""
                            freshDraftRevision = selectionRevision
                            freshThoughtNoteId = noteId
                            freshThoughtOpen = true
                        }
                    }
                }
                SelectionAction.COPY -> {
                    val quote = activeNote?.displayQuote ?: sentence?.quote
                    if (!quote.isNullOrBlank()) {
                        runCatching {
                            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                ?: error("Clipboard unavailable")
                            manager.setPrimaryClip(ClipData.newPlainText("划线", quote))
                        }.onSuccess { clearSelection() }
                            .onFailure { onNotice(UiNotice("复制失败，请重试")) }
                    }
                }
                SelectionAction.DELETE -> activeHighlightId?.let { id ->
                    if (activeNote?.isMixedHighlight == true &&
                        (!translationEnabled || !activeNote.allTranslationsVisible(translationPresentation))
                    ) {
                        confirmMixedDelete = id
                    } else {
                        selectionBusy = true
                        vm.deleteSelectionHighlight(id) { finishSelection(it, token, chapterIndex) }
                    }
                }
                SelectionAction.QUERY -> Unit
            }
        }
        BackHandler(enabled = sentence != null || activeHighlightId != null) {
            clearSelection()
        }
        confirmMixedDelete?.takeIf { it == activeHighlightId }?.let { id ->
            AppConfirmDialog(
                title = "删除整条划线？",
                message = "原文、译文和这条划线下的感想都会删除。",
                confirmLabel = "删除",
                onConfirm = {
                    confirmMixedDelete = null
                    selectionBusy = true
                    val token = selectionRevision
                    val chapterIndex = state.currentChapter
                    vm.deleteSelectionHighlight(id) { finishSelection(it, token, chapterIndex) }
                },
                onDismiss = { confirmMixedDelete = null },
            )
        }
        ReaderDictionarySheet(
            state = dictionaryState,
            onRetry = vm::retryDictionary,
            onDismiss = { vm.dismissDictionary() },
        )
        ReaderSelectionTranslationSheet(
            state = selectionTranslationState,
            onRetry = vm::retrySelectionTranslation,
            onDismiss = { vm.dismissSelectionTranslation() },
        )
        if (freshThoughtOpen && (sentence != null || freshThoughtNoteId != null)) {
            val panelNote = freshThoughtNoteId?.let { id -> state.notes.firstOrNull { it.id == id } }
            val panelQuote = panelNote?.displayQuote ?: sentence?.quote.orEmpty()
            FreshThoughtPanel(
                quote = panelQuote, value = freshThoughtText,
                onValueChange = { freshThoughtText = it }, busy = selectionBusy,
                onDismiss = { clearSelection() },
                onSave = {
                    val noteId = freshThoughtNoteId
                    if (noteId != null) {
                        vm.addThought(noteId, freshThoughtText.trim())
                        clearSelection()
                    } else {
                        sentence?.let { anchor ->
                            selectionBusy = true
                            val token = selectionRevision
                            val chapterIndex = state.currentChapter
                            vm.saveSelection(anchor, freshThoughtText.trim()) { finishSelection(it, token, chapterIndex) }
                        }
                    }
                },
            )
        }

        // 两种阅读方式共用的位置记忆：[章号, 段落, 段内偏移, 当时的跳转令牌]。
        val positionMemory = remember { IntArray(4) { Int.MIN_VALUE } }
        val pendingNavigation = state.pendingNavigation?.takeIf { it.chapterIndex == state.currentChapter }
            ?.withNoteExcerpt(state.notes)
        val memoryHit = pendingNavigation == null &&
            positionMemory[0] == state.currentChapter &&
            positionMemory[3] == state.jumpToken
        val livePresentation = translationPresentation?.takeIf {
            translationEnabled && it.chapterIndex == state.currentChapter
        }
        val pinnedPresentation = remember(state.currentChapter, selectionBody, sentence != null) {
            if (sentence != null) livePresentation else null
        }
        val presentation = if (sentence != null) pinnedPresentation else livePresentation
        val translationSnapshot = presentation?.translations
        val jumpAnchor = (pendingNavigation?.destination as? ReaderDestination.SourcePosition)?.anchor
        val needsTranslation = jumpAnchor?.layer == HighlightAnchorLayer.TRANSLATION ||
            (jumpAnchor?.translatedPiece != null &&
                state.translationSettings.effectiveReaderDisplayMode() == TranslationDisplayMode.REPLACE)
        val awaitingTranslationJump = needsTranslation && translationEnabled &&
            translationError == null && translationSnapshot == null
        val viewNavigation = if (awaitingTranslationJump) null else pendingNavigation
        val autoPageTranslation = autoPageTranslationState(
            translationEnabled = translationEnabled,
            translationFailed = translationError != null,
            sectionPending = sectionTranslationPending,
            hasCommittedTranslation = translationSnapshot != null,
            layoutReady = presentation?.ready == true,
        )
        val autoPagePaused = chrome || state.retainedReader != null || state.finishNotice != null || settingsOpen || tocOpen || notesOpen || commentsOpen ||
            loginOpen || challengeOpen || state.adultConsentUrl != null ||
            progressOpen || seeking ||
            sentence != null || activeHighlightId != null || freshThoughtOpen ||
            notePanelId != null || dictionaryOpen ||
            state.chapterLoading || state.chapterError != null ||
            (autoPageTranslation != AutoPageTranslationState.DISABLED &&
                autoPageTranslation != AutoPageTranslationState.READY) ||
            !readerResumed
        val effectiveAutoPageEnabled = state.settings.autoPageEnabled &&
            state.settings.pageMode == PageMode.PAGED && !autoPagePaused
        LaunchedEffect(
            effectiveAutoPageEnabled,
            state.settings.autoPageEnabled,
            state.settings.autoPageIntervalSeconds,
        ) {
            if (!state.settings.autoPageEnabled) {
                autoPageNoticeShown[0] = false
                return@LaunchedEffect
            }
            if (effectiveAutoPageEnabled && !autoPageNoticeShown[0]) {
                autoPageNoticeShown[0] = true
                onNotice(UiNotice("自动翻页已开启 · ${state.settings.autoPageIntervalSeconds} 秒/页"))
            }
        }
        val translationStatus = when {
            presentation == null -> null
            sectionTranslationPending -> "本节翻译中…"
            presentation.available == null -> "翻译中，请稍等"
            translationSnapshot == null -> "翻译中，请稍等"
            presentation.displayMode != state.translationSettings.effectiveReaderDisplayMode() -> "译文已就绪"
            !presentation.ready -> "排版中，请稍等"
            else -> null
        }
        val progressLabel = sectionProgress?.takeIf { it.chapterIndex == state.currentChapter }
            ?.let { "${it.ready}/${it.total} 节" }
        val footerTranslation = when {
            !translationEnabled -> "翻译未开启"
            sectionTranslationPending -> progressLabel?.let { "本节翻译中 $it" } ?: "本节翻译中…"
            translationStatus != null -> progressLabel?.let { "$translationStatus · $it" } ?: translationStatus
            else -> progressLabel?.let { "翻译 $it" } ?: "翻译中…"
        }
        val anchorParagraph = if (memoryHit) positionMemory[1] else state.startParagraph
        val anchorOffset = if (memoryHit) positionMemory[2] else state.startOffset
        val openingAnchor = if (viewNavigation == null) {
            vm.readerContentAnchor(chapter?.index ?: state.currentChapter, anchorParagraph, anchorOffset)
        } else {
            null
        }
        val modeRestoreDestination = if (memoryHit) {
            ReaderDestination.SourcePosition(positionMemory[1], positionMemory[2])
        } else {
            ReaderDestination.SourcePosition(state.startParagraph, state.startOffset)
        }
        val initialDestination = viewNavigation?.destination ?: modeRestoreDestination
        val commentsEntryAvailable = vm.commentsAvailable()
        val onTranslationLayoutFinished: (Boolean) -> Unit = { success ->
            presentation?.let { vm.onTranslationLayoutFinished(it.token, it.chapterIndex, success) }
        }
        val currentPoint = remember(state.currentChapter, state.jumpToken) {
            mutableStateOf(ReaderSavedPosition(state.currentChapter, anchorParagraph, anchorOffset))
        }
        fun rememberPosition(paragraph: Int, offset: Int) {
            currentPoint.value = ReaderSavedPosition(state.currentChapter, paragraph, offset)
            positionMemory[0] = state.currentChapter
            positionMemory[1] = paragraph
            positionMemory[2] = offset
            positionMemory[3] = state.jumpToken
        }

        fun jumpTo(point: ReaderSavedPosition) {
            progressWriter.flush()
            vm.setChapter(point.chapter, ReaderDestination.SourcePosition(point.paragraph, point.offset))
        }
        fun showMatch(index: Int) {
            val match = find.matches?.hits?.getOrNull(index) ?: return
            find.selected = index
            progressWriter.flush()
            vm.openAt(match.point.chapter, match.point.paragraph, match.point.offset)
        }
        fun exitFind() {
            val origin = find.origin
            find.origin = null
            find.resetResults()
            if (origin != null && origin != currentPoint.value) {
                onNotice(UiNotice("已退出搜索", "返回原处") { jumpTo(origin) })
            }
        }
        BackHandler(enabled = find.active && sentence == null && activeHighlightId == null) { exitFind() }
        LaunchedEffect(find.active, find.query, state.readingVersion, state.chapters.size) {
            find.resetResults()
            if (!find.active || find.query.isBlank()) return@LaunchedEffect
            val query = find.query.trim()
            delay(250)
            try {
                val results = vm.searchCachedText(query)
                if (find.active && query == find.query.trim()) {
                    find.matches = results
                    showMatch(0)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                find.failed = true
            }
        }
        if (find.showList) ReaderResults(find, state.chapters, ::showMatch)

        val hasReadableBody = chapter != null && chapter.body.isNotBlank()
        val targetChapter = state.currentChapter
        val placeholderActive = chapter != null && !hasReadableBody
        var placeholderChrome by remember(placeholderActive) { mutableStateOf(true) }

        val readingActive = readingStatsEnabled && readerResumed && hasReadableBody &&
            state.retainedReader == null && !state.chapterLoading && state.chapterError == null
        LaunchedEffect(readingActive) { vm.setReadingActive(readingActive) }
        LaunchedEffect(readingActive) {
            if (!readingActive) return@LaunchedEffect
            while (true) {
                delay(30_000)
                vm.checkpointReading()
            }
        }

        Box(
            Modifier.fillMaxSize().background(readerBackground.color()),
        ) {
            if (state.loading || state.error != null || chapter == null) {
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    TextButton(onClick = onBack) { Text("返回") }
                    Box(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                        contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Muted(
                                if (state.loading) "正在打开作品…" else state.error ?: "没有可阅读的章节。",
                                maxLines = Int.MAX_VALUE,
                            )
                            if (!state.loading && state.error != null && state.openRetryable) {
                                TextButton(onClick = vm::retryOpen) { Text("重试") }
                            }
                        }
                    }
                }
                return@Box
            }
            when {
                hasReadableBody -> when (state.settings.pageMode) {
                    PageMode.PAGED -> PagedReader(
                        chapter = chapter,
                        settings = state.settings.copy(background = readerBackground),
                        bodyFonts = bodyFonts,
                        isChinese = isChinese,
                        translations = translationSnapshot.orEmpty(),
                        translationEnabled = translationSnapshot != null,
                        modifier = Modifier,
                        positionCapture = positionCapture,
                        onLayoutFinished = onTranslationLayoutFinished,
                        onDestinationApplied = vm::consumeNavigation,
                        translationColor = state.translationSettings.effectiveReaderTextColor(),
                        translationDisplay = presentation?.displayMode ?: state.translationSettings.effectiveReaderDisplayMode(),
                        translationLayoutNowToken = presentation?.layoutNowToken ?: 0L,
                        translationProfile = currentTranslationProfile,
                        documentLanguageTag = documentLanguageTag,
                        translationLanguageTag = translationLanguageTag,
                        initialContentAnchor = openingAnchor,
                        navigationRequest = viewNavigation,
                        initialDestination = initialDestination,
                        topInsetPx = systemBarTop,
                        bottomInsetPx = readerBottomInset,
                        highlights = chapterHighlights,
                        images = state.images,
                        imageVersion = state.imageVersion,
                        selectionToken = selectionToken,
                        initialSelection = sentence,
                        selectionActionsVisible = !freshThoughtOpen && notePanelId == null && !dictionaryOpen,
                        volumePageEnabled = !chrome && !dictionaryOpen && state.retainedReader == null &&
                            !audioController.playing && !audioController.loading,
                        jumpToken = state.jumpToken,
                        chromeVisible = chrome,
                        pageTurnEffect = state.settings.pageTurnEffect,
                        autoPageEnabled = effectiveAutoPageEnabled,
                        autoPageIntervalSeconds = state.settings.autoPageIntervalSeconds,
                        onAutoChapterEdge = { forward ->
                            if (!autoChapterSwitch[0]) {
                                val target = if (forward) {
                                    state.currentChapter + 1
                                } else {
                                    state.currentChapter - 1
                                }
                                if (target in state.chapters.indices) {
                                    autoChapterSwitch[0] = true
                                    progressWriter.flush()
                                    if (forward) {
                                        vm.setChapter(target)
                                    } else {
                                        vm.setChapter(target, ReaderDestination.ChapterEnd)
                                    }
                                }
                            }
                        },
                        onPageChanged = { paragraph, offset ->
                            // 翻页 = 读者还在看：重置 5 分钟闲置计时。
                            vm.noteReadingActivity()
                            if (!seekFlags[0]) {
                                rememberPosition(paragraph, offset)
                                progressWriter.post(state.currentChapter, paragraph, offset)
                            }
                            pageInfo.value = pageInfo.value.copy(
                                fraction = vm.fractionAt(state.currentChapter, paragraph, offset),
                            )
                        },
                        onPageInfo = { chapterIndex, page, count, sliceIndex, sliceCount ->
                            pageInfo.value = pageInfo.value.copy(
                                chapter = chapterIndex,
                                page = page,
                                pageCount = count,
                                scrollMode = false,
                                sliceIndex = sliceIndex,
                                sliceCount = sliceCount,
                            )
                            if (sliceIndex == sliceCount - 1 && pageAtTail(page, count)) {
                                vm.onChapterTailVisible(chapterIndex, allowCatchUp = !effectiveAutoPageEnabled)
                            }
                        },
                        onNeedTranslations = vm::onTranslationScope,
                        onTap = {
                            when {
                                audioProgressOpen -> audioProgressOpen = false
                                progressOpen -> {
                                    seekFraction.value = null
                                    progressOpen = false
                                }
                                activeHighlightId != null || sentence != null -> clearSelection()
                                find.active -> Unit
                                else -> vm.toggleChrome()
                            }
                        },
                        onPreviousChapter = {
                            if (state.currentChapter > 0) {
                                progressWriter.flush()
                                vm.setChapter(state.currentChapter - 1, ReaderDestination.ChapterEnd)
                            }
                        },
                        onNextChapter = {
                            if (state.currentChapter + 1 < state.chapters.size) {
                                progressWriter.flush()
                                vm.setChapter(state.currentChapter + 1)
                            } else {
                                progressWriter.flush()
                                vm.onReachedBookEnd()
                            }
                        },
                        onSelectionChanged = { selection ->
                            selectionRevision++
                            sentence = selection
                            activeHighlightId = vm.existingHighlightFor(selection)
                            progressOpen = false
                            seekFraction.value = null
                            vm.setChromeVisible(false)
                        },
                        onHighlightTapped = { id ->
                            selectionRevision++
                            sentence = null
                            activeHighlightId = id
                            progressOpen = false
                            seekFraction.value = null
                            vm.setChromeVisible(false)
                        },
                        onHighlightLongPressed = { id ->
                            selectionRevision++
                            sentence = null
                            activeHighlightId = id
                            vm.setChromeVisible(false)
                        },
                        onSelectionCleared = { clearSelection() },
                        onSelectionAction = ::selectionAction,
                        onSelectionLookup = vm::lookupSelection,
                        onLinkTapped = ::followLink,
                    )

                    PageMode.SCROLL -> ScrollingReader(
                        chapter = chapter,
                        settings = state.settings.copy(background = readerBackground),
                        bodyFonts = bodyFonts,
                        isChinese = isChinese,
                        translations = translationSnapshot.orEmpty(),
                        translationEnabled = translationSnapshot != null,
                        modifier = Modifier,
                        positionCapture = positionCapture,
                        onLayoutFinished = onTranslationLayoutFinished,
                        onDestinationApplied = vm::consumeNavigation,
                        translationColor = state.translationSettings.effectiveReaderTextColor(),
                        translationDisplay = presentation?.displayMode ?: state.translationSettings.effectiveReaderDisplayMode(),
                        translationProfile = currentTranslationProfile,
                        documentLanguageTag = documentLanguageTag,
                        translationLanguageTag = translationLanguageTag,
                        initialContentAnchor = openingAnchor,
                        navigationRequest = viewNavigation,
                        initialDestination = initialDestination,
                        topInsetPx = systemBarTop,
                        bottomInsetPx = readerBottomInset,
                        highlights = chapterHighlights,
                        images = state.images,
                        imageVersion = state.imageVersion,
                        selectionToken = selectionToken,
                        initialSelection = sentence,
                        selectionActionsVisible = !freshThoughtOpen && notePanelId == null && !dictionaryOpen,
                        volumePageEnabled = !chrome && !dictionaryOpen && state.retainedReader == null &&
                            !audioController.playing && !audioController.loading,
                        jumpToken = state.jumpToken,
                        onPositionChanged = { paragraph, offset ->
                            vm.noteReadingActivity()
                            rememberPosition(paragraph, offset)
                            vm.saveProgress(state.currentChapter, paragraph, offset)
                            pageInfo.value = pageInfo.value.copy(
                                page = 0,
                                pageCount = 0,
                                chapter = state.currentChapter,
                                fraction = vm.fractionAt(state.currentChapter, paragraph, offset),
                                scrollMode = true,
                            )
                        },
                        onTailVisible = { chapterIndex, atTail ->
                            if (atTail) vm.onChapterTailVisible(chapterIndex)
                        },
                        onSliceInfo = { sliceIndex, sliceCount ->
                            pageInfo.value = pageInfo.value.copy(sliceIndex = sliceIndex, sliceCount = sliceCount)
                        },
                        onNeedTranslations = vm::onTranslationScope,
                        onTap = {
                            when {
                                audioProgressOpen -> audioProgressOpen = false
                                progressOpen -> {
                                    seekFraction.value = null
                                    progressOpen = false
                                }
                                activeHighlightId != null || sentence != null -> clearSelection()
                                find.active -> Unit
                                else -> vm.toggleChrome()
                            }
                        },
                        onPreviousChapter = {
                            if (state.currentChapter > 0) {
                                progressWriter.flush()
                                vm.setChapter(state.currentChapter - 1, ReaderDestination.ChapterEnd)
                            }
                        },
                        onNextChapter = {
                            if (state.currentChapter + 1 < state.chapters.size) {
                                progressWriter.flush()
                                vm.setChapter(state.currentChapter + 1)
                            } else {
                                progressWriter.flush()
                                vm.onReachedBookEnd()
                            }
                        },
                        onSelectionChanged = { selection ->
                            selectionRevision++
                            sentence = selection
                            activeHighlightId = vm.existingHighlightFor(selection)
                            progressOpen = false
                            seekFraction.value = null
                            vm.setChromeVisible(false)
                        },
                        onHighlightTapped = { id ->
                            selectionRevision++
                            sentence = null
                            activeHighlightId = id
                            progressOpen = false
                            seekFraction.value = null
                            vm.setChromeVisible(false)
                        },
                        onHighlightLongPressed = { id ->
                            selectionRevision++
                            sentence = null
                            activeHighlightId = id
                            vm.setChromeVisible(false)
                        },
                        onSelectionCleared = { clearSelection() },
                        onSelectionAction = ::selectionAction,
                        onSelectionLookup = vm::lookupSelection,
                        onLinkTapped = ::followLink,
                    )
                }
                else -> ReaderChapterPlaceholder(
                    chapterNumber = targetChapter + 1,
                    loading = state.chapterLoading,
                    errorTitle = state.chapterErrorTitle,
                    errorDetail = state.chapterError,
                    retryable = state.chapterErrorRetryable,
                    primaryAction = when {
                        state.loginRequired -> {
                            { ReaderChapterGateAction("登录 AO3") { loginOpen = true } }
                        }
                        state.challengeRequired -> {
                            { ReaderChapterGateAction("继续验证") { challengeOpen = true } }
                        }
                        else -> null
                    },
                    onRetry = vm::retryChapter,
                    onPrevious = if (targetChapter > 0) {
                        {
                            progressWriter.flush()
                            vm.setChapter(targetChapter - 1, ReaderDestination.ChapterEnd)
                        }
                    } else {
                        null
                    },
                    onNext = if (targetChapter + 1 < state.chapters.size) {
                        {
                            progressWriter.flush()
                            vm.setChapter(targetChapter + 1)
                        }
                    } else {
                        null
                    },
                    onToggleChrome = {
                        if (progressOpen) {
                            seekFraction.value = null
                            progressOpen = false
                        } else {
                            placeholderChrome = !placeholderChrome
                        }
                    },
                    footerHeight = if (placeholderChrome) 56.dp else translationFooterHeight,
                )
            }
            val barsVisible = (find.active || if (placeholderActive) placeholderChrome else chrome) &&
                sentence == null && activeHighlightId == null
            var failureDismissed by remember(translationError, state.currentChapter) { mutableStateOf(false) }
            ReaderChrome(
                visible = barsVisible,
                translationFailed = translationError != null,
                currentChapter = state.currentChapter,
                toolbar = {
                    val point = currentPoint.value
                    val existing = bookmarks.firstOrNull {
                        it.chapterKey == chapter.bookmarkKey && it.paragraph == point.paragraph && it.offset == point.offset
                    }
                    ReaderToolBar(
                        find = find, bookmarked = existing != null, readable = hasReadableBody,
                        onBack = onBack,
                        onAudio = if (hasReadableBody && chapter.audios.isNotEmpty() && audioController.active != null) ({
                            progressOpen = false
                            seekFraction.value = null
                            audioProgressOpen = !audioProgressOpen
                        }) else null,
                        onSearch = {
                            progressOpen = false
                            audioProgressOpen = false
                            seekFraction.value = null
                            find.origin = point
                        },
                        onBookmark = {
                            val mark = existing ?: chapter.bookmarkAt(point)
                            if (mark != null) bookmarkActions.change(mark, add = existing == null)
                            else onNotice(UiNotice("当前位置没有可标记的正文。"))
                        },
                        onList = { openToc(true) },
                        onProgress = {
                            if (progressOpen) seekFraction.value = null
                            progressOpen = !progressOpen
                            audioProgressOpen = false
                        },
                        onMatch = ::showMatch,
                        onExit = ::exitFind,
                    )
                },
                translationEnabled = translationEnabled,
                backgroundColor = readerBackground.color(),
                mode = ReaderBarMode.Normal,
                pageState = pageInfo,
                progressOpen = progressOpen,
                audioController = audioController,
                audioProgressOpen = audioProgressOpen && hasReadableBody,
                onSeekAudio = audioController::seek,
                onToggleAudioPlayback = { audioController.active?.let(audioController::toggle) },
                seekFraction = seekFraction,
                onSeekDrag = { fraction ->
                    seekFraction.value = fraction
                    seeking = true
                    if (state.settings.pageMode == PageMode.PAGED) {
                        seekFlags[0] = true
                        vm.setTranslationSeekPreview(true)
                        vm.seekTo(fraction, commit = false)
                    }
                },
                onSeekEnd = { fraction ->
                    seekFlags[0] = false
                    seeking = false
                    vm.setTranslationSeekPreview(false)
                    seekFraction.value = null
                    progressOpen = false
                    if (fraction != null) vm.seekTo(fraction)
                },
                chapterTitleAt = { fraction ->
                    val index = vm.chapterAtFraction(fraction)
                    state.chapters.getOrNull(index)?.title?.takeIf { it.isNotBlank() }
                        ?: "第 ${index + 1} 章"
                },
                currentChapterTitle = chapter.title,
                onToggleTranslation = {
                    clearSelection()
                    if (translationError != null) {
                        failureDismissed = false
                    } else {
                        vm.toggleTranslation(positionCapture.read?.invoke())
                    }
                },
                onToc = {
                    if (find.active) exitFind()
                    openToc(false)
                },
                onNotes = { notesOpen = true },
                onComments = if (commentsEntryAvailable) {
                    { vm.openComments() }
                } else {
                    null
                },
                onSettings = { settingsOpen = true },
                onHighlight = { selectionAction(SelectionAction.HIGHLIGHT) },
                onSentenceNote = { selectionAction(SelectionAction.THOUGHT) },
                onCopySelection = { selectionAction(SelectionAction.COPY) },
                onDeleteHighlight = { selectionAction(SelectionAction.DELETE) },
                onCancelSelection = { clearSelection() },
                onShowLinks = if (selectionLinkEntries.isEmpty()) null else ({ chapterLinksOpen = true }),
            )
            if (translationError != null && !failureDismissed && hasReadableBody &&
                sentence == null && activeHighlightId == null
            ) {
                val bottom = if (barsVisible) ReaderBottomBarHeight else translationFooterHeight
                var bannerHeight by remember { mutableIntStateOf(0) }
                ReportBottomObstruction(BottomObstructionLayer.PAGE_FOOTER,
                    bannerHeight + with(density) { (bottom + 8.dp).roundToPx() })
                TranslationFailureBanner(
                    partial = translationEnabled,
                    paused = state.settings.autoPageEnabled && state.settings.pageMode == PageMode.PAGED,
                    onClose = { failureDismissed = true },
                    onContinue = vm::continueInOriginal,
                    onRetry = vm::retryTranslation,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                        .padding(horizontal = 12.dp).padding(bottom = bottom + 8.dp)
                        .onSizeChanged { bannerHeight = it.height },
                )
            }
            if (!chrome && !placeholderActive && state.chapterError == null) {
                // 空标题回退到章号，与目录面板、进度浮层的取名规则一致。
                val footerChapterTitle = chapter.title.takeIf { it.isNotBlank() }
                    ?: "第 ${state.currentChapter + 1} 章"
                Row(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                        .fillMaxWidth().height(translationFooterHeight)
                        .padding(horizontal = Inset.Page),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = footerChapterTitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = footerTranslation,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

        }

        val consentUrl = state.adultConsentUrl
        if (consentUrl != null) {
            AdultConsentDialog(
                url = consentUrl,
                onConfirmed = vm::confirmAdultConsent,
                onDismiss = vm::dismissAdultConsent,
            )
        }
        challenge?.let { active ->
            if (challengeOpen) {
                ChallengeDialog(
                    challenge = active,
                    onVerified = {
                        challengeOpen = false
                        vm.confirmChapterChallenge()
                    },
                    onCancel = {
                        challengeOpen = false
                        vm.dismissChapterChallenge()
                    },
                )
            }
        }
        if (loginOpen) {
            LoginDialog(
                onDismiss = { loginOpen = false },
                onLoggedIn = { name, session ->
                    loginOpen = false
                    vm.onLoggedIn(name, session)
                },
                onMessage = {},
            )
        }
        val tocSliceCounts = remember(sliceIndex, state.chapters) {
            state.chapters.associate { chapter ->
                chapter.index to (
                    sliceIndex[chapter.index]?.sliceCount
                        ?: ChapterSliceIndexCache.indexOf(chapter).sliceCount
                    )
            }
        }
        val tocRows = remember(state.chapters) {
            state.chapters.mapIndexed { index, chapter -> TocRow.Normal(index, chapter) }
        }
        val changes = if (tocOpen && state.readingVersion != null) {
            remember(vm, state.readingVersion) { vm.chapterChanges(requireNotNull(state.readingVersion)) }
                .collectAsStateWithLifecycle(initialValue = emptyMap()).value
        } else emptyMap()
        val chapterOrder = remember(state.chapters, tocOpen) {
            if (tocOpen) state.chapters.associate { it.bookmarkKey to it.index } else emptyMap()
        }
        if (tocOpen) TocDialog(
            marks = remember(bookmarks, chapterOrder) {
                bookmarks.sortedBy { chapterOrder[it.chapterKey] ?: Int.MAX_VALUE }
            },
            actions = bookmarkActions,
            startWithBookmarks = startWithBookmarks,
            onBookmark = { mark ->
                val index = chapterOrder[mark.chapterKey]
                val target = index?.let { state.chapters.getOrNull(it) }
                if (target == null || (target.body.isNotBlank() &&
                    target.paragraphs.getOrNull(mark.paragraph)?.startsWith(mark.excerpt, mark.offset) != true)
                ) {
                    tocOpen = false
                    onNotice(UiNotice("章节已变化，无法定位原书签。"))
                } else {
                    val origin = currentPoint.value
                    tocOpen = false
                    jumpTo(ReaderSavedPosition(index, mark.paragraph, mark.offset))
                    onNotice(UiNotice("已定位至第 ${index + 1} 章", "返回原处") { jumpTo(origin) })
                }
            },
            changes = changes,
            rows = tocRows,
            currentRow = state.currentChapter,
            listState = tocListState,
            expanded = tocExpanded,
            scrollAnchor = tocDidScroll,
            onDismiss = { tocOpen = false },
            onSelect = { index ->
                progressWriter.flush()
                vm.setChapter(index)
                tocOpen = false
            },
            onSelectRetained = { detachedIndex ->
                progressWriter.flush()
                tocOpen = false
                vm.openRetainedFromToc(detachedIndex)
            },
            currentSlice = pageInfo.value.sliceIndex,
            sliceCounts = tocSliceCounts,
            onSelectSlice = { index, slice ->
                val target = state.chapters.getOrNull(index)
                if (target != null) {
                    val stored = sliceIndex[index]
                    val start = stored?.starts?.getOrNull(slice)
                        ?: ChapterSliceIndexCache.indexOf(target).sliceStartPosition(slice)
                    // 第一片入口含标题 / 摘要 / 章前注，仍是章首；其余片按原文坐标进片首。
                    val destination = if (slice == 0) ReaderDestination.ChapterStart
                    else ReaderDestination.SourcePosition(start.first, start.second)
                    progressWriter.flush()
                    vm.setChapter(index, destination)
                }
                tocOpen = false
            },
        )
        if (settingsOpen) {
            ReaderSettingsSheet(
                settings = state.settings.copy(background = readerBackground),
                onChange = vm::updateReaderSettings,
                onDismiss = { settingsOpen = false },
                eink = EinkDeviceRegistry.isEink(),
                translationSettings = state.translationSettings,
                onTranslationChange = vm::updateTranslationSettings,
                syncReaderBackground = appearance.syncReaderBackground,
            )
        }
        when (val notice = state.finishNotice) {
            null -> Unit
            FinishNotice.CaughtUp -> NoticeDialog(
                title = "已追平",
                message = "已追到最新一章，等作者更新。",
                onDismiss = vm::dismissFinishNotice,
            )
            is FinishNotice.LocalEnd -> NoticeDialog(
                title = "已读到本地末尾",
                message = if (notice.pendingContent) "还有更新未应用，可在作品详情中查看。"
                    else "作品可能有更新，可在作品详情中核对。",
                onDismiss = vm::dismissFinishNotice,
            )
            is FinishNotice.Finished -> NoticeDialog(
                title = "读完了",
                message = "这是你读完的第 ${notice.ordinal} 本。",
                onDismiss = vm::dismissFinishNotice,
            )
            is FinishNotice.Problem -> NoticeDialog(
                title = "暂时无法确认阅读进度",
                message = notice.message,
                onDismiss = vm::dismissFinishNotice,
            )
            FinishNotice.Reload -> AppConfirmDialog(
                title = "正文已更新",
                message = "当前阅读的内容与书库版本不同。切换后可继续阅读新版。",
                confirmLabel = "切换到新版",
                onConfirm = vm::reloadLatestVersion,
                onDismiss = vm::dismissFinishNotice,
            )
            is FinishNotice.Missing -> {
                val gaps = notice.gaps
                val goToFirst = {
                    vm.dismissFinishNotice()
                    progressWriter.flush()
                    vm.setChapter(gaps.first)
                }
                if (gaps.history.isNotEmpty()) {
                    AppDialog(
                        title = "确认以前读过的章节",
                        confirmLabel = "确认已读",
                        onConfirm = vm::confirmHistory,
                        onDismiss = vm::dismissFinishNotice,
                    ) {
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                            DialogText("旧版记录显示你读到了末尾。以下 ${gaps.history.size} 章缺少逐章记录，确认都读过了吗？")
                            Spacer(Modifier.height(8.dp))
                            DialogText(gaps.history.joinToString("、") { "第 ${it.index + 1} 章" })
                            if (gaps.count > gaps.history.size) {
                                DialogText("另有 ${gaps.count - gaps.history.size} 章需要补读。")
                            }
                            TextButton(onClick = goToFirst) { Text("从第 ${gaps.first + 1} 章开始补读") }
                        }
                    }
                } else {
                    AppConfirmDialog(
                        title = "还有 ${gaps.count} 章未确认读完",
                        message = "从第 ${gaps.first + 1} 章开始补读，读到章末后会自动记录。",
                        confirmLabel = "前往第 ${gaps.first + 1} 章",
                        onConfirm = goToFirst,
                        onDismiss = vm::dismissFinishNotice,
                    )
                }
            }
        }
        val panelNote = notePanelId?.let { id -> state.notes.firstOrNull { it.id == id } }
        if (panelNote != null) {
            ThoughtsSheet(
                note = panelNote,
                startCreating = notePanelCreate,
                onAdd = { text ->
                    notePanelCreate = false
                    vm.addThought(panelNote.id, text)
                },
                onUpdate = { thoughtId, text -> vm.updateThought(thoughtId, text) },
                onDeleteThought = vm::deleteThought,
                onDeleteHighlight = {
                    notePanelId = null
                    clearSelection()
                    vm.deleteNote(panelNote.id)
                },
                onDismiss = { notePanelId = null },
            )
        }
        if (notesOpen) {
            ReaderNotesSheet(
                notes = state.notes,
                chapters = state.chapters,
                detachedTitles = state.detachedTitles,
                currentChapter = state.currentChapter,
                onAdd = vm::addNote,
                onDeleteLine = { lineId ->
                    // 负数 = 裸划线（删整条，级联删感想）；正数 = 只删这一条感想。
                    if (lineId < 0) vm.deleteNote(-lineId) else vm.deleteThought(lineId)
                },
                onDeleteSelected = vm::deleteSelected,
                onExport = { ids ->
                    vm.exportSelected(ids) { export ->
                        if (export == null) {
                            onNotice(UiNotice("没有可导出的笔记"))
                        } else {
                            pendingExport = export
                            exportLauncher.launch(export.fileName)
                        }
                    }
                },
                onAddThought = vm::addThought,
                onUpdateThought = vm::updateThought,
                onDeleteThought = vm::deleteThought,
                onDeleteHighlight = { id ->
                    clearSelection()
                    vm.deleteNote(id)
                },
                onUpdateNoteText = vm::updateNoteText,
                onJump = { chapterIndex, paragraphIndex, startOffset, anchor ->
                    clearSelection()
                    notesOpen = false
                    if (chapterIndex >= org.ao3reader.core.model.DETACHED_CHAPTER_BASE) {
                        // 完整归档编号直达，坐标失效时仍打开正文并保留摘录。
                        vm.openRetainedFromNotes(
                            chapterIndex,
                            paragraphIndex ?: -1,
                            startOffset ?: -1,
                        )
                    } else vm.openAt(chapterIndex, paragraphIndex, startOffset, anchor = anchor)
                },
                onDismiss = { notesOpen = false },
            )
        }
        val retainedSession = state.retainedReader
        if (retainedSession != null && retainedSession.chapter == null && !retainedSession.loading) {
            LaunchedEffect(retainedSession.requestId) {
                retainedSession.error?.let { text -> onNotice(UiNotice(text)) }
                vm.closeRetainedReader()
            }
        }
        retainedSession?.chapter?.let { retained ->
            RetainedReaderOverlay(
                chapter = retained,
                settings = state.settings,
                bodyFonts = bodyFonts,
                translationSettings = state.translationSettings,
                translationEnabled = translationEnabled,
                isChinese = isChinese,
                documentLanguageTag = documentLanguageTag,
                library = container.library,
                translation = container.translation,
                dictionary = container.dictionary,
                aiApiKey = container.settings.aiApiKey(),
                onClose = {
                    val fromToc = retainedSession.origin == RetainedReaderUiState.Origin.TOC
                    val fromNotes = retainedSession.origin == RetainedReaderUiState.Origin.NOTES
                    vm.closeRetainedReader()
                    if (fromToc) openToc(false)
                    if (fromNotes) notesOpen = true
                },
                initialParagraph = retainedSession.paragraphIndex,
                initialOffset = retainedSession.startOffset,
                onMessage = { text -> onNotice(UiNotice(text)) },
            )
        }
        ReaderCommentsHost(
            vm = vm,
            remoteId = work?.remoteId,
            onLogin = { loginOpen = true },
            onPendingLink = { url -> pendingExternalUrl = url },
        )
        pendingExternalUrl?.let { url ->
            ExternalLinkDialog(
                url = url,
                onOpen = { openExternal(url) },
                onDismiss = { pendingExternalUrl = null },
            )
        }        // 「原文链接」清单：仅译文模式下的可发现入口，链接文字一律取自原文。
        if (chapterLinksOpen) {
            ChapterLinksDialog(
                entries = selectionLinkEntries,
                onDismiss = { chapterLinksOpen = false },
                onOpen = { entry ->
                    chapterLinksOpen = false
                    followLink(entry.target, entry.kind)
                },
            )
        }
    }
}

@Composable
private fun ReaderCommentsHost(
    vm: ReaderViewModel,
    remoteId: String?,
    onLogin: () -> Unit,
    onPendingLink: (String) -> Unit,
) {
    val state by vm.comments.collectAsStateWithLifecycle()
    if (!state.open) return

    var challenge by remember { mutableStateOf<OnlineChallenge?>(null) }

    fun pageUrl(): String? {
        val id = remoteId?.takeIf { it.isNotBlank() } ?: return null
        return when (val target = state.target) {
            is CommentPostTarget.Chapter ->
                "https://archiveofourown.org/works/$id/chapters/${target.chapterId}?show_comments=true"
            // 单章作品 / 目标未解析：作品评论页（避免作品正文页 302 到第一章）。
            CommentPostTarget.Work, null ->
                "https://archiveofourown.org/works/$id/comments?show_comments=true"
        }
    }

    ReaderCommentsSheet(
        state = state,
        onView = vm::selectCommentView,
        onRefresh = vm::refreshComments,
        onLoadMore = vm::loadMoreComments,
        onDraftChange = vm::onCommentDraftChange,
        onPseud = vm::selectCommentPseud,
        onReply = vm::replyToComment,
        onTranslate = vm::toggleCommentTranslation,
        onSubmit = vm::submitComment,
        onAction = { action ->
            when (action) {
                CommentAction.LOGIN -> onLogin()
                CommentAction.VERIFY -> {
                    val url = pageUrl()
                    if (url != null) {
                        challenge = OnlineChallenge(
                            url = url,
                            message = "AO3 要求完成一次人工浏览器验证，完成后会自动重试。",
                            userAgent = Ao3Client.DESKTOP_USER_AGENT,
                        )
                    }
                }
                CommentAction.ADULT_CONFIRM -> vm.confirmCommentAdultConsent()
                CommentAction.RETRY_LOAD, CommentAction.REFRESH -> vm.refreshComments()
                CommentAction.RETRY_POST -> vm.retryCommentPost()
            }
        },
        onDismissMessage = vm::dismissCommentMessage,
        onDismissNotice = vm::dismissCommentNotice,
        onLogin = onLogin,
        onOpenLink = onPendingLink,
        onDismiss = vm::closeComments,
    )
    challenge?.let { active ->
        ChallengeDialog(
            challenge = active,
            onVerified = {
                challenge = null
                vm.confirmCommentsChallenge()
            },
            onCancel = { challenge = null },
        )
    }
}

private fun ReaderNote.allTranslationsVisible(presentation: ReaderTranslationPresentation?): Boolean {
    if (presentation?.displayMode != TranslationDisplayMode.STACKED || presentation.chapterIndex != chapterIndex) return false
    val start = paragraphIndex ?: return false
    return pieces.all { piece ->
        if (piece.layer == HighlightAnchorLayer.ORIGINAL) return@all true
        val key = "$chapterIndex:${start + piece.paragraphDelta}${piece.chunk}"
        val text = presentation.translations?.get(key)?.text?.trim() ?: return@all false
        locateExcerpt(text, piece.quote, piece.startOffset, piece.beforeText, piece.afterText) != null
    }
}

@Composable
private fun TranslationFailureBanner(
    partial: Boolean,
    paused: Boolean,
    onClose: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = when {
        paused -> "翻译失败，自动翻页暂停"
        partial -> "本节翻译失败"
        else -> "翻译失败，已恢复原文"
    }
    WineBanner(
        text = message,
        modifier = modifier,
        onClose = onClose,
        action = {
            val ink = MaterialTheme.colorScheme.onPrimary
            TopTextAction(if (partial) "关闭翻译" else "继续", onContinue, trailing = true, color = ink)
            TopTextAction("重试", onRetry, trailing = true, color = ink)
        },
    )
}
