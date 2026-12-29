package org.ao3reader.ui.reader

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.ui.common.argb
import org.ao3reader.ui.common.spScale
import java.util.Locale
import kotlin.math.abs

private const val TURN_DURATION_MS = 220L

private const val DRAG_COMMIT_FRACTION = 0.33f

private const val DRAG_DIRECTION_RATIO = 1.3f

private const val DRAG_EDGE_DAMPING = 0.22f

private const val DRAG_EDGE_MAX = 0.35f

private const val DRAG_EDGE_CHAPTER_DP = 72f

private const val DRAG_FLING_VELOCITY_DP = 400f

private const val DRAG_SETTLE_MAX_MS = 260L
private const val DRAG_SETTLE_MIN_MS = 90L

private const val AUTO_TURN_BAND_DP = 56f

private const val AUTO_TURN_FIRST_MS = 500L

private const val AUTO_TURN_REPEAT_MS = 620L
private const val AUTO_TURN_ACCEL_MS = 120L
private const val AUTO_TURN_REPEAT_MAX_MS = 1200L

private const val TRANSLATION_REBUILD_DELAY_MS = 500L

data class HighlightSpan(
    val id: Long,
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val quote: String? = null,
    val hasNote: Boolean = false,
    val selected: Boolean = false,
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationProfile: String = "",
    val translationQuote: String? = null,
    val translationStartOffset: Int? = null,
    val translationEndOffset: Int? = null,
    val translationKey: String = "",
    val beforeText: String = "",
    val afterText: String = "",
    val searchResult: Boolean = false,
)

class ReaderPageView(context: Context) : View(context) {
    interface Listener {
        fun onPageChanged(paragraphIndex: Int, characterOffset: Int)
        /** 页码：`page` 从 0 起，`count` 是本章总页数。 */
        fun onPageInfo(chapter: Int, page: Int, count: Int, sliceIndex: Int = 0, sliceCount: Int = 1)
        fun onNeedTranslations(scope: ReaderTranslationScope)
        fun onLayoutFinished(success: Boolean) {}
        fun onTap()
        fun onChapterEdge(forward: Boolean)
        fun onAutoPageChapterEdge(forward: Boolean) {
            onChapterEdge(forward)
        }
        fun onSelectionChanged(selection: ReaderSelection)
        fun onHighlightTapped(id: Long)

        fun onHighlightLongPressed(id: Long)
        fun onSelectionAction(action: SelectionAction) {}
        /** 点「查词/翻译」：带上选区原文、默认查询词与候选词（只取触点所在层，按阅读顺序）。 */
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
        val geometry: PageGeometry,
        val styles: List<StyleRun>,
        val imageSlots: List<ImageSlot>,
        val palette: ReaderPalette,
        val specKey: String,
        val chapterIndex: Int,
        val inkDescent: Int,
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
        /** 本版面所属片段下标（0 起）。 */
        val sliceIndex: Int = 0,
        /** 本版面所属片段的上下文；旧路径为 null（等价整章单片）。 */
        val sliceContext: SliceContext? = null,
    ) {
        val bodyIndex by lazy(LazyThreadSafetyMode.NONE) {
            BodySelectionIndex(layout.text, contentSpans, translationProfile, styles)
        }
    }

    private enum class Drag { None, Start, End, Collapsed }

    /** 一个手柄在视图坐标里的落点。 */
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

    private var chapter: Chapter? = null
    /** 当前章的切片索引与当前片上下文；所有局部 ↔ 原文章节坐标换算都通过 [sliceContextData]。 */
    private var sliceIndexData: ChapterSliceIndex? = null
    private var sliceContextData: SliceContext? = null
    /** 片切换后首次落位：true = 片首，false = 片尾最后一个有内容的页；null = 无待落位。 */
    private var pendingSliceLandingFirst: Boolean? = null
    private var pendingSliceUserNavigation = false
    private var sliceSwitchSelection: ReaderSelection? = null
    private var sliceSwitchDrag: Drag = Drag.None
    private data class DragOrigin(
        val data: LayoutData,
        val selected: ReaderSelection,
        val role: Drag,
        val position: Int,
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
    /** 首次排版的显式落位目标。只在 [initialApplied] 为 false 时生效。 */
    private var initialDestination: ReaderDestination = ReaderDestination.ChapterStart
    private var initialApplied = false
    private var lastContentKey: String? = null
    private var lastStructKey: String? = null
    /** 最近一次已处理的「要求立即排版」译文令牌。同一个令牌只跳过防抖一次。 */
    private var lastTranslationLayoutNowToken = 0L
    private var inflightKey: String? = null
    private var layoutPending = false
    private var layoutFailed = false
    @Volatile
    private var layoutRequestId = 0
    /** 在跑那份排版的取消令牌。提交新请求时先作废它，让旧任务在段落边界提前退出； 只靠 `requestId` 的话，旧任务会白排完一整个版面才被丢弃。 */
    @Volatile
    private var layoutCancel: LayoutCancelToken? = null
    private val uiHandler = ReaderLayoutThread.main
    private var deferredRebuildPending = false
    private val deferredRebuild = Runnable {
        deferredRebuildPending = false
        if (chapter != null) rebuild(if (initialApplied) currentPosition() else null)
    }

    private val autoTurnTick = object : Runnable {
        override fun run() {
            if (!autoTurnArmed) return
            if (!turnPageForDrag(autoTurnForward)) {
                stopAutoTurn()
                return
            }
            updateDrag(autoTurnX, autoTurnY)
            postDelayed(this, nextAutoTurnDelay())
            autoTurnStep++
        }
    }

    private fun nextAutoTurnDelay(): Long =
        (AUTO_TURN_REPEAT_MS + AUTO_TURN_ACCEL_MS * autoTurnStep).coerceAtMost(AUTO_TURN_REPEAT_MAX_MS)
    private var layoutData: LayoutData? = null
    private var currentPage = 0
    private var listener: Listener? = null
    private var onDestinationApplied: ((Long, Int) -> Unit)? = null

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
    private var lastSelectionToken = 0
    private var lastJumpToken = 0
    private var pendingJump: ReaderDestination? = null
    private var pendingNavigationRequest: ReaderNavigationRequest? = null
    private var lastNavigationRequestId = Long.MIN_VALUE

    private var navigationEpoch = 0L
    private var activeNavigationEpoch = 0L
    private var navigationOpen = false

    private var autoTurnArmed = false
    private var autoTurnForward = false
    private var autoTurnX = 0f
    private var autoTurnY = 0f
    private var autoTurned = false
    private var autoTurnStep = 0

    private val readingAutoAdvance = ReadingAutoAdvanceTimer(
        post = { delay, action -> postDelayed(action, delay) },
        remove = { action -> removeCallbacks(action) },
        onDue = { onReadingAutoAdvanceDue() },
    )

    private var pageTurnEffect = PageTurnEffect.NONE
    private var turnBitmap: Bitmap? = null
    private var turnBuffer: Bitmap? = null
    private var turnProgress = 1f
    private var turnDirection = 1
    private class PendingRebuild(val restore: Pair<Int, Int>?)
    private var pendingRebuild: PendingRebuild? = null

    private var previewPage: Int? = null
    private var turnAnimator: ValueAnimator? = null

    private enum class TurnPhase { IDLE, PENDING, DRAGGING, SETTLING }

    private var turnPhase = TurnPhase.IDLE

    /** 当前吸附动画的落点：true = 提交翻页，false = 回弹。 */
    private var settleCommits = false

    private var edgeDrag = false

    private var dragForward = true

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val turnThresholds = TurnThresholds(
        commitFraction = DRAG_COMMIT_FRACTION,
        flingVelocityPx = DRAG_FLING_VELOCITY_DP * density,
        edgeChapterPx = DRAG_EDGE_CHAPTER_DP * density,
        edgeFlickMinPx = touchSlop * 3f,
        edgeDamping = DRAG_EDGE_DAMPING,
        edgeMaxProgress = DRAG_EDGE_MAX,
    )
    private var downX = 0f
    private var downY = 0f
    private var velocityTracker: VelocityTracker? = null

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (layoutFailed) return performClick()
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
            when {
                event.x < width * 0.30f -> previousPage()
                event.x > width * 0.70f -> nextPage()
                else -> listener?.onTap()
            }
            return true
        }

