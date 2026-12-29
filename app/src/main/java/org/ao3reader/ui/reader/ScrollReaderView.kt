package org.ao3reader.ui.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.ui.common.argb
import org.ao3reader.ui.common.spScale
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 章边界触发阈值：到顶/到底后再拖这么远才换章，避免"章末歇一下就被推走"。 */
private const val EDGE_OVERSCROLL_DP = 192f

/** 换章的「按住」门槛（ms）：从落到屏幕上到越界累计满阈值，至少要持续这么久。 */
private const val EDGE_MIN_HOLD_MS = 300L

private const val REPORT_DEBOUNCE_MS = 300L

private const val EDGE_UNLOCK_MS = 600L

private const val EDGE_DAMPING = 0.45f

private const val EDGE_MAX_PULL_DP = 90f

private const val EDGE_HINT_MIN_FRACTION = 0.75f

private const val EDGE_HINT_TEXT_SP = 14f

private const val EDGE_HINT_NEXT = "下一章"
private const val EDGE_HINT_PREV = "上一章"
private const val EDGE_HINT_NEXT_SLICE = "下一片"
private const val EDGE_HINT_PREV_SLICE = "上一片"

private const val EDGE_HINT_DAY = 0xFF6A6A6A.toInt()

private const val EDGE_SETTLE_MS = 150L

private const val DRAG_SCROLL_BAND_DP = 56f
private const val DRAG_SCROLL_STEP_DP = 14f

private const val ENTER_ANIM_MS = 140L

private const val ENTER_ALPHA_FROM = 0.85f

private const val FLING_VERTICAL_RATIO = 1.2f
private const val FLING_MIN_VELOCITY_PX = 240f

class ScrollReaderView(context: Context) : View(context) {
    interface Listener {
        fun onPositionChanged(paragraphIndex: Int, characterOffset: Int)
        fun onNeedTranslations(scope: ReaderTranslationScope)
        fun onLayoutFinished(success: Boolean) {}
        fun onSliceInfo(sliceIndex: Int, sliceCount: Int) {}
        fun onTailVisible(chapterIndex: Int, atTail: Boolean) {}
        fun onTap()
        fun onChapterEdge(forward: Boolean)
        fun onSelectionChanged(selection: ReaderSelection)
        fun onHighlightTapped(id: Long)

        fun onHighlightLongPressed(id: Long)
        fun onSelectionAction(action: SelectionAction) {}
        /** 点「查词」：带上默认查询词与候选词（只取触点所在层，按阅读顺序）。 */
        fun onSelectionLookup(query: SelectionLookup) {}
        fun onSelectionCleared()
        fun onLinkTapped(target: String, kind: LinkKind) {}
    }

    private data class LayoutData(
        val layout: ReaderTextLayout,
        val paint: TextPaint,
        val paragraphRanges: List<IntRange>,
        val originalRanges: List<IntRange>,
        val paragraphs: List<String>,
        val styles: List<StyleRun>,
        val imageSlots: List<ImageSlot>,
        val palette: ReaderPalette,
        val content: Rect,
        val contentBottom: Int,
        val specKey: String,
        val chapterIndex: Int,
        val descent: Float,
        val imageClamped: Boolean = false,
        val contentSpans: List<ReaderContentSpan> = emptyList(),
        /** 原文段落：仅译文模式下 [paragraphs] 是译文，划线偏移换算要用原文长度。 */
        val originalParagraphs: List<String> = paragraphs,
        val displayIsTranslation: Boolean = false,
        val translationProfile: String = "",
        val links: List<ResolvedLink> = emptyList(),
        val paragraphLinks: List<List<LinkFormat>> = emptyList(),
        val fonts: ReaderFontSet = ReaderFontSet.SYSTEM,
        /** 本版面所属片段下标（0 起）与上下文；旧路径为 null（等价整章单片）。 */
        val sliceIndex: Int = 0,
        val sliceContext: SliceContext? = null,
    ) {
        val bodyIndex by lazy(LazyThreadSafetyMode.NONE) {
            BodySelectionIndex(layout.text, contentSpans, translationProfile, styles)
        }
    }

    /** 选区收拢后继续消费触摸事件，直到手指抬起。 */
    private enum class Drag { None, Start, End, Collapsed }

    /** 一个手柄在视图坐标里的落点。两端分开存：跨页/跨段时本页往往只看得见一端， 那一端也必须能画、能拖。 */
    private class HandlePlace(
        var drag: Drag,
        var x: Float,
        var y: Float,
    )

