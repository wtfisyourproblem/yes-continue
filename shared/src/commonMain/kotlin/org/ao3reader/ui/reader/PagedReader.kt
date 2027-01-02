package org.ao3reader.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import org.ao3reader.core.model.AutoPageSpeed
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.PlatformBackgroundManager
import org.ao3reader.platform.setIosEdgeSwipeBackEnabled
import org.ao3reader.ui.common.color

private const val TURN_DURATION_MS = 220
private const val DRAG_COMMIT_FRACTION = 0.33f
private const val DRAG_DIRECTION_RATIO = 1.3f
private const val DRAG_EDGE_DAMPING = 0.22f
private const val DRAG_EDGE_MAX = 0.35f
private const val DRAG_EDGE_CHAPTER_DP = 72f
private const val DRAG_FLING_VELOCITY_DP = 400f
/** Android ViewConfiguration.scaledMinimumFlingVelocity (MINIMUM_FLING_VELOCITY = 50dp/s). */
private const val DRAG_SETTLE_MAX_MS = 260
private const val DRAG_SETTLE_MIN_MS = 90
private const val HINT_LAYOUT_FAILED = "本章排版失败，点一下重试"
/** 初次打开/切片切换时合并图片索引、字体与网络正文等连续状态变化，避免冷排版被反复取消重开。 */
private const val INITIAL_LAYOUT_COALESCE_MS = 250L

private data class DisplayedPageLayout(
    val chapterIndex: Int,
    val sliceIndex: Int,
    val layoutKey: Any,
    val contentKey: Any,
    val contentHeightPx: Int,
    val measured: MeasuredChapterLayout,
    val pages: List<PaginatedPage>,
)

/** Latest committed layout snapshot for gestures/coroutines that outlive a recomposition. */
private class LiveLayoutRef {
    var pages: List<PaginatedPage> = emptyList()
    var items: List<ReaderItem> = emptyList()
}