        override fun onLongPress(event: MotionEvent) {
            // 过场还在跑时长按，选区坐标是按"落位之后的那一页"算的，与视觉差一屏：先定住再取词。
            endTurnNow()
            selectWordAt(event.x, event.y)
        }

        override fun onDown(event: MotionEvent): Boolean = true

        override fun onFling(
            first: MotionEvent?,
            second: MotionEvent,
            velocityX: Float,
            velocityY: Float,
        ): Boolean {
            if (first == null) return false
            val dx = second.x - first.x
            val dy = second.y - first.y
            if (abs(dx) > abs(dy) && abs(dx) > 48f) {
                if (dx < 0) nextPage() else previousPage()
                return true
            }
            return false
        }
    })

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun setListener(value: Listener?) {
        listener = value
    }

    fun setOnDestinationApplied(value: ((Long, Int) -> Unit)?) {
        onDestinationApplied = value
    }

    /** 参数变化时才重置计时器，避免重组推迟翻页。 */
    fun setReadingAutoAdvance(enabled: Boolean, intervalMs: Long) {
        if (!readingAutoAdvance.update(enabled, intervalMs)) return
        if (readingAutoAdvance.enabled) restartReadingAutoAdvance() else stopReadingAutoAdvance()
    }

    private fun showReadingAutoAdvanceKeepScreenOn() {
        keepScreenOn = isAttachedToWindow && windowVisibility == VISIBLE
    }

    private fun restartReadingAutoAdvance() {
        if (!readingAutoAdvance.enabled) {
            keepScreenOn = false
            return
        }
        readingAutoAdvance.arm()
        showReadingAutoAdvanceKeepScreenOn()
    }

    private fun stopReadingAutoAdvance() {
        readingAutoAdvance.cancel()
        keepScreenOn = false
    }

    private fun canReadingAutoAdvanceTurnNow(): Boolean {
        val data = layoutData
        return canAutoPageTurnNow(
            attached = isAttachedToWindow,
            windowVisible = windowVisibility == VISIBLE,
            layoutApplied = initialApplied && data != null,
            layoutPending = layoutPending,
            layoutFailed = layoutFailed,
            hasPages = data?.geometry?.pageStarts?.isNotEmpty() == true,
            selectionActive = selection != null,
            gestureActive = drag != Drag.None || touchActive,
            turnIdle = turnPhase == TurnPhase.IDLE && turnBitmap == null,
        )
    }

    private fun onReadingAutoAdvanceDue() {
        keepScreenOn = false
        if (!canReadingAutoAdvanceTurnNow()) return
        val data = layoutData ?: return
        if (currentPage + 1 >= data.geometry.pageStarts.size) {
            val next = adjacentSlice(forward = true)
            if (next != null) {
                switchSlice(next, landingFirst = true, userNavigation = true)
                return
            }
            listener?.onAutoPageChapterEdge(true)
            return
        }
        if (startTurn(forward = true)) return
        activeNavigationEpoch = ++navigationEpoch
        currentPage++
        notifyPageChanged(userNavigation = true)
        invalidate()
        restartReadingAutoAdvance()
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
        pageTurnEffect: PageTurnEffect = PageTurnEffect.NONE,
        /** 译文提交要求立即排版的令牌；变化时跳过 500ms 合并窗口，立即重排。 */
        translationLayoutNowToken: Long = 0L,
        translationProfile: String = "",
        initialSelection: ReaderSelection? = null,
        bodyFonts: ReaderFontSet = ReaderFontSet.SYSTEM,
    ) {
        if (this.translationProfile != translationProfile) {
            this.translationProfile = translationProfile
            cachedMarksFor = null
        }
        this.pageTurnEffect = pageTurnEffect
        this.initialDestination = initialDestination
        if (!initialApplied) {
            openingContentAnchor = initialContentAnchor
                ?.takeUnless { initialDestination == ReaderDestination.ChapterEnd }
        }
        // 跨章跳转等首次排版完成后执行，同章跳转记录为 pendingJump。
        navigationRequest?.let { request ->
            if (request.chapterIndex == chapter.index && request.id != lastNavigationRequestId) {
                lastNavigationRequestId = request.id
                pendingNavigationRequest = request
                if (initialApplied && this.chapter?.index == chapter.index) {
                    pendingJump = request.destination
                }
            }
        }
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
            stopAutoTurn()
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
                anchor != null && dest == ReaderDestination.ChapterStart -> sliceIndexForAnchor(index, anchor)
                else -> 0
            }.coerceIn(0, (index.sliceCount - 1).coerceAtLeast(0))
            sliceContextData = SliceContext(index, index.slices[target])
        }
        val navigationDestination = pendingNavigationRequest?.takeIf { it.chapterIndex == chapter.index }?.destination
            ?: if (jumpChanged) this.initialDestination else null
        val currentIndex = sliceIndexData
        if (!chapterChanged && !contentChanged && navigationDestination != null && currentIndex != null) {
            val target = sliceIndexForDestination(currentIndex, navigationDestination)
            if (target != sliceContextData?.sliceIndex) {
                val changed = sliceContextData?.sliceIndex != target
                sliceContextData = SliceContext(currentIndex, currentIndex.slices[target])
                if (changed) {
                    layoutData = null
                    initialApplied = false
                    selection = null
                    drag = Drag.None
                    abortTurn()
                }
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
        // 仅接收后台验证并加载完成的字形。 字体变化会改变字宽与行高，必须进入结构指纹触发整章重排。
        this.fonts = bodyFonts
        val activeContext = sliceContextData
        val sliceKey = activeContext?.let { "${it.sliceIndex}/${it.slice.ruleVersion}/${it.slice.contentVersion}" } ?: "all"
        val relevantTranslationKeys = activeContext?.slice?.relevantTranslationKeys(chapter)
        val structKey = buildString(128) {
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
            append(isChinese).append('|').append(translationEnabled)
            append('|').append(translationDisplay.name)
            // 语言证据变化会换引擎，同样必须重排。
            append('|').append(documentLanguageTag).append('|').append(translationLanguageTag)
            // 正文字体身份（中/英两项有效选择）变化必须整章重排。
            append('|').append(bodyFonts.key)
        }
        val key = buildString(160) {
            append(structKey)
            // 图片集合变了（新图落盘、下载失败转占位）必须重排：图片高度参与分页。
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
            if (width > 0 && height > 0 && layoutData == null) {
                rebuild(null)
            } else if (viewportChanged) {
                reapplyViewport()
            } else if (pendingRebuild != null && turnPhase == TurnPhase.IDLE) {
                flushPendingRebuild()
            } else {
                applyPendingJump()
            }
            return
        }
        if (structKey == lastStructKey) {
            this.translations = translations
            this.images = images
            lastContentKey = key
            val immediate = translationLayoutNowToken != lastTranslationLayoutNowToken
            lastTranslationLayoutNowToken = translationLayoutNowToken
            if (viewportChanged && !immediate) reapplyViewport()
            if (immediate) {
                rebuild(if (initialApplied) currentPosition() else null)
            } else {
                scheduleDeferredRebuild()
            }
            return
        }
        val sameChapter = this.chapter?.index == chapter.index
        val saved = if (sameChapter) currentPosition() else null
        this.chapter = chapter
        this.settings = settings
        this.isChinese = isChinese
        this.translations = translations
        this.translationEnabled = translationEnabled
        this.translationColor = translationColor
        this.images = images
        lastContentKey = key
        lastStructKey = structKey
        lastTranslationLayoutNowToken = translationLayoutNowToken
        if (!sameChapter) {
            stopAutoTurn()
            readingAutoAdvance.cancel()
            keepScreenOn = false
            autoTurned = false
            pendingRebuild = null
            abortTurn()
            initialApplied = false
            layoutData = null
            currentPage = 0
            selection = null
            drag = Drag.None
            pendingJump = null
            lastJumpToken = jumpToken
            pendingSliceLandingFirst = null
            sliceSwitchSelection = null
            sliceSwitchDrag = Drag.None
            if (pendingNavigationRequest?.chapterIndex != chapter.index) {
                pendingNavigationRequest = null
            }
        }
        if (width > 0 && height > 0) {
            rebuild(if (initialApplied) saved else null)
        }
        invalidate()
    }

    private fun scheduleDeferredRebuild() {
        deferredRebuildPending = true
        uiHandler.removeCallbacks(deferredRebuild)
        uiHandler.postDelayed(deferredRebuild, TRANSLATION_REBUILD_DELAY_MS)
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

    private fun sliceIndexForAnchor(index: ChapterSliceIndex, anchor: ReaderContentAnchor): Int {
        val paragraph = contentKeyParagraph(anchor.key) ?: return 0
        val offset = contentKeyParagraphStart(anchor.key) + anchor.sourceOffset.coerceAtLeast(0)
        return index.sliceForPosition(paragraph, offset)
    }

    private fun sliceIndexForDestination(index: ChapterSliceIndex, destination: ReaderDestination): Int = when (destination) {
        ReaderDestination.ChapterStart -> 0
        ReaderDestination.ChapterEnd -> index.sliceCount - 1
        is ReaderDestination.SourcePosition -> index.sliceForPosition(destination.paragraph, destination.offset)
    }

    private fun adjacentSlice(forward: Boolean): Int? {
        val ctx = sliceContextData ?: return null
        val target = ctx.sliceIndex + if (forward) 1 else -1
        return target.takeIf { it in 0 until ctx.sliceCount }
    }

    private fun switchSlice(
        targetIndex: Int,
        landingFirst: Boolean,
        userNavigation: Boolean,
        selectionGlobal: ReaderSelection? = null,
        dragRole: Drag = Drag.None,
    ) {
        val index = sliceIndexData ?: return
        if (targetIndex !in index.slices.indices) return
        sliceContextData = SliceContext(index, index.slices[targetIndex])
        pendingSliceLandingFirst = landingFirst
        pendingSliceUserNavigation = userNavigation
        sliceSwitchSelection = selectionGlobal
        sliceSwitchDrag = dragRole
        pendingJump = null
        openingContentAnchor = null
        initialDestination = ReaderDestination.ChapterStart
        layoutData = null
        initialApplied = false
        currentPage = 0
        selection = null
        if (dragRole == Drag.None) drag = Drag.None
        stopAutoTurn()
        abortTurn()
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

    private fun rebuild(restore: Pair<Int, Int>?) {
        if (turnPhase == TurnPhase.DRAGGING || turnPhase == TurnPhase.SETTLING) {
            pendingRebuild = PendingRebuild(restore)
            return
        }
        pendingRebuild = null
        uiHandler.removeCallbacks(deferredRebuild)
        deferredRebuildPending = false
        if (turnBitmap != null || turnAnimator != null) abortTurn()
        val currentChapter = chapter
        if (currentChapter == null) {
            layoutData = null
            return
        }
        val rect = contentRect()
        if (rect.width() <= 0 || rect.height() <= 0) {
            layoutData = null
            return
        }

        val activeCtx = sliceContextData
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
            contentWidth = rect.width(),
            contentHeight = rect.height(),
            textSizePx = (settings.fontSizeSp * scaledDensity).toInt(),
        )
        val text = built.text
        // 每次排版独立创建画笔，避免后续字号变化影响已生成的版面。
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
            width = rect.width(),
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

        val targetSliceIndex = activeCtx?.sliceIndex ?: 0
        val reusable = layoutData
        if (reusable != null && reusable.specKey == specKey &&
            reusable.chapterIndex == currentChapter.index && reusable.sliceIndex == targetSliceIndex
        ) {
            invalidatePendingLayout()
            applyLayout(
                layout = reusable.layout,
                paint = paint,
                built = built,
                layoutWidth = rect.width(),
                restore = restore,
                specKey = specKey,
                chapterIndex = currentChapter.index,
                sliceContext = activeCtx,
            )
            return
        }
        if (inflightKey == specKey) return

        if (reusable != null && (reusable.chapterIndex != currentChapter.index || reusable.sliceIndex != targetSliceIndex)) {
            layoutData = null
            initialApplied = false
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

        // 后台排版结果须同时匹配当前请求 ID 和章号。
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
                    readingAutoAdvance.cancel()
                    keepScreenOn = false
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
                    layout = layout,
                    paint = paint,
                    built = built,
                    layoutWidth = layoutWidth,
                    restore = restore,
                    specKey = specKey,
                    chapterIndex = chapterIndex,
                    sliceContext = activeCtx,
                )
            }
        }
    }

    /** 在主线程按最新视口恢复阅读位置，排版期间面板高度可能变化。 */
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
                    if (touchActive || drag != Drag.None || turnPhase == TurnPhase.DRAGGING || turnPhase == TurnPhase.SETTLING) {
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
        if (sliceSwitchSelection == null && (selection != null || (layoutData != null && highlights.any { it.selected }) || touchActive || drag != Drag.None || turnPhase == TurnPhase.DRAGGING || turnPhase == TurnPhase.SETTLING)) {
            postLayoutWhenIdle(layoutRequestId) {
                applyLayout(layout, paint, built, layoutWidth, restore, specKey, chapterIndex, sliceContext)
            }
            return
        }
        val ctx = sliceContext
        val sliceIndex = ctx?.sliceIndex ?: 0
        val activateScope = pendingNavigationRequest != null || pendingJump != null ||
            !initialApplied || translationScopePending
        // 替换排版前，从当前显示的版面读取锚点。
        val hasLiveLayout = initialApplied && layoutData?.chapterIndex == chapterIndex &&
            layoutData?.sliceIndex == sliceIndex
        val livePageAnchor = if (hasLiveLayout) currentContentAnchor() else null
        val livePositionGlobal = if (hasLiveLayout) currentPosition() else null
        val livePosition = localizePosition(livePositionGlobal, ctx)
        val request = pendingNavigationRequest?.takeIf { it.chapterIndex == chapterIndex }
        // 模式切换（同章恢复）才允许 opening anchor 参与；有显式请求时它必须让位。
        val openingAnchor = if (!initialApplied && request == null) openingContentAnchor else null
        val liveAnchor = if (hasLiveLayout) {
            midPageContentAnchor() ?: livePageAnchor ?: openingAnchor
        } else {
            openingAnchor
        }
        val rect = contentRect()
        if (rect.width() <= 0 || rect.height() <= 0) return
        if (rect.width() != layoutWidth) {
            layoutData = null
            rebuild(restore)
            return
        }
        val inkDescent = ReaderTextComposer.inkDescentOf(built, paint)
        val geometry = computeGeometry(layout, rect, inkDescent)
        layoutData = LayoutData(
            layout,
            paint,
            built.ranges,
            built.originalRanges,
            built.paragraphs,
            geometry,
            built.styles,
            built.imageSlots,
            built.palette,
            specKey,
            chapterIndex,
            inkDescent,
            paint.fontMetrics.descent,
            built.imageClamped,
            built.contentSpans,
            originalParagraphs = built.originalParagraphs,
            displayIsTranslation = built.displayIsTranslation,
            translationProfile = translationProfile,
            links = built.links,
            paragraphLinks = built.paragraphLinks,
            fonts = built.fonts,
            sliceIndex = sliceIndex,
            sliceContext = ctx,
        )
        val switchSelection = sliceSwitchSelection
        dragOrigin = null
        sliceSwitchSelection = null
        openingSelection?.let { pending ->
            selection = pending
            openingSelection = null
        }
        requestPendingImages(built.pendingImages)
        val explicit = pendingJump
        val active = selection
        // 落位优先级：显式导航请求 → 待执行的显式跳转 → 当前选区 → 同章实时语义锚点 → 首次显式目标 → 普通进度恢复。
        val semanticOffset = if (request == null && explicit == null && active == null && liveAnchor != null) {
            contentOffsetOf(built.contentSpans, liveAnchor)
        } else {
            null
        }
        val initialLanding = if (request == null && !initialApplied && explicit == null &&
            active == null && restore == null
        ) {
            initialDestination
        } else {
            null
        }
        // 恢复坐标是原文章节坐标：先换成本地原文坐标，再按「仅译文」换成屏幕坐标。
        val restoreTarget = localizePosition(restore, ctx)?.let {
            it.first to ReaderTextComposer.displayOffset(
                built.originalRanges,
                built.originalParagraphs,
                it.first,
                it.second,
            )
        }
        val requestLocal = request?.let { localizeDestination(it.destination, ctx) }
        val explicitLocal = explicit?.let { localizeDestination(it, ctx) }
        val landingFirst = pendingSliceLandingFirst
        currentPage = when {
            requestLocal != null -> pageForDestination(
                layout, geometry.pageStarts, built.originalRanges, built.originalParagraphs,
                requestLocal, built.contentSpans, translationProfile,
            )
            explicitLocal != null -> pageForDestination(
                layout, geometry.pageStarts, built.originalRanges, built.originalParagraphs, explicitLocal,
                built.contentSpans, translationProfile,
            )
            active != null -> layoutData?.bodyIndex?.firstOffset(active)?.let {
                pageForContentOffset(layout, geometry.pageStarts, it)
            } ?: 0
            semanticOffset != null -> pageForContentOffset(layout, geometry.pageStarts, semanticOffset)
            landingFirst != null -> if (landingFirst) 0 else lastContentPage(layout, geometry.pageStarts)
            initialLanding != null -> pageForDestination(
                layout, geometry.pageStarts, built.originalRanges, built.originalParagraphs,
                localizeDestination(initialLanding, ctx), built.contentSpans, translationProfile,
            )
            restoreTarget != null -> restorePage(
                layout, geometry.pageStarts, built, restoreTarget, livePageAnchor, livePosition,
            )
            else -> 0
        }
        pendingSliceLandingFirst = null
        pendingJump = null
        initialApplied = true
        request?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        if (switchSelection != null) {
            selection = switchSelection
            drag = sliceSwitchDrag
            sliceSwitchDrag = Drag.None
            layoutData?.bodyIndex?.entry(landingFirst == true)?.let { moveEndpoint(it, allowCollapse = false) }
            if (touchActive && drag != Drag.None) {
                maybeAutoTurn(autoTurnX, autoTurnY)
                updateDrag(autoTurnX, autoTurnY)
            } else {
                drag = Drag.None
                selection?.let(::publishSelection)
            }
        }
        listener?.onLayoutFinished(true)
        val userNavigation = pendingSliceUserNavigation
        pendingSliceUserNavigation = false
        notifyPageChanged(activateScope, userNavigation = userNavigation)
        invalidate()
        restartReadingAutoAdvance()
    }

    private fun restorePage(
        layout: ReaderTextLayout,
        pageStarts: IntArray,
        built: BuiltText,
        target: Pair<Int, Int>?,
        livePageAnchor: ReaderContentAnchor?,
        livePosition: Pair<Int, Int>?,
    ): Int {
        if (target != null) {
            val page = pageForPosition(layout, pageStarts, built.originalRanges, target.first, target.second)
            val range = built.originalRanges.getOrNull(target.first)
            val lines = pageLines(pageStarts, layout.lineCount, page)
            if (range != null && !lines.isEmpty()) {
                val offset = range.first + target.second.coerceAtLeast(0)
                if (offset >= layout.getLineStart(lines.first) && offset < layout.getLineEnd(lines.last)) {
                    return page
                }
            }
        }
        if (livePageAnchor != null) {
            val offset = contentOffsetOf(built.contentSpans, livePageAnchor)
            if (offset != null) return pageForContentOffset(layout, pageStarts, offset)
        }
        if (livePosition != null) {
            val display = ReaderTextComposer.displayOffset(
                built.originalRanges,
                built.originalParagraphs,
                livePosition.first,
                livePosition.second,
            )
            return pageForPosition(layout, pageStarts, built.originalRanges, livePosition.first, display)
        }
        return 0
    }

    private fun reapplyViewport() {
        val data = layoutData ?: return
        val rect = contentRect()
        if (rect.width() <= 0 || rect.height() <= 0 ||
            rect.width() != data.geometry.content.width() || data.imageClamped
        ) {
            rebuild(if (initialApplied) currentPosition() else null)
            return
        }
        if (turnPhase == TurnPhase.DRAGGING || turnPhase == TurnPhase.SETTLING) {
            pendingRebuild = PendingRebuild(if (initialApplied) currentPosition() else null)
            return
        }
        // 用旧页表记录当前页首字符，再替换 layoutData。
        val semanticAnchor = if (initialApplied) currentContentAnchor() else null
        val anchor = if (initialApplied) currentPosition() else null
        val geometry = computeGeometry(data.layout, rect, data.inkDescent)
        val next = data.copy(geometry = geometry)
        layoutData = next
        val explicit = pendingJump
        val request = pendingNavigationRequest?.takeIf { it.chapterIndex == next.chapterIndex }
        val active = selection
        val ctx = next.sliceContext
        val semanticOffset = if (request == null && explicit == null && active == null && semanticAnchor != null) {
            contentOffsetOf(next.contentSpans, semanticAnchor)
        } else {
            null
        }
        val initialLanding = if (request == null && !initialApplied && explicit == null &&
            active == null && anchor == null
        ) {
            initialDestination
        } else {
            null
        }
        currentPage = when {
            request != null -> pageForDestination(
                next.layout, geometry.pageStarts, next.originalRanges, next.originalParagraphs,
                localizeDestination(request.destination, ctx), next.contentSpans, translationProfile,
            )
            explicit != null -> pageForDestination(
                next.layout, geometry.pageStarts, next.originalRanges, next.originalParagraphs,
                localizeDestination(explicit, ctx), next.contentSpans, translationProfile,
            )
            active != null -> next.bodyIndex.firstOffset(active)?.let {
                pageForContentOffset(next.layout, geometry.pageStarts, it)
            } ?: currentPage.coerceIn(0, geometry.pageStarts.lastIndex)
            semanticOffset != null -> pageForContentOffset(next.layout, geometry.pageStarts, semanticOffset)
            initialLanding != null -> pageForDestination(
                next.layout, geometry.pageStarts, next.originalRanges, next.originalParagraphs,
                localizeDestination(initialLanding, ctx), next.contentSpans, translationProfile,
            )
            anchor != null -> localizePosition(anchor, ctx)?.let { local ->
                pageForPosition(
                    next.layout,
                    geometry.pageStarts,
                    next.originalRanges,
                    local.first,
                    ReaderTextComposer.displayOffset(
                        next.originalRanges, next.originalParagraphs, local.first, local.second,
                    ),
                )
            } ?: 0
            else -> 0
        }
        pendingJump = null
        initialApplied = true
        request?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        notifyPageChanged(activateTranslations = explicit != null)
        invalidate()
        restartReadingAutoAdvance()
    }

    private fun requestPendingImages(requests: List<ImageRequest>) {
        if (requests.isEmpty()) return
        requests.forEach { request ->
            ReaderImageCache.decodeAsync(request.path, request.width) {
                if (isAttachedToWindow) invalidate()
            }
        }
    }

    /** 按基线加下伸高度计算分页边界，并为抗锯齿预留一个像素。 */
    private fun computeGeometry(layout: ReaderTextLayout, content: Rect, inkDescent: Int): PageGeometry =
        pageGeometry(layout, content, inkDescent)

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (chapter != null) rebuild(if (initialApplied) currentPosition() else null)
    }

    override fun onDraw(canvas: Canvas) {
        val data = layoutData
        val background = readerBackground.argb()
        canvas.drawColor(background)
        if (data == null) {
            when {
                layoutPending -> drawHint(canvas, HINT_LAYOUT_PENDING)
                layoutFailed -> drawHint(canvas, HINT_LAYOUT_FAILED)
            }
            return
        }
        val pageStarts = data.geometry.pageStarts
        if (pageStarts.isEmpty()) return
        // A rebuild can shrink the page count under the cursor; clamp before indexing.
        if (currentPage >= pageStarts.size) currentPage = pageStarts.size - 1
        if (currentPage < 0) currentPage = 0

        val snapshot = turnBitmap
        val incoming = previewPage
        if (snapshot != null && (incoming != null || turnProgress < 1f)) {
            val widthPx = width.toFloat()
            val oldDx = -turnDirection * turnProgress * widthPx
            val newDx = oldDx + turnDirection * widthPx
            canvas.save()
            canvas.translate(oldDx, 0f)
            canvas.drawBitmap(snapshot, 0f, 0f, null)
            canvas.restore()
            if (incoming != null && incoming in pageStarts.indices) {
                drawPageContent(canvas, data, background, incoming, newDx)
            }
            return
        }
        drawPageContent(canvas, data, background, currentPage, 0f)
        drawHandles(canvas)
        drawSelectionMenu(canvas)
    }

    private fun drawPageContent(
        canvas: Canvas,
        data: LayoutData,
        background: Int,
        page: Int,
        dx: Float,
    ) {
        val geometry = data.geometry
        val rect = geometry.content
        val pageStarts = geometry.pageStarts
        if (rect.width() <= 0 || rect.height() <= 0 || pageStarts.isEmpty()) return
        val safePage = page.coerceIn(0, pageStarts.size - 1)
        val pageTop = geometry.lineTops[pageStarts[safePage]]

        // 裁剪到本页末行，防止下一行字形进入页底。
        val lastLine = (if (safePage + 1 < pageStarts.size) {
            pageStarts[safePage + 1] - 1
        } else {
            data.layout.lineCount - 1
        }).coerceIn(0, (data.layout.lineCount - 1).coerceAtLeast(0))
        val pageOffsetY = rect.top - pageTop
        val lastInkBottomY = pageOffsetY + data.layout.getLineBaseline(lastLine) + data.inkDescent
        val pageClipBottom = minOf(
            rect.bottom,
            maxOf(pageOffsetY + data.layout.getLineBottom(lastLine), lastInkBottomY) + 1,
        )

        canvas.save()
        if (dx != 0f) canvas.translate(dx, 0f)
        canvas.clipRect(rect.left, rect.top, rect.right, pageClipBottom)
        canvas.translate(rect.left.toFloat(), pageOffsetY.toFloat())
        val baseSize = data.paint.textSize
        val firstLine = pageStarts[safePage]
        // 覆盖底色必须画在正文之前：正文原墨色压在底色上，已保存划线随后照常画。
        drawSelectionOverlay(canvas, data, rect, firstLine..lastLine)
        styledRun = null
        styledLink = null
        styledRunValid = false
        data.layout.drawLines(canvas, firstLine, lastLine) { value, start, end, clusterX, clusterBaseline, offset ->
            val image = imageSlotAt(data.imageSlots, offset)
            if (image != null) {
                image.span.draw(canvas, "", 0, 0, clusterX, 0, clusterBaseline.toInt(), 0, justifiedPaint)
            } else {
                val run = ReaderTextComposer.styleAt(data.styles, offset)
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
        drawMarks(canvas, data, rect, safePage)
        canvas.restore()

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

    private fun xForOffset(layout: ReaderTextLayout, offset: Int): Float =
        layout.getPrimaryHorizontal(offset)

    /** 本页包含的行号区间（闭区间）。空页返回空区间。 */
    private fun pageLines(data: LayoutData): IntRange = pageLines(data, currentPage)

    private fun pageLines(data: LayoutData, page: Int): IntRange =
        pageLines(data.geometry.pageStarts, data.layout.lineCount, page)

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

    /** 画已保存的划线与当前选区。调用点必须在 `drawJustifiedCjkLines` 之后。 */
    private fun drawMarks(canvas: Canvas, data: LayoutData, rect: Rect, page: Int) {
        if (highlights.isEmpty() && selection == null) return
        val lines = pageLines(data, page)
        if (lines.isEmpty()) return
        val contentWidth = rect.width()
        if (contentWidth <= 0) return

        for (mark in highlightMarks(data)) {
            markPaint.color = mark.color
            markPainter.draw(
                canvas = canvas,
                layout = data.layout,
                contentWidth = contentWidth,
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
                contentWidth = contentWidth,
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

    fun captureReaderPosition(): ReaderTranslationScope? {
        val current = chapter ?: return null
        val data = layoutData ?: return null
        if (!isAttachedToWindow || data.chapterIndex != current.index) return null
        val ctx = data.sliceContext ?: sliceContextData
        val range = ctx?.bodyParagraphRange() ?: (-1 to -1)
        val next = ctx?.nextBodyParagraphRange() ?: (-1 to -1)
        return ReaderTranslationScope(
            current.index, current.hashCode(), emptySet(), activate = false,
            anchor = currentContentAnchor(), sourcePosition = currentPosition(),
            sliceIndex = ctx?.sliceIndex ?: 0,
            sliceCount = ctx?.sliceCount ?: 1,
            sliceParagraphStart = range.first,
            sliceParagraphEnd = range.second,
            nextSliceParagraphStart = next.first,
            nextSliceParagraphEnd = next.second,
        )
    }

    private fun currentContentAnchor(): ReaderContentAnchor? {
        val data = layoutData ?: return null
        val line = data.geometry.pageStarts.getOrNull(currentPage) ?: return null
        return contentAnchorAt(data.contentSpans, data.layout.getLineStart(line))
    }

    private fun midPageContentAnchor(): ReaderContentAnchor? {
        val data = layoutData ?: return null
        val layout = data.layout
        val pageStarts = data.geometry.pageStarts
        if (pageStarts.isEmpty() || currentPage !in pageStarts.indices) return null
        val firstLine = pageStarts[currentPage]
        val lastLine = ((pageStarts.getOrNull(currentPage + 1) ?: layout.lineCount) - 1)
            .coerceIn(0, (layout.lineCount - 1).coerceAtLeast(0))
        if (lastLine < firstLine) return null

        fun offsetOfContent(line: Int, bodyOnly: Boolean): Int? {
            if (line !in firstLine..lastLine) return null
            val end = layout.getLineEnd(line)
            var offset = layout.getLineStart(line)
            while (offset < end) {
                val c = layout.text[offset]
                if (!c.isWhitespace() && c != IMAGE_PLACEHOLDER) {
                    if (bodyOnly) {
                        val key = data.contentSpans.lastOrNull { offset >= it.start && offset < it.end }?.key
                        if (key == null || contentKeyParagraph(key) == null) {
                            offset++
                            continue
                        }
                    }
                    return offset
                }
                offset++
            }
            return null
        }

        val middle = firstLine + (lastLine - firstLine) / 2
        val maxDistance = lastLine - firstLine
        for (bodyOnly in booleanArrayOf(true, false)) {
            for (distance in 0..maxDistance) {
                val forward = middle + distance
                val backward = middle - distance
                offsetOfContent(forward, bodyOnly)?.let { return contentAnchorAt(data.contentSpans, it) }
                if (distance != 0) {
                    offsetOfContent(backward, bodyOnly)?.let { return contentAnchorAt(data.contentSpans, it) }
                }
            }
        }
        return null
    }

    private fun currentPosition(): Pair<Int, Int>? {
        val data = layoutData ?: return null
        val line = data.geometry.pageStarts.getOrNull(currentPage) ?: return null
        sourceProgressAt(data.contentSpans, data.layout.getLineStart(line))?.let { return it }
        val local = positionForPage(data.layout, data.geometry.pageStarts, data.originalRanges, currentPage)
            ?: return null
        // 回退路径量的是显示偏移：先换成本地原文偏移，再加片段在原段内的起点。
        val originalLocal = ReaderTextComposer.originalOffset(
            data.originalRanges,
            data.originalParagraphs,
            local.first,
            local.second,
        )
        val ctx = data.sliceContext ?: return local
        val part = ctx.part(local.first) ?: return local
        return part.paragraphIndex to (part.start + originalLocal.coerceIn(0, part.length))
    }

    private fun notifyPageChanged(activateTranslations: Boolean = true, userNavigation: Boolean = false) {
        val data = layoutData ?: return
        val ctx = data.sliceContext
        listener?.onPageInfo(
            data.chapterIndex,
            currentPage,
            data.geometry.pageStarts.size,
            ctx?.sliceIndex ?: 0,
            ctx?.sliceCount ?: 1,
        )
        val position = currentPosition() ?: return
        // 进度落库统一用原文坐标；「仅译文」下屏幕坐标先换回原文，免得切回上下对照时跳位。
        listener?.onPageChanged(position.first, position.second)
        val lines = pageLines(data, currentPage)
        if (!lines.isEmpty()) {
            listener?.onNeedTranslations(translationScopeFor(
                data,
                activateTranslations || translationScopePending,
                currentContentAnchor(),
                position,
                userNavigation,
                keys = visibleContentKeys(
                    data.contentSpans,
                    data.layout.getLineStart(lines.first),
                    data.layout.getLineEnd(lines.last),
                ),
                epoch = activeNavigationEpoch,
            ))
            translationScopePending = false
        }
    }

    private fun translationScopeFor(
        data: LayoutData,
        activate: Boolean,
        anchor: ReaderContentAnchor?,
        position: Pair<Int, Int>?,
        userNavigation: Boolean,
        keys: Set<String>,
        navigationInProgress: Boolean = false,
        epoch: Long = 0L,
    ): ReaderTranslationScope {
        val ctx = data.sliceContext ?: sliceContextData
        val range = ctx?.bodyParagraphRange() ?: (-1 to -1)
        val next = ctx?.nextBodyParagraphRange() ?: (-1 to -1)
        return ReaderTranslationScope(
            chapterIndex = data.chapterIndex,
            contentRevision = chapter?.hashCode() ?: 0,
            keys = keys,
            activate = activate,
            anchor = anchor,
            sourcePosition = position,
            navigationInProgress = navigationInProgress,
            userNavigation = userNavigation,
            navigationEpoch = epoch,
            sliceIndex = ctx?.sliceIndex ?: 0,
            sliceCount = ctx?.sliceCount ?: 1,
            sliceParagraphStart = range.first,
            sliceParagraphEnd = range.second,
            nextSliceParagraphStart = next.first,
            nextSliceParagraphEnd = next.second,
        )
    }

    private fun beginNavigationSession() {
        activeNavigationEpoch = ++navigationEpoch
        navigationOpen = true
        val current = chapter ?: return
        val ctx = sliceContextData
        val range = ctx?.bodyParagraphRange() ?: (-1 to -1)
        val next = ctx?.nextBodyParagraphRange() ?: (-1 to -1)
        listener?.onNeedTranslations(ReaderTranslationScope(
            current.index, current.hashCode(), emptySet(), activate = false,
            navigationInProgress = true, navigationEpoch = activeNavigationEpoch,
            sliceIndex = ctx?.sliceIndex ?: 0,
            sliceCount = ctx?.sliceCount ?: 1,
            sliceParagraphStart = range.first,
            sliceParagraphEnd = range.second,
            nextSliceParagraphStart = next.first,
            nextSliceParagraphEnd = next.second,
        ))
    }

    private fun reportNavigationSettled(committed: Boolean) {
        navigationOpen = false
        if (committed) {
            notifyPageChanged(userNavigation = true)
            return
        }
        // 取消/中止也必须发出同一 epoch 的结束 scope：否则 ViewModel 会一直等在导航里。
        val current = chapter
        val scope = captureReaderPosition()
            ?: current?.let {
                val ctx = sliceContextData
                val range = ctx?.bodyParagraphRange() ?: (-1 to -1)
                val next = ctx?.nextBodyParagraphRange() ?: (-1 to -1)
                ReaderTranslationScope(
                    it.index, it.hashCode(), emptySet(), activate = false,
                    sliceIndex = ctx?.sliceIndex ?: 0,
                    sliceCount = ctx?.sliceCount ?: 1,
                    sliceParagraphStart = range.first,
                    sliceParagraphEnd = range.second,
                    nextSliceParagraphStart = next.first,
                    nextSliceParagraphEnd = next.second,
                )
            }
            ?: return
        listener?.onNeedTranslations(
            scope.copy(userNavigation = false, navigationEpoch = activeNavigationEpoch),
        )
    }

    private fun applyPendingJump() {
        val destination = pendingJump ?: return
        val data = layoutData ?: return
        pendingJump = null
        clearSelection(notify = true)
        currentPage = pageForDestination(
            data.layout,
            data.geometry.pageStarts,
            data.originalRanges,
            data.originalParagraphs,
            localizeDestination(destination, data.sliceContext),
            data.contentSpans,
            data.translationProfile,
        )
        pendingNavigationRequest?.let { done ->
            pendingNavigationRequest = null
            onDestinationApplied?.invoke(done.id, done.chapterIndex)
        }
        if (navigationOpen) reportNavigationSettled(committed = false)
        activeNavigationEpoch = ++navigationEpoch
        notifyPageChanged(userNavigation = true)
        invalidate()
    }

    private fun turnPageForDrag(forward: Boolean): Boolean {
        val data = layoutData ?: return false
        endTurnNow()
        val count = data.geometry.pageStarts.size
        val target = if (forward) currentPage + 1 else currentPage - 1
        if (target < 0 || target >= count) {
            val targetSlice = data.sliceContext?.adjacentSelectableSlice(forward, chapter ?: return false) ?: return false
            dragOrigin = DragOrigin(data, selection ?: return false, drag, currentPage)
            moveEndpoint(data.bodyIndex.edge(forward), allowCollapse = false)
            val extended = selection ?: return false
            switchSlice(
                targetSlice,
                landingFirst = forward,
                userNavigation = false,
                selectionGlobal = extended,
                dragRole = drag,
            )
            autoTurned = true
            return false
        }
        currentPage = target
        autoTurned = true
        val ctx = data.sliceContext
        listener?.onPageInfo(data.chapterIndex, target, count, ctx?.sliceIndex ?: 0, ctx?.sliceCount ?: 1)
        invalidate()
        return true
    }

    private fun maybeAutoTurn(x: Float, y: Float) {
        if (drag == Drag.None || drag == Drag.Collapsed) {
            stopAutoTurn()
            return
        }
        val rect = layoutData?.geometry?.content
        if (rect == null || rect.height() <= 0) {
            stopAutoTurn()
            return
        }
        autoTurnX = x
        autoTurnY = y
        val band = AUTO_TURN_BAND_DP * density
        val forward = when {
            y > rect.bottom - band -> true
            y < rect.top + band -> false
            else -> {
                stopAutoTurn()
                return
            }
        }
        if (autoTurnArmed && autoTurnForward == forward) return
        stopAutoTurn()
        autoTurnArmed = true
        autoTurnForward = forward
        postDelayed(autoTurnTick, AUTO_TURN_FIRST_MS)
    }

    private fun stopAutoTurn() {
        autoTurnArmed = false
        autoTurnStep = 0
        removeCallbacks(autoTurnTick)
    }

    fun nextPage() {
        if (chromeVisible) {
            listener?.onTap()
            return
        }
        if (drag != Drag.None) return
        clearSelection(notify = true)
        endTurnNow()
        val data = layoutData ?: return
        if (currentPage + 1 >= data.geometry.pageStarts.size) {
            val next = adjacentSlice(forward = true)
            if (next != null) {
                switchSlice(next, landingFirst = true, userNavigation = true)
                return
            }
            readingAutoAdvance.cancel()
            keepScreenOn = false
            listener?.onChapterEdge(true)
            return
        }
        if (startTurn(forward = true)) return
        activeNavigationEpoch = ++navigationEpoch
        currentPage++
        notifyPageChanged(userNavigation = true)
        invalidate()
        restartReadingAutoAdvance()
    }

    fun previousPage() {
        if (chromeVisible) {
            listener?.onTap()
            return
        }
        if (drag != Drag.None) return
        clearSelection(notify = true)
        endTurnNow()
        if (currentPage <= 0) {
            val previous = adjacentSlice(forward = false)
            if (previous != null) {
                switchSlice(previous, landingFirst = false, userNavigation = true)
                return
            }
            readingAutoAdvance.cancel()
            keepScreenOn = false
            listener?.onChapterEdge(false)
            return
        }
        if (startTurn(forward = false)) return
        activeNavigationEpoch = ++navigationEpoch
        currentPage--
        notifyPageChanged(userNavigation = true)
        invalidate()
        restartReadingAutoAdvance()
    }

    private fun canAnimateTurn(): Boolean =
        pageTurnEffect == PageTurnEffect.PARALLEL && !EinkDeviceRegistry.isEink() &&
            width > 0 && height > 0 && isAttachedToWindow

    private fun startTurn(forward: Boolean): Boolean {
        if (!canAnimateTurn()) return false
        // 先提交上一次翻页，再用更新后的 currentPage 计算目标页。
        endTurnNow()
        val data = layoutData ?: return false
        val target = if (forward) currentPage + 1 else currentPage - 1
        if (target < 0 || target >= data.geometry.pageStarts.size) return false
        if (!beginPreview(target, direction = if (forward) 1 else -1)) return false
        settleTo(commit = true, durationMs = TURN_DURATION_MS, linear = true)
        return true
    }

    private fun beginPreview(target: Int?, direction: Int): Boolean {
        val data = layoutData ?: return false
        if (width <= 0 || height <= 0) return false
        val snapshot = acquireTurnBitmap() ?: return false
        val background = readerBackground.argb()
        val snapshotCanvas = Canvas(snapshot)
        snapshotCanvas.drawColor(background)
        drawPageContent(snapshotCanvas, data, background, currentPage, 0f)
        turnBitmap = snapshot
        previewPage = target
        turnDirection = direction
        turnProgress = 0f
        beginNavigationSession()
        invalidate()
        return true
    }

    private fun acquireTurnBitmap(): Bitmap? {
        val cached = turnBuffer
        if (cached != null && !cached.isRecycled && cached.width == width && cached.height == height) {
            return cached
        }
        turnBuffer = null
        cached?.recycle()
        return runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        }.getOrNull()?.also { turnBuffer = it }
    }

    private fun settleTo(commit: Boolean, durationMs: Long? = null, linear: Boolean = false) {
        if (turnBitmap == null) {
            abortTurn()
            return
        }
        turnPhase = TurnPhase.SETTLING
        settleCommits = commit
        val from = turnProgress
        val to = if (commit) 1f else 0f
        val duration = durationMs
            ?: (abs(to - from) * DRAG_SETTLE_MAX_MS).toLong()
                .coerceIn(DRAG_SETTLE_MIN_MS, DRAG_SETTLE_MAX_MS)
        val animator = ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            interpolator = if (linear) LinearInterpolator() else DecelerateInterpolator(1.8f)
            addUpdateListener {
                turnProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (turnAnimator !== animation) return
                    turnAnimator = null
                    if (settleCommits) commitTurn() else abortTurn()
                }
            })
        }
        turnAnimator = animator
        animator.start()
    }

    private fun commitTurn() {
        val target = previewPage
        previewPage = null
        edgeDrag = false
        turnPhase = TurnPhase.IDLE
        if (target != null) currentPage = target
        releaseTurn()
        reportNavigationSettled(committed = target != null)
        restartReadingAutoAdvance()
    }

    private fun abortTurn() {
        previewPage = null
        edgeDrag = false
        turnPhase = TurnPhase.IDLE
        if (turnBitmap == null && turnAnimator == null) {
            if (navigationOpen) reportNavigationSettled(committed = false)
            return
        }
        releaseTurn()
        reportNavigationSettled(committed = false)
    }

    private fun endTurnNow() {
        when (turnPhase) {
            TurnPhase.DRAGGING -> abortTurn()
            TurnPhase.SETTLING -> if (settleCommits) commitTurn() else abortTurn()
            TurnPhase.PENDING, TurnPhase.IDLE -> if (turnBitmap != null) abortTurn()
        }
    }

    private fun releaseTurn() {
        val animator = turnAnimator
        turnAnimator = null
        turnBitmap = null
        turnProgress = 1f
        animator?.cancel()
        invalidate()
        flushPendingRebuild()
    }

    private fun flushPendingRebuild() {
        val pending = pendingRebuild ?: return
        pendingRebuild = null
        val restore = if (pending.restore != null) currentPosition() else null
        rebuild(restore)
    }

    private fun beginDrag(dx: Float): Boolean {
        if (!canAnimateTurn()) return false
        val data = layoutData ?: return false
        val pageStarts = data.geometry.pageStarts
        if (pageStarts.isEmpty()) return false
        val forward = dx < 0f
        val target = if (forward) currentPage + 1 else currentPage - 1
        clearSelection(notify = true)
        dragForward = forward
        val direction = if (forward) 1 else -1
        edgeDrag = target !in pageStarts.indices
        val preview = if (edgeDrag) null else target
        if (!beginPreview(preview, direction)) {
            edgeDrag = false
            return false
        }
        turnPhase = TurnPhase.DRAGGING
        return true
    }

    /** 手指位移 → 过场进度。章边界按 [DRAG_EDGE_DAMPING] 衰减并封顶。 */
    private fun updateTurnDrag(dx: Float) {
        val w = width.toFloat()
        if (w <= 0f) return
        turnProgress = turnProgressFor(dx, w, turnDirection, edgeDrag, turnThresholds)
        invalidate()
    }

    private fun endDrag(dx: Float, velocityX: Float) {
        parent?.requestDisallowInterceptTouchEvent(false)
        when (decideTurnRelease(turnProgress, dx, velocityX, turnDirection, edgeDrag, turnThresholds)) {
            TurnRelease.CHAPTER_EDGE -> {
                val forward = dragForward
                abortTurn()
                val next = adjacentSlice(forward = forward)
                if (next != null) {
                    switchSlice(next, landingFirst = forward, userNavigation = true)
                } else {
                    listener?.onChapterEdge(forward)
                }
            }
            TurnRelease.COMMIT -> settleTo(commit = true)
            TurnRelease.BOUNCE -> settleTo(commit = false)
        }
    }

    private fun cancelDetector() {
        val cancel = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        gestureDetector.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun clearSelection(notify: Boolean) {
        selectionMenu.hide()
        stopAutoTurn()
        if (selection == null && highlights.none { it.selected }) return
        selection = null
        selectionTouchOffset = -1
        drag = Drag.None
        invalidate()
        if (notify) listener?.onSelectionCleared()
    }

    private fun offsetAt(x: Float, y: Float): Int? {
        val data = layoutData ?: return null
        val lines = pageLines(data)
        if (lines.isEmpty()) return null
        val rect = data.geometry.content
        val pageTop = data.geometry.lineTops.getOrNull(data.geometry.pageStarts[currentPage]) ?: return null
        val layoutY = (y - (rect.top - pageTop)).toInt()
        val top = data.layout.getLineTop(lines.first)
        val bottom = data.layout.getLineBottom(lines.last)
        val line = data.layout.getLineForVertical(layoutY.coerceIn(top, (bottom - 1).coerceAtLeast(top)))
        val layoutX = (x - rect.left).coerceIn(0f, rect.width().toFloat())
        return data.layout.getOffsetForHorizontal(line, layoutX)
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

    /** 触点落到的字符偏移（而非插入点），避免点在字右半侧时落到下一个空白上。 */
    private fun offsetAtForWord(x: Float, y: Float): Int? {
        val data = layoutData ?: return null
        val lines = pageLines(data)
        if (lines.isEmpty()) return null
        val rect = data.geometry.content
        val pageTop = data.geometry.lineTops.getOrNull(data.geometry.pageStarts[currentPage]) ?: return null
        val layoutY = (y - (rect.top - pageTop)).toInt()
        val top = data.layout.getLineTop(lines.first)
        val bottom = data.layout.getLineBottom(lines.last)
        val line = data.layout.getLineForVertical(layoutY.coerceIn(top, (bottom - 1).coerceAtLeast(top)))
        val layoutX = (x - rect.left).coerceIn(0f, rect.width().toFloat())
        val offset = data.layout.getOffsetForHorizontal(line, layoutX)
        return charOffsetAt(data.layout, line, offset, layoutX)
    }

    private fun charOffsetAt(layout: ReaderTextLayout, line: Int, offset: Int, layoutX: Float): Int {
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

    private fun publishSelection(active: ReaderSelection) {
        listener?.onSelectionChanged(active)
    }

    private fun linkAt(x: Float, y: Float): ResolvedLink? {
        val data = layoutData ?: return null
        if (data.links.isEmpty()) return null
        val offset = offsetAt(x, y) ?: return null
        return ReaderTextComposer.linkAt(data.links, offset)
    }

    /** 命中已有划线：落点必须在某条已保存划线的区间内（半开）。 */
    private fun highlightAt(x: Float, y: Float, selected: Long? = null): Long? {
        if (highlights.isEmpty()) return null
        val data = layoutData ?: return null
        val offset = offsetAt(x, y) ?: return null
        return highlightIdAt(highlightMarks(data), offset, selected)
    }

    /** 当前页上看得见、点得到的手柄落点（视图坐标）。 */
    private fun handlePlaces(): List<HandlePlace> {
        handleOut.clear()
        val data = layoutData ?: return handleOut
        val active = selection ?: return handleOut
        val lines = pageLines(data)
        if (lines.isEmpty()) return handleOut
        val rect = data.geometry.content
        if (rect.width() <= 0 || rect.height() <= 0) return handleOut
        val pageTop = data.geometry.lineTops.getOrNull(data.geometry.pageStarts[currentPage]) ?: return handleOut
        val offsetY = (rect.top - pageTop).toFloat()
        val layout = data.layout
        for (end in 0..1) {
            val segment = if (end == 0) active.segments.first() else active.segments.last()
            val range = data.bodyIndex.range(segment) ?: continue
            val absolute = if (end == 0) range.from else range.to
            if (layout.lineCount == 0) continue
            val isEnd = end == 1
            val lineOffset = if (isEnd) (absolute - 1).coerceAtLeast(0) else absolute
            val line = layout.getLineForOffset(lineOffset.coerceIn(0, layout.text.length - 1))
            if (line !in lines) continue
            // 行末取本行真实字形右边界、行内取插入点 x，与下划线右端同一口径。
            val handleX = if (isEnd) layout.selectionEndXOnLine(absolute, line) else xForOffset(layout, absolute)
            val x = (handleX + rect.left)
                .coerceIn(rect.left + handleRadius, rect.right - handleRadius)
            val rawY = handlePainter.centerY(layout.getLineBaseline(line), offsetY)
            if (rawY < rect.top - handleCullPad * 2 || rawY > rect.bottom + handleCullPad * 2) continue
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
            val rect = origin.data.geometry.content
            val band = AUTO_TURN_BAND_DP * density
            val stillAtEdge = if (pendingSliceLandingFirst == true) y > rect.bottom - band else y < rect.top + band
            if (stillAtEdge) {
                autoTurnX = x
                autoTurnY = y
                return
            }
            restoreDragOrigin()
        }
        val offset = offsetAt(x, y) ?: return
        moveEndpoint(offset, allowCollapse = !touchActive)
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
            DragOutcome.Collapsed -> collapseSelection()
            DragOutcome.Unchanged -> Unit
        }
    }

    private fun collapseSelection() {
        if (selection == null && drag == Drag.Collapsed) return
        selection = null
        drag = Drag.Collapsed
        stopAutoTurn()
        invalidate()
        listener?.onSelectionCleared()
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
        currentPage = origin.position
        return true
    }

    private fun finishDrag() {
        restoreDragOrigin()
        stopAutoTurn()
        drag = Drag.None
        turnPhase = TurnPhase.IDLE
        val active = selection
        invalidate()
        if (active != null) publishSelection(active)
        if (autoTurned) {
            autoTurned = false
            notifyPageChanged()
        }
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
        if (touchActive || drag != Drag.None || turnPhase != TurnPhase.IDLE) return
        val data = layoutData ?: return
        val savedIds = highlights.filter { it.selected }.map { it.id }.toSet()
        val lines = pageLines(data)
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
        val rect = data.geometry.content
        if (rect.width() <= 0 || rect.height() <= 0) return
        val originY = (rect.top - data.geometry.lineTops[data.geometry.pageStarts[currentPage]]).toFloat()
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
                readingAutoAdvance.cancel()
                keepScreenOn = false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> restartReadingAutoAdvance()
        }
        if (turnPhase == TurnPhase.DRAGGING &&
            event.actionMasked != MotionEvent.ACTION_MOVE &&
            event.actionMasked != MotionEvent.ACTION_UP &&
            event.actionMasked != MotionEvent.ACTION_CANCEL
        ) {
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                endTurnNow()
                turnPhase = TurnPhase.PENDING
                downX = event.x
                downY = event.y
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                val handle = if (selection != null) hitHandle(event.x, event.y) else Drag.None
                if (handle != Drag.None) {
                    handleMoved = false
                    drag = handle
                    autoTurnX = event.x
                    autoTurnY = event.y
                    autoTurned = false
                    releaseVelocityTracker()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag != Drag.None) {
                    handleMoved = true
                    updateDrag(event.x, event.y)
                    maybeAutoTurn(event.x, event.y)
                    return true
                }
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (turnPhase == TurnPhase.PENDING) {
                    val horizontal = abs(dx) > touchSlop && abs(dx) > abs(dy) * DRAG_DIRECTION_RATIO
                    if (horizontal) {
                        if (chromeVisible) {
                            turnPhase = TurnPhase.IDLE
                            cancelDetector()
                            listener?.onTap()
                            return true
                        }
                        if (beginDrag(dx)) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            cancelDetector()
                            updateTurnDrag(dx)
                            return true
                        }
                        turnPhase = TurnPhase.IDLE
                    } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        turnPhase = TurnPhase.IDLE
                    }
                }
                if (turnPhase == TurnPhase.DRAGGING) {
                    updateTurnDrag(dx)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (drag != Drag.None) {
                    if (handleMoved && dragOrigin == null) updateDrag(event.x, event.y)
                    finishDrag()
                    return true
                }
                if (turnPhase == TurnPhase.DRAGGING) {
                    val tracker = velocityTracker
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    endDrag(event.x - downX, vx)
                    releaseVelocityTracker()
                    return true
                }
                releaseVelocityTracker()
                turnPhase = TurnPhase.IDLE
            }
            MotionEvent.ACTION_CANCEL -> {
                if (drag != Drag.None) {
                    autoTurned = false
                    finishDrag()
                    return true
                }
                if (turnPhase == TurnPhase.DRAGGING) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    abortTurn()
                    releaseVelocityTracker()
                    return true
                }
                releaseVelocityTracker()
                turnPhase = TurnPhase.IDLE
            }
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    private fun releaseVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    internal var chromeVisible = false
    private var volumePageEnabled = true

    fun setVolumePageEnabled(enabled: Boolean) {
        volumePageEnabled = enabled
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> {
            if (volumePageEnabled) {
                nextPage()
                true
            } else super.onKeyDown(keyCode, event)
        }
        KeyEvent.KEYCODE_VOLUME_UP -> {
            if (volumePageEnabled) {
                previousPage()
                true
            } else super.onKeyDown(keyCode, event)
        }
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> {
            nextPage()
            true
        }
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> {
            previousPage()
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartReadingAutoAdvance()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            restartReadingAutoAdvance()
        } else {
            stopReadingAutoAdvance()
        }
    }

    override fun onDetachedFromWindow() {
        restoreDragOrigin()
        waitingLayoutCommit?.let { ReaderLayoutThread.main.removeCallbacks(it) }
        waitingLayoutCommit = null
        touchActive = false
        stopAutoTurn()
        // 定时自动翻页同理：离屏必须清掉，否则退出阅读页后还在按间隔翻页。
        stopReadingAutoAdvance()
        abortTurn()
        turnBuffer?.let { if (!it.isRecycled) it.recycle() }
        turnBuffer = null
        releaseVelocityTracker()
        uiHandler.removeCallbacks(deferredRebuild)
        deferredRebuildPending = false
        layoutCancel?.cancel()
        layoutCancel = null
        layoutRequestId++
        inflightKey = null
        layoutPending = false
        layoutData = null
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        if (layoutFailed) {
            layoutFailed = false
            rebuild(null)
            invalidate()
            return true
        }
        listener?.onTap()
        return super.performClick()
    }
}