    private val handleOut = ArrayList<HandlePlace>(2)
    private val handlePool = arrayOf(HandlePlace(Drag.None, 0f, 0f), HandlePlace(Drag.None, 0f, 0f))
    private var handleXs = FloatArray(2)
    private var handleYs = FloatArray(2)

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.spScale
    private val regularTypeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = regularTypeface
        color = Color.BLACK
    }
    private val backgroundPaint = Paint().apply { style = Paint.Style.FILL }
    private val justifiedPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = regularTypeface
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var styledRun: StyleRun? = null
    /** 上一簇生效的链接：链接可能在一段中间开始/结束，只判 run 变化会漏掉边界。 */
    private var styledLink: ResolvedLink? = null
    private var styledRunValid = false

    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val edgeHintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val markWineDay = 0xFF7A1734.toInt()
    private val markNormalWidth = 1.2f * density
    private val markNoteWidth = 1.4f * density
    private val markActiveWidth = 2f * density
    private val handlePainter = SelectionHandlePainter(density)
    private val handleRadius: Float get() = handlePainter.radius
    private val handleCullPad = 7f * density
    private val handleTouchRadius = 18f * density
    private val tickWidth = 1.5f * density

    private val markPainter = MarkPainter(markPaint, tickWidth)
    private val edgeThreshold = EDGE_OVERSCROLL_DP * density
    private val edgeMaxPull = EDGE_MAX_PULL_DP * density

    private var chapter: Chapter? = null
    private var sliceIndexData: ChapterSliceIndex? = null
    private var sliceContextData: SliceContext? = null
    /** 片切换后的落位方向：true = 片首（scrollY=0），false = 片尾（贴底）。 */
    private var pendingSliceLandingFirst: Boolean? = null
    private var pendingSliceUserNavigation = false
    private var pendingReportUserNavigation = false
    /** 跨片拖动选区：全局原文坐标选区落到新片后恢复成本地选区与拖拽端。 */
    private var sliceSwitchSelection: ReaderSelection? = null
    private var sliceSwitchDrag: Drag = Drag.None
    private data class DragOrigin(
        val data: LayoutData,
        val selected: ReaderSelection,
        val role: Drag,
        val position: Float,
    )
    private var dragOrigin: DragOrigin? = null
    private var handleMoved = false
    private var images: Map<Int, ChapterImage> = emptyMap()
    private var settings = ReaderSettings()
    private var fonts: ReaderFontSet = ReaderFontSet.SYSTEM
    private var isChinese = true
    private var translations: Map<String, ParagraphTranslation> = emptyMap()
    private var translationEnabled = false
    private var translationScopePending = true
    private var translationScrollInProgress = false
    private var navigationEpoch = 0L
    private var activeNavigationEpoch = 0L
    private var openingContentAnchor: ReaderContentAnchor? = null
    private var waitingLayoutCommit: Runnable? = null
    private var touchActive = false
    private var translationColor = TranslationTextColor.GRAY
    private var translationDisplay = TranslationDisplayMode.STACKED
    private var translationProfile = ""
    private var documentLanguageTag: String? = null
    private var translationLanguageTag: String? = null
    private var bodyTextColor = TranslationTextColor.GRAY
    private var readerBackground = ReaderBackground.IVORY
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    /** 首次落位的显式目标；只在 [initialApplied] 为 false 时生效。 */
    private var initialDestination: ReaderDestination = ReaderDestination.ChapterStart

    /** 章末落位锁：为 true 时，每一次重排都继续 `scrollY = maxScroll`。 */
    private var pinnedToBottom = false

    private var initialApplied = false
    private var lastContentKey: String? = null
    private var inflightKey: String? = null
    private var layoutPending = false
    private var layoutFailed = false
    @Volatile
    private var layoutRequestId = 0
    /** 在跑那份排版的取消令牌。提交新请求时先作废它，让旧任务在段落边界提前退出； 只靠 `requestId` 的话，旧任务会白排完一整个版面才被丢弃。 */
    @Volatile
    private var layoutCancel: LayoutCancelToken? = null
    private var layoutData: LayoutData? = null
    private var listener: Listener? = null
    private var onDestinationApplied: ((Long, Int) -> Unit)? = null

    /** 视口顶端在整章内容坐标里的位置；0 = 第一行贴住内容区顶。 */
    private var scrollY = 0f
    private var maxScroll = 0

    private var highlights: List<HighlightSpan> = emptyList()
    private var lastHighlightsKey = Int.MIN_VALUE

    private var cachedMarks: List<ResolvedMark> = emptyList()
    private var cachedMarksFor: LayoutData? = null
    private var cachedMarksHighlightsKey = Int.MIN_VALUE
    private var selection: ReaderSelection? = null
    private var openingSelection: ReaderSelection? = null
    /** 选区初始触点偏移：查词时用来确定默认词；整条划线选中时记录点击位置。 */
    private var selectionTouchOffset = -1
    private var readOnlyQuery = false
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var drag = Drag.None
    /** 拖手柄到视口边缘时的自动滚动；到片边界会转成跨片选区延伸。 */
    private var dragScrollX = 0f
    private var dragScrollY = 0f
    private var dragScrollArmed = false
    private var dragScrollForward = true
    private val dragScrollTick = object : Runnable {
        override fun run() {
            if (!dragScrollArmed || drag == Drag.None || drag == Drag.Collapsed || selection == null) return
            val data = layoutData
            if (data == null) {
                stopDragScroll()
                return
            }
            val rect = data.content
            val distance = if (dragScrollForward) rect.bottom - dragScrollY else dragScrollY - rect.top
            val proximity = 1f - (distance / (DRAG_SCROLL_BAND_DP * density)).coerceIn(0f, 1f)
            val step = DRAG_SCROLL_STEP_DP * density * (0.4f + 1.2f * proximity)
            if (dragScrollForward) {
                if (scrollY >= maxScroll - 0.5f) {
                    if (!extendSelectionAcrossSlice(forward = true)) stopDragScroll()
                    return
                }
                scrollY = (scrollY + step).coerceAtMost(maxScroll.toFloat())
            } else {
                if (scrollY <= 0.5f) {
                    if (!extendSelectionAcrossSlice(forward = false)) stopDragScroll()
                    return
                }
                scrollY = (scrollY - step).coerceAtLeast(0f)
            }
            pinnedToBottom = false
            scheduleReport()
            updateDrag(dragScrollX, dragScrollY)
            invalidate()
            if (dragScrollArmed) ReaderLayoutThread.main.postDelayed(this, 32L)
        }
    }
    private var lastSelectionToken = 0
    private var lastJumpToken = 0
    private var pendingJump: ReaderDestination? = null
    private var pendingNavigationRequest: ReaderNavigationRequest? = null
    private var lastNavigationRequestId = Long.MIN_VALUE

    /** 到底/到顶后继续拖的累计距离。超阈值触发换章，触发后加锁直到新章到达。 */
    private var pullForward = 0f
    private var pullBackward = 0f
    private var edgeFired = false

    private var touchDownAt = 0L

    private fun heldEnough(): Boolean =
        touchDownAt == 0L || SystemClock.uptimeMillis() - touchDownAt >= EDGE_MIN_HOLD_MS

    private var pullOffset = 0f
    private var pullAnimator: ValueAnimator? = null

    private var pendingEnter = 0
    private var enterAnimator: ValueAnimator? = null

    private val scroller = OverScroller(context)

    private val edgeResetRunnable = Runnable { edgeFired = false }

    private val reportRunnable = Runnable {
        if (translationScrollInProgress && (touchActive || !scroller.isFinished)) {
            scheduleReport(markNavigation = false)
            return@Runnable
        }
        val data = layoutData ?: return@Runnable
        val sliceCtx = data.sliceContext ?: sliceContextData
        if (sliceCtx != null) listener?.onSliceInfo(sliceCtx.sliceIndex, sliceCtx.sliceCount)
        val position = positionAt(scrollY) ?: return@Runnable
        // 进度统一用原文坐标；「仅译文」下屏幕坐标先换回原文，免得切回上下对照时跳位。
        listener?.onPositionChanged(position.first, position.second)
        val lastSlice = data.sliceContext?.let { it.sliceIndex == it.sliceCount - 1 } ?: true
        listener?.onTailVisible(data.chapterIndex, lastSlice && scrollAtTail(scrollY, maxScroll))
        // 按实际可见区域计算视口范围。
        val first = data.layout.getLineForVertical(scrollY.toInt().coerceAtLeast(0))
        val last = data.layout.getLineForVertical((scrollY + data.content.height() - 1).toInt().coerceAtLeast(0))
        val keys = visibleContentKeys(data.contentSpans, data.layout.getLineStart(first), data.layout.getLineEnd(last))
        val userNavigation = (pendingReportUserNavigation || translationScrollInProgress) &&
            selection == null && highlights.none { it.selected }
        pendingReportUserNavigation = false
        chapter?.let { current ->
            listener?.onNeedTranslations(
                readerScope(
                    current,
                    data.sliceContext ?: sliceContextData,
                    keys = keys,
                    activate = translationScopePending,
                    anchor = currentContentAnchor(),
                    sourcePosition = position,
                    userNavigation = userNavigation,
                    navigationEpoch = activeNavigationEpoch,
                ),
            )
        }
        translationScopePending = false
        translationScrollInProgress = false
    }

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (layoutFailed) return performClick()
            if (edgeFired) return true
            if (selection != null || highlights.any { it.selected }) {
                val selected = highlights.firstOrNull { it.selected }?.id
                if (selected != null && selection == null) {
                    val next = highlightAt(event.x, event.y, selected)
                    if (next != null) {
                        selectionTouchOffset = offsetAt(event.x, event.y) ?: -1
                        listener?.onHighlightTapped(next)
                        return true
                    }
                }
                clearSelection(notify = false)
                listener?.onSelectionCleared()
                invalidate()
                return true
            }
            if (!scroller.isFinished) {
                scroller.abortAnimation()
                invalidate()
                return true
            }
            val link = linkAt(event.x, event.y)
            if (link != null) {
                listener?.onLinkTapped(link.target, link.kind)
                return true
            }
            val hit = highlightAt(event.x, event.y)
            if (hit != null) {
                selectionTouchOffset = offsetAt(event.x, event.y) ?: -1
                listener?.onHighlightTapped(hit)
                return true
            }
            listener?.onTap()
            return true
        }

        override fun onLongPress(event: MotionEvent) {
            if (!scroller.isFinished) {
                scroller.abortAnimation()
                invalidate()
            }
            // 与翻页版同一顺序：长按统一取词；落在已划线内空白 / 标点退回整条选中。
            selectWordAt(event.x, event.y)
        }

        override fun onDown(event: MotionEvent): Boolean = true

        override fun onScroll(
            first: MotionEvent?,
            current: MotionEvent,
            distanceX: Float,
            distanceY: Float,
        ): Boolean {
            if (edgeFired) return true
            scrollBy(distanceY)
            return true
        }

        override fun onFling(
            first: MotionEvent?,
            second: MotionEvent,
            velocityX: Float,
            velocityY: Float,
        ): Boolean {
            if (first == null || edgeFired) return false
            if (abs(velocityY) <= abs(velocityX) * FLING_VERTICAL_RATIO ||
                abs(velocityY) < FLING_MIN_VELOCITY_PX
            ) {
                return false
            }
            scroller.fling(
                0,
                scrollY.roundToInt(),
                0,
                -velocityY.toInt(),
                0,
                0,
                0,
                maxScroll,
            )
            invalidate()
            return true
        }
    })

    fun setListener(value: Listener?) {
        listener = value
    }

    fun setOnDestinationApplied(value: ((Long, Int) -> Unit)?) {
        onDestinationApplied = value
    }

    private fun applyBackground(background: ReaderBackground) {
        if (readerBackground == background) return
        readerBackground = background
        invalidate()
    }

    private fun refreshPalette() {
        val palette = layoutData?.palette ?: return
        val body = bodyTextColor.argb()
        val translated = translationColor.argb()
        if (palette.body == body && palette.translation == translated) return
        palette.body = body
        palette.translation = translated
        invalidate()
    }

    private fun applyInk(ink: ReaderInk) {
        if (InkStroke.ratio == ink.ratio) return
        InkStroke.ratio = ink.ratio
        invalidate()
    }

    internal fun submit(
        chapter: Chapter,
        settings: ReaderSettings,
        isChinese: Boolean,
        translations: Map<String, ParagraphTranslation>,
        translationEnabled: Boolean,
        translationColor: TranslationTextColor = TranslationTextColor.GRAY,
        /** 译文排版：仅在 [translationEnabled] 时有意义。 */
        translationDisplay: TranslationDisplayMode = TranslationDisplayMode.STACKED,
        documentLanguageTag: String? = null,
        translationLanguageTag: String? = null,
        initialContentAnchor: ReaderContentAnchor? = null,
        navigationRequest: ReaderNavigationRequest? = null,
        initialDestination: ReaderDestination = ReaderDestination.ChapterStart,
        topInsetPx: Int = 0,
        bottomInsetPx: Int = 0,
        highlights: List<HighlightSpan> = emptyList(),
        images: Map<Int, ChapterImage> = emptyMap(),
        imageVersion: Int = 0,
        selectionToken: Int = 0,
        jumpToken: Int = 0,
        translationProfile: String = "",
        initialSelection: ReaderSelection? = null,
        bodyFonts: ReaderFontSet = ReaderFontSet.SYSTEM,
    ) {
        if (this.translationProfile != translationProfile) {
            this.translationProfile = translationProfile
            cachedMarksFor = null
        }
        this.initialDestination = initialDestination
        if (!initialApplied) {
            openingContentAnchor = initialContentAnchor
                ?.takeUnless { initialDestination == ReaderDestination.ChapterEnd }
        }
        navigationRequest?.let { request ->
            if (request.chapterIndex == chapter.index && request.id != lastNavigationRequestId) {
                lastNavigationRequestId = request.id
                pendingNavigationRequest = request
                if (initialApplied && this.chapter?.index == chapter.index) {
                    pendingJump = request.destination
                }
            }
        }
        // 只在"换了章"（含新建 View 的第一次 submit）时采纳贴底意图。
        val isNewChapter = this.chapter?.index != chapter.index
        val pinBottom = initialDestination == ReaderDestination.ChapterEnd
        if (pinBottom || isNewChapter) pinnedToBottom = pinBottom
        val previousTopInset = this.topInsetPx
        val previousBottomInset = this.bottomInsetPx
        this.topInsetPx = topInsetPx.coerceAtLeast(0)
        this.bottomInsetPx = bottomInsetPx.coerceAtLeast(0)
        val viewportChanged =
            this.topInsetPx != previousTopInset || this.bottomInsetPx != previousBottomInset

        val highlightsKey = highlightsSignature(highlights)
        if (highlightsKey != lastHighlightsKey) {
            this.highlights = highlights
            lastHighlightsKey = highlightsKey
            invalidate()
        }
        val bodyReplaced = this.chapter?.let { it.index == chapter.index && it.body != chapter.body } == true
        if (selectionToken != lastSelectionToken || bodyReplaced) {
            lastSelectionToken = selectionToken
            restoreDragOrigin()
            stopDragScroll()
            openingSelection = null
            sliceSwitchSelection = null
            sliceSwitchDrag = Drag.None
            if (selection != null) {
                selection = null
                drag = Drag.None
                invalidate()
            }
        }
        if (selection == null && highlights.none { it.selected }) {
            selectionMenu.hide()
            waitingLayoutCommit?.let {
                ReaderLayoutThread.main.removeCallbacks(it)
                ReaderLayoutThread.main.post(it)
            }
        }
        val jumpChanged = jumpToken != lastJumpToken
        if (jumpChanged) {
            lastJumpToken = jumpToken
            pendingJump = this.initialDestination
        }
        val chapterChanged = this.chapter?.index != chapter.index
        if (chapterChanged || !initialApplied && sliceSwitchSelection == null && !bodyReplaced) {
            openingSelection = initialSelection
        }
        val contentChanged = sliceIndexData?.contentVersion != chapter.hashCode()
        if (chapterChanged || contentChanged) {
            dragOrigin = null
            sliceSwitchSelection = null
            sliceSwitchDrag = Drag.None
            val index = ChapterSliceIndexCache.indexOf(chapter)
            sliceIndexData = index
            val dest = pendingNavigationRequest?.takeIf { it.chapterIndex == chapter.index }?.destination
                ?: this.initialDestination
            val anchor = openingContentAnchor
            val target = when {
                dest == ReaderDestination.ChapterEnd -> index.sliceCount - 1
                dest is ReaderDestination.SourcePosition -> index.sliceForPosition(dest.paragraph, dest.offset)
                anchor != null && dest == ReaderDestination.ChapterStart -> {
                    val p = contentKeyParagraph(anchor.key) ?: 0
                    index.sliceForPosition(p, contentKeyParagraphStart(anchor.key) + anchor.sourceOffset.coerceAtLeast(0))
                }
                else -> 0
            }.coerceIn(0, (index.sliceCount - 1).coerceAtLeast(0))
            sliceContextData = SliceContext(index, index.slices[target])
            pendingSliceLandingFirst = null
            pendingSliceUserNavigation = false
            pendingReportUserNavigation = false
        }
        val navigationDestination = pendingNavigationRequest?.takeIf { it.chapterIndex == chapter.index }?.destination
            ?: if (jumpChanged) this.initialDestination else null
        val currentIndex = sliceIndexData
        if (!chapterChanged && !contentChanged && navigationDestination != null && currentIndex != null) {
            val target = when (navigationDestination) {
                ReaderDestination.ChapterStart -> 0
                ReaderDestination.ChapterEnd -> currentIndex.sliceCount - 1
                is ReaderDestination.SourcePosition ->
                    currentIndex.sliceForPosition(navigationDestination.paragraph, navigationDestination.offset)
            }
            if (target != sliceContextData?.sliceIndex) {
                sliceContextData = SliceContext(currentIndex, currentIndex.slices[target])
                layoutData = null
                initialApplied = false
                selection = null
                drag = Drag.None
                scroller.forceFinished(true)
            }
        }

        this.translationColor = translationColor
        this.translationDisplay = translationDisplay
        this.documentLanguageTag = documentLanguageTag
        this.translationLanguageTag = translationLanguageTag
        this.bodyTextColor = settings.bodyTextColor
        refreshPalette()
        applyBackground(settings.background)
        applyInk(settings.ink)
        this.fonts = bodyFonts
        val activeContext = sliceContextData
        val sliceKey = activeContext?.let { "${it.sliceIndex}/${it.slice.ruleVersion}/${it.slice.contentVersion}" } ?: "all"
        val relevantTranslationKeys = activeContext?.slice?.relevantTranslationKeys(chapter)
        val key = buildString(128) {
            append(chapter.index).append('|')
            append("slice=").append(sliceKey).append('|')
            append(chapter.title.length).append('/').append(chapter.title.hashCode()).append('|')
            append(chapter.titleAlignment.storageId).append('|')
            append(chapter.paragraphs.size).append('/').append(chapter.paragraphs.hashCode()).append('|')
            append(chapter.notes.length).append('/').append(chapter.notes.hashCode()).append('|')
            append(chapter.endNotes.length).append('/').append(chapter.endNotes.hashCode()).append('|')
            append(chapter.chapterSummary.length).append('/').append(chapter.chapterSummary.hashCode()).append('|')
            append(settings.fontSizeSp).append('|').append(settings.lineHeight).append('|')
            append(settings.marginDp).append('|')
            append(settings.preserveStyles).append('|').append(settings.paragraphIndent).append('|')
            append(chapter.formatting.hashCode()).append('|')
            append(isChinese).append('|').append(translationEnabled).append('|')
            append(translationDisplay.name)
            // 语言证据变化会换引擎，同样必须重排。
            append('|').append(documentLanguageTag).append('|').append(translationLanguageTag)
            // 正文字体身份变化必须整章重排（字宽与自然行高都会变）。
            append('|').append(bodyFonts.key)
            append('\u0003').append(imageVersion)
            if (translationEnabled) {
                var signature = 17L
                translations.forEach { (paragraph, value) ->
                    if (relevantTranslationKeys != null && paragraph !in relevantTranslationKeys) return@forEach
                    signature = signature * 31 + paragraph.hashCode()
                    signature = signature * 31 + value.text.orEmpty().hashCode()
                }
                append('\u0002').append('=').append(signature)
            }
        }
        if (key == lastContentKey) {
            edgeFired = false
            when {
                layoutData == null && width > 0 && height > 0 -> rebuild(null)
                viewportChanged && layoutData != null -> reapplyViewport()
                else -> applyPendingJump()
            }
            return
        }
        val sameChapter = this.chapter?.index == chapter.index
        val saved = if (sameChapter) positionAt(scrollY) else null
        this.chapter = chapter
        this.settings = settings
        this.isChinese = isChinese
        this.translations = translations
        this.translationEnabled = translationEnabled
        this.translationColor = translationColor
        this.images = images
        lastContentKey = key
        if (!sameChapter) {
            initialApplied = false
            layoutData = null
            scrollY = 0f
            maxScroll = 0
            pullForward = 0f
            pullBackward = 0f
            pullAnimator?.cancel()
            pullAnimator = null
            pullOffset = 0f
            edgeFired = false
            scroller.forceFinished(true)
            removeCallbacks(reportRunnable)
            selection = null
            drag = Drag.None
            pendingJump = null
            lastJumpToken = jumpToken
            pendingSliceLandingFirst = null
            if (pendingNavigationRequest?.chapterIndex != chapter.index) {
                pendingNavigationRequest = null
            }
        }
        if (width > 0 && height > 0) {
            rebuild(saved)
        }
        invalidate()
    }

    private fun highlightsSignature(list: List<HighlightSpan>): Int = list.hashCode()

    private fun contentRect(): Rect {
        val horizontal = (settings.marginDp * density).toInt()
        val top = (CONTENT_TOP_BREATH_DP * density).toInt()
        val bottomBreath =
            (CONTENT_BOTTOM_BREATH_SP * density * resources.configuration.fontScale).toInt()
        return Rect(
            horizontal,
            topInsetPx + top,
            (width - horizontal).coerceAtLeast(horizontal),
            (height - bottomInsetPx - bottomBreath).coerceAtLeast(topInsetPx + top),
        )
    }

    private fun rebuild(restore: Pair<Int, Int>?) {
        val currentChapter = chapter
        if (currentChapter == null) {
            layoutData = null
            return
        }
        val rect = contentRect()
        val contentWidth = rect.width()
        val contentHeight = rect.height()
        if (contentWidth <= 0 || contentHeight <= 0) {
            layoutData = null
            return
        }

        val activeCtx = sliceContextData
        val targetSliceIndex = activeCtx?.sliceIndex ?: 0
        val relevantKeys = activeCtx?.slice?.relevantTranslationKeys(currentChapter)
        val sliceTranslations = if (relevantKeys == null) translations else translations.filterKeys { it in relevantKeys }
        val built = ReaderTextComposer.build(
            source = TextSource(
                chapter = currentChapter,
                images = images,
                translations = sliceTranslations,
                translationEnabled = translationEnabled,
                isChinese = isChinese,
                preserveStyles = settings.preserveStyles,
                paragraphIndent = settings.paragraphIndent,
                translationColor = translationColor,
                bodyTextColor = settings.bodyTextColor,
                translationDisplay = translationDisplay,
                documentLanguageTag = documentLanguageTag,
                translationLanguageTag = translationLanguageTag,
                chineseFont = fonts.chineseFont,
                englishFont = fonts.englishFont,
                fonts = fonts,
                slice = activeCtx?.slice,
            ),
            contentWidth = contentWidth,
            contentHeight = contentHeight,
            textSizePx = (settings.fontSizeSp * scaledDensity).toInt(),
        )
        val text = built.text
        val paint = TextPaint(textPaint).apply {
            textSize = settings.fontSizeSp * scaledDensity
            color = Color.BLACK
            textLocale = if (isChinese) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
        }
        val metrics = paint.fontMetrics
        val lineHeightPx = (metrics.descent - metrics.ascent) *
            settings.lineHeight.coerceIn(1.0f, 2.5f)
        val textSpans = built.layoutSpans(paint.textSize)
        val schemeKey = if (built.blocks.any { it.route != org.ao3reader.core.model.LanguageRoute.ZH_HANS || it.kind.headingLike || it.alignment != org.ao3reader.core.model.ReaderBlockAlign.DEFAULT || it.preformatted }) {
            "day"
        } else {
            ""
        }
        val specKey = layoutSpecKey(
            text = text,
            width = contentWidth,
            fontPx = paint.textSize,
            lineHeightPx = lineHeightPx,
            spans = textSpans,
            objects = built.objects,
            blocks = built.blocks,
            scheme = schemeKey,
            indentPolicy = built.indentPolicy,
            preserveStyles = settings.preserveStyles,
            typefaceKey = fonts.key,
        )

        val reusable = layoutData
        if (reusable != null && reusable.specKey == specKey && reusable.sliceIndex == targetSliceIndex) {
            invalidatePendingLayout()
            applyLayout(
                reusable.layout, paint, built, rect.width(), restore, specKey, currentChapter.index,
                sliceContext = activeCtx,
            )
            return
        }
        if (inflightKey == specKey) return

        if (reusable != null && (reusable.chapterIndex != currentChapter.index || reusable.sliceIndex != targetSliceIndex)) {
            layoutData = null
        }
        inflightKey = specKey
        layoutPending = true
        layoutFailed = false
        invalidate()

        val requestId = ++layoutRequestId
        layoutCancel?.cancel()
        val cancel = LayoutCancelToken().also { layoutCancel = it }
        val chapterIndex = currentChapter.index
        val layoutWidth = rect.width()
        val locale = if (isChinese) "zh-Hans" else "en"
        val multiplier = settings.lineHeight.coerceIn(1.0f, 2.5f)
        val typeface = regularTypeface

        ReaderLayoutThread.executor.execute {
            if (requestId != layoutRequestId) return@execute
            val layout = try {
                buildReaderTextLayout(
                    text = text,
                    paint = paint,
                    widthPx = layoutWidth.toFloat(),
                    fontPx = paint.textSize,
                    lineHeightPx = lineHeightPx,
                    lineSpacingMultiplier = multiplier,
                    locale = locale,
                    typeface = typeface,
                    textSpans = textSpans,
                    inlineObjects = built.objects,
                    blocks = built.blocks,
                    indentPolicy = built.indentPolicy,
                    cancel = cancel,
                    fontSet = fonts,
                )
            } catch (_: LayoutCancelled) {
                null
            } catch (_: Throwable) {
                null
            }
            postLayoutWhenIdle(requestId) {
                if (requestId != layoutRequestId) return@postLayoutWhenIdle
                inflightKey = null
                layoutPending = false
                if (layout == null) {
                    if (restoreDragOrigin()) {
                        finishDrag()
                        listener?.onLayoutFinished(false)
                        return@postLayoutWhenIdle
                    }
                    layoutFailed = true
                    listener?.onLayoutFinished(false)
                    invalidate()
                    return@postLayoutWhenIdle
                }
                if (chapter?.index != chapterIndex ||
                    (sliceContextData?.sliceIndex ?: 0) != targetSliceIndex
                ) {
                    invalidate()
                    return@postLayoutWhenIdle
                }
                layoutFailed = false
                applyLayout(
                    layout, paint, built, layoutWidth, restore, specKey, chapterIndex,
                    sliceContext = activeCtx,
                )
            }
        }
    }

    /** Invalidate both queued layout work and a result waiting for an idle/selection boundary. */
    private fun invalidatePendingLayout() {
        ++layoutRequestId
        layoutCancel?.cancel()
        layoutCancel = null
        inflightKey = null
        layoutPending = false
        layoutFailed = false
        waitingLayoutCommit?.let { ReaderLayoutThread.main.removeCallbacks(it) }
        waitingLayoutCommit = null
    }

    private fun postLayoutWhenIdle(requestId: Int, commit: () -> Unit) {
        ReaderLayoutThread.main.post {
            if (requestId != layoutRequestId) return@post
            waitingLayoutCommit?.let { ReaderLayoutThread.main.removeCallbacks(it) }
            val action = object : Runnable {
                override fun run() {
                    if (requestId != layoutRequestId) return
                    if (sliceSwitchSelection != null) {
                        waitingLayoutCommit = null
                        commit()
                        return
                    }
                    if (selection != null || (layoutData != null && highlights.any { it.selected })) return
                    if (touchActive || drag != Drag.None || !scroller.isFinished) {
                        ReaderLayoutThread.main.postDelayed(this, 40L)
                        return
                    }
                    waitingLayoutCommit = null
                    commit()
                }
            }
            waitingLayoutCommit = action
            action.run()
        }
    }

    /** 在主线程按最新视口恢复阅读位置，排版期间面板高度可能变化。 */
    private fun applyLayout(
        layout: ReaderTextLayout,
        paint: TextPaint,
        built: BuiltText,
        layoutWidth: Int,
        restore: Pair<Int, Int>?,
        specKey: String,
        chapterIndex: Int,
        sliceContext: SliceContext?,
    ) {
        if (sliceSwitchSelection == null && (selection != null || (layoutData != null && highlights.any { it.selected }) || touchActive || drag != Drag.None || !scroller.isFinished)) {
            postLayoutWhenIdle(layoutRequestId) {
                applyLayout(layout, paint, built, layoutWidth, restore, specKey, chapterIndex, sliceContext)
            }
            return
        }
        val ctx = sliceContext
        val sliceIndex = ctx?.sliceIndex ?: 0
        val activateScope = pendingNavigationRequest != null || pendingJump != null ||
            !initialApplied || translationScopePending || pendingSliceUserNavigation
        // 替换排版前，从当前显示的版面读取锚点。
        val liveAnchor = if (initialApplied && layoutData?.chapterIndex == chapterIndex &&
            layoutData?.sliceIndex == sliceIndex
        ) {
            currentContentAnchor()
        } else {
            null
        }
        // 模式切换（同章恢复）才允许 opening anchor 参与；有显式请求时它必须让位。
        val openingAnchor = if (!initialApplied && pendingNavigationRequest == null) {
            openingContentAnchor
        } else {
            null
        }
        val rect = contentRect()
        if (rect.width() <= 0 || rect.height() <= 0) return
        if (rect.width() != layoutWidth) {
            layoutData = null
            rebuild(restore)
            return
        }
        val contentBottom = ReaderTextComposer.lastContentBottom(
            layout,
            paint,
            ReaderTextComposer.inkDescentOf(built, paint),
        )
        val data = LayoutData(
            layout = layout,
            paint = paint,
            paragraphRanges = built.ranges,
            originalRanges = built.originalRanges,
            paragraphs = built.paragraphs,
            styles = built.styles,
            imageSlots = built.imageSlots,
            palette = built.palette,
            content = rect,
            contentBottom = contentBottom,
            specKey = specKey,
            chapterIndex = chapterIndex,
            descent = paint.fontMetrics.descent,
            imageClamped = built.imageClamped,
            contentSpans = built.contentSpans,
            originalParagraphs = built.originalParagraphs,
            displayIsTranslation = built.displayIsTranslation,
            translationProfile = translationProfile,
            links = built.links,
            paragraphLinks = built.paragraphLinks,
            fonts = built.fonts,
            sliceIndex = sliceIndex,
            sliceContext = ctx,
        )
        layoutData = data
        maxScroll = (contentBottom - rect.height()).coerceAtLeast(0)
        requestPendingImages(built.pendingImages)

        val switchSelection = sliceSwitchSelection
        dragOrigin = null
        sliceSwitchSelection = null
        openingSelection?.let { pending ->
            selection = pending
            openingSelection = null
        }
        val request = pendingNavigationRequest?.takeIf { it.chapterIndex == chapterIndex }
        val jump = pendingJump
        val active = selection
        val landingFirst = pendingSliceLandingFirst
        // 恢复坐标是原文章节坐标：换成本片局部原文坐标后才能交给布局行表换算。
        val restoreLocal = localizePosition(restore, ctx)
        var consumedRequest: ReaderNavigationRequest? = null
        when {
            request != null -> {
                applyDestination(data, localizeDestination(request.destination, ctx))
                consumedRequest = request
            }
            jump != null -> {
                applyDestination(data, localizeDestination(jump, ctx))
            }
            active != null -> {
                pinnedToBottom = false
                data.bodyIndex.firstOffset(active)?.let { offset ->
                    scrollY = data.layout.getLineTop(data.layout.getLineForOffset(offset)).coerceIn(0, maxScroll).toFloat()
                }
            }
            landingFirst != null -> {
                pinnedToBottom = false
                scrollY = if (landingFirst) 0f else maxScroll.toFloat()
            }
            pinnedToBottom -> {
                scrollY = maxScroll.toFloat()
            }
            liveAnchor != null && contentOffsetOf(data.contentSpans, liveAnchor) != null -> {
                scrollY = scrollForContentAnchor(data, liveAnchor)
            }
            restoreLocal != null -> {
                scrollY = scrollYForPosition(data, restoreLocal.first, restoreLocal.second, leadLines = 0).toFloat()
            }
            restore != null -> {
                scrollY = 0f
            }
            openingAnchor != null && contentOffsetOf(data.contentSpans, openingAnchor) != null -> {
                scrollY = scrollForContentAnchor(data, openingAnchor)
            }
            !initialApplied -> {
                applyDestination(data, localizeDestination(initialDestination, ctx))
            }
            else -> {
                scrollY = scrollY.coerceIn(0f, maxScroll.toFloat())
            }
        }
        scrollY = scrollY.coerceIn(0f, maxScroll.toFloat())
        pendingSliceLandingFirst = null
        val userNavigation = pendingSliceUserNavigation
        pendingSliceUserNavigation = false
        if (userNavigation) pendingReportUserNavigation = true
        pendingJump = null
        initialApplied = true
        consumedRequest?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        playEnterIfNeeded()
        if (switchSelection != null) {
            selection = switchSelection
            drag = sliceSwitchDrag
            sliceSwitchDrag = Drag.None
            layoutData?.bodyIndex?.entry(landingFirst == true)?.let { moveEndpoint(it, allowCollapse = false) }
            if (touchActive && drag != Drag.None) {
                updateDrag(dragScrollX, dragScrollY)
            } else {
                drag = Drag.None
                selection?.let(::publishSelection)
            }
        }
        listener?.onLayoutFinished(true)
        reportNow(activateScope)
        invalidate()
    }

    private fun reapplyViewport() {
        val data = layoutData ?: return
        val rect = contentRect()
        if (rect.width() <= 0 || rect.height() <= 0 ||
            rect.width() != data.content.width() || data.imageClamped
        ) {
            rebuild(if (initialApplied) positionAt(scrollY) else null)
            return
        }
        val semanticAnchor = if (initialApplied) currentContentAnchor() else null
        val anchor = if (initialApplied) positionAt(scrollY) else null
        val next = data.copy(content = rect)
        layoutData = next
        maxScroll = (next.contentBottom - rect.height()).coerceAtLeast(0)
        val jump = pendingJump
        val request = pendingNavigationRequest?.takeIf { it.chapterIndex == next.chapterIndex }
        val active = selection
        val ctx = next.sliceContext
        val landingFirst = pendingSliceLandingFirst
        // 位置/目标都是原文章节坐标；轻路径同样要按当前片夹取后再换算。
        val restoreLocal = localizePosition(anchor, ctx)
        var consumedRequest: ReaderNavigationRequest? = null
        when {
            request != null -> {
                applyDestination(next, localizeDestination(request.destination, ctx))
                consumedRequest = request
            }
            jump != null -> {
                applyDestination(next, localizeDestination(jump, ctx))
            }
            active != null -> {
                next.bodyIndex.firstOffset(active)?.let { offset ->
                    scrollY = next.layout.getLineTop(next.layout.getLineForOffset(offset)).coerceIn(0, maxScroll).toFloat()
                }
            }
            landingFirst != null -> {
                pinnedToBottom = false
                scrollY = if (landingFirst) 0f else maxScroll.toFloat()
            }
            pinnedToBottom -> {
                scrollY = maxScroll.toFloat()
            }
            semanticAnchor != null -> {
                scrollY = scrollForContentAnchor(next, semanticAnchor)
            }
            restoreLocal != null -> {
                scrollY = scrollYForPosition(next, restoreLocal.first, restoreLocal.second, leadLines = 0).toFloat()
            }
            !initialApplied -> {
                applyDestination(next, localizeDestination(initialDestination, ctx))
            }
            else -> {
                scrollY = scrollY.coerceIn(0f, maxScroll.toFloat())
            }
        }
        scrollY = scrollY.coerceIn(0f, maxScroll.toFloat())
        pendingSliceLandingFirst = null
        pendingJump = null
        initialApplied = true
        consumedRequest?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        playEnterIfNeeded()
        reportNow(activateTranslations = jump != null)
        invalidate()
    }

    private fun requestPendingImages(requests: List<ImageRequest>) {
        if (requests.isEmpty()) return
        requests.forEach { request ->
            ReaderImageCache.decodeAsync(request.path, request.width) {
                if (isAttachedToWindow) invalidate()
            }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (chapter != null) rebuild(if (initialApplied) positionAt(scrollY) else null)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val next = scroller.currY.toFloat().coerceIn(0f, maxScroll.toFloat())
            if (next != scrollY) {
                scrollY = next
                invalidate()
                scheduleReport()
            }
            if (scroller.isFinished) scheduleReport()
        }
    }

    private fun drawHint(canvas: Canvas, text: String) {
        hintPaint.color = Color.GRAY
        hintPaint.textSize = HINT_TEXT_SP * scaledDensity
        hintPaint.textAlign = Paint.Align.CENTER
        hintPaint.typeface = regularTypeface
        val rect = contentRect()
        val cx = if (rect.width() > 0) rect.exactCenterX() else width * 0.5f
        val cy = if (rect.height() > 0) rect.exactCenterY() else height * 0.5f
        canvas.drawText(text, cx, cy, hintPaint)
    }

    private fun drawEdgeHint(canvas: Canvas, rect: Rect) {
        val pull = abs(pullOffset)
        if (pull < 1f) return
        val forward = pullForward > 0f
        val raw = if (forward) pullForward else pullBackward
        if (raw < edgeThreshold * EDGE_HINT_MIN_FRACTION) return

        edgeHintPaint.color = EDGE_HINT_DAY
        edgeHintPaint.textSize = EDGE_HINT_TEXT_SP * scaledDensity
        edgeHintPaint.textAlign = Paint.Align.CENTER
        edgeHintPaint.typeface = regularTypeface
        val hasSlice = adjacentSlice(forward) != null
        val text = if (forward) {
            if (hasSlice) EDGE_HINT_NEXT_SLICE else EDGE_HINT_NEXT
        } else {
            if (hasSlice) EDGE_HINT_PREV_SLICE else EDGE_HINT_PREV
        }
        val centerY = if (forward) rect.bottom - pull / 2f else rect.top + pull / 2f
        val fm = edgeHintPaint.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, rect.exactCenterX(), baseline, edgeHintPaint)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(readerBackground.argb())
        val data = layoutData
        if (data == null) {
            when {
                layoutPending -> drawHint(canvas, HINT_LAYOUT_PENDING)
                layoutFailed -> drawHint(canvas, HINT_LAYOUT_FAILED)
            }
            return
        }
        val rect = data.content
        if (rect.width() <= 0 || rect.height() <= 0 || data.layout.lineCount == 0) return
        val lines = visibleLines(data)
        if (lines.isEmpty()) return

        canvas.save()
        if (pullOffset != 0f) canvas.translate(0f, pullOffset)
        canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
        canvas.translate(rect.left.toFloat(), rect.top - scrollY)
        val baseSize = data.paint.textSize
        // 覆盖底色必须画在正文之前：正文原墨色压在底色上，已保存划线随后照常画。
        drawSelectionOverlay(canvas, data, rect, lines)
        styledRun = null
        styledLink = null
        styledRunValid = false
        data.layout.drawLines(canvas, lines.first, lines.last) { value, start, end, clusterX, clusterBaseline, offset ->
            val image = imageSlotAt(data.imageSlots, offset)
            if (image != null) {
                image.span.draw(canvas, "", 0, 0, clusterX, 0, clusterBaseline.toInt(), 0, justifiedPaint)
            } else {
                val run = ReaderTextComposer.styleAt(data.styles, offset)
                // 与翻页视图同一口径：样式与链接各自独立，任一变化都重新上笔。
                val link = if (data.links.isEmpty()) null else ReaderTextComposer.linkAt(data.links, offset)
                if (!styledRunValid || run !== styledRun || link !== styledLink) {
                    applyStyle(run, baseSize, data.paint, data.palette, data.fonts)
                    styledRun = run
                    styledLink = link
                    styledRunValid = true
                    if (link != null) {
                        justifiedPaint.color = LINK_DAY
                        justifiedPaint.isUnderlineText = true
                    } else {
                        justifiedPaint.isUnderlineText = false
                    }
                }
                canvas.drawText(value, start, end, clusterX, clusterBaseline, justifiedPaint)
            }
        }
        drawMarks(canvas, data, rect, lines)
        canvas.restore()

        drawEdgeHint(canvas, rect)

        drawHandles(canvas)
        drawSelectionMenu(canvas)
    }

    private fun visibleLines(data: LayoutData): IntRange =
        visibleLineRange(data.layout, scrollY, data.content.height())

    private fun xForOffset(layout: ReaderTextLayout, offset: Int): Float =
        layout.getPrimaryHorizontal(offset)

    private fun applyStyle(
        run: StyleRun?,
        baseSize: Float,
        basePaint: TextPaint,
        palette: ReaderPalette,
        fonts: ReaderFontSet,
    ) {
        val scale = run?.scale ?: 1f
        justifiedPaint.textSize = baseSize * scale
        justifiedPaint.color = palette.resolveRun(run, Color.BLACK)
        // 字形按该样式段所属正文块的字体身份取，与测量/塑形/StaticLayout span 同一支。
        val face = fonts.face(run?.font ?: ReaderBodyFont.SYSTEM)
        val bold = run?.weight == Weight.Bold
        when (run?.weight ?: Weight.Regular) {
            Weight.Bold -> {
                justifiedPaint.style = Paint.Style.FILL
                justifiedPaint.strokeWidth = 0f
            }
            Weight.SemiBold -> {
                justifiedPaint.style = Paint.Style.FILL_AND_STROKE
                justifiedPaint.strokeWidth = baseSize * scale * InkStroke.ratio
                justifiedPaint.strokeJoin = Paint.Join.ROUND
            }
            Weight.Regular -> {
                justifiedPaint.style = Paint.Style.FILL
                justifiedPaint.strokeWidth = 0f
            }
        }
        justifiedPaint.typeface = face.typeface(bold = bold, italic = run?.italic == true)
        justifiedPaint.textLocale = run?.textLocale ?: basePaint.textLocale
    }

    private fun drawSelectionOverlay(canvas: Canvas, data: LayoutData, rect: Rect, lines: IntRange) {
        highlights.lastOrNull()?.takeIf { it.searchResult }?.let { hit ->
            data.bodyIndex.searchRanges(hit).forEach { range ->
                overlayPaint.color = if (EinkDeviceRegistry.isEink()) SELECTION_OVERLAY_EINK else SELECTION_OVERLAY_DAY
                selectionOverlayRuns(data.layout, rect.width(), range.from, range.to, lines, density).forEach { run ->
                    canvas.drawRect(run.left, run.top, run.right, run.bottom, overlayPaint)
                }
            }
        }
        val active = selection ?: return
        if (!selectionOverlapsSaved(active, data.bodyIndex, highlightMarks(data))) return
        overlayPaint.color = if (EinkDeviceRegistry.isEink()) SELECTION_OVERLAY_EINK else SELECTION_OVERLAY_DAY
        val visibleStart = data.layout.getLineStart(lines.first)
        val visibleEnd = data.layout.getLineEnd(lines.last)
        val padX = 2f * density
        for (index in data.bodyIndex.visibleIndices(active, visibleStart, visibleEnd)) {
            val range = data.bodyIndex.range(active.segments[index]) ?: continue
            if (range.to <= visibleStart || range.from >= visibleEnd) continue
            selectionOverlayRuns(data.layout, rect.width(), range.from, range.to, lines, padX).forEach { run ->
                canvas.drawRect(run.left, run.top, run.right, run.bottom, overlayPaint)
            }
        }
    }

    private fun drawMarks(canvas: Canvas, data: LayoutData, rect: Rect, lines: IntRange) {
        if (lines.isEmpty()) return
        if (rect.width() <= 0) return
        for (mark in highlightMarks(data)) {
            markPaint.color = mark.color
            markPainter.draw(
                canvas = canvas,
                layout = data.layout,
                contentWidth = rect.width(),
                descent = data.descent,
                lines = lines,
                from = mark.from,
                to = mark.to,
                strokePx = mark.strokePx,
                tickStart = mark.tickStart,
                tickEnd = mark.tickEnd,
                line0Hint = mark.line0,
                line1Hint = mark.line1,
            )
        }
        val active = selection ?: return
        if (selectionOverlapsSaved(active, data.bodyIndex, highlightMarks(data))) return
        markPaint.color = Color.BLACK
        val visibleStart = data.layout.getLineStart(lines.first)
        val visibleEnd = data.layout.getLineEnd(lines.last)
        for (index in data.bodyIndex.visibleIndices(active, visibleStart, visibleEnd)) {
            val range = data.bodyIndex.range(active.segments[index]) ?: continue
            if (range.to <= visibleStart || range.from >= visibleEnd) continue
            markPainter.draw(
                canvas = canvas,
                layout = data.layout,
                contentWidth = rect.width(),
                descent = data.descent,
                lines = lines,
                from = range.from,
                to = range.to,
                strokePx = markActiveWidth,
                tickStart = index == 0,
                tickEnd = index == active.segments.lastIndex,
            )
        }
    }

    private fun highlightMarks(data: LayoutData): List<ResolvedMark> {
        if (cachedMarksFor === data && cachedMarksHighlightsKey == lastHighlightsKey) {
            return cachedMarks
        }
        val inkColor = Color.BLACK
        val wineColor = markWineDay
        val out = ArrayList<ResolvedMark>(highlights.size)
        val layout = data.layout
        highlights.forEach { span ->
            if (span.searchResult) return@forEach
            val range = data.bodyIndex.savedRange(span) ?: return@forEach
            out += ResolvedMark(
                from = range.from,
                to = range.to,
                color = if (span.hasNote) wineColor else inkColor,
                strokePx = when {
                    span.selected -> markActiveWidth
                    span.hasNote -> markNoteWidth
                    else -> markNormalWidth
                },
                id = span.id,
            ).also { mark ->
                if (mark.to > mark.from && mark.from < layout.text.length) {
                    mark.line0 = layout.getLineForOffset(mark.from)
                    mark.line1 = layout.getLineForOffset((mark.to - 1).coerceAtLeast(mark.from))
                }
            }
        }
        cachedMarks = out
        cachedMarksFor = data
        cachedMarksHighlightsKey = lastHighlightsKey
        return out
    }

    private fun drawHandles(canvas: Canvas) {
        val places = handlePlaces()
        if (places.isEmpty()) return
        if (handleXs.size < places.size) {
            handleXs = FloatArray(places.size)
            handleYs = FloatArray(places.size)
        }
        for (i in places.indices) {
            handleXs[i] = places[i].x
            handleYs[i] = places[i].y
        }
        handlePainter.draw(canvas, handleXs, handleYs, places.size)
    }

    private fun readerScope(
        current: Chapter,
        ctx: SliceContext? = sliceContextData,
        keys: Set<String> = emptySet(),
        activate: Boolean = false,
        anchor: ReaderContentAnchor? = null,
        sourcePosition: Pair<Int, Int>? = null,
        navigationInProgress: Boolean = false,
        userNavigation: Boolean = false,
        navigationEpoch: Long = 0L,
    ): ReaderTranslationScope {
        val range = ctx?.bodyParagraphRange() ?: (-1 to -1)
        val next = ctx?.nextBodyParagraphRange() ?: (-1 to -1)
        return ReaderTranslationScope(
            chapterIndex = current.index,
            contentRevision = current.hashCode(),
            keys = keys,
            activate = activate,
            anchor = anchor,
            sourcePosition = sourcePosition,
            navigationInProgress = navigationInProgress,
            userNavigation = userNavigation,
            navigationEpoch = navigationEpoch,
            sliceIndex = ctx?.sliceIndex ?: 0,
            sliceCount = ctx?.sliceCount ?: 1,
            sliceParagraphStart = range.first,
            sliceParagraphEnd = range.second,
            nextSliceParagraphStart = next.first,
            nextSliceParagraphEnd = next.second,
        )
    }

    private fun adjacentSlice(forward: Boolean): Int? {
        val ctx = sliceContextData ?: return null
        val target = ctx.sliceIndex + if (forward) 1 else -1
        return target.takeIf { it in 0 until ctx.sliceCount }
    }

    /** 切换到相邻片：仍属同一章，只换装配范围与滚动高度。 */
    private fun switchSlice(
        targetIndex: Int,
        landingFirst: Boolean,
        userNavigation: Boolean,
        selectionGlobal: ReaderSelection? = null,
        dragRole: Drag = Drag.None,
    ) {
        val index = sliceIndexData ?: return
        if (targetIndex !in index.slices.indices || targetIndex == sliceContextData?.sliceIndex) return
        sliceContextData = SliceContext(index, index.slices[targetIndex])
        pendingSliceLandingFirst = landingFirst
        pendingSliceUserNavigation = userNavigation
        pendingReportUserNavigation = false
        sliceSwitchSelection = selectionGlobal
        sliceSwitchDrag = dragRole
        pendingJump = null
        openingContentAnchor = null
        initialDestination = ReaderDestination.ChapterStart
        layoutData = null
        initialApplied = false
        scrollY = 0f
        maxScroll = 0
        settlePull(immediate = true)
        edgeFired = false
        removeCallbacks(edgeResetRunnable)
        scroller.forceFinished(true)
        removeCallbacks(reportRunnable)
        selection = null
        drag = if (dragRole == Drag.None) Drag.None else drag
        invalidatePendingLayout()
        layoutFailed = false
        invalidate()
        if (width > 0 && height > 0) rebuild(null)
    }

    private fun localizePosition(position: Pair<Int, Int>?, ctx: SliceContext?): Pair<Int, Int>? {
        if (position == null) return null
        val c = ctx ?: return position
        if (!c.slice.hasBody) return null
        val local = c.toLocalParagraph(position.first) ?: return null
        val part = c.part(local) ?: return null
        return local to (position.second.coerceIn(part.start, part.end) - part.start)
    }

    private fun localizeDestination(destination: ReaderDestination, ctx: SliceContext?): ReaderDestination {
        if (ctx == null) return destination
        return when (destination) {
            ReaderDestination.ChapterStart -> ReaderDestination.ChapterStart
            ReaderDestination.ChapterEnd -> ReaderDestination.ChapterEnd
            is ReaderDestination.SourcePosition -> {
                val local = ctx.toLocalParagraph(destination.paragraph)
                if (local == null) {
                    if (destination.paragraph < ctx.slice.paragraphStart) ReaderDestination.ChapterStart
                    else ReaderDestination.ChapterEnd
                } else {
                    val part = ctx.part(local)
                    val offset = destination.offset.coerceIn(part?.start ?: 0, part?.end ?: 0) - (part?.start ?: 0)
                    ReaderDestination.SourcePosition(local, offset, destination.leadLines, destination.anchor)
                }
            }
        }
    }

    private fun publishSelection(active: ReaderSelection) {
        listener?.onSelectionChanged(active)
    }

    private fun extendSelectionAcrossSlice(forward: Boolean): Boolean {
        val data = layoutData ?: return false
        val targetSlice = data.sliceContext?.adjacentSelectableSlice(forward, chapter ?: return false) ?: return false
        dragOrigin = DragOrigin(data, selection ?: return false, drag, scrollY)
        moveEndpoint(data.bodyIndex.edge(forward), allowCollapse = false)
        val extended = selection ?: return false
        stopDragScroll()
        switchSlice(
            targetSlice,
            landingFirst = forward,
            userNavigation = false,
            selectionGlobal = extended,
            dragRole = drag,
        )
        return true
    }

    private fun maybeArmDragScroll(x: Float, y: Float) {
        if (drag == Drag.None || drag == Drag.Collapsed) {
            stopDragScroll()
            return
        }
        val rect = layoutData?.content ?: return stopDragScroll()
        if (rect.height() <= 0) return stopDragScroll()
        val band = DRAG_SCROLL_BAND_DP * density
        val forward = when {
            y > rect.bottom - band -> true
            y < rect.top + band -> false
            else -> return stopDragScroll()
        }
        dragScrollX = x
        dragScrollY = y
        if (dragScrollArmed && dragScrollForward == forward) return
        stopDragScroll()
        dragScrollArmed = true
        dragScrollForward = forward
        ReaderLayoutThread.main.postDelayed(dragScrollTick, 120L)
    }

    private fun stopDragScroll() {
        dragScrollArmed = false
        ReaderLayoutThread.main.removeCallbacks(dragScrollTick)
    }

    /** 字符锚点 → 视口顶端坐标。 */
    private fun scrollYForPosition(
        data: LayoutData,
        paragraphIndex: Int,
        characterOffset: Int,
        leadLines: Int,
        displayCoordinates: Boolean = false,
    ): Int = scrollYForAnchor(
        layout = data.layout,
        ranges = data.originalRanges,
        paragraphIndex = paragraphIndex,
        // 库里是原文偏移；「仅译文」下区间里放的是译文，先换算成屏幕坐标。
        characterOffset = if (displayCoordinates) {
            characterOffset
        } else {
            ReaderTextComposer.displayOffset(
                data.originalRanges,
                data.originalParagraphs,
                paragraphIndex,
                characterOffset,
            )
        },
        leadLines = leadLines,
        maxScroll = maxScroll,
    )

    private fun applyDestination(data: LayoutData, destination: ReaderDestination) {
        pinnedToBottom = destination == ReaderDestination.ChapterEnd
        scrollY = scrollYForDestination(
            layout = data.layout,
            ranges = data.originalRanges,
            paragraphs = data.originalParagraphs,
            destination = destination,
            maxScroll = maxScroll,
            contentSpans = data.contentSpans,
            currentProfile = data.translationProfile,
        ).toFloat()
    }

    fun captureReaderPosition(): ReaderTranslationScope? {
        val current = chapter ?: return null
        val data = layoutData ?: return null
        if (!isAttachedToWindow || data.chapterIndex != current.index) return null
        return readerScope(
            current,
            data.sliceContext ?: sliceContextData,
            anchor = currentContentAnchor(),
            sourcePosition = positionAt(scrollY),
        )
    }

    private fun currentContentAnchor(): ReaderContentAnchor? {
        val data = layoutData ?: return null
        val line = data.layout.getLineForVertical(scrollY.toInt().coerceAtLeast(0))
        return contentAnchorAt(data.contentSpans, data.layout.getLineStart(line), data.layout.getLineTop(line) - scrollY.toInt())
    }

    private fun scrollForContentAnchor(data: LayoutData, anchor: ReaderContentAnchor): Float {
        val offset = contentOffsetOf(data.contentSpans, anchor) ?: return scrollY
        val line = data.layout.getLineForOffset(offset)
        return (data.layout.getLineTop(line) - anchor.viewportOffsetPx).coerceIn(0, maxScroll).toFloat()
    }

    private fun positionAt(value: Float): Pair<Int, Int>? {
        val data = layoutData ?: return null
        val line = data.layout.getLineForVertical(value.toInt().coerceAtLeast(0))
        // sourceProgressAt 的 key 用的是原文章节段落号（含超长段子范围起点），已经是全局坐标。
        sourceProgressAt(data.contentSpans, data.layout.getLineStart(line))?.let { return it }
        val local = anchorAtY(data.layout, data.originalRanges, value) ?: return null
        val ctx = data.sliceContext ?: sliceContextData ?: return local
        val part = ctx.part(local.first) ?: return local
        return part.paragraphIndex to (part.start + local.second)
    }

    private fun reportNow(activateTranslations: Boolean = true) {
        translationScopePending = translationScopePending || activateTranslations
        removeCallbacks(reportRunnable)
        reportRunnable.run()
    }

    private fun scheduleReport(markNavigation: Boolean = true) {
        val navigation = selection == null && highlights.none { it.selected }
        if (markNavigation && navigation) {
            translationScopePending = true
            if (!translationScrollInProgress) {
                translationScrollInProgress = true
                activeNavigationEpoch = ++navigationEpoch
                val current = chapter
                if (current != null) listener?.onNeedTranslations(
                    readerScope(
                        current,
                        navigationInProgress = true,
                        navigationEpoch = activeNavigationEpoch,
                    ),
                )
            }
        }
        removeCallbacks(reportRunnable)
        postDelayed(reportRunnable, REPORT_DEBOUNCE_MS)
    }

    private fun applyPendingJump() {
        val destination = pendingJump ?: return
        val data = layoutData ?: return
        pendingJump = null
        clearSelection(notify = true)
        applyDestination(data, localizeDestination(destination, data.sliceContext))
        scroller.forceFinished(true)
        pendingNavigationRequest?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        activeNavigationEpoch = ++navigationEpoch
        translationScrollInProgress = true
        reportNow()
        invalidate()
    }

    private fun scrollBy(delta: Float) {
        if (delta == 0f) return
        val data = layoutData
        if (data == null) {
            return
        }
        val target = scrollY + delta
        if (target < 0f) {
            // 到顶：记下"还想往上拖多少"，超阈值才回上一章末尾。
            pullBackward += -target
            pullForward = 0f
            scrollY = 0f
            updatePull()
            if (pullBackward >= edgeThreshold && heldEnough()) fireEdge(forward = false)
        } else if (target > maxScroll) {
            pullForward += target - maxScroll
            pullBackward = 0f
            scrollY = maxScroll.toFloat()
            updatePull()
            if (pullForward >= edgeThreshold && heldEnough()) fireEdge(forward = true)
        } else {
            scrollY = target
            pullForward = 0f
            pullBackward = 0f
            pinnedToBottom = false
            if (pullOffset != 0f) settlePull()
            scheduleReport()
        }
        invalidate()
    }

    /** 越界位移 → 橡皮筋视觉偏移。 */
    private fun updatePull() {
        val raw = if (pullForward > 0f) pullForward else pullBackward
        val damped = (raw * EDGE_DAMPING).coerceIn(0f, edgeMaxPull)
        val next = if (pullForward > 0f) -damped else damped
        if (next == pullOffset) return
        pullOffset = next
        invalidate()
    }

    private fun settlePull(immediate: Boolean = false) {
        pullForward = 0f
        pullBackward = 0f
        val from = pullOffset
        if (from == 0f) return
        pullAnimator?.cancel()
        pullAnimator = null
        if (immediate) {
            pullOffset = 0f
            invalidate()
            return
        }
        val ratio = (abs(from) / edgeMaxPull).coerceIn(0f, 1f)
        val animator = ValueAnimator.ofFloat(from, 0f).apply {
            duration = (EDGE_SETTLE_MS * ratio).toLong().coerceIn(60L, EDGE_SETTLE_MS)
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                pullOffset = it.animatedValue as Float
                invalidate()
            }
        }
        pullAnimator = animator
        animator.start()
    }

    private fun finishPull() {
        val animator = pullAnimator
        pullAnimator = null
        animator?.cancel()
        if (pullOffset != 0f) {
            pullOffset = 0f
            invalidate()
        }
    }

    fun setEnterDirection(direction: Int) {
        pendingEnter = direction
    }

    private fun playEnterIfNeeded() {
        if (pendingEnter == 0) return
        pendingEnter = 0
        if (EinkDeviceRegistry.isEink()) return
        translationY = 0f
        alpha = ENTER_ALPHA_FROM
        val animator = ValueAnimator.ofFloat(ENTER_ALPHA_FROM, 1f).apply {
            duration = ENTER_ANIM_MS
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { alpha = it.animatedValue as Float }
        }
        enterAnimator = animator
        animator.start()
    }

    private fun finishEnter() {
        val animator = enterAnimator ?: return
        enterAnimator = null
        animator.cancel()
        translationY = 0f
        alpha = 1f
    }

    private fun fireEdge(forward: Boolean) {
        if (edgeFired) return
        edgeFired = true
        clearSelection(notify = true)
        settlePull(immediate = true)
        scroller.forceFinished(true)
        val targetSlice = adjacentSlice(forward)
        if (targetSlice != null) {
            switchSlice(targetSlice, landingFirst = forward, userNavigation = true)
        } else {
            if (forward && scrollAtTail(scrollY, maxScroll)) {
                layoutData?.let { listener?.onTailVisible(it.chapterIndex, true) }
            }
            listener?.onChapterEdge(forward)
        }
        postDelayed(edgeResetRunnable, EDGE_UNLOCK_MS)
    }

    /** 整屏滚动（音量键 / 方向键用）：片边界与章边界走同一条 [switchSlice] / 跨章路径。 */
    private fun scrollPage(forward: Boolean) {
        val data = layoutData ?: return
        if (drag != Drag.None) return
        val remaining = if (forward) maxScroll - scrollY else scrollY
        val step = data.content.height() * 0.85f
        if (remaining <= 1f) {
            fireEdge(forward)
            return
        }
        clearSelection(notify = true)
        val distance = minOf(step, remaining)
        scrollBy(if (forward) distance else -distance)
    }

    private fun clearSelection(notify: Boolean) {
        stopDragScroll()
        selectionMenu.hide()
        if (selection == null && highlights.none { it.selected }) return
        selection = null
        selectionTouchOffset = -1
        drag = Drag.None
        invalidate()
        if (notify) listener?.onSelectionCleared()
    }

    private fun offsetAt(x: Float, y: Float): Int? {
        val data = layoutData ?: return null
        val layout = data.layout
        if (layout.lineCount == 0) return null
        val rect = data.content
        val layoutY = (y - (rect.top - scrollY + pullOffset)).toInt()
        val top = 0
        val bottom = data.contentBottom
        val line = layout.getLineForVertical(layoutY.coerceIn(top, (bottom - 1).coerceAtLeast(top)))
        val layoutX = (x - rect.left).coerceIn(0f, rect.width().toFloat())
        return layout.getOffsetForHorizontal(line, layoutX)
    }

    private fun linkAt(x: Float, y: Float): ResolvedLink? {
        val data = layoutData ?: return null
        if (data.links.isEmpty()) return null
        val offset = offsetAt(x, y) ?: return null
        return ReaderTextComposer.linkAt(data.links, offset)
    }

    private fun selectWordAt(x: Float, y: Float): Boolean {
        val data = layoutData ?: return false
        val offset = offsetAtForWord(x, y) ?: return false
        val word = data.bodyIndex.word(offset)
        if (word != null) {
            clearSelection(notify = false)
            selectionTouchOffset = offset
            selection = word
            drag = Drag.None
            invalidate()
            publishSelection(word)
            return true
        }
        val hit = highlightIdAt(highlightMarks(data), offset)
        if (hit != null) {
            clearSelection(notify = false)
            selectionTouchOffset = offset
            listener?.onHighlightTapped(hit)
            return true
        }
        return false
    }

    private fun offsetAtForWord(x: Float, y: Float): Int? {
        val data = layoutData ?: return null
        val layout = data.layout
        if (layout.lineCount == 0) return null
        val rect = data.content
        val layoutY = (y - (rect.top - scrollY + pullOffset)).toInt()
        val top = 0
        val bottom = data.contentBottom
        val line = layout.getLineForVertical(layoutY.coerceIn(top, (bottom - 1).coerceAtLeast(top)))
        val layoutX = (x - rect.left).coerceIn(0f, rect.width().toFloat())
        val offset = layout.getOffsetForHorizontal(line, layoutX)
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line)
        val inside = offset < lineEnd && if (layout.isRtlAt(offset)) {
            layout.getPrimaryHorizontal(offset) >= layoutX
        } else layout.getPrimaryHorizontal(offset) <= layoutX
        val candidate = if (inside) offset else offset - 1
        return candidate.coerceIn(lineStart, (lineEnd - 1).coerceAtLeast(lineStart))
    }

    private fun dispatchSelectionAction(action: SelectionAction) {
        if (action == SelectionAction.QUERY) {
            val query = currentSelectionLookup() ?: return
            listener?.onSelectionLookup(query)
            return
        }
        listener?.onSelectionAction(action)
    }

    private fun currentSelectionLookup(): SelectionLookup? {
        val data = layoutData ?: return null
        val active = selection
        if (active != null) {
            val layer = layerAtTouch(active, data, selectionTouchOffset)
            val candidates = data.bodyIndex.wordsIn(active, layer)
            val text = active.quote.trim()
            if (text.isEmpty()) return null
            val atTouch = selectionTouchOffset.takeIf { it >= 0 }?.let { data.bodyIndex.word(it)?.quote }
            val default = atTouch?.takeIf { word -> candidates.any { it.equals(word, ignoreCase = true) } }
                ?: candidates.firstOrNull()
                ?: text
            return SelectionLookup(text, default, candidates, active.startParagraph, layer)
        }
        val saved = highlights.filter { it.selected }
        if (saved.isEmpty()) return null
        val candidates = LinkedHashSet<String>()
        for (span in saved) {
            val range = data.bodyIndex.savedRange(span) ?: continue
            val locale = ReaderTextComposer.styleAt(data.styles, range.from)?.textLocale ?: Locale.getDefault()
            WordBoundaryResolver.wordsIn(data.layout.text, range.from, range.to, BodySelectionIndex.MAX_CANDIDATES, locale)
                .forEach { candidates += it }
            if (candidates.size >= BodySelectionIndex.MAX_CANDIDATES) break
        }
        val text = saved.mapNotNull { it.quote?.trim() }.filter { it.isNotEmpty() }
            .distinct().joinToString("\n")
        if (text.isEmpty()) return null
        val list = candidates.take(BodySelectionIndex.MAX_CANDIDATES)
        val atTouch = selectionTouchOffset.takeIf { it >= 0 }?.let { data.bodyIndex.word(it)?.quote }
        val default = atTouch?.takeIf { word -> list.any { it.equals(word, ignoreCase = true) } }
            ?: list.firstOrNull()
            ?: text
        return SelectionLookup(
            text = text,
            word = default,
            candidates = list,
            paragraphIndex = saved.minOfOrNull { it.paragraphIndex } ?: 0,
            layer = saved.first().layer,
        )
    }

    private fun layerAtTouch(active: ReaderSelection, data: LayoutData, touch: Int): HighlightAnchorLayer {
        if (touch >= 0) {
            for (segment in active.segments) {
                val range = data.bodyIndex.range(segment) ?: continue
                if (touch >= range.from && touch < range.to) return segment.layer
            }
        }
        return active.segments.firstOrNull()?.layer ?: HighlightAnchorLayer.ORIGINAL
    }

    private fun highlightAt(x: Float, y: Float, selected: Long? = null): Long? {
        if (highlights.isEmpty()) return null
        val data = layoutData ?: return null
        val offset = offsetAt(x, y) ?: return null
        return highlightIdAt(highlightMarks(data), offset, selected)
    }

    /** 可视区内看得见、点得到的手柄落点（视图坐标）。 */
    private fun handlePlaces(): List<HandlePlace> {
        handleOut.clear()
        val data = layoutData ?: return handleOut
        val active = selection ?: return handleOut
        val lines = visibleLines(data)
        if (lines.isEmpty()) return handleOut
        val rect = data.content
        if (rect.width() <= 0 || rect.height() <= 0) return handleOut
        val layout = data.layout
        if (layout.lineCount == 0) return handleOut
        val offsetY = rect.top - scrollY + pullOffset
        for (end in 0..1) {
            // 与下划线、菜单同一个解析口径（按层 + 显示坐标）：柄要精确落在线的两端。
            val segment = if (end == 0) active.segments.first() else active.segments.last()
            val range = data.bodyIndex.range(segment) ?: continue
            val absolute = if (end == 0) range.from else range.to
            val isEnd = end == 1
            val lineOffset = if (isEnd) (absolute - 1).coerceAtLeast(0) else absolute
            val line = layout.getLineForOffset(lineOffset.coerceIn(0, layout.text.length - 1))
            if (line !in lines) continue
            val rawY = handlePainter.centerY(layout.getLineBaseline(line), offsetY)
            if (rawY < rect.top - handleCullPad * 2 || rawY > rect.bottom + handleCullPad * 2) continue
            // 行末取本行真实字形右边界、行内取插入点 x，与下划线右端同一口径。
            val handleX = if (isEnd) layout.selectionEndXOnLine(absolute, line) else xForOffset(layout, absolute)
            val x = (handleX + rect.left)
                .coerceIn(rect.left + handleRadius, rect.right - handleRadius)
            val y = rawY.coerceIn(rect.top + handleRadius, (rect.bottom - handleRadius).coerceAtLeast(rect.top + handleRadius))
            val slot = handlePool[handleOut.size]
            slot.drag = if (end == 0) Drag.Start else Drag.End
            slot.x = x
            slot.y = y
            handleOut += slot
        }
        return handleOut
    }

    private fun hitHandle(x: Float, y: Float): Drag {
        for (place in handlePlaces()) {
            if (near(x, y, place.x, place.y)) return place.drag
        }
        return Drag.None
    }

    private fun near(x: Float, y: Float, targetX: Float, targetY: Float): Boolean {
        val dx = x - targetX
        val dy = y - targetY
        return dx * dx + dy * dy <= handleTouchRadius * handleTouchRadius
    }

    private fun updateDrag(x: Float, y: Float) {
        if (drag == Drag.None || drag == Drag.Collapsed) return
        dragOrigin?.let { origin ->
            val rect = origin.data.content
            val band = DRAG_SCROLL_BAND_DP * density
            val stillAtEdge = if (pendingSliceLandingFirst == true) y > rect.bottom - band else y < rect.top + band
            if (stillAtEdge) {
                dragScrollX = x
                dragScrollY = y
                return
            }
            restoreDragOrigin()
        }
        val offset = offsetAt(x, y) ?: return
        moveEndpoint(offset, allowCollapse = !touchActive)
        maybeArmDragScroll(x, y)
    }

    private fun moveEndpoint(offset: Int, allowCollapse: Boolean) {
        val active = selection ?: return
        val data = layoutData ?: return
        val role = when (drag) {
            Drag.Start -> DragRole.Start
            Drag.End -> DragRole.End
            Drag.None, Drag.Collapsed -> return
        }
        val outcome = data.bodyIndex.drag(active, role, offset, allowCollapse)
        when (outcome) {
            is DragOutcome.Move -> {
                drag = when (outcome.role) {
                    DragRole.Start -> Drag.Start
                    DragRole.End -> Drag.End
                    DragRole.None -> drag
                }
                selection = outcome.selection
                invalidate()
            }
            DragOutcome.Collapsed -> {
                selection = null
                drag = Drag.Collapsed
                invalidate()
                listener?.onSelectionCleared()
            }
            DragOutcome.Unchanged -> Unit
        }
    }

    private fun restoreDragOrigin(): Boolean {
        val origin = dragOrigin ?: return false
        dragOrigin = null
        invalidatePendingLayout()
        sliceSwitchSelection = null
        sliceSwitchDrag = Drag.None
        pendingSliceLandingFirst = null
        sliceContextData = origin.data.sliceContext
        layoutData = origin.data
        initialApplied = true
        lastContentKey = null
        selection = origin.selected
        drag = origin.role
        invalidate()
        scrollY = origin.position
        maxScroll = (origin.data.contentBottom - origin.data.content.height()).coerceAtLeast(0)
        return true
    }

    private fun finishDrag() {
        restoreDragOrigin()
        stopDragScroll()
        drag = Drag.None
        val active = selection
        invalidate()
        if (active != null) publishSelection(active)
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        selectionMenu.availableActions.forEach { action ->
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(0x01020000 + action.ordinal, action.label))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        selectionMenu.availableActions.firstOrNull { 0x01020000 + it.ordinal == action }?.let {
            dispatchSelectionAction(it)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    fun setReadOnlyQuery(enabled: Boolean) {
        if (readOnlyQuery == enabled) return
        readOnlyQuery = enabled
        invalidate()
    }

    private var selectionActionsVisible = true
    fun setSelectionActionsVisible(visible: Boolean) {
        if (selectionActionsVisible == visible) return
        selectionActionsVisible = visible
        if (!visible) selectionMenu.hide()
        invalidate()
    }
    private val selectionMenu = SelectionActionMenu(resources.displayMetrics.density)

    private fun drawSelectionMenu(canvas: Canvas) {
        selectionMenu.hide()
        if (!selectionActionsVisible) return
        if (touchActive || drag != Drag.None || !scroller.isFinished) return
        val data = layoutData ?: return
        val savedIds = highlights.filter { it.selected }.map { it.id }.toSet()
        val lines = visibleLines(data)
        if (lines.isEmpty()) return
        val first = data.layout.getLineStart(lines.first)
        val last = data.layout.getLineEnd(lines.last)
        val ranges = if (savedIds.isNotEmpty()) {
            highlightMarks(data).filter { it.id in savedIds && it.to > first && it.from < last }.map { it.from to it.to }
        } else {
            val active = selection ?: return
            data.bodyIndex.visibleIndices(active, first, last).mapNotNull { index ->
                data.bodyIndex.range(active.segments[index])?.let { it.from to it.to }
            }
        }
        if (ranges.isEmpty()) return
        val rect = data.content
        if (rect.width() <= 0 || rect.height() <= 0) return
        val originY = rect.top - scrollY
        val viewport = android.graphics.RectF(rect)
        val anchor = selectionMenuAnchor(data.layout, ranges, viewport, originY) ?: return
        val actions = if (savedIds.isNotEmpty()) {
            selectionActions(saved = true, readOnly = readOnlyQuery)
        } else {
            val active = selection ?: return
            selectionActions(
                saved = false,
                overlap = selectionOverlapsSaved(active, data.bodyIndex, highlightMarks(data)),
                readOnly = readOnlyQuery,
            )
        }
        selectionMenu.place(anchor, viewport, actions)
        selectionMenu.draw(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectionMenu.touch(event, ::dispatchSelectionAction)) {
            touchActive = false
            invalidate()
            return true
        }
        // Hide immediately while moving the handles; show again only after release.
        invalidate()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touchActive = true
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) touchActive = false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                touchDownAt = SystemClock.uptimeMillis()
                if (!scroller.isFinished) {
                    scroller.abortAnimation()
                    invalidate()
                }
                finishPull()
                // 入场动画期间按下：立即落到终态，否则选句的命中点会跟着那 12dp 偏移。
                finishEnter()
                val handle = if (selection != null) hitHandle(event.x, event.y) else Drag.None
                if (handle != Drag.None) {
                    handleMoved = false
                    drag = handle
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag != Drag.None) {
                    handleMoved = true
                    updateDrag(event.x, event.y)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                touchDownAt = 0L
                if (drag != Drag.None) {
                    if (handleMoved && dragOrigin == null) updateDrag(event.x, event.y)
                    finishDrag()
                    return true
                }
                settlePull()
                scheduleReport(markNavigation = false)
            }
            MotionEvent.ACTION_CANCEL -> {
                touchDownAt = 0L
                stopDragScroll()
                if (drag != Drag.None) {
                    finishDrag()
                    return true
                }
                settlePull()
                scheduleReport(markNavigation = false)
            }
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    private var volumePageEnabled = true

    fun setVolumePageEnabled(enabled: Boolean) {
        volumePageEnabled = enabled
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> {
            if (volumePageEnabled) {
                scrollPage(forward = true)
                true
            } else super.onKeyDown(keyCode, event)
        }
        KeyEvent.KEYCODE_VOLUME_UP -> {
            if (volumePageEnabled) {
                scrollPage(forward = false)
                true
            } else super.onKeyDown(keyCode, event)
        }
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
            scrollPage(forward = true)
            true
        }
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> {
            scrollPage(forward = false)
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onDetachedFromWindow() {
        restoreDragOrigin()
        positionAt(scrollY)?.let { listener?.onPositionChanged(it.first, it.second) }
        if (translationScrollInProgress) {
            translationScrollInProgress = false
            val current = chapter
            if (current != null) listener?.onNeedTranslations(
                readerScope(
                    current,
                    userNavigation = false,
                    navigationEpoch = activeNavigationEpoch,
                ),
            )
        }
        waitingLayoutCommit?.let { ReaderLayoutThread.main.removeCallbacks(it) }
        waitingLayoutCommit = null
        stopDragScroll()
        touchActive = false
        removeCallbacks(reportRunnable)
        removeCallbacks(edgeResetRunnable)
        scroller.forceFinished(true)
        pullAnimator?.cancel()
        pullAnimator = null
        enterAnimator?.cancel()
        enterAnimator = null
        layoutCancel?.cancel()
        layoutCancel = null
        layoutRequestId++
        inflightKey = null
        layoutPending = false
        layoutFailed = false
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        if (layoutFailed) {
            val anchor = if (initialApplied) positionAt(scrollY) else null
            layoutFailed = false
            layoutData = null
            inflightKey = null
            rebuild(anchor)
            invalidate()
            return true
        }
        listener?.onTap()
        return super.performClick()
    }
}