@Composable
internal fun PagedReader(
    chapter: Chapter,
    settings: ReaderSettings,
    bodyFonts: ReaderFontSet,
    isChinese: Boolean,
    translations: Map<String, ParagraphTranslation>,
    translationEnabled: Boolean,
    translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    translationDisplay: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    translationLayoutNowToken: Long = 0L,
    translationProfile: String = "",
    documentLanguageTag: String? = null,
    translationLanguageTag: String? = null,
    initialContentAnchor: ReaderContentAnchor? = null,
    navigationRequest: ReaderNavigationRequest? = null,
    initialDestination: ReaderDestination = ReaderDestination.ChapterStart,
    topInsetPx: Int,
    bottomInsetPx: Int,
    highlights: List<HighlightSpan>,
    images: Map<Int, ChapterImage> = emptyMap(),
    imageVersion: Int = 0,
    selectionToken: Int,
    selectionActionsVisible: Boolean = true,
    readOnlyQuery: Boolean = false,
    volumePageEnabled: Boolean = false,
    chromeVisible: Boolean = false,
    jumpToken: Int,
    pageTurnEffect: PageTurnEffect = PageTurnEffect.NONE,
    onPageChanged: (paragraphIndex: Int, characterOffset: Int) -> Unit,
    onPageInfo: (chapter: Int, page: Int, count: Int, sliceIndex: Int, sliceCount: Int) -> Unit = { _, _, _, _, _ -> },
    onNeedTranslations: (ReaderTranslationScope) -> Unit,
    onTap: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    hasPreviousChapter: Boolean = true,
    hasNextChapter: Boolean = true,
    onAutoChapterEdge: ((forward: Boolean) -> Unit)? = null,
    autoPageEnabled: Boolean = false,
    autoPageIntervalSeconds: Int = AutoPageSpeed.DEFAULT.seconds,
    onSelectionChanged: (ReaderSelection) -> Unit,
    onHighlightTapped: (Long) -> Unit,
    onHighlightLongPressed: (Long) -> Unit,
    onSelectionCleared: () -> Unit,
    onSelectionAction: (SelectionAction) -> Unit = {},
    onSelectionLookup: (SelectionLookup) -> Unit = {},
    onLinkTapped: (target: String, kind: LinkKind) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onLayoutFinished: (Boolean) -> Unit = {},
    onDestinationApplied: (requestId: Long, chapterIndex: Int) -> Unit = { _, _ -> },
    positionCapture: ReaderPositionCapture? = null,
    initialSelection: ReaderSelection? = null,
) {
    // Disable iOS left-edge pop gesture while horizontal page-turn reading mode is active.
    DisposableEffect(Unit) {
        setIosEdgeSwipeBackEnabled(false)
        onDispose { setIosEdgeSwipeBackEnabled(true) }
    }

    val platformContext = LocalPlatformContext.current
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var activeSelection by remember(chapter.index) { mutableStateOf(initialSelection) }

    // Exact Android ReaderPageView.contentRect() integer truncation (toInt, NOT roundToPx).
    val marginPx = (settings.marginDp * density.density).toInt()
    val topPadPx = topInsetPx + (12f * density.density).toInt()
    val bottomPadPx = bottomInsetPx + (2f * density.density * density.fontScale).toInt()
    val contentWidthPx = (viewportSize.width - marginPx * 2).coerceAtLeast(0)
    val contentHeightPx = (viewportSize.height - topPadPx - bottomPadPx).coerceAtLeast(0)
    val fontSizePx = with(density) { settings.fontSizeSp.sp.toPx() }
    val fontScalePxPerSp = with(density) { 1.sp.toPx() }
    val chapterRevision = remember(chapter) { chapter.hashCode() }
    val surfaceColor = settings.background.color()

    // Slice very long chapters (>60k chars) via ChapterSlicer to keep pagination instant.
    val sliceIndexData = remember(chapter) { ChapterSliceIndexCache.indexOf(chapter) }
    var activeSliceIdx by remember(chapter.index) { mutableIntStateOf(0) }
    val safeSliceIdx = activeSliceIdx.coerceIn(0, (sliceIndexData.sliceCount - 1).coerceAtLeast(0))
    val activeSlice = sliceIndexData.slices.getOrNull(safeSliceIdx)
    val nextSlice = sliceIndexData.slices.getOrNull(safeSliceIdx + 1)
    var pendingSliceLandAtStart by remember(chapter.index) { mutableStateOf(false) }
    var pendingSliceLandAtEnd by remember(chapter.index) { mutableStateOf(false) }
    var pendingSliceUserNav by remember(chapter.index) { mutableStateOf(false) }
    var touchWord by remember(chapter.index) { mutableStateOf<String?>(null) }
    var touchLayer by remember(chapter.index) { mutableStateOf<HighlightAnchorLayer?>(null) }
    var lastSelectionToken by remember(chapter.index) { mutableIntStateOf(selectionToken) }
    if (lastSelectionToken != selectionToken) {
        lastSelectionToken = selectionToken
        activeSelection = initialSelection
        if (initialSelection == null) {
            touchWord = null
            touchLayer = null
        }
    }

    // Double-buffered displayed layout: keeps the previous committed layout visible & interactive
    // on screen while the next layout builds cooperatively in time-sliced UI chunks (Android Gate 5).
    var displayed by remember { mutableStateOf<DisplayedPageLayout?>(null) }
    var lastBuiltStructKey by remember { mutableStateOf<Any?>(null) }
    var lastHandledNowToken by remember(chapter.index) { mutableLongStateOf(-1L) }
    var layoutPending by remember(chapter.index, safeSliceIdx) { mutableStateOf(false) }
    var layoutFailed by remember(chapter.index, safeSliceIdx) { mutableStateOf(false) }
    var retryNonce by remember(chapter.index, safeSliceIdx) { mutableIntStateOf(0) }

    var pageIndex by remember(chapter.index) { mutableIntStateOf(0) }
    var appliedInitial by remember(chapter.index) { mutableStateOf(false) }
    var lastHandledNavId by remember(chapter.index) { mutableLongStateOf(-1L) }
    var lastHandledJumpToken by remember(chapter.index) { mutableIntStateOf(jumpToken) }
    var pendingJumpDest by remember(chapter.index) { mutableStateOf<ReaderDestination?>(null) }
    val slideOffsetX = remember { Animatable(0f) }
    var isAnimatingTurn by remember { mutableStateOf(false) }
    var isHorizontalDragging by remember { mutableStateOf(false) }
    var isPointerDown by remember { mutableStateOf(false) }
    var isDraggingHandle by remember(chapter.index) { mutableStateOf(false) }
    var activeTurnJob by remember { mutableStateOf<Job?>(null) }
    var activeTurnCommit by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }
    var navigationEpoch by remember { mutableLongStateOf(0L) }
    var activeNavigationEpoch by remember { mutableLongStateOf(0L) }
    val selectedHighlights = remember(highlights) { highlights.filter { it.selected && !it.searchResult } }
    val hasActiveMark = activeSelection != null || selectedHighlights.isNotEmpty()
    val hasActiveMarkState = rememberUpdatedState(hasActiveMark)

    val latestNext by rememberUpdatedState(onNextChapter)
    val latestPrev by rememberUpdatedState(onPreviousChapter)
    val latestAutoEdge by rememberUpdatedState(onAutoChapterEdge)
    val latestPageChanged by rememberUpdatedState(onPageChanged)
    val latestPageInfo by rememberUpdatedState(onPageInfo)
    val latestNeedTranslations by rememberUpdatedState(onNeedTranslations)
    val latestLayoutFinished by rememberUpdatedState(onLayoutFinished)
    val latestDestinationApplied by rememberUpdatedState(onDestinationApplied)
    val latestIsAnimatingTurn by rememberUpdatedState(isAnimatingTurn)
    val latestIsHorizontalDragging by rememberUpdatedState(isHorizontalDragging)
    val latestIsDraggingHandle by rememberUpdatedState(isDraggingHandle)

    // Gate 4: Slice-filtered content signature (ignores non-current-slice translations & map churn).
    val relevantKeys = remember(chapter, activeSlice) {
        relevantSliceTranslationKeys(chapter, activeSlice)
    }
    val translationSig = remember(translations, translationEnabled, relevantKeys) {
        translationContentSignature(translations, translationEnabled, relevantKeys)
    }
    val structKey = remember(
        chapter,
        safeSliceIdx,
        settings.layoutSignature(),
        bodyFonts.key,
        isChinese,
        translationEnabled,
        translationDisplay,
        documentLanguageTag,
        translationLanguageTag,
        imageVersion,
        contentWidthPx,
        surfaceColor,
    ) {
        listOf(
            chapter.index,
            chapterRevision,
            safeSliceIdx,
            settings.layoutSignature(),
            bodyFonts.key,
            isChinese,
            translationEnabled,
            translationDisplay,
            documentLanguageTag,
            translationLanguageTag,
            imageVersion,
            contentWidthPx,
            surfaceColor,
        )
    }
    // Width- and content-dependent key (excludes contentHeightPx so height-only changes take reapplyViewport()).
    val layoutKey = remember(structKey, translationSig) { structKey to translationSig }
    val contentKey = remember(layoutKey, contentHeightPx) { layoutKey to contentHeightPx }

    val liveDisplayed = displayed
        ?.takeIf { it.chapterIndex == chapter.index && it.sliceIndex == safeSliceIdx }
    val pages = liveDisplayed?.pages.orEmpty()
    val liveItems = liveDisplayed?.measured?.items.orEmpty()
    val safePage = pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val currentPage = pages.getOrNull(safePage)
    val prevPage = pages.getOrNull(safePage - 1)
    val nextPage = pages.getOrNull(safePage + 1)

    // Gate 1: Report ONLY the currently visible page's keys (never next page!).
    fun buildScopeForPage(
        targetPages: List<PaginatedPage>,
        targetItems: List<ReaderItem>,
        pIdx: Int,
        userNav: Boolean,
        activate: Boolean = true,
        epoch: Long = 0L,
    ): ReaderTranslationScope? {
        val page = targetPages.getOrNull(pIdx) ?: return null
        val sourcePos = page.sourceProgress(chapter.index, targetItems)
        return ReaderTranslationScope(
            chapterIndex = chapter.index,
            contentRevision = chapterRevision,
            keys = page.translationKeys(),
            activate = activate,
            anchor = page.topPageAnchor(chapter.index),
            sourcePosition = sourcePos,
            navigationInProgress = false,
            userNavigation = userNav,
            navigationEpoch = epoch,
            sliceIndex = safeSliceIdx,
            sliceCount = sliceIndexData.sliceCount,
            sliceParagraphStart = activeSlice?.paragraphStart ?: 0,
            sliceParagraphEnd = activeSlice?.paragraphEnd ?: chapter.paragraphs.size,
            nextSliceParagraphStart = nextSlice?.paragraphStart ?: -1,
            nextSliceParagraphEnd = nextSlice?.paragraphEnd ?: -1,
        )
    }

    // Gate 3: Lock TranslationNavigationGate when the user starts dragging or turning a page.
    fun beginNavigationSession(): Long {
        val epoch = ++navigationEpoch
        activeNavigationEpoch = epoch
        latestNeedTranslations(
            ReaderTranslationScope(
                chapterIndex = chapter.index,
                contentRevision = chapterRevision,
                keys = emptySet(),
                activate = false,
                navigationInProgress = true,
                userNavigation = false,
                navigationEpoch = epoch,
                sliceIndex = safeSliceIdx,
                sliceCount = sliceIndexData.sliceCount,
                sliceParagraphStart = activeSlice?.paragraphStart ?: 0,
                sliceParagraphEnd = activeSlice?.paragraphEnd ?: chapter.paragraphs.size,
                nextSliceParagraphStart = nextSlice?.paragraphStart ?: -1,
                nextSliceParagraphEnd = nextSlice?.paragraphEnd ?: -1,
            ),
        )
        return epoch
    }

    fun reportPageState(
        targetPages: List<PaginatedPage>,
        targetItems: List<ReaderItem>,
        pIdx: Int,
        userNav: Boolean,
        epoch: Long = activeNavigationEpoch,
    ) {
        val clamped = pIdx.coerceIn(0, (targetPages.size - 1).coerceAtLeast(0))
        val page = targetPages.getOrNull(clamped) ?: return
        val sourcePos = page.sourceProgress(chapter.index, targetItems)
        latestPageInfo(chapter.index, clamped, targetPages.size, safeSliceIdx, sliceIndexData.sliceCount)
        latestPageChanged(sourcePos.first, sourcePos.second)
        buildScopeForPage(targetPages, targetItems, clamped, userNav = userNav, epoch = epoch)?.let { scopeData ->
            latestNeedTranslations(scopeData)
        }
    }

    // Synchronous anchor capture invoked when user toggles translation.
    positionCapture?.read = {
        buildScopeForPage(pages, liveItems, safePage, userNav = true, epoch = activeNavigationEpoch)
    }

    // Pre-route to the right slice before building if opening/jumping into a multi-slice chapter.
    // Exact Android priority (ReaderPageView.submit): ChapterEnd / SourcePosition take precedence
    // over openingContentAnchor; openingContentAnchor is only used when dest == ChapterStart.
    val pendingReq = navigationRequest?.takeIf { it.chapterIndex == chapter.index }
    val jumpChangedNow = jumpToken != lastHandledJumpToken
    val activeDest = pendingReq?.destination
        ?: pendingJumpDest
        ?: if (jumpChangedNow || !appliedInitial) initialDestination else null
    val requiredSlice = remember(activeDest, initialContentAnchor, pendingReq?.id, sliceIndexData) {
        if (activeDest == null) null
        else {
            val openingAnchor = if (pendingReq == null && !jumpChangedNow && pendingJumpDest == null && activeDest != ReaderDestination.ChapterEnd) {
                initialContentAnchor
            } else null
            when {
                activeDest == ReaderDestination.ChapterEnd -> (sliceIndexData.sliceCount - 1).coerceAtLeast(0)
                activeDest is ReaderDestination.SourcePosition ->
                    sliceIndexData.sliceForPosition(activeDest.paragraph, activeDest.offset)
                openingAnchor != null && activeDest == ReaderDestination.ChapterStart -> {
                    val p = contentKeyParagraph(openingAnchor.key) ?: 0
                    val off = openingAnchor.sourceOffset + contentKeyParagraphStart(openingAnchor.key)
                    sliceIndexData.sliceForPosition(p, off)
                }
                else -> 0
            }
        }
    }
    LaunchedEffect(requiredSlice, safeSliceIdx) {
        if (requiredSlice != null && requiredSlice != safeSliceIdx) {
            activeSliceIdx = requiredSlice
        }
    }

    // Gates 4, 5 & 6: Coalesced 500ms debounce -> cancellable time-sliced UI pagination ->
    // postLayoutWhenIdle wait -> atomic swap with mid-page anchor -> onLayoutFinished(true).
    LaunchedEffect(contentKey, translationLayoutNowToken, requiredSlice, retryNonce) {
        if (contentWidthPx <= 0 || contentHeightPx <= 0) return@LaunchedEffect
        if (requiredSlice != null && requiredSlice != safeSliceIdx) return@LaunchedEffect

        val curDisplayed = displayed
        val sameLiveSlice = curDisplayed != null &&
            curDisplayed.chapterIndex == chapter.index &&
            curDisplayed.sliceIndex == safeSliceIdx

        // Identical slice content & viewport already on screen -> no rebuild needed.
        if (sameLiveSlice && curDisplayed!!.contentKey == contentKey && curDisplayed.pages.isNotEmpty() && !layoutFailed) {
            lastHandledNowToken = translationLayoutNowToken
            layoutPending = false
            latestLayoutFinished(true)
            return@LaunchedEffect
        }

        // Fast viewport-height-only path matching Android ReaderPageView.reapplyViewport():
        // reuses measured text layouts and restores via TOP-of-page anchor.
        if (sameLiveSlice &&
            curDisplayed!!.layoutKey == layoutKey &&
            !curDisplayed.measured.imageClamped &&
            !layoutFailed
        ) {
            snapshotFlow {
                isAnimatingTurn || isHorizontalDragging || isDraggingHandle || isPointerDown || hasActiveMarkState.value
            }.first { busy -> !busy }

            val liveNow = displayed?.takeIf { it.chapterIndex == chapter.index && it.sliceIndex == safeSliceIdx } ?: curDisplayed
            val oldPage = liveNow.pages.getOrNull(pageIndex.coerceIn(0, (liveNow.pages.size - 1).coerceAtLeast(0)))
            val liveTopAnchor = oldPage?.topPageAnchor(chapter.index)
            val livePos = oldPage?.sourceProgress(chapter.index, liveNow.measured.items)
            val repaginated = try {
                withContext(Dispatchers.Default) {
                    paginateMeasuredLayoutSuspend(liveNow.measured, contentHeightPx)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                layoutPending = false
                layoutFailed = true
                latestLayoutFinished(false)
                return@LaunchedEffect
            }
            val req = navigationRequest?.takeIf { it.chapterIndex == chapter.index }
            val explicitJump = pendingJumpDest ?: if (jumpToken != lastHandledJumpToken) initialDestination else null
            val dest = req?.destination ?: explicitJump ?: if (!appliedInitial) initialDestination else null
            val targetPage = when {
                req != null -> {
                    appliedInitial = true
                    lastHandledNavId = req.id
                    lastHandledJumpToken = jumpToken
                    pendingJumpDest = null
                    latestDestinationApplied(req.id, chapter.index)
                    findPageForDestination(repaginated, liveNow.measured.items, req.destination, translationProfile, chapter.paragraphs)
                }
                explicitJump != null -> {
                    appliedInitial = true
                    lastHandledJumpToken = jumpToken
                    pendingJumpDest = null
                    findPageForDestination(repaginated, liveNow.measured.items, explicitJump, translationProfile, chapter.paragraphs)
                }
                activeSelection != null -> findPageForSelection(repaginated, activeSelection!!)
                    ?: pageIndex.coerceIn(0, (repaginated.size - 1).coerceAtLeast(0))
                liveTopAnchor != null -> findPageForContentAnchor(repaginated, liveTopAnchor)
                dest != null -> {
                    if (chapter.paragraphs.isNotEmpty() || chapter.body.isNotBlank()) appliedInitial = true
                    findPageForDestination(repaginated, liveNow.measured.items, dest, translationProfile, chapter.paragraphs)
                }
                livePos != null -> findPageForPosition(repaginated, livePos.first, livePos.second)
                else -> 0
            }.coerceIn(0, (repaginated.size - 1).coerceAtLeast(0))

            displayed = liveNow.copy(
                contentKey = contentKey,
                contentHeightPx = contentHeightPx,
                pages = repaginated,
            )
            pageIndex = targetPage
            layoutPending = false
            latestLayoutFinished(true)
            reportPageState(repaginated, liveNow.measured.items, targetPage, userNav = req != null || explicitJump != null, epoch = activeNavigationEpoch)
            return@LaunchedEffect
        }

        val isTranslationOnlyUpdate = sameLiveSlice && lastBuiltStructKey == structKey
        val immediate = !isTranslationOnlyUpdate || translationLayoutNowToken != lastHandledNowToken
        lastHandledNowToken = translationLayoutNowToken
        layoutFailed = false

        // Gate 4: Coalesce background translation updates for 500ms unless immediate token changed;
        // coalesce initial/slice builds over a short window so in-flight changes collapse into one cold measure.
        if (!sameLiveSlice) {
            delay(INITIAL_LAYOUT_COALESCE_MS)
        } else if (!immediate) {
            delay(500L)
        }

        layoutPending = true
        val builtResult = try {
            withContext(Dispatchers.Default) {
                val sliceTranslations = if (relevantKeys == null) translations else translations.filterKeys { it in relevantKeys }
                val builtItems = buildChapterItems(
                    chapter = chapter,
                    settings = settings,
                    bodyFonts = bodyFonts,
                    isChinese = isChinese,
                    translations = sliceTranslations,
                    translationEnabled = translationEnabled,
                    translationColor = translationColor,
                    translationDisplay = translationDisplay,
                    images = images,
                    slice = activeSlice,
                    documentLanguageTag = documentLanguageTag,
                    translationLanguageTag = translationLanguageTag,
                    surfaceColor = surfaceColor,
                )

                // Gate 5: Run cancellable background measurement/pagination (Skia/FontMeter are thread-safe off UI thread).
                val measured = measureChapterItemsSuspend(
                    items = builtItems,
                    fontFamilyResolver = fontFamilyResolver,
                    density = density,
                    layoutDirection = layoutDirection,
                    contentWidthPx = contentWidthPx,
                    contentHeightPx = contentHeightPx,
                    fontSizePx = fontSizePx,
                    fontScalePxPerSp = fontScalePxPerSp,
                    platformContext = platformContext,
                )
                val paginated = paginateMeasuredLayoutSuspend(measured, contentHeightPx)
                measured to paginated
            }
        } catch (cancelled: CancellationException) {
            layoutPending = false
            throw cancelled
        } catch (_: Throwable) {
            layoutPending = false
            layoutFailed = true
            latestLayoutFinished(false)
            return@LaunchedEffect
        }
        val builtMeasured = builtResult.first
        val builtPages = builtResult.second
        layoutPending = false
        if (builtPages.isEmpty() && chapter.body.isNotBlank()) {
            // 空分页结果若提交成 displayed，会让 currentPage 永久为 null 且被同 key 短路，改为可点击重试的失败态。
            layoutFailed = true
            latestLayoutFinished(false)
            return@LaunchedEffect
        }

        // Gate 6: Event-driven idle wait (0ms immediate wake-up matching Android waitingLayoutCommit).
        if (sameLiveSlice) {
            snapshotFlow {
                isAnimatingTurn || isHorizontalDragging || isDraggingHandle || isPointerDown || hasActiveMarkState.value
            }.first { busy -> !busy }
        }

        // Capture live anchors from the OLD layout right before atomic swap (exact Android applyLayout).
        val liveNow = displayed?.takeIf { it.chapterIndex == chapter.index && it.sliceIndex == safeSliceIdx }
        val oldPage = liveNow?.pages?.getOrNull(pageIndex.coerceIn(0, (liveNow.pages.size - 1).coerceAtLeast(0)))
        val liveTopAnchor = oldPage?.topPageAnchor(chapter.index)
        val liveMidAnchor = oldPage?.midPageAnchor(chapter.index)
        val livePosition = oldPage?.sourceProgress(chapter.index, liveNow.measured.items)

        val req = navigationRequest?.takeIf { it.chapterIndex == chapter.index }
        val explicitJump = pendingJumpDest ?: if (jumpToken != lastHandledJumpToken) initialDestination else null
        val openingAnchor = if (!appliedInitial && req == null && explicitJump == null && initialDestination != ReaderDestination.ChapterEnd) {
            initialContentAnchor
        } else null
        val liveAnchor = if (liveNow != null) {
            liveMidAnchor ?: liveTopAnchor ?: openingAnchor
        } else {
            openingAnchor
        }

        val initialLanding = if (req == null && explicitJump == null && !appliedInitial && activeSelection == null) initialDestination else null
        val targetPage = when {
            req != null -> {
                appliedInitial = true
                lastHandledNavId = req.id
                lastHandledJumpToken = jumpToken
                pendingJumpDest = null
                latestDestinationApplied(req.id, chapter.index)
                findPageForDestination(builtPages, builtMeasured.items, req.destination, translationProfile, chapter.paragraphs)
            }
            explicitJump != null -> {
                appliedInitial = true
                lastHandledJumpToken = jumpToken
                pendingJumpDest = null
                findPageForDestination(builtPages, builtMeasured.items, explicitJump, translationProfile, chapter.paragraphs)
            }
            pendingSliceLandAtStart -> {
                pendingSliceLandAtStart = false
                0
            }
            pendingSliceLandAtEnd -> {
                pendingSliceLandAtEnd = false
                lastContentPage(builtPages)
            }
            activeSelection != null -> findPageForSelection(builtPages, activeSelection!!) ?: 0
            liveAnchor != null -> findPageForContentAnchor(builtPages, liveAnchor)
            initialLanding != null -> {
                if (chapter.paragraphs.isNotEmpty() || chapter.body.isNotBlank()) appliedInitial = true
                findPageForDestination(builtPages, builtMeasured.items, initialLanding, translationProfile, chapter.paragraphs)
            }
            livePosition != null -> restorePageMatchingAndroid(builtPages, livePosition, liveTopAnchor)
            else -> 0
        }.coerceIn(0, (builtPages.size - 1).coerceAtLeast(0))

        appliedInitial = true

        // Atomic swap onto screen in a single main-thread snapshot frame.
        displayed = DisplayedPageLayout(
            chapterIndex = chapter.index,
            sliceIndex = safeSliceIdx,
            layoutKey = layoutKey,
            contentKey = contentKey,
            contentHeightPx = contentHeightPx,
            measured = builtMeasured,
            pages = builtPages,
        )
        lastBuiltStructKey = structKey
        pageIndex = targetPage

        // Gate 2: Unlock ReaderTranslationController ONLY AFTER atomic screen commit.
        latestLayoutFinished(true)
        val userNav = pendingSliceUserNav || req != null || explicitJump != null
        pendingSliceUserNav = false
        reportPageState(builtPages, builtMeasured.items, targetPage, userNav = userNav, epoch = activeNavigationEpoch)
    }

    // Handle explicit same-slice navigation requests (TOC / search / note jump) AND
    // jumpToken-only preview seeks (progress slider drag with commit = false), matching Android applyPendingJump().
    LaunchedEffect(navigationRequest?.id, jumpToken) {
        val req = navigationRequest?.takeIf { it.chapterIndex == chapter.index && it.id != lastHandledNavId }
        val jumpChanged = jumpToken != lastHandledJumpToken
        if (req == null && !jumpChanged) return@LaunchedEffect
        val dest = req?.destination ?: initialDestination
        val targetSlice = when (dest) {
            ReaderDestination.ChapterStart -> 0
            ReaderDestination.ChapterEnd -> (sliceIndexData.sliceCount - 1).coerceAtLeast(0)
            is ReaderDestination.SourcePosition -> sliceIndexData.sliceForPosition(dest.paragraph, dest.offset)
        }
        if (targetSlice != safeSliceIdx) {
            if (req == null) pendingJumpDest = dest
            activeSliceIdx = targetSlice
            return@LaunchedEffect
        }
        val live = displayed?.takeIf { it.chapterIndex == chapter.index && it.sliceIndex == safeSliceIdx } ?: run {
            if (req == null) pendingJumpDest = dest
            return@LaunchedEffect
        }
        if (activeSelection != null || selectedHighlights.isNotEmpty()) {
            activeSelection = null
            touchWord = null
            touchLayer = null
            onSelectionCleared()
        }
        val targetPage = findPageForDestination(
            live.pages,
            live.measured.items,
            dest,
            translationProfile,
            chapter.paragraphs,
        ).coerceIn(0, (live.pages.size - 1).coerceAtLeast(0))
        pageIndex = targetPage
        appliedInitial = true
        lastHandledJumpToken = jumpToken
        pendingJumpDest = null
        if (req != null) {
            lastHandledNavId = req.id
            latestDestinationApplied(req.id, chapter.index)
        }
        activeNavigationEpoch = ++navigationEpoch
        reportPageState(live.pages, live.measured.items, targetPage, userNav = true, epoch = activeNavigationEpoch)
    }

    fun commitPageChange(forward: Boolean, userNav: Boolean = true, epoch: Long = activeNavigationEpoch) {
        if (forward) {
            if (safePage < pages.lastIndex) {
                val nextIdx = safePage + 1
                pageIndex = nextIdx
                reportPageState(pages, liveItems, nextIdx, userNav = userNav, epoch = epoch)
            } else if (safeSliceIdx < sliceIndexData.sliceCount - 1) {
                pendingSliceLandAtStart = true
                pendingSliceUserNav = userNav
                activeSliceIdx = safeSliceIdx + 1
                pageIndex = 0
            } else if (hasNextChapter) {
                latestNext()
            } else {
                // No next chapter: release the translation navigation gate and settle on the
                // current page (Android abortTurn -> reportNavigationSettled(committed = false)).
                reportPageState(pages, liveItems, safePage, userNav = false, epoch = epoch)
            }
        } else {
            if (safePage > 0) {
                val prevIdx = safePage - 1
                pageIndex = prevIdx
                reportPageState(pages, liveItems, prevIdx, userNav = userNav, epoch = epoch)
            } else if (safeSliceIdx > 0) {
                pendingSliceLandAtEnd = true
                pendingSliceUserNav = userNav
                activeSliceIdx = safeSliceIdx - 1
                pageIndex = 0
            } else if (hasPreviousChapter) {
                latestPrev()
            } else {
                reportPageState(pages, liveItems, safePage, userNav = false, epoch = epoch)
            }
        }
    }

    /**
     * Completes any in-flight page-turn animation immediately (matching Android `finishTurnIfSettling`)
     * so rapid consecutive taps or swipes never get dropped.
     */
    fun finishInFlightTurn() {
        val pending = activeTurnCommit
        activeTurnJob?.cancel()
        activeTurnJob = null
        activeTurnCommit = null
        isAnimatingTurn = false
        if (pending != null) {
            commitPageChange(forward = pending.first, userNav = true, epoch = pending.second)
        }
        scope.launch { slideOffsetX.snapTo(0f) }
    }

    fun animateTurnSettle(
        forward: Boolean,
        durationMs: Int,
        existingEpoch: Long? = null,
    ) {
        val targetX = if (forward) -viewportSize.width.toFloat() else viewportSize.width.toFloat()
        val epoch = existingEpoch ?: beginNavigationSession()
        activeTurnCommit = forward to epoch
        val job = scope.launch {
            isAnimatingTurn = true
            try {
                slideOffsetX.animateTo(
                    targetValue = targetX,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
                )
                val commitInfo = activeTurnCommit
                activeTurnCommit = null
                if (commitInfo != null) {
                    commitPageChange(commitInfo.first, userNav = true, epoch = commitInfo.second)
                }
                slideOffsetX.snapTo(0f)
            } finally {
                isAnimatingTurn = false
            }
        }
        activeTurnJob = job
    }

    fun animateTurnBounce(durationMs: Int, epoch: Long) {
        activeTurnCommit = null
        val job = scope.launch {
            isAnimatingTurn = true
            try {
                slideOffsetX.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
                )
                if (epoch != 0L) reportPageState(pages, liveItems, safePage, userNav = false, epoch = epoch)
            } finally {
                isAnimatingTurn = false
            }
        }
        activeTurnJob = job
    }

    fun turnPage(forward: Boolean, existingEpoch: Long? = null, durationMs: Int = TURN_DURATION_MS) {
        if (hasActiveMark) {
            activeSelection = null
            touchWord = null
            touchLayer = null
            onSelectionCleared()
            return
        }
        if (isAnimatingTurn) {
            finishInFlightTurn()
        }
        val curSafePage = pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        val canSlideLocally = pageTurnEffect == PageTurnEffect.PARALLEL &&
            viewportSize.width > 0 &&
            ((forward && curSafePage < pages.lastIndex) || (!forward && curSafePage > 0))
        if (!canSlideLocally) {
            scope.launch { slideOffsetX.snapTo(0f) }
            commitPageChange(forward, userNav = true, epoch = existingEpoch ?: activeNavigationEpoch)
            return
        }
        animateTurnSettle(forward = forward, durationMs = durationMs, existingEpoch = existingEpoch)
    }

    // Keep screen awake during active auto page-turn reading (matching Android keepScreenOn).
    // Must also require that a forward target still exists, otherwise the last page of the book
    // keeps the screen lit forever after auto-page stalls at the book end.
    val canAutoAdvance = safePage < pages.lastIndex ||
        safeSliceIdx < sliceIndexData.sliceCount - 1 ||
        hasNextChapter
    val bgManager = remember(platformContext) { PlatformBackgroundManager(platformContext) }
    val keepAwakeForAutoPage = autoPageEnabled && !chromeVisible && !hasActiveMark && !layoutFailed &&
        pages.isNotEmpty() && canAutoAdvance
    DisposableEffect(keepAwakeForAutoPage) {
        if (keepAwakeForAutoPage) {
            bgManager.setKeepScreenAwake(true)
        }
        onDispose {
            if (keepAwakeForAutoPage) {
                bgManager.setKeepScreenAwake(false)
            }
        }
    }

    // Auto page-turn loop (no volume keys on iOS): pauses immediately on pointer press, drag,
    // turn animation, active selection, chrome, or pending/failed layout, and restarts cleanly on release.
    LaunchedEffect(
        autoPageEnabled,
        autoPageIntervalSeconds,
        chromeVisible,
        hasActiveMark,
        isPointerDown,
        isHorizontalDragging,
        isAnimatingTurn,
        isDraggingHandle,
        layoutPending,
        layoutFailed,
        safePage,
        safeSliceIdx,
        pages.size,
    ) {
        if (
            !autoPageEnabled ||
            chromeVisible ||
            hasActiveMark ||
            isPointerDown ||
            isHorizontalDragging ||
            isAnimatingTurn ||
            isDraggingHandle ||
            layoutPending ||
            layoutFailed ||
            pages.isEmpty()
        ) {
            return@LaunchedEffect
        }
        delay(autoPageIntervalSeconds.coerceAtLeast(2) * 1_000L)
        if (safePage < pages.lastIndex || safeSliceIdx < sliceIndexData.sliceCount - 1) {
            turnPage(forward = true)
        } else {
            val edge = latestAutoEdge
            if (edge != null) edge(true) else latestNext()
        }
    }

    fun retryLayoutIfFailed(): Boolean {
        if (!layoutFailed) return false
        layoutFailed = false
        retryNonce++
        return true
    }

    fun handleTapAtFraction(xFraction: Float) {
        if (retryLayoutIfFailed()) return
        if (hasActiveMark) {
            activeSelection = null
            touchWord = null
            touchLayer = null
            onSelectionCleared()
            return
        }
        if (chromeVisible) {
            onTap()
            return
        }
        when {
            xFraction < 0.30f -> turnPage(forward = false)
            xFraction > 0.70f -> turnPage(forward = true)
            else -> onTap()
        }
    }

    val topDp = with(density) { topPadPx.toDp() }
    val bottomDp = with(density) { bottomPadPx.toDp() }
    val marginDp = settings.marginDp.dp
    val viewConfig = LocalViewConfiguration.current
    val turnThresholds = remember(density.density, viewConfig.touchSlop) {
        TurnThresholds(
            commitFraction = DRAG_COMMIT_FRACTION,
            flingVelocityPx = DRAG_FLING_VELOCITY_DP * density.density,
            edgeChapterPx = DRAG_EDGE_CHAPTER_DP * density.density,
            edgeFlickMinPx = viewConfig.touchSlop * 3f,
            edgeDamping = DRAG_EDGE_DAMPING,
            edgeMaxProgress = DRAG_EDGE_MAX,
        )
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    val pageWidthPx = viewportSize.width.toFloat().coerceAtLeast(1f)
    val handleRadiusPx = with(density) { 4.5.dp.toPx() }
    val handleHaloRadiusPx = with(density) { 9.0.dp.toPx() }
    val handleHitRadiusPx = with(density) { 18.dp.toPx() }
    val handleCullMarginPx = with(density) { 28.dp.toPx() }
    val autoTurnBandPx = with(density) { 56.dp.toPx() }

    val latestCurrentPage by rememberUpdatedState(currentPage)
    val latestDisplayed by rememberUpdatedState(displayed)
    val latestLayoutFailed by rememberUpdatedState(layoutFailed)
    // Lightweight refs for coroutines that outlive a recomposition (handle-drag auto-turn).
    val latestLayoutRef = remember { LiveLayoutRef() }
    SideEffect {
        latestLayoutRef.pages = pages
        latestLayoutRef.items = liveItems
    }
    val latestSelection by rememberUpdatedState(activeSelection)
    val latestOnSelectionCleared by rememberUpdatedState(onSelectionCleared)
    val latestSafePage by rememberUpdatedState(safePage)
    val latestPagesSize by rememberUpdatedState(pages.size)
    val latestSafeSliceIdx by rememberUpdatedState(safeSliceIdx)
    val latestSliceCount by rememberUpdatedState(sliceIndexData.sliceCount)
    val latestTranslations by rememberUpdatedState(translations)
    val latestChapter by rememberUpdatedState(chapter)
    val latestOnSelectionChanged by rememberUpdatedState(onSelectionChanged)
    val latestChromeVisible by rememberUpdatedState(chromeVisible)
    val latestTranslationProfile by rememberUpdatedState(translationProfile)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(settings.background.color())
            .clipToBounds()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || latestChromeVisible || hasActiveMarkState.value) {
                    false
                } else {
                    when (ev.key) {
                        Key.DirectionRight, Key.PageDown -> {
                            turnPage(forward = true)
                            true
                        }
                        Key.DirectionLeft, Key.PageUp -> {
                            turnPage(forward = false)
                            true
                        }
                        else -> false
                    }
                }
            }
            .onSizeChanged { viewportSize = it }
            // Passive touch-active tracker (never consumes events) so auto-page pauses on finger press.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    isPointerDown = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        isPointerDown = false
                    }
                }
            }
            .pointerInput(chapter.index, marginPx, topPadPx, bottomPadPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val page = latestCurrentPage ?: return@awaitEachGesture
                    val curSel = latestSelection ?: return@awaitEachGesture
                    val contentW = (viewportSize.width - marginPx * 2).toFloat().coerceAtLeast(1f)
                    val vpTop = topPadPx.toFloat()
                    val vpBottom = (viewportSize.height - bottomPadPx).toFloat()
                    val candidates = ArrayList<HandleHitCandidate>(2)
                    page.slices.forEachIndexed { idx, s ->
                        if (s is PageSlice.TextSlice) {
                            val topY = topPadPx + page.topYOfSlice(idx)
                            for (h in sliceHandlePositions(s, curSel, contentW, handleRadiusPx)) {
                                val clampedY = clampHandleYForViewport(topY + h.pos.y, vpTop, vpBottom, handleCullMarginPx)
                                    ?: continue
                                candidates += HandleHitCandidate(h.role, h.layer, Offset(marginPx + h.pos.x, clampedY))
                            }
                        }
                    }
                    val hit = findNearestHandleHit(down.position, candidates, handleHitRadiusPx)
                        ?: return@awaitEachGesture
                    down.consume()
                    isDraggingHandle = true
                    var role = hit.role
                    var latestPos = down.position
                    var autoTurnJob: Job? = null
                    var autoTurnDir: Boolean? = null
                    var autoTurned = false
                    var workingSelection: ReaderSelection? = curSel
                    var pointerReleased = false
                    var handleMoved = false
                    var dragOrigin: CrossSliceDragOrigin? = null

                    fun restoreDragOrigin() {
                        val origin = dragOrigin ?: return
                        dragOrigin = null
                        pendingSliceLandAtStart = false
                        pendingSliceLandAtEnd = false
                        activeSliceIdx = origin.sliceIndex
                        pageIndex = origin.pageIndex
                        role = origin.role
                        workingSelection = origin.selection
                        activeSelection = origin.selection
                    }

                    fun applyDragToBlock(
                        blocks: List<ReaderItem.TextBlock>,
                        targetKey: String,
                        targetLocalOffset: Int,
                        allowCollapse: Boolean = false,
                    ) {
                        val selNow = workingSelection ?: return
                        val outcome = ReaderSelectionIndex(blocks, latestTranslationProfile)
                            .drag(selNow, role, targetKey, targetLocalOffset, allowCollapse = allowCollapse)
                        when (outcome) {
                            is DragOutcome.Move -> {
                                role = outcome.role
                                workingSelection = outcome.selection
                                activeSelection = outcome.selection
                            }
                            DragOutcome.Collapsed -> {
                                if (allowCollapse) {
                                    workingSelection = null
                                    activeSelection = null
                                    touchWord = null
                                    touchLayer = null
                                    latestOnSelectionCleared()
                                }
                            }
                            DragOutcome.Unchanged -> Unit
                        }
                    }

                    fun applyDragAt(pos: Offset, allowCollapse: Boolean = false) {
                        val activePage = latestCurrentPage ?: return
                        val pagePos = Offset(
                            (pos.x - marginPx).coerceAtLeast(0f),
                            (pos.y - topPadPx).coerceAtLeast(0f),
                        )
                        val target = activePage.resolveSelectionTarget(pagePos, preferredLayer = null) ?: return
                        val blocks = activePage.slices.mapNotNull { (it as? PageSlice.TextSlice)?.item }
                            .distinctBy { it.key }
                        applyDragToBlock(blocks, target.first, target.second, allowCollapse = allowCollapse)
                    }

                    fun updateAutoTurn(pos: Offset) {
                        val h = viewportSize.height.toFloat()
                        val dir: Boolean? = when {
                            pos.y > h - bottomPadPx - autoTurnBandPx -> true
                            pos.y < topPadPx + autoTurnBandPx -> false
                            else -> null
                        }
                        if (dir == autoTurnDir) return
                        autoTurnJob?.cancel()
                        autoTurnJob = null
                        autoTurnDir = dir
                        if (dir == null) {
                            if (dragOrigin != null) restoreDragOrigin()
                            return
                        }
                        autoTurnJob = scope.launch {
                            delay(500L)
                            var step = 0
                            while (true) {
                                val p = latestSafePage
                                val pCount = latestPagesSize
                                val sIdx = latestSafeSliceIdx
                                val sCount = latestSliceCount
                                val turnedLocal = if (dir) {
                                    if (p + 1 < pCount) {
                                        pageIndex = p + 1
                                        reportPageState(latestLayoutRef.pages, latestLayoutRef.items, p + 1, userNav = false)
                                        autoTurned = true
                                        true
                                    } else false
                                } else {
                                    if (p > 0) {
                                        pageIndex = p - 1
                                        reportPageState(latestLayoutRef.pages, latestLayoutRef.items, p - 1, userNav = false)
                                        autoTurned = true
                                        true
                                    } else false
                                }
                                if (turnedLocal) {
                                    delay(48L)
                                    applyDragAt(latestPos)
                                } else {
                                    val targetSlice = if (dir && sIdx + 1 < sCount) sIdx + 1
                                    else if (!dir && sIdx > 0) sIdx - 1
                                    else break
                                    val selBefore = workingSelection ?: break
                                    if (dragOrigin == null) {
                                        dragOrigin = CrossSliceDragOrigin(
                                            sliceIndex = sIdx,
                                            pageIndex = p,
                                            selection = selBefore,
                                            role = role,
                                        )
                                    }
                                    val curBlocks = latestLayoutRef.items.filterIsInstance<ReaderItem.TextBlock>()
                                    ReaderSelectionIndex(curBlocks, latestTranslationProfile).edge(dir)
                                        ?.let { (k, off) -> applyDragToBlock(curBlocks, k, off) }
                                    pendingSliceLandAtStart = dir
                                    pendingSliceLandAtEnd = !dir
                                    activeSliceIdx = targetSlice
                                    pageIndex = 0
                                    snapshotFlow {
                                        val d = latestDisplayed
                                        latestLayoutFailed || (
                                            d != null &&
                                                d.chapterIndex == latestChapter.index &&
                                                d.sliceIndex == targetSlice &&
                                                d.pages.isNotEmpty()
                                            )
                                    }.first { it }
                                    if (latestLayoutFailed) {
                                        restoreDragOrigin()
                                        break
                                    }
                                    val newBlocks = latestLayoutRef.items.filterIsInstance<ReaderItem.TextBlock>()
                                    ReaderSelectionIndex(newBlocks, latestTranslationProfile).entry(dir)
                                        ?.let { (k, off) -> applyDragToBlock(newBlocks, k, off) }
                                    dragOrigin = null
                                    autoTurned = true
                                    applyDragAt(latestPos)
                                }
                                val nextDelay = (620L + 120L * step).coerceAtMost(1200L)
                                step++
                                delay(nextDelay)
                            }
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                pointerReleased = true
                                break
                            }
                            if (change.positionChanged()) {
                                handleMoved = true
                                change.consume()
                                latestPos = change.position
                                applyDragAt(latestPos)
                                updateAutoTurn(latestPos)
                            }
                        }
                    } finally {
                        autoTurnJob?.cancel()
                        isDraggingHandle = false
                        if (dragOrigin != null) {
                            restoreDragOrigin()
                        } else if (pointerReleased && handleMoved && workingSelection != null) {
                            applyDragAt(latestPos, allowCollapse = true)
                        }
                        workingSelection?.let(latestOnSelectionChanged)
                        if (autoTurned) {
                            autoTurned = false
                            reportPageState(latestLayoutRef.pages, latestLayoutRef.items, latestSafePage, userNav = false)
                        }
                    }
                }
            }
            .pointerInput(safePage, safeSliceIdx, pages.size, hasActiveMark, pageTurnEffect, turnThresholds) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var totalDx = 0f
                    var totalDy = 0f
                    var dragging = false
                    var dragDirection = 1 // 1 = forward (next), -1 = backward (prev)
                    var dragEdge = false
                    var dragEpoch = 0L
                    var cancelled = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (dragging) change.consume()
                                break
                            }
                            if (!dragging && change.isConsumed) {
                                cancelled = true
                                break
                            }
                            val delta = change.position - change.previousPosition
                            totalDx += delta.x
                            totalDy += delta.y
                            velocityTracker.addPosition(change.uptimeMillis, change.position)

                            if (!dragging) {
                                val horizontalGate = if (pageTurnEffect == PageTurnEffect.NONE) {
                                    abs(totalDx) > abs(totalDy)
                                } else {
                                    abs(totalDx) >= abs(totalDy) * DRAG_DIRECTION_RATIO
                                }
                                if (abs(totalDx) > slop && horizontalGate) {
                                    if (hasActiveMarkState.value || isDraggingHandle) {
                                        cancelled = true
                                        break
                                    }
                                    if (isAnimatingTurn) finishInFlightTurn()
                                    dragging = true
                                    dragDirection = if (totalDx < 0f) 1 else -1
                                    dragEdge = (dragDirection > 0 && nextPage == null) ||
                                        (dragDirection < 0 && prevPage == null)
                                    isHorizontalDragging = true
                                    if (!latestChromeVisible) {
                                        dragEpoch = beginNavigationSession()
                                    }
                                } else if (abs(totalDy) > slop && abs(totalDy) > abs(totalDx)) {
                                    cancelled = true
                                    break
                                }
                            }

                            if (dragging) {
                                change.consume()
                                if (pageTurnEffect == PageTurnEffect.PARALLEL && !latestChromeVisible) {
                                    val w = viewportSize.width.toFloat().coerceAtLeast(1f)
                                    val progress = turnProgressFor(totalDx, w, dragDirection, dragEdge, turnThresholds)
                                    scope.launch { slideOffsetX.snapTo(-dragDirection * progress * w) }
                                }
                            }
                        }
                    } finally {
                        if (dragging) {
                            isHorizontalDragging = false
                        }
                    }

                    if (!dragging) return@awaitEachGesture
                    val ep = dragEpoch
                    if (cancelled || hasActiveMarkState.value || isDraggingHandle) {
                        if (pageTurnEffect == PageTurnEffect.PARALLEL) {
                            animateTurnBounce(durationMs = 180, epoch = ep)
                        } else if (ep != 0L) {
                            reportPageState(pages, liveItems, safePage, userNav = false, epoch = ep)
                        }
                        return@awaitEachGesture
                    }

                    val w = viewportSize.width.toFloat().coerceAtLeast(1f)
                    val velocityX = velocityTracker.calculateVelocity().x
                    val progress = turnProgressFor(totalDx, w, dragDirection, dragEdge, turnThresholds)

                    if (latestChromeVisible) {
                        if (abs(totalDx) >= slop * 2f) onTap()
                        if (ep != 0L) reportPageState(pages, liveItems, safePage, userNav = false, epoch = ep)
                        return@awaitEachGesture
                    }

                    val release = decideTurnRelease(
                        progress = progress,
                        dx = totalDx,
                        velocityX = velocityX,
                        direction = dragDirection,
                        edgeDrag = dragEdge,
                        thresholds = turnThresholds,
                    )

                    if (pageTurnEffect == PageTurnEffect.NONE) {
                        // Exact Android ReaderPageView NONE mode: page turn only via GestureDetector
                        // onFling — horizontal dominance, >48px raw displacement and a real fling
                        // velocity; slow drags past the commit fraction must NOT turn the page.
                        val fling = shouldCommitNonePageTurn(
                            dx = totalDx,
                            dy = totalDy,
                            velocityX = velocityX,
                            minFlingVelocityPx = NONE_FLING_MIN_VELOCITY_DP * density.density,
                        )
                        if (fling) {
                            commitPageChange(
                                forward = totalDx < 0f,
                                userNav = true,
                                epoch = ep.takeIf { it != 0L } ?: activeNavigationEpoch,
                            )
                        } else if (ep != 0L) {
                            reportPageState(pages, liveItems, safePage, userNav = false, epoch = ep)
                        }
                        return@awaitEachGesture
                    }

                    when (release) {
                        TurnRelease.CHAPTER_EDGE -> {
                            scope.launch { slideOffsetX.snapTo(0f) }
                            commitPageChange(
                                forward = dragDirection > 0,
                                userNav = true,
                                epoch = ep.takeIf { it != 0L } ?: activeNavigationEpoch,
                            )
                        }
                        TurnRelease.COMMIT -> {
                            val settleMs = ((1f - progress) * DRAG_SETTLE_MAX_MS).toInt()
                                .coerceIn(DRAG_SETTLE_MIN_MS, DRAG_SETTLE_MAX_MS)
                            animateTurnSettle(
                                forward = dragDirection > 0,
                                durationMs = settleMs,
                                existingEpoch = ep.takeIf { it != 0L },
                            )
                        }
                        TurnRelease.BOUNCE -> {
                            val bounceMs = (progress * DRAG_SETTLE_MAX_MS).toInt()
                                .coerceIn(DRAG_SETTLE_MIN_MS, DRAG_SETTLE_MAX_MS)
                            animateTurnBounce(durationMs = bounceMs, epoch = ep)
                        }
                    }
                }
            }
            .pointerInput(safePage, safeSliceIdx, pages.size, hasActiveMark, chromeVisible) {
                detectTapGestures { offset ->
                    val w = viewportSize.width.toFloat().coerceAtLeast(1f)
                    handleTapAtFraction(offset.x / w)
                }
            },
    ) {
        val offsetPx = if (pageTurnEffect == PageTurnEffect.PARALLEL) slideOffsetX.value else 0f

        // Adjacent neighbor page rendered side-by-side during PARALLEL slide transition.
        if (offsetPx < -0.5f && nextPage != null) {
            PagedPageSurface(
                page = nextPage,
                chapter = chapter,
                settings = settings,
                translationProfile = translationProfile,
                translationColor = translationColor,
                highlights = highlights,
                activeSelection = null,
                topDp = topDp,
                bottomDp = bottomDp,
                marginDp = marginDp,
                outerViewportWidthPx = pageWidthPx,
                horizontalMarginPx = marginPx.toFloat(),
                translationXPx = offsetPx + pageWidthPx,
                onTap = onTap,
                onTapEdge = ::handleTapAtFraction,
                onClearSelection = {},
                onSelect = { _, _, _ -> },
                onHighlightTapped = { _, _, _ -> },
                onLinkTapped = onLinkTapped,
            )
        } else if (offsetPx > 0.5f && prevPage != null) {
            PagedPageSurface(
                page = prevPage,
                chapter = chapter,
                settings = settings,
                translationProfile = translationProfile,
                translationColor = translationColor,
                highlights = highlights,
                activeSelection = null,
                topDp = topDp,
                bottomDp = bottomDp,
                marginDp = marginDp,
                outerViewportWidthPx = pageWidthPx,
                horizontalMarginPx = marginPx.toFloat(),
                translationXPx = offsetPx - pageWidthPx,
                onTap = onTap,
                onTapEdge = ::handleTapAtFraction,
                onClearSelection = {},
                onSelect = { _, _, _ -> },
                onHighlightTapped = { _, _, _ -> },
                onLinkTapped = onLinkTapped,
            )
        }

        if (currentPage == null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layoutFailed) {
                            Modifier.clickable {
                                layoutFailed = false
                                retryNonce++
                            }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (layoutFailed) HINT_LAYOUT_FAILED else "排版中…",
                    fontSize = 15.sp,
                    color = settings.bodyTextColor.color().copy(alpha = 0.55f),
                )
            }
        } else {
            PagedPageSurface(
                page = currentPage,
                chapter = chapter,
                settings = settings,
                translationProfile = translationProfile,
                translationColor = translationColor,
                highlights = highlights,
                activeSelection = activeSelection,
                topDp = topDp,
                bottomDp = bottomDp,
                marginDp = marginDp,
                outerViewportWidthPx = pageWidthPx,
                horizontalMarginPx = marginPx.toFloat(),
                translationXPx = offsetPx,
                onTap = tap@{
                    if (retryLayoutIfFailed()) return@tap
                    if (hasActiveMark) {
                        activeSelection = null
                        touchWord = null
                        touchLayer = null
                        onSelectionCleared()
                    } else {
                        onTap()
                    }
                },
                onTapEdge = ::handleTapAtFraction,
                onClearSelection = {
                    activeSelection = null
                    touchWord = null
                    touchLayer = null
                    onSelectionCleared()
                },
                onSelect = { sel, word, layer ->
                    touchWord = word
                    touchLayer = layer
                    activeSelection = sel
                    onSelectionChanged(sel)
                },
                onHighlightTapped = { id, word, layer ->
                    touchWord = word
                    touchLayer = layer
                    activeSelection = null
                    onHighlightTapped(id)
                },
                onHighlightLongPressed = { id, word, layer ->
                    touchWord = word
                    touchLayer = layer
                    activeSelection = null
                    onHighlightLongPressed(id)
                },
                onLinkTapped = onLinkTapped,
            )
        }

        if (currentPage != null && activeSelection != null && abs(offsetPx) < 0.5f && viewportSize.width > 0) {
            val contentW = (viewportSize.width - marginPx * 2).toFloat().coerceAtLeast(1f)
            val handles = ArrayList<HandleHitCandidate>(2)
            currentPage.slices.forEachIndexed { idx, s ->
                if (s is PageSlice.TextSlice) {
                    val topY = topPadPx + currentPage.topYOfSlice(idx)
                    for (h in sliceHandlePositions(s, activeSelection, contentW, handleRadiusPx)) {
                        handles += HandleHitCandidate(h.role, h.layer, Offset(marginPx + h.pos.x, topY + h.pos.y))
                    }
                }
            }
            SelectionHandlesOverlay(
                handles = handles,
                viewportTopPx = topPadPx.toFloat(),
                viewportBottomPx = (viewportSize.height - bottomPadPx).toFloat(),
                handleRadiusPx = handleRadiusPx,
                handleHaloRadiusPx = handleHaloRadiusPx,
                cullMarginPx = handleCullMarginPx,
            )
        }

        // True floating overlay toolbar (0px layout shift), matching Android SelectionActionMenu.
        if (currentPage != null && selectionActionsVisible && !isDraggingHandle && !isPointerDown && abs(offsetPx) < 0.5f && viewportSize.width > 0) {
            val savedMode = selectedHighlights.isNotEmpty()
            val sel = activeSelection
            if (savedMode || sel != null) {
                val marginPxF = marginPx.toFloat()
                val topPadPxF = topPadPx.toFloat()
                val viewport = Rect(
                    left = marginPxF,
                    top = topPadPxF,
                    right = (viewportSize.width.toFloat() - marginPxF).coerceAtLeast(marginPxF),
                    bottom = (viewportSize.height.toFloat() - bottomPadPx).coerceAtLeast(topPadPxF),
                )
                val visibleSlices = currentPage.slices.mapIndexedNotNull { idx, s ->
                    if (s is PageSlice.TextSlice) s to (topPadPxF + currentPage.topYOfSlice(idx)) else null
                }
                val anchor = resolveSelectionMenuAnchor(
                    visibleSlicesInOrder = visibleSlices,
                    savedMode = savedMode,
                    selectedHighlights = selectedHighlights,
                    selection = sel,
                    translationProfile = translationProfile,
                    viewport = viewport,
                )
                if (anchor != null) {
                    val overlap = !savedMode && sel != null &&
                        selectionOverlapsSaved(sel, highlights, liveItems, translationProfile)
                    val actions = selectionActions(saved = savedMode, overlap = overlap, readOnly = readOnlyQuery)
                    val placement = placeSelectionToolbar(
                        anchor = anchor,
                        actionCount = actions.size,
                        viewportWidthPx = viewportSize.width.toFloat(),
                        viewportHeightPx = viewportSize.height.toFloat(),
                        marginPx = marginPxF,
                        topBoundPx = topPadPxF,
                        bottomBoundPx = bottomPadPx.toFloat(),
                        density = density.density,
                    )
                    if (placement != null) {
                        FloatingSelectionToolbar(
                            actions = actions,
                            placement = placement,
                            onAction = { action ->
                                if (action == SelectionAction.QUERY) {
                                    val lookup = if (savedMode) {
                                        buildSavedHighlightsLookup(selectedHighlights, liveItems, translationProfile, touchWord)
                                    } else if (sel != null) {
                                        buildSelectionLookup(sel, liveItems, touchLayer = touchLayer, touchWord = touchWord)
                                    } else null
                                    if (lookup != null) onSelectionLookup(lookup)
                                } else {
                                    onSelectionAction(action)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PagedPageSurface(
    page: PaginatedPage,
    chapter: Chapter,
    settings: ReaderSettings,
    translationProfile: String,
    translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    highlights: List<HighlightSpan>,
    activeSelection: ReaderSelection?,
    topDp: Dp,
    bottomDp: Dp,
    marginDp: Dp,
    outerViewportWidthPx: Float,
    horizontalMarginPx: Float,
    translationXPx: Float,
    onTap: () -> Unit,
    onTapEdge: (Float) -> Unit,
    onClearSelection: () -> Unit,
    onSelect: (ReaderSelection, String?, HighlightAnchorLayer) -> Unit,
    onHighlightTapped: (Long, String?, HighlightAnchorLayer) -> Unit,
    onHighlightLongPressed: (Long, String?, HighlightAnchorLayer) -> Unit = { _, _, _ -> },
    onLinkTapped: (target: String, kind: LinkKind) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = translationXPx }
            .background(settings.background.color())
            .padding(top = topDp, bottom = bottomDp, start = marginDp, end = marginDp),
    ) {
        page.slices.forEach { slice ->
            ReaderSliceView(
                slice = slice,
                chapter = chapter,
                settings = settings,
                translationProfile = translationProfile,
                translationColor = translationColor,
                highlights = highlights,
                activeSelection = activeSelection,
                onTap = onTap,
                onTapEdge = onTapEdge,
                outerViewportWidthPx = outerViewportWidthPx,
                horizontalMarginPx = horizontalMarginPx,
                onClearSelection = onClearSelection,
                onSelect = onSelect,
                onHighlightTapped = onHighlightTapped,
                onHighlightLongPressed = onHighlightLongPressed,
                onLinkTapped = onLinkTapped,
            )
        }
    }
}

private fun findPageForDestination(
    pages: List<PaginatedPage>,
    items: List<ReaderItem>,
    destination: ReaderDestination,
    currentProfile: String,
    originalParagraphs: List<String> = emptyList(),
): Int = when (destination) {
    ReaderDestination.ChapterStart -> 0
    ReaderDestination.ChapterEnd -> lastContentPage(pages)
    is ReaderDestination.SourcePosition -> {
        val resolved = resolveJumpTargetInItems(items, destination, currentProfile, originalParagraphs)
        if (resolved != null) {
            val targetItem = items.getOrNull(resolved.first)
            if (targetItem is ReaderItem.TextBlock) {
                lastPageAtOrBeforeOffset(pages, targetItem.key, resolved.second)
                    ?: findPageForPosition(pages, destination.paragraph, destination.offset)
            } else {
                pages.indexOfFirst { p -> p.slices.any { it.item.key == targetItem?.key } }
                    .takeIf { it >= 0 }
                    ?: findPageForPosition(pages, destination.paragraph, destination.offset)
            }
        } else {
            findPageForPosition(pages, destination.paragraph, destination.offset)
        }
    }
}

private fun findPageForSelection(
    pages: List<PaginatedPage>,
    selection: ReaderSelection,
): Int? {
    val first = selection.segments.firstOrNull() ?: return null
    var result: Int? = null
    for (pIdx in pages.indices) {
        for (slice in pages[pIdx].slices) {
            if (slice is PageSlice.TextSlice &&
                slice.item.selectable &&
                !slice.item.isNoteSurface &&
                slice.item.paragraphIndex == first.paragraphIndex &&
                slice.item.layer == first.layer &&
                slice.displayCharStart <= slice.item.toDisplayOffset(first.startOffset)
            ) {
                result = pIdx
            }
        }
    }
    return result
}

private fun lastPageAtOrBeforeOffset(
    pages: List<PaginatedPage>,
    itemKey: String,
    localOffset: Int,
): Int? {
    var result: Int? = null
    var firstSeen: Int? = null
    for (pIdx in pages.indices) {
        for (slice in pages[pIdx].slices) {
            if (slice is PageSlice.TextSlice && slice.item.key == itemKey) {
                if (firstSeen == null) firstSeen = pIdx
                if (slice.displayCharStart <= localOffset) {
                    result = pIdx
                }
            }
        }
    }
    return result ?: firstSeen
}

private fun restorePageMatchingAndroid(
    pages: List<PaginatedPage>,
    livePosition: Pair<Int, Int>,
    liveTopAnchor: ReaderContentAnchor?,
): Int {
    val p = findPageForPosition(pages, livePosition.first, livePosition.second)
    val page = pages.getOrNull(p)
    if (page != null) {
        val inside = page.slices.any { slice ->
            slice is PageSlice.TextSlice &&
                slice.item.isBodyContentItem() &&
                slice.item.paragraphIndex == livePosition.first &&
                livePosition.second >= slice.charStart &&
                livePosition.second < slice.charEnd
        }
        if (inside) return p
    }
    if (liveTopAnchor != null) {
        return findPageForContentAnchor(pages, liveTopAnchor)
    }
    return p
}

/**
 * Exact 1:1 port of Android `contentOffsetOf` + `pageForContentOffset`:
 * resolves the target `(key, layer, localOffset)` first, then returns the LAST page whose
 * `displayCharStart <= targetOff` (eliminating boundary off-by-one and `sameKeyLayer` jump-to-start bugs).
 */
private fun findPageForContentAnchor(
    pages: List<PaginatedPage>,
    anchor: ReaderContentAnchor,
): Int {
    if (pages.isEmpty()) return 0
    val targetLayer = if (anchor.translated) {
        org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION
    } else {
        org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL
    }

    fun matchBlock(layer: org.ao3reader.core.model.HighlightAnchorLayer, useExactOffset: Boolean): Int? {
        var result: Int? = null
        var firstSeen: Int? = null
        for (pIdx in pages.indices) {
            for (slice in pages[pIdx].slices) {
                if (slice is PageSlice.TextSlice &&
                    slice.item.translationKey == anchor.key &&
                    slice.item.layer == layer
                ) {
                    if (firstSeen == null) firstSeen = pIdx
                    val targetOff = when {
                        useExactOffset -> anchor.offset.coerceIn(0, (slice.item.text.length - 1).coerceAtLeast(0))
                        layer == org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL ->
                            anchor.sourceOffset.coerceIn(0, (slice.item.text.length - 1).coerceAtLeast(0))
                        slice.item.sourceLength != null -> {
                            val srcLen = slice.item.sourceLength ?: 0
                            scaleProportionalOffset(anchor.sourceOffset, srcLen, slice.item.text.length)
                        }
                        else -> 0
                    }
                    if (slice.displayCharStart <= targetOff) {
                        result = pIdx
                    }
                }
            }
        }
        return result ?: firstSeen
    }

    matchBlock(targetLayer, useExactOffset = true)?.let { return it }
    matchBlock(org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL, useExactOffset = false)?.let { return it }
    matchBlock(org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION, useExactOffset = false)?.let { return it }
    val para = contentKeyParagraph(anchor.key) ?: 0
    val srcOff = anchor.sourceOffset + contentKeyParagraphStart(anchor.key)
    return findPageForPosition(pages, para, srcOff)
}

private fun findPageForPosition(
    pages: List<PaginatedPage>,
    paragraph: Int,
    offset: Int,
): Int {
    if (pages.isEmpty()) return 0
    if (paragraph <= 0 && offset <= 0) return 0
    // Exact 1:1 port of Android pageForPosition: pick the LAST page whose body slice starts
    // at or before (paragraph, offset), avoiding inclusive-charEnd off-by-one at page breaks.
    var matchedPage: Int? = null
    var firstParaPage: Int? = null
    for (pIdx in pages.indices) {
        for (slice in pages[pIdx].slices) {
            if (!slice.item.isBodyContentItem()) continue
            if (slice.item.paragraphIndex == paragraph) {
                if (firstParaPage == null) firstParaPage = pIdx
                when (slice) {
                    is PageSlice.TextSlice -> {
                        val isTr = slice.item.layer == org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION
                        val origStart = if (isTr) {
                            contentKeyParagraphStart(slice.item.translationKey.orEmpty())
                        } else {
                            slice.item.paragraphOffset
                        }
                        val sliceStartOrig = if (!isTr) {
                            origStart + slice.displayCharStart
                        } else {
                            val srcLen = slice.item.sourceLength
                            if (srcLen != null) {
                                origStart + scaleProportionalOffset(slice.displayCharStart, slice.item.text.length, srcLen)
                            } else {
                                origStart
                            }
                        }
                        if (sliceStartOrig <= offset) matchedPage = pIdx
                    }
                    is PageSlice.AtomicSlice -> matchedPage = pIdx
                }
            }
        }
    }
    if (matchedPage != null) return matchedPage
    if (firstParaPage != null) return firstParaPage
    val byPara = pages.indexOfFirst { page ->
        page.slices.any { it.item.isBodyContentItem() && it.item.paragraphIndex >= paragraph }
    }
    return if (byPara >= 0) byPara else lastContentPage(pages)
}
