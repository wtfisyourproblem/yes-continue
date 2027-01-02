package org.ao3reader.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.math.abs
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.setIosEdgeSwipeBackEnabled
import org.ao3reader.ui.common.color
import kotlin.math.roundToInt

private const val SCROLL_EDGE_OVERSCROLL_DP = 192f
private const val SCROLL_EDGE_MIN_HOLD_MS = 300L
private const val SCROLL_EDGE_UNLOCK_MS = 600L
private const val SCROLL_EDGE_DAMPING = 0.45f
private const val SCROLL_EDGE_MAX_PULL_DP = 90f
private const val SCROLL_EDGE_HINT_MIN_FRACTION = 0.75f
private const val SCROLL_EDGE_SETTLE_MS = 150
private const val SCROLL_REPORT_DEBOUNCE_MS = 300L
private const val SCROLL_HINT_LAYOUT_FAILED = "本章排版失败，点一下重试"

private const val LONG_BLOCK_PREMEASURE_CHARS = 4000

private class ScrollTextSliceCacheEntry(
    val contentWidthPx: Int,
    val fontScalePxPerSp: Float,
    val slice: PageSlice.TextSlice,
)

private data class TargetBlockAt(
    val key: String,
    val topY: Float,
    val slice: PageSlice.TextSlice,
)

@Composable
internal fun ScrollingReader(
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
    jumpToken: Int,
    onPositionChanged: (paragraphIndex: Int, characterOffset: Int) -> Unit,
    onTailVisible: (chapterIndex: Int, atTail: Boolean) -> Unit = { _, _ -> },
    onSliceInfo: (sliceIndex: Int, sliceCount: Int) -> Unit = { _, _ -> },
    onNeedTranslations: (ReaderTranslationScope) -> Unit,
    onTap: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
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
    LaunchedEffect(Unit) { setIosEdgeSwipeBackEnabled(true) }

    val platformContext = LocalPlatformContext.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val listState = rememberLazyListState()
    var activeSelection by remember(chapter.index) { mutableStateOf(initialSelection) }
    var appliedInitial by remember(chapter.index) { mutableStateOf(false) }
    var lastHandledNavId by remember(chapter.index) { mutableLongStateOf(-1L) }
    var lastHandledJumpToken by remember(chapter.index) { mutableIntStateOf(jumpToken) }
    var pendingJumpDest by remember(chapter.index) { mutableStateOf<ReaderDestination?>(null) }

    // Scroll anchor tracked continuously so translation insertion / reflow preserves visual position.
    var anchorItemKey by remember(chapter.index) { mutableStateOf<String?>(null) }
    var anchorContent by remember(chapter.index) { mutableStateOf<ReaderContentAnchor?>(null) }
    var anchorParagraph by remember(chapter.index) { mutableIntStateOf(0) }
    var anchorScrollOffset by remember(chapter.index) { mutableIntStateOf(0) }
    // Exact Android ScrollReaderView pinnedToBottom lock.
    var pinnedToBottom by remember(chapter.index) {
        mutableStateOf(initialDestination == ReaderDestination.ChapterEnd)
    }
    // Sentinel preventing scrollSnapshot from overwriting saved anchor before reflow scrollToItem completes.
    var settledItems by remember(chapter.index) { mutableStateOf<List<ReaderItem>?>(null) }

    val marginPx = with(density) { settings.marginDp.dp.roundToPx() }
    val contentWidthPx = (viewportSize.width - marginPx * 2).coerceAtLeast(0)
    val fontSizePx = with(density) { settings.fontSizeSp.sp.toPx() }
    val fontScalePxPerSp = with(density) { 1.sp.toPx() }
    val chapterRevision = remember(chapter) { chapter.hashCode() }
    val surfaceColor = settings.background.color()
    val wordCache = remember(textMeasurer, settings.layoutSignature(), bodyFonts.key, platformContext) {
        WordMeasureCache(textMeasurer, platformContext)
    }

    // 60k-char chapter slicing matching Android ScrollReaderView so huge chapters translate per-slice.
    val sliceIndexData = remember(chapter) { ChapterSliceIndexCache.indexOf(chapter) }
    var activeSliceIdx by remember(chapter.index) { mutableIntStateOf(0) }
    val safeSliceIdx = activeSliceIdx.coerceIn(0, (sliceIndexData.sliceCount - 1).coerceAtLeast(0))
    val activeSlice = sliceIndexData.slices.getOrNull(safeSliceIdx)
    val nextSlice = sliceIndexData.slices.getOrNull(safeSliceIdx + 1)
    var pendingSliceLandAtStart by remember(chapter.index) { mutableStateOf(false) }
    var pendingSliceLandAtEnd by remember(chapter.index) { mutableStateOf(false) }
    var pendingSliceUserNav by remember(chapter.index) { mutableStateOf(false) }

    var isDraggingHandle by remember(chapter.index) { mutableStateOf(false) }
    var isPointerDown by remember { mutableStateOf(false) }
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
    val selectedHighlights = remember(highlights) { highlights.filter { it.selected && !it.searchResult } }
    val hasActiveMark = activeSelection != null || selectedHighlights.isNotEmpty()
    val hasActiveMarkState = rememberUpdatedState(hasActiveMark)
    var layoutFailed by remember(chapter.index, safeSliceIdx) { mutableStateOf(false) }
    var retryNonce by remember(chapter.index, safeSliceIdx) { mutableIntStateOf(0) }
    var lastHandledRetryNonce by remember(chapter.index, safeSliceIdx) { mutableIntStateOf(-1) }
    var navigationEpoch by remember { mutableLongStateOf(0L) }
    var activeNavigationEpoch by remember { mutableLongStateOf(0L) }

    val latestPos by rememberUpdatedState(onPositionChanged)
    val latestTail by rememberUpdatedState(onTailVisible)
    val latestSlice by rememberUpdatedState(onSliceInfo)
    val latestNeedTranslations by rememberUpdatedState(onNeedTranslations)
    val latestLayoutFinished by rememberUpdatedState(onLayoutFinished)
    val latestDestinationApplied by rememberUpdatedState(onDestinationApplied)
    val latestPrevChapter by rememberUpdatedState(onPreviousChapter)
    val latestNextChapter by rememberUpdatedState(onNextChapter)
    val latestSafeSliceIdx by rememberUpdatedState(safeSliceIdx)
    val latestSliceCount by rememberUpdatedState(sliceIndexData.sliceCount)

    // Android ScrollReaderView.scrollAtTail(): last item visible AND no further scroll possible
    // (`scrollY >= maxScroll - 2`). The old `lastIdx >= lastIndex - 1` heuristic marked a chapter
    // read while the final long paragraph was still partially off-screen.
    fun isAtChapterTail(targetItems: List<ReaderItem>, lastVisibleIdx: Int): Boolean {
        if (latestSafeSliceIdx != latestSliceCount - 1) return false
        if (targetItems.isEmpty()) return false
        if (lastVisibleIdx < targetItems.lastIndex) return false
        return !listState.canScrollForward
    }

    // Gate 4: Slice-filtered content-signature deduplication + 500ms coalescing + Gate 5/6 idle atomic swap.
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
    val contentKey = remember(structKey, translationSig) { structKey to translationSig }

    var items by remember(chapter.index, safeSliceIdx) { mutableStateOf<List<ReaderItem>>(emptyList()) }
    var lastAppliedContentKey by remember(chapter.index, safeSliceIdx) { mutableStateOf<Any?>(null) }
    var lastBuiltStructKey by remember(chapter.index, safeSliceIdx) { mutableStateOf<Any?>(null) }
    var lastHandledNowToken by remember(chapter.index) { mutableLongStateOf(-1L) }

    // Single stable slice cache for the whole component lifetime. Previously this was
    // `remember(items, contentWidthPx, ...) { HashMap() }`, which created a NEW map on every
    // layout generation; a still-running rebuild coroutine held the OLD map reference and could
    // resolve landing targets against stale measurements. A stable map updated in place (each
    // item's Lazy `remember` overwrites its entry whenever its measurement inputs change) makes
    // every reader observe the same cache generation.
    val measuredTextSlices = remember { HashMap<String, ScrollTextSliceCacheEntry>() }
    // Never return a cached slice measured for a different width, font scale, or item instance
    // (e.g. before the Lazy `remember` for a rebuilt item has re-run and overwritten its entry).
    fun cachedTextSlice(item: ReaderItem): PageSlice.TextSlice? {
        val entry = measuredTextSlices[item.key] ?: return null
        if (entry.contentWidthPx != contentWidthPx || entry.fontScalePxPerSp != fontScalePxPerSp) return null
        if (entry.slice.measured.item !== item) return null
        return entry.slice
    }

    fun measureScrollTextSlice(item: ReaderItem.TextBlock): PageSlice.TextSlice {
        val blockNaturalH = wordCache.naturalLineHeight(item.bodyFont, fontSizePx)
        val blockLineH = ReaderType.lineHeightOf(
            kind = item.blockKind,
            fontPx = fontSizePx,
            bodyLineHeightPx = blockNaturalH * item.lineHeightMultiplier,
        )
        val gapPx = blockLineH.roundToInt().coerceAtLeast(1)
        val layout = measureTextBlock(
            item = item,
            textMeasurer = textMeasurer,
            wordCache = wordCache,
            contentWidthPx = contentWidthPx,
            fontScalePxPerSp = fontScalePxPerSp,
            platformContext = platformContext,
            baseFontSizePx = fontSizePx,
        )
        val last = (layout.lineCount - 1).coerceAtLeast(0)
        return PageSlice.TextSlice(
            measured = MeasuredItem.MeasuredText(item, layout, gapPx),
            startLine = 0,
            endLine = last,
            topPx = 0f,
            bottomPx = layout.getLineBottom(last),
            gapAfterPx = gapPx,
        )
    }

    /** Cache-first lookup with synchronous main-thread fallback so handles/toolbar never vanish on a miss. */
    fun resolveScrollTextSlice(item: ReaderItem.TextBlock): PageSlice.TextSlice? {
        cachedTextSlice(item)?.let { return it }
        if (contentWidthPx <= 0) return null
        val slice = runCatching { measureScrollTextSlice(item) }.getOrNull() ?: return null
        measuredTextSlices[item.key] = ScrollTextSliceCacheEntry(
            contentWidthPx = contentWidthPx,
            fontScalePxPerSp = fontScalePxPerSp,
            slice = slice,
        )
        return slice
    }
    val hrHeight = (24f * density.density).roundToInt()
    val topDp = with(density) { topInsetPx.toDp() } + 12.dp
    val bottomDp = with(density) { bottomInsetPx.toDp() } + 6.dp
    val topPadPx = with(density) { topDp.roundToPx() }
    val bottomPadPx = with(density) { bottomDp.roundToPx() }
    val contentHeightPx = (viewportSize.height - topPadPx - bottomPadPx).coerceAtLeast(1)
    val bodyLineHeightPx = remember(items, wordCache, fontSizePx) {
        resolveBodyLineHeightPx(items, wordCache, fontSizePx)
    }

    fun measureItemTotalHeightPx(item: ReaderItem): Int = when (item) {
        is ReaderItem.TextBlock -> {
            val cached = cachedTextSlice(item)
            if (cached != null) {
                cached.heightPx + cached.gapAfterPx
            } else {
                val blockNaturalH = wordCache.naturalLineHeight(item.bodyFont, fontSizePx)
                val blockLineH = ReaderType.lineHeightOf(
                    kind = item.blockKind,
                    fontPx = fontSizePx,
                    bodyLineHeightPx = blockNaturalH * item.lineHeightMultiplier,
                )
                val gapPx = blockLineH.roundToInt().coerceAtLeast(1)
                val layout = if (contentWidthPx > 0) {
                    runCatching {
                        measureTextBlock(
                            item = item,
                            textMeasurer = textMeasurer,
                            wordCache = wordCache,
                            contentWidthPx = contentWidthPx,
                            fontScalePxPerSp = fontScalePxPerSp,
                            platformContext = platformContext,
                            baseFontSizePx = fontSizePx,
                        )
                    }.getOrNull()
                } else null
                val textH = if (layout != null && layout.lineCount > 0) {
                    kotlin.math.ceil(layout.getLineBottom(layout.lineCount - 1)).toInt().coerceAtLeast(1)
                } else {
                    blockLineH.roundToInt().coerceAtLeast(1)
                }
                textH + gapPx
            }
        }
        is ReaderItem.HorizontalRule -> hrHeight + blockGapPx(item, bodyLineHeightPx)
        is ReaderItem.ImageBlock -> {
            readerImageBox(item.image, contentWidthPx, contentHeightPx).heightPx +
                blockGapPx(item, bodyLineHeightPx)
        }
    }

    // Line- & character-level semantic anchor matching Android ScrollReaderView.currentContentAnchor:
    // stores `viewportOffsetPx = lineTop - scrollOffPx` (<= 0), measuring on demand if uncached.
    // If scrollOffPx falls inside the trailing paragraph gap, advances to the next item's line 0.
    fun itemAnchorAt(targetItems: List<ReaderItem>, itemIdx: Int, scrollOffPx: Int): Pair<Int, ReaderContentAnchor> {
        val safeIdx = itemIdx.coerceIn(0, (targetItems.size - 1).coerceAtLeast(0))
        val item = targetItems[safeIdx]
        val safeOff = scrollOffPx.coerceAtLeast(0)
        if (item is ReaderItem.TextBlock) {
            val isTr = item.layer == org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION
            val layout = cachedTextSlice(item)?.measured?.layout ?: if (contentWidthPx > 0) {
                runCatching {
                    measureTextBlock(
                        item = item,
                        textMeasurer = textMeasurer,
                        wordCache = wordCache,
                        contentWidthPx = contentWidthPx,
                        fontScalePxPerSp = fontScalePxPerSp,
                        platformContext = platformContext,
                        baseFontSizePx = fontSizePx,
                    )
                }.getOrNull()
            } else {
                null
            }
            if (layout != null && layout.lineCount > 0) {
                val lastBottom = layout.getLineBottom(layout.lineCount - 1)
                if (safeOff >= lastBottom && safeIdx + 1 < targetItems.size) {
                    return itemAnchorAt(targetItems, safeIdx + 1, 0)
                }
                var targetLine = layout.lineCount - 1
                for (l in 0 until layout.lineCount) {
                    if (layout.getLineBottom(l) > safeOff) {
                        targetLine = l
                        break
                    }
                }
                val charOff = layout.getLineStart(targetLine)
                val viewportOffPx = (layout.getLineTop(targetLine) - safeOff).roundToInt()
                val srcOff = if (!isTr) {
                    charOff
                } else {
                    item.sourceLength?.let { srcLen ->
                        scaleProportionalOffset(charOff, item.text.length, srcLen)
                    } ?: 0
                }
                val key = item.translationKey ?: "${chapter.index}:${item.paragraphIndex.coerceAtLeast(0)}"
                return safeIdx to ReaderContentAnchor(
                    key = key,
                    translated = isTr,
                    offset = charOff,
                    viewportOffsetPx = viewportOffPx,
                    sourceOffset = srcOff,
                )
            }
            val key = item.translationKey ?: "${chapter.index}:${item.paragraphIndex.coerceAtLeast(0)}"
            return safeIdx to ReaderContentAnchor(
                key = key,
                translated = isTr,
                offset = 0,
                viewportOffsetPx = -safeOff,
                sourceOffset = 0,
            )
        }
        val key = item.translationKey ?: "${chapter.index}:${item.paragraphIndex.coerceAtLeast(0)}"
        return safeIdx to ReaderContentAnchor(
            key = key,
            translated = false,
            offset = 0,
            viewportOffsetPx = -safeOff,
            sourceOffset = 0,
        )
    }

    /**
     * Exact 1:1 port of Android `ScrollReaderView.positionAt` / `sourceProgressAt`:
     * - Body paragraph -> `(para, partStart + sourceOffset)`
     * - Image / audio body block -> `(paragraphIndex, 0)`
     * - Front matter (title / summary / notes) -> `(0, 0)`
     * - Back matter (end notes / afterword) -> end of last preceding body paragraph
     */
    fun sourcePositionAt(targetItems: List<ReaderItem>, itemIdx: Int, scrollOffPx: Int): Pair<Int, Int> {
        if (targetItems.isEmpty()) return 0 to 0
        val (resolvedIdx, anchor) = itemAnchorAt(targetItems, itemIdx, scrollOffPx)
        val item = targetItems[resolvedIdx]
        val para = item.translationKey?.let(::contentKeyParagraph)
        if (para != null) {
            return para to (anchor.sourceOffset + contentKeyParagraphStart(item.translationKey!!))
        }
        if (item.isBodyContentItem()) {
            return item.paragraphIndex to 0
        }
        return precedingBodyEndPosition(targetItems, item.key)
    }

    fun visibleContentRange(targetItems: List<ReaderItem>, fallbackIdx: Int): Pair<Int, Int> {
        if (targetItems.isEmpty()) return 0 to 0
        val layoutInfo = listState.layoutInfo
        val contentEnd = (layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding).coerceAtLeast(1)
        val lo = listState.firstVisibleItemIndex.coerceIn(0, targetItems.lastIndex)
        var hi = lo
        for (vi in layoutInfo.visibleItemsInfo) {
            if (vi.index !in targetItems.indices) continue
            if (vi.offset + vi.size > 0 && vi.offset < contentEnd) {
                if (vi.index > hi) hi = vi.index
            }
        }
        return lo to hi.coerceIn(lo, targetItems.lastIndex)
    }

    // Gate 1: Report ONLY currently visible items inside the content viewport (no off-screen lookahead).
    fun buildScopeForRange(
        targetItems: List<ReaderItem>,
        firstIdx: Int,
        lastIdx: Int,
        userNav: Boolean,
        epoch: Long = activeNavigationEpoch,
    ): ReaderTranslationScope? {
        if (targetItems.isEmpty()) return null
        val lo = firstIdx.coerceIn(0, targetItems.lastIndex)
        val hi = lastIdx.coerceIn(lo, targetItems.lastIndex)
        val scrollOff = listState.firstVisibleItemScrollOffset
        val (_, anchor) = itemAnchorAt(targetItems, lo, scrollOff)
        val srcPos = sourcePositionAt(targetItems, lo, scrollOff)
        val keys = buildSet {
            for (i in lo..hi) {
                targetItems[i].translationKey?.let(::add)
            }
        }
        return ReaderTranslationScope(
            chapterIndex = chapter.index,
            contentRevision = chapterRevision,
            keys = keys,
            activate = true,
            anchor = anchor,
            sourcePosition = srcPos,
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

    /** Resolves (itemIndex, scrollOffsetPx) for [anchor], scaling offsets proportionally across layers. */
    fun resolveAnchorScrollTarget(
        targetItems: List<ReaderItem>,
        anchor: ReaderContentAnchor,
    ): Pair<Int, Int>? {
        val targetLayer = if (anchor.translated) {
            org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION
        } else {
            org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL
        }
        val exactIdx = targetItems.indexOfFirst {
            it is ReaderItem.TextBlock && it.translationKey == anchor.key && it.layer == targetLayer
        }
        val idx = when {
            exactIdx >= 0 -> exactIdx
            else -> targetItems.indexOfFirst {
                it is ReaderItem.TextBlock &&
                    it.translationKey == anchor.key &&
                    it.layer == org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL
            }.takeIf { it >= 0 }
                ?: targetItems.indexOfFirst { it.translationKey == anchor.key }.takeIf { it >= 0 }
                ?: contentKeyParagraph(anchor.key)?.let { para ->
                    targetItems.indexOfFirst { it.isBodyContentItem() && it.paragraphIndex >= para }.takeIf { it >= 0 }
                }
        } ?: return null

        val item = targetItems[idx]
        if (item !is ReaderItem.TextBlock || contentWidthPx <= 0) {
            return idx to (-anchor.viewportOffsetPx).coerceAtLeast(0)
        }
        val targetOff = when {
            exactIdx >= 0 -> anchor.offset.coerceIn(0, (item.text.length - 1).coerceAtLeast(0))
            item.layer == org.ao3reader.core.model.HighlightAnchorLayer.ORIGINAL ->
                anchor.sourceOffset.coerceIn(0, (item.text.length - 1).coerceAtLeast(0))
            item.sourceLength != null ->
                scaleProportionalOffset(anchor.sourceOffset, item.sourceLength, item.text.length)
            else -> 0
        }
        if (targetOff <= 0) return idx to (-anchor.viewportOffsetPx).coerceAtLeast(0)
        val layout = cachedTextSlice(item)?.measured?.layout ?: runCatching {
            measureTextBlock(
                item = item,
                textMeasurer = textMeasurer,
                wordCache = wordCache,
                contentWidthPx = contentWidthPx,
                fontScalePxPerSp = fontScalePxPerSp,
                platformContext = platformContext,
                baseFontSizePx = fontSizePx,
            )
        }.getOrNull()
        val pxOff = if (layout != null && layout.lineCount > 0) {
            val line = layout.getLineForOffset(targetOff.coerceIn(0, layout.textLength))
            // Exact Android scrollForContentAnchor formula: lineTop - viewportOffsetPx.
            (layout.getLineTop(line) - anchor.viewportOffsetPx).roundToInt().coerceAtLeast(0)
        } else {
            (-anchor.viewportOffsetPx).coerceAtLeast(0)
        }
        return idx to pxOff
    }

    fun resolveDestinationScrollTarget(
        targetItems: List<ReaderItem>,
        dest: ReaderDestination,
    ): Pair<Int, Int> = when (dest) {
        ReaderDestination.ChapterStart -> 0 to 0
        ReaderDestination.ChapterEnd -> targetItems.lastIndex to 0
        is ReaderDestination.SourcePosition -> {
            val resolved = resolveJumpTargetInItems(targetItems, dest, translationProfile, chapter.paragraphs)
            if (resolved == null) {
                val idx = targetItems.indexOfFirst { it.isBodyContentItem() && it.paragraphIndex >= dest.paragraph }
                (if (idx >= 0) idx else 0) to 0
            } else {
                val (itemIdx, localOff) = resolved
                val item = targetItems.getOrNull(itemIdx)
                if (item is ReaderItem.TextBlock && contentWidthPx > 0) {
                    val layout = cachedTextSlice(item)?.measured?.layout ?: runCatching {
                        measureTextBlock(
                            item = item,
                            textMeasurer = textMeasurer,
                            wordCache = wordCache,
                            contentWidthPx = contentWidthPx,
                            fontScalePxPerSp = fontScalePxPerSp,
                            platformContext = platformContext,
                            baseFontSizePx = fontSizePx,
                        )
                    }.getOrNull()
                    if (layout != null && layout.lineCount > 0) {
                        val line = layout.getLineForOffset(localOff.coerceIn(0, layout.textLength))
                        val top = layout.getLineTop(line)
                        val lead = if (dest.leadLines > 0) {
                            (layout.getLineBottom(line) - top).coerceAtLeast(1f) * dest.leadLines
                        } else 0f
                        if (top >= lead) {
                            itemIdx to (top - lead).roundToInt()
                        } else {
                            // Cross paragraph boundaries upward to preserve full leadLines context
                            // above the target match/note (exact 1:1 match with Android ScrollReaderView).
                            var remaining = lead - top
                            var curIdx = itemIdx
                            var landed = 0 to 0
                            var placed = false
                            while (curIdx > 0 && remaining > 0f) {
                                curIdx--
                                val prevH = measureItemTotalHeightPx(targetItems[curIdx]).toFloat()
                                if (prevH >= remaining) {
                                    landed = curIdx to (prevH - remaining).roundToInt().coerceAtLeast(0)
                                    placed = true
                                    break
                                }
                                remaining -= prevH
                            }
                            if (placed) landed else 0 to 0
                        }
                    } else {
                        itemIdx to 0
                    }
                } else {
                    itemIdx to 0
                }
            }
        }
    }

    suspend fun scrollToChapterBottom(targetItems: List<ReaderItem>) {
        if (targetItems.isEmpty()) return
        val lastIdx = targetItems.lastIndex
        listState.scrollToItem(lastIdx, 0)
        withFrameNanos {}
        val maxScrollDelta = Float.MAX_VALUE / 4f
        listState.scrollBy(maxScrollDelta)
    }

    // Pre-route to the right 60k-char slice before building if opening/jumping into a multi-slice chapter.
    // Exact Android priority (ScrollReaderView.submit): ChapterEnd / SourcePosition take precedence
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

    // Android ScrollReaderView rebuilds immediately without the 500ms debounce used by ReaderPageView.
    LaunchedEffect(contentKey, translationLayoutNowToken, requiredSlice, retryNonce) {
        if (contentWidthPx <= 0) return@LaunchedEffect
        if (requiredSlice != null && requiredSlice != safeSliceIdx) return@LaunchedEffect
        if (lastAppliedContentKey == contentKey && items.isNotEmpty() && !layoutFailed &&
            lastHandledRetryNonce == retryNonce
        ) {
            lastHandledNowToken = translationLayoutNowToken
            latestLayoutFinished(true)
            return@LaunchedEffect
        }
        lastHandledNowToken = translationLayoutNowToken
        layoutFailed = false

        val sliceTranslations = if (relevantKeys == null) translations else translations.filterKeys { it in relevantKeys }
        val builtItems = try {
            withContext(Dispatchers.Default) {
                buildChapterItems(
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
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            layoutFailed = true
            latestLayoutFinished(false)
            return@LaunchedEffect
        }

        // Gate 6: Event-driven 0ms idle wait — never mutate LazyColumn items during scroll, handle drag, or selection.
        if (items.isNotEmpty()) {
            snapshotFlow {
                listState.isScrollInProgress || isDraggingHandle || hasActiveMarkState.value
            }.first { busy -> !busy }
        }

        // Capture live line-level anchor from old items right before atomic swap.
        // Only trust listState once the previous list has completed its initial scroll.
        val liveAnchorNow = if (items.isNotEmpty() && settledItems === items) {
            val curIdx = listState.firstVisibleItemIndex.coerceIn(0, items.lastIndex)
            itemAnchorAt(items, curIdx, listState.firstVisibleItemScrollOffset).second
        } else {
            null
        }

        // R11: pre-measure long blocks (>4000 chars) before committing the new list so Lazy
        // composition hits the cache instead of measuring a 10k-char block on first frame.
        // Runs on the main thread (TextMeasurer/Skia thread affinity is preserved) after the
        // Gate-6 idle wait, in segments with yield()+ensureActive() between blocks so coroutine
        // cancellation and UI responsiveness are preserved. Results are staged locally and
        // swapped into `measuredTextSlices` only on successful completion.
        val preMeasured = ArrayList<Pair<String, ScrollTextSliceCacheEntry>>()
        if (contentWidthPx > 0) {
            for (block in builtItems.filterIsInstance<ReaderItem.TextBlock>()) {
                if (block.text.length <= LONG_BLOCK_PREMEASURE_CHARS) continue
                currentCoroutineContext().ensureActive()
                val slice = runCatching { measureScrollTextSlice(block) }.getOrNull()
                if (slice != null) {
                    preMeasured += block.key to ScrollTextSliceCacheEntry(
                        contentWidthPx = contentWidthPx,
                        fontScalePxPerSp = fontScalePxPerSp,
                        slice = slice,
                    )
                }
                yield()
            }
        }

        // Commit the new list. Retain still-valid entries for surviving item instances: Lazy
        // `remember` does NOT re-run for unchanged `item` keys, so clearing the whole map would
        // permanently evict their measurements until another key changed. Only drop removed keys
        // and stale width/scale entries, then overlay the freshly pre-measured long blocks.
        val newKeys = HashSet<String>(builtItems.size)
        for (it in builtItems) newKeys += it.key
        val cacheIter = measuredTextSlices.entries.iterator()
        while (cacheIter.hasNext()) {
            val entry = cacheIter.next().value
            if (entry.slice.measured.item.key !in newKeys ||
                entry.contentWidthPx != contentWidthPx ||
                entry.fontScalePxPerSp != fontScalePxPerSp
            ) {
                cacheIter.remove()
            }
        }
        for ((k, entry) in preMeasured) measuredTextSlices[k] = entry
        items = builtItems
        lastAppliedContentKey = contentKey
        lastBuiltStructKey = structKey
        lastHandledRetryNonce = retryNonce

        var landedIndex = 0
        var appliedExplicitNav = false
        if (builtItems.isNotEmpty()) {
            val req = navigationRequest?.takeIf { it.chapterIndex == chapter.index }
            val explicitJump = pendingJumpDest ?: if (jumpToken != lastHandledJumpToken) initialDestination else null
            val openingAnchor = if (!appliedInitial && req == null && explicitJump == null && initialDestination != ReaderDestination.ChapterEnd) {
                initialContentAnchor
            } else null
            val sel = activeSelection
            when {
                req != null -> {
                    appliedInitial = true
                    appliedExplicitNav = true
                    lastHandledNavId = req.id
                    lastHandledJumpToken = jumpToken
                    pendingJumpDest = null
                    pinnedToBottom = req.destination == ReaderDestination.ChapterEnd
                    if (pinnedToBottom) {
                        landedIndex = builtItems.lastIndex
                        scrollToChapterBottom(builtItems)
                    } else {
                        val (targetIdx, targetOff) = resolveDestinationScrollTarget(builtItems, req.destination)
                        landedIndex = targetIdx
                        listState.scrollToItem(targetIdx, targetOff)
                    }
                    anchorItemKey = builtItems.getOrNull(landedIndex)?.key
                    anchorParagraph = sourcePositionAt(builtItems, landedIndex, listState.firstVisibleItemScrollOffset).first
                    anchorScrollOffset = listState.firstVisibleItemScrollOffset
                    latestDestinationApplied(req.id, chapter.index)
                }
                explicitJump != null -> {
                    appliedInitial = true
                    appliedExplicitNav = true
                    lastHandledJumpToken = jumpToken
                    pendingJumpDest = null
                    pinnedToBottom = explicitJump == ReaderDestination.ChapterEnd
                    if (pinnedToBottom) {
                        landedIndex = builtItems.lastIndex
                        scrollToChapterBottom(builtItems)
                    } else {
                        val (targetIdx, targetOff) = resolveDestinationScrollTarget(builtItems, explicitJump)
                        landedIndex = targetIdx
                        listState.scrollToItem(targetIdx, targetOff)
                    }
                    anchorItemKey = builtItems.getOrNull(landedIndex)?.key
                    anchorParagraph = sourcePositionAt(builtItems, landedIndex, listState.firstVisibleItemScrollOffset).first
                    anchorScrollOffset = listState.firstVisibleItemScrollOffset
                }
                pendingSliceLandAtStart -> {
                    pendingSliceLandAtStart = false
                    pinnedToBottom = false
                    landedIndex = 0
                    listState.scrollToItem(0, 0)
                    anchorItemKey = builtItems.firstOrNull()?.key
                    anchorParagraph = sourcePositionAt(builtItems, 0, 0).first
                    anchorScrollOffset = 0
                }
                pendingSliceLandAtEnd -> {
                    pendingSliceLandAtEnd = false
                    pinnedToBottom = true
                    landedIndex = builtItems.lastIndex
                    scrollToChapterBottom(builtItems)
                    anchorItemKey = builtItems.lastOrNull()?.key
                    anchorParagraph = sourcePositionAt(builtItems, landedIndex, listState.firstVisibleItemScrollOffset).first
                    anchorScrollOffset = listState.firstVisibleItemScrollOffset
                }
                sel != null -> {
                    pinnedToBottom = false
                    val firstSeg = sel.segments.firstOrNull()
                    if (firstSeg != null) {
                        val (targetIdx, targetOff) = resolveDestinationScrollTarget(
                            builtItems,
                            ReaderDestination.SourcePosition(
                                paragraph = firstSeg.paragraphIndex,
                                offset = firstSeg.startOffset,
                                anchor = ReaderJumpAnchor(
                                    layer = firstSeg.layer,
                                    translationOffset = if (firstSeg.layer == org.ao3reader.core.model.HighlightAnchorLayer.TRANSLATION) firstSeg.startOffset else null,
                                    translationProfile = firstSeg.translationProfile,
                                ),
                            ),
                        )
                        landedIndex = targetIdx
                        listState.scrollToItem(targetIdx, targetOff)
                    }
                }
                pinnedToBottom -> {
                    landedIndex = builtItems.lastIndex
                    scrollToChapterBottom(builtItems)
                }
                liveAnchorNow != null -> {
                    val resolved = resolveAnchorScrollTarget(builtItems, liveAnchorNow)
                        ?: builtItems.indexOfFirst { it.isBodyContentItem() && it.paragraphIndex >= anchorParagraph }
                            .takeIf { it >= 0 }?.let { it to 0 }
                    if (resolved != null) {
                        val (targetIdx, targetOff) = resolved
                        landedIndex = targetIdx
                        val curIdx = listState.firstVisibleItemIndex
                        val curOff = listState.firstVisibleItemScrollOffset
                        if (curIdx != targetIdx || curOff != targetOff) {
                            listState.scrollToItem(targetIdx, targetOff)
                        }
                    }
                }
                openingAnchor != null -> {
                    appliedInitial = true
                    val (targetIdx, targetOff) = resolveAnchorScrollTarget(builtItems, openingAnchor) ?: (0 to 0)
                    landedIndex = targetIdx
                    listState.scrollToItem(targetIdx, targetOff)
                    anchorItemKey = builtItems.getOrNull(targetIdx)?.key
                    anchorParagraph = sourcePositionAt(builtItems, targetIdx, targetOff).first
                    anchorScrollOffset = targetOff
                }
                !appliedInitial -> {
                    if (chapter.paragraphs.isNotEmpty() || chapter.body.isNotBlank()) appliedInitial = true
                    pinnedToBottom = initialDestination == ReaderDestination.ChapterEnd
                    if (pinnedToBottom) {
                        landedIndex = builtItems.lastIndex
                        scrollToChapterBottom(builtItems)
                    } else {
                        val (targetIdx, targetOff) = resolveDestinationScrollTarget(builtItems, initialDestination)
                        landedIndex = targetIdx
                        listState.scrollToItem(targetIdx, targetOff)
                    }
                    anchorItemKey = builtItems.getOrNull(landedIndex)?.key
                    anchorParagraph = sourcePositionAt(builtItems, landedIndex, listState.firstVisibleItemScrollOffset).first
                    anchorScrollOffset = listState.firstVisibleItemScrollOffset
                }
            }
        }

        settledItems = builtItems
        latestSlice(safeSliceIdx, sliceIndexData.sliceCount)
        latestLayoutFinished(true)
        val userNav = pendingSliceUserNav || appliedExplicitNav
        pendingSliceUserNav = false
        if (builtItems.isNotEmpty()) {
            withFrameNanos {}
            // Second frame: LazyColumn must finish measuring the newly committed items before
            // canScrollForward can be trusted for the tail check.
            withFrameNanos {}
            val (lo, hi) = visibleContentRange(builtItems, landedIndex)
            val srcPos = sourcePositionAt(builtItems, lo, listState.firstVisibleItemScrollOffset)
            latestPos(srcPos.first, srcPos.second)
            latestTail(chapter.index, isAtChapterTail(builtItems, hi))
            buildScopeForRange(builtItems, lo, hi, userNav = userNav)?.let { latestNeedTranslations(it) }
        }
    }

    // Handle explicit same-chapter navigation requests AND jumpToken-only jumps immediately on live items,
    // matching Android ScrollReaderView.applyPendingJump().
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
        if (items.isEmpty()) {
            if (req == null) pendingJumpDest = dest
            return@LaunchedEffect
        }
        if (activeSelection != null || selectedHighlights.isNotEmpty()) {
            activeSelection = null
            touchWord = null
            touchLayer = null
            onSelectionCleared()
        }
        pinnedToBottom = dest == ReaderDestination.ChapterEnd
        val landedIdx: Int
        if (pinnedToBottom) {
            landedIdx = items.lastIndex
            scrollToChapterBottom(items)
        } else {
            val (targetIdx, targetOff) = resolveDestinationScrollTarget(items, dest)
            landedIdx = targetIdx
            listState.scrollToItem(targetIdx, targetOff)
        }
        anchorItemKey = items.getOrNull(landedIdx)?.key
        anchorParagraph = sourcePositionAt(items, landedIdx, listState.firstVisibleItemScrollOffset).first
        anchorScrollOffset = listState.firstVisibleItemScrollOffset
        appliedInitial = true
        lastHandledJumpToken = jumpToken
        pendingJumpDest = null
        if (req != null) {
            lastHandledNavId = req.id
            latestDestinationApplied(req.id, chapter.index)
        }
        activeNavigationEpoch = ++navigationEpoch
        withFrameNanos {}
        withFrameNanos {}
        val (lo, hi) = visibleContentRange(items, landedIdx)
        val srcPos = sourcePositionAt(items, lo, listState.firstVisibleItemScrollOffset)
        latestPos(srcPos.first, srcPos.second)
        latestTail(chapter.index, isAtChapterTail(items, hi))
        buildScopeForRange(items, lo, hi, userNav = true, epoch = activeNavigationEpoch)?.let { latestNeedTranslations(it) }
    }

    // Gate 3: Lock TranslationNavigationGate while user is scrolling, unlock with userNav=true on settle.
    val scrolling by remember { derivedStateOf { listState.isScrollInProgress } }
    var wasScrolling by remember(chapter.index) { mutableStateOf(false) }
    LaunchedEffect(scrolling, chapter.index) {
        if (scrolling && !wasScrolling) {
            wasScrolling = true
            pinnedToBottom = false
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
        } else if (!scrolling && wasScrolling) {
            wasScrolling = false
            if (items.isNotEmpty()) {
                val (lo, hi) = visibleContentRange(items, listState.firstVisibleItemIndex)
                buildScopeForRange(items, lo, hi, userNav = !hasActiveMark, epoch = activeNavigationEpoch)
                    ?.let { latestNeedTranslations(it) }
            }
        }
    }

    positionCapture?.read = {
        val (lo, hi) = visibleContentRange(items, listState.firstVisibleItemIndex)
        buildScopeForRange(items, lo, hi, userNav = true)
    }

    // Pair listState.firstVisibleItemIndex with listState.firstVisibleItemScrollOffset (both measured
    // against the content viewport start below beforeContentPadding), avoiding off-by-one item mismatch.
    val scrollSnapshot by remember(items) {
        derivedStateOf {
            val (lo, hi) = visibleContentRange(items, listState.firstVisibleItemIndex)
            Triple(lo, hi, listState.firstVisibleItemScrollOffset)
        }
    }

    // Continuously track in-memory anchor, and debounce onPositionChanged by 300ms while scrolling
    // (matching Android ScrollReaderView.REPORT_DEBOUNCE_MS) to avoid per-frame DB writes.
    LaunchedEffect(chapter.index, chapterRevision, safeSliceIdx, scrollSnapshot, scrolling, items.size, settledItems) {
        if (items.isEmpty() || settledItems !== items) return@LaunchedEffect
        val firstIdx = scrollSnapshot.first.coerceIn(0, items.lastIndex)
        val lastIdx = scrollSnapshot.second.coerceIn(firstIdx, items.lastIndex)
        val (resolvedIdx, anchor) = itemAnchorAt(items, firstIdx, scrollSnapshot.third)
        val srcPos = sourcePositionAt(items, firstIdx, scrollSnapshot.third)
        anchorItemKey = items[resolvedIdx].key
        anchorContent = anchor
        anchorParagraph = srcPos.first
        anchorScrollOffset = scrollSnapshot.third
        if (scrolling) {
            delay(SCROLL_REPORT_DEBOUNCE_MS)
        }
        latestPos(srcPos.first, srcPos.second)
        latestTail(chapter.index, isAtChapterTail(items, lastIdx))
    }

    val marginDp = settings.marginDp.dp
    val scope = rememberCoroutineScope()
    val handleRadiusPx = with(density) { 4.5.dp.toPx() }
    val handleHaloRadiusPx = with(density) { 9.0.dp.toPx() }
    val handleHitRadiusPx = with(density) { 18.dp.toPx() }
    val handleCullMarginPx = with(density) { 28.dp.toPx() }
    val autoScrollBandPx = with(density) { 56.dp.toPx() }
    val autoScrollStepPx = with(density) { 14.dp.toPx() }

    // Android ScrollReaderView overscroll pull-to-switch-chapter parameters:
    // 192dp pull threshold, 300ms hold, 0.45 damping, 90dp max pull, 75% hint threshold, 600ms cooldown.
    val edgeThresholdPx = SCROLL_EDGE_OVERSCROLL_DP * density.density
    val edgeMaxPullPx = SCROLL_EDGE_MAX_PULL_DP * density.density
    var edgePullRaw by remember(chapter.index, safeSliceIdx) { mutableFloatStateOf(0f) }
    var edgeStartMark by remember(chapter.index, safeSliceIdx) { mutableStateOf<TimeMark?>(null) }
    var lastEdgeSwitchMark by remember { mutableStateOf<TimeMark?>(null) }
    val edgeVisualPull = remember(chapter.index, safeSliceIdx) { Animatable(0f) }

    val latestItems by rememberUpdatedState(items)
    val latestSettledItems by rememberUpdatedState(settledItems)
    val latestLayoutFailed by rememberUpdatedState(layoutFailed)
    val latestSelection by rememberUpdatedState(activeSelection)
    val latestTranslations by rememberUpdatedState(translations)
    val latestChapter by rememberUpdatedState(chapter)
    val latestOnSelectionChanged by rememberUpdatedState(onSelectionChanged)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestClearSelection by rememberUpdatedState(onSelectionCleared)
    val latestTranslationProfile by rememberUpdatedState(translationProfile)

    fun triggerOverscrollEdge(forward: Boolean) {
        lastEdgeSwitchMark = TimeSource.Monotonic.markNow()
        if (forward) {
            if (latestSafeSliceIdx + 1 < latestSliceCount) {
                pendingSliceLandAtStart = true
                pendingSliceUserNav = true
                activeSliceIdx = latestSafeSliceIdx + 1
            } else {
                latestNextChapter()
            }
        } else {
            if (latestSafeSliceIdx > 0) {
                pendingSliceLandAtEnd = true
                pendingSliceUserNav = true
                activeSliceIdx = latestSafeSliceIdx - 1
            } else {
                latestPrevChapter()
            }
        }
    }

    // Android ScrollReaderView.scrollPage: keyboard paging crosses slice/chapter boundaries via
    // fireEdge when there is no remaining scroll in that direction.
    fun scrollPageBy(forward: Boolean) {
        val step = (contentHeightPx * 0.85f).coerceAtLeast(160f)
        val canScroll = if (forward) listState.canScrollForward else listState.canScrollBackward
        if (!canScroll) {
            triggerOverscrollEdge(forward)
            return
        }
        scope.launch { listState.animateScrollBy(if (forward) step else -step) }
    }

    val overscrollConnection = remember(
        chapter.index,
        safeSliceIdx,
        edgeThresholdPx,
        edgeMaxPullPx,
    ) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || edgePullRaw == 0f) return Offset.Zero
                // If user pulls back toward neutral while in overscroll, consume back to 0 first.
                val dy = available.y
                if ((edgePullRaw < 0f && dy > 0f) || (edgePullRaw > 0f && dy < 0f)) {
                    val prev = edgePullRaw
                    val next = if (prev < 0f) (prev + dy).coerceAtMost(0f) else (prev + dy).coerceAtLeast(0f)
                    edgePullRaw = next
                    if (next == 0f) edgeStartMark = null
                    val visual = (next * SCROLL_EDGE_DAMPING).coerceIn(-edgeMaxPullPx, edgeMaxPullPx)
                    scope.launch { edgeVisualPull.snapTo(visual) }
                    return Offset(0f, next - prev)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || isDraggingHandle || hasActiveMarkState.value) {
                    return Offset.Zero
                }
                val dy = available.y
                if (abs(dy) < 0.1f) return Offset.Zero
                val lastSwitch = lastEdgeSwitchMark
                if (lastSwitch != null && lastSwitch.elapsedNow().inWholeMilliseconds < SCROLL_EDGE_UNLOCK_MS) {
                    return Offset.Zero
                }

                val atBottomPullUp = dy < 0f && !listState.canScrollForward
                val atTopPullDown = dy > 0f && !listState.canScrollBackward
                if (!atBottomPullUp && !atTopPullDown) return Offset.Zero

                if (edgePullRaw == 0f) {
                    edgeStartMark = TimeSource.Monotonic.markNow()
                }
                edgePullRaw += dy
                val visual = (edgePullRaw * SCROLL_EDGE_DAMPING).coerceIn(-edgeMaxPullPx, edgeMaxPullPx)
                scope.launch { edgeVisualPull.snapTo(visual) }
                return Offset(0f, dy)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (edgePullRaw == 0f) return Velocity.Zero
                val raw = edgePullRaw
                val heldMs = edgeStartMark?.elapsedNow()?.inWholeMilliseconds ?: 0L
                edgePullRaw = 0f
                edgeStartMark = null
                val triggered = abs(raw) >= edgeThresholdPx && heldMs >= SCROLL_EDGE_MIN_HOLD_MS
                edgeVisualPull.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = SCROLL_EDGE_SETTLE_MS, easing = FastOutSlowInEasing),
                )
                if (triggered) {
                    triggerOverscrollEdge(forward = raw < 0f)
                }
                return available
            }
        }
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(settings.background.color())
            .clipToBounds()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || hasActiveMarkState.value) {
                    false
                } else {
                    when (ev.key) {
                        Key.DirectionDown, Key.PageDown -> {
                            scrollPageBy(forward = true)
                            true
                        }
                        Key.DirectionUp, Key.PageUp -> {
                            scrollPageBy(forward = false)
                            true
                        }
                        else -> false
                    }
                }
            }
            .nestedScroll(overscrollConnection)
            .onSizeChanged { viewportSize = it }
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
            // Fallback tap for blank gutter / image / spacer areas that are not covered by a text
            // canvas: clears an active mark or toggles chrome, matching Android ScrollReaderView.
            .pointerInput(chapter.index, safeSliceIdx, selectionToken) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                    val downConsumed = down.isConsumed
                    var moved = false
                    val slop = viewConfiguration.touchSlop
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > slop) moved = true
                        if (!change.pressed) {
                            if (!moved && !downConsumed && !change.isConsumed) {
                                if (latestSelection != null || hasActiveMarkState.value) {
                                    activeSelection = null
                                    touchWord = null
                                    touchLayer = null
                                    latestClearSelection()
                                } else {
                                    latestOnTap()
                                }
                            }
                            break
                        }
                    }
                }
            }
            .pointerInput(chapter.index, marginPx, topPadPx, bottomPadPx) {
                val gestureContext = currentCoroutineContext()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val curSel = latestSelection ?: return@awaitEachGesture
                    val contentW = (viewportSize.width - marginPx * 2).toFloat().coerceAtLeast(1f)
                    val vpTop = topPadPx.toFloat()
                    val vpBottom = (viewportSize.height - bottomPadPx).toFloat()

                    val handles = ArrayList<HandleHitCandidate>(2)
                    val info = listState.layoutInfo
                    val beforePad = info.beforeContentPadding
                    val pullY = edgeVisualPull.value
                    info.visibleItemsInfo.forEach { vi ->
                        val item = latestItems.getOrNull(vi.index) as? ReaderItem.TextBlock ?: return@forEach
                        val slice = resolveScrollTextSlice(item) ?: return@forEach
                        val topY = topPadPx + beforePad + vi.offset + pullY
                        for (h in sliceHandlePositions(slice, curSel, contentW, handleRadiusPx)) {
                            val clampedY = clampHandleYForViewport(topY + h.pos.y, vpTop, vpBottom, handleCullMarginPx)
                                ?: continue
                            handles += HandleHitCandidate(h.role, h.layer, Offset(marginPx + h.pos.x, clampedY))
                        }
                    }
                    val hit = findNearestHandleHit(down.position, handles, handleHitRadiusPx)
                        ?: return@awaitEachGesture

                    down.consume()
                    isDraggingHandle = true
                    var role = hit.role
                    var workingSelection: ReaderSelection? = curSel
                    var latestPos = down.position
                    var autoScrollJob: Job? = null
                    var scrollDir = 0
                    var pointerReleased = false
                    var handleMoved = false
                    var dragOrigin: CrossSliceDragOrigin? = null

                    fun restoreDragOrigin() {
                        val origin = dragOrigin ?: return
                        dragOrigin = null
                        pendingSliceLandAtStart = false
                        pendingSliceLandAtEnd = false
                        activeSliceIdx = origin.sliceIndex
                        role = origin.role
                        workingSelection = origin.selection
                        activeSelection = origin.selection
                        scope.launch {
                            snapshotFlow {
                                latestSettledItems === latestItems && latestSafeSliceIdx == origin.sliceIndex
                            }.first { it }
                            listState.scrollToItem(origin.scrollItemIndex, origin.scrollItemOffset)
                        }
                    }

                    fun findTargetBlock(posY: Float): TargetBlockAt? {
                        val curInfo = listState.layoutInfo
                        val pad = curInfo.beforeContentPadding
                        val curPullY = edgeVisualPull.value
                        var best: TargetBlockAt? = null
                        var bestDist = Float.MAX_VALUE
                        curInfo.visibleItemsInfo.forEach { vi ->
                            val item = latestItems.getOrNull(vi.index) as? ReaderItem.TextBlock ?: return@forEach
                            if (!item.selectable || item.isNoteSurface || item.paragraphIndex < 0 || item.text.isEmpty()) {
                                return@forEach
                            }
                            val slice = resolveScrollTextSlice(item) ?: return@forEach
                            val topY = (topPadPx + pad + vi.offset).toFloat() + curPullY
                            val bottomY = topY + slice.heightPx
                            val dist = when {
                                posY < topY -> topY - posY
                                posY > bottomY -> posY - bottomY
                                else -> 0f
                            }
                            if (dist < bestDist) {
                                bestDist = dist
                                best = TargetBlockAt(item.key, topY, slice)
                            }
                        }
                        return best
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
                                    latestClearSelection()
                                }
                            }
                            DragOutcome.Unchanged -> Unit
                        }
                    }

                    fun applyDragAt(pos: Offset, allowCollapse: Boolean = false) {
                        val target = findTargetBlock(pos.y) ?: return
                        val localY = (pos.y - target.topY).coerceIn(0f, target.slice.heightPx.toFloat())
                        val localX = (pos.x - marginPx).coerceAtLeast(0f)
                        val dispOff = target.slice.measured.layout
                            .getOffsetForPosition(Offset(localX, localY + target.slice.topPx))
                            .coerceIn(0, target.slice.item.text.length)
                        val blocks = latestItems.filterIsInstance<ReaderItem.TextBlock>()
                        applyDragToBlock(blocks, target.key, dispOff, allowCollapse = allowCollapse)
                    }

                    fun updateAutoScroll(pos: Offset) {
                        val h = viewportSize.height.toFloat()
                        val bottomEdge = h - bottomPadPx
                        val topEdge = topPadPx.toFloat()
                        val dir = when {
                            pos.y > bottomEdge - autoScrollBandPx -> 1
                            pos.y < topEdge + autoScrollBandPx -> -1
                            else -> 0
                        }
                        if (dir == scrollDir) return
                        autoScrollJob?.cancel()
                        autoScrollJob = null
                        scrollDir = dir
                        if (dir == 0) {
                            if (dragOrigin != null) restoreDragOrigin()
                            return
                        }
                        autoScrollJob = scope.launch {
                            delay(120L)
                            while (true) {
                                val distance = if (dir > 0) bottomEdge - latestPos.y else latestPos.y - topEdge
                                val proximity = 1f - (distance / autoScrollBandPx).coerceIn(0f, 1f)
                                val step = autoScrollStepPx * (0.4f + 1.2f * proximity)
                                listState.scrollBy(dir * step)
                                applyDragAt(latestPos)
                                val needForwardSlice = dir > 0 && !listState.canScrollForward && latestSafeSliceIdx + 1 < latestSliceCount
                                val needBackwardSlice = dir < 0 && !listState.canScrollBackward && latestSafeSliceIdx > 0
                                if (needForwardSlice || needBackwardSlice) {
                                    val forward = needForwardSlice
                                    val curSlice = latestSafeSliceIdx
                                    val targetSlice = if (forward) curSlice + 1 else curSlice - 1
                                    val selBefore = workingSelection ?: break
                                    if (dragOrigin == null) {
                                        dragOrigin = CrossSliceDragOrigin(
                                            sliceIndex = curSlice,
                                            scrollItemIndex = listState.firstVisibleItemIndex,
                                            scrollItemOffset = listState.firstVisibleItemScrollOffset,
                                            selection = selBefore,
                                            role = role,
                                        )
                                    }
                                    val curBlocks = latestItems.filterIsInstance<ReaderItem.TextBlock>()
                                    ReaderSelectionIndex(curBlocks, latestTranslationProfile).edge(forward)
                                        ?.let { (k, off) -> applyDragToBlock(curBlocks, k, off) }
                                    pendingSliceLandAtStart = forward
                                    pendingSliceLandAtEnd = !forward
                                    pendingSliceUserNav = true
                                    activeSliceIdx = targetSlice
                                    snapshotFlow {
                                        latestLayoutFailed || (
                                            latestSettledItems === latestItems &&
                                                latestSafeSliceIdx == targetSlice &&
                                                latestItems.isNotEmpty()
                                            )
                                    }.first { it }
                                    if (latestLayoutFailed) {
                                        restoreDragOrigin()
                                        break
                                    }
                                    val newBlocks = latestItems.filterIsInstance<ReaderItem.TextBlock>()
                                    ReaderSelectionIndex(newBlocks, latestTranslationProfile).entry(forward)
                                        ?.let { (k, off) -> applyDragToBlock(newBlocks, k, off) }
                                    dragOrigin = null
                                    applyDragAt(latestPos)
                                }
                                delay(32L)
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
                                updateAutoScroll(latestPos)
                            }
                        }
                    } finally {
                        autoScrollJob?.cancel()
                        isDraggingHandle = false
                        if (dragOrigin != null) {
                            restoreDragOrigin()
                        } else if (pointerReleased && handleMoved && gestureContext.isActive && workingSelection != null) {
                            applyDragAt(latestPos, allowCollapse = true)
                        }
                        if (gestureContext.isActive) {
                            workingSelection?.let(latestOnSelectionChanged)
                        }
                    }
                }
            },
    ) {
        if (layoutFailed) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable {
                        layoutFailed = false
                        retryNonce++
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = SCROLL_HINT_LAYOUT_FAILED,
                    fontSize = 15.sp,
                    color = settings.bodyTextColor.color().copy(alpha = 0.55f),
                )
            }
        } else if (contentWidthPx > 0) {
            val visualPullPx = edgeVisualPull.value
            val pullFraction = (abs(edgePullRaw) / edgeThresholdPx).coerceIn(0f, 1.5f)
            val showEdgeHint = pullFraction >= SCROLL_EDGE_HINT_MIN_FRACTION && abs(visualPullPx) > 1f
            val pullingNext = edgePullRaw < 0f
            val hasNextSlice = safeSliceIdx + 1 < sliceIndexData.sliceCount
            val hasPrevSlice = safeSliceIdx > 0

            // Clip the scroll viewport to the safe reading bounds (matching Android ScrollReaderView
            // canvas.clipRect) so scrolling text never bleeds into the status bar or footer.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topDp, bottom = bottomDp)
                    .clipToBounds(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = visualPullPx },
                    contentPadding = PaddingValues(
                        start = marginDp,
                        end = marginDp,
                    ),
                ) {
                // Measure each item lazily on demand inside LazyColumn so huge 100k+ char chapters open instantly.
                itemsIndexed(items, key = { _, item -> item.key }) { _, item ->
                    val sliceResult = remember(item, contentWidthPx, bodyLineHeightPx, fontScalePxPerSp, density.density, contentHeightPx, retryNonce) {
                        runCatching<PageSlice> {
                        when (item) {
                            is ReaderItem.TextBlock -> {
                                val hit = cachedTextSlice(item)
                                if (hit != null) {
                                    hit
                                } else {
                                    val measuredSlice = measureScrollTextSlice(item)
                                    measuredTextSlices[item.key] = ScrollTextSliceCacheEntry(
                                        contentWidthPx = contentWidthPx,
                                        fontScalePxPerSp = fontScalePxPerSp,
                                        slice = measuredSlice,
                                    )
                                    measuredSlice
                                }
                            }
                            is ReaderItem.HorizontalRule -> {
                                val gapPx = blockGapPx(item, bodyLineHeightPx)
                                PageSlice.AtomicSlice(MeasuredItem.MeasuredAtomic(item, hrHeight, gapPx))
                            }
                            is ReaderItem.ImageBlock -> {
                                val gapPx = blockGapPx(item, bodyLineHeightPx)
                                val box = readerImageBox(item.image, contentWidthPx, contentHeightPx)
                                PageSlice.AtomicSlice(MeasuredItem.MeasuredAtomic(item, box.heightPx, gapPx))
                            }
                        }
                        }
                    }
                    val slice = sliceResult.getOrNull()
                    if (slice == null) {
                        // Measurement failure inside Lazy: mirror Android by flagging layoutFailed
                        // instead of crashing the whole composition; tapping the hint retries.
                        LaunchedEffect(item.key, retryNonce) { layoutFailed = true }
                        return@itemsIndexed
                    }

                    ReaderSliceView(
                        slice = slice,
                        chapter = chapter,
                        settings = settings,
                        translationProfile = translationProfile,
                        translationColor = translationColor,
                        highlights = highlights,
                        activeSelection = activeSelection,
                        onTap = {
                            if (hasActiveMark) {
                                activeSelection = null
                                touchWord = null
                                touchLayer = null
                                onSelectionCleared()
                            } else {
                                onTap()
                            }
                        },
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
                        outerViewportWidthPx = viewportSize.width.toFloat(),
                        horizontalMarginPx = marginPx.toFloat(),
                    )
                }
                }

            }

            // Overscroll chapter/slice switch hint matching Android ScrollReaderView (75% pull threshold).
            if (showEdgeHint) {
                val hintText = if (pullingNext) {
                    if (hasNextSlice) "下一片 ↑" else "下一章 ↑"
                } else {
                    if (hasPrevSlice) "上一片 ↓" else "上一章 ↓"
                }
                val hintAlpha = ((pullFraction - SCROLL_EDGE_HINT_MIN_FRACTION) / (1f - SCROLL_EDGE_HINT_MIN_FRACTION))
                    .coerceIn(0.35f, 1f)
                Box(
                    modifier = Modifier
                        .align(if (pullingNext) Alignment.BottomCenter else Alignment.TopCenter)
                        .padding(
                            top = if (pullingNext) 0.dp else topDp + 8.dp,
                            bottom = if (pullingNext) bottomDp + 12.dp else 0.dp,
                        ),
                ) {
                    Text(
                        text = hintText,
                        fontSize = 14.sp,
                        color = Color(0xFF6A6A6A).copy(alpha = hintAlpha),
                    )
                }
            }

            if (activeSelection != null && viewportSize.width > 0) {
                val layoutInfo = listState.layoutInfo
                val beforePad = layoutInfo.beforeContentPadding
                val contentW = (viewportSize.width - marginPx * 2).toFloat().coerceAtLeast(1f)
                val handles = ArrayList<HandleHitCandidate>(2)
                layoutInfo.visibleItemsInfo.forEach { vi ->
                    val item = items.getOrNull(vi.index) as? ReaderItem.TextBlock ?: return@forEach
                    val slice = resolveScrollTextSlice(item) ?: return@forEach
                    val topY = topPadPx + beforePad + vi.offset + visualPullPx
                    for (h in sliceHandlePositions(slice, activeSelection, contentW, handleRadiusPx)) {
                        handles += HandleHitCandidate(h.role, h.layer, Offset(marginPx + h.pos.x, topY + h.pos.y))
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

            // True floating overlay toolbar in Scrolling mode (0px layout shift), matching Android SelectionActionMenu.
            if (selectionActionsVisible && !isDraggingHandle && !isPointerDown && !listState.isScrollInProgress && viewportSize.width > 0) {
                val savedMode = selectedHighlights.isNotEmpty()
                val sel = activeSelection
                if (savedMode || sel != null) {
                    val layoutInfo = listState.layoutInfo
                    val beforePad = layoutInfo.beforeContentPadding
                    val marginPxF = marginPx.toFloat()
                    val topPadPxF = topPadPx.toFloat()
                    val viewport = Rect(
                        left = marginPxF,
                        top = topPadPxF,
                        right = (viewportSize.width.toFloat() - marginPxF).coerceAtLeast(marginPxF),
                        bottom = (viewportSize.height.toFloat() - bottomPadPx).coerceAtLeast(topPadPxF),
                    )
                    val visibleSlices = layoutInfo.visibleItemsInfo
                        .sortedBy { it.index }
                        .mapNotNull { info ->
                            val item = items.getOrNull(info.index) as? ReaderItem.TextBlock ?: return@mapNotNull null
                            val slice = resolveScrollTextSlice(item) ?: return@mapNotNull null
                            slice to (topPadPxF + beforePad + info.offset + visualPullPx)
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
                            selectionOverlapsSaved(sel, highlights, items, translationProfile)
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
                                            buildSavedHighlightsLookup(selectedHighlights, items, translationProfile, touchWord)
                                        } else if (sel != null) {
                                            buildSelectionLookup(sel, items, touchLayer = touchLayer, touchWord = touchWord)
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
}
