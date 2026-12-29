package org.ao3reader.ui.common

import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.ao3reader.core.model.EinkUiMode

@Immutable
data class EinkUiPolicy(
    val enabled: Boolean = false,
)

val LocalEinkUi = compositionLocalOf { EinkUiPolicy() }

fun resolveEinkUiEnabled(mode: EinkUiMode, deviceIsEink: Boolean): Boolean = when (mode) {
    EinkUiMode.AUTO -> deviceIsEink
    EinkUiMode.ON -> true
    EinkUiMode.OFF -> false
}

fun flipControlsShown(policyEnabled: Boolean, scrollable: Boolean, imeVisible: Boolean): Boolean =
    policyEnabled && scrollable && !imeVisible

/** 每次滚动保留上下文重叠区，最小移动距离为 1px。 */
fun flipStep(viewportPx: Int, overlapPx: Int): Int = (viewportPx - overlapPx).coerceAtLeast(1)

fun flipForwardTarget(offset: Int, viewportPx: Int, maxScroll: Int, overlapPx: Int): Int =
    (offset + flipStep(viewportPx, overlapPx)).coerceIn(0, maxScroll.coerceAtLeast(0))

fun flipBackwardTarget(offset: Int, anchor: Int?, viewportPx: Int, overlapPx: Int): Int {
    if (anchor != null && anchor >= 0 && anchor < offset) return anchor
    return (offset - flipStep(viewportPx, overlapPx)).coerceAtLeast(0)
}

@Immutable
data class FlipItem(val index: Int, val key: Any, val offset: Int, val size: Int)

@Immutable
data class FlipAnchor(val index: Int, val key: Any, val offset: Int)

sealed interface LazyFlipPlan {
    data class ToAnchor(val anchor: FlipAnchor) : LazyFlipPlan
    data class ByPixels(val delta: Float) : LazyFlipPlan
    data object None : LazyFlipPlan
}

fun planLazyForward(
    items: List<FlipItem>,
    viewportStart: Int,
    viewportEnd: Int,
    overlapPx: Int,
): LazyFlipPlan {
    val viewport = viewportEnd - viewportStart
    if (items.isEmpty() || viewport <= 0) return LazyFlipPlan.None
    val step = flipStep(viewport, overlapPx)
    val first = items.first()
    val lastFull = items.lastOrNull {
        it.size > 0 && it.offset >= viewportStart && it.offset + it.size <= viewportEnd
    }
    if (lastFull != null &&
        lastFull.index > first.index &&
        lastFull.size < viewport &&
        lastFull.offset >= viewportStart + viewport / 2
    ) {
        return LazyFlipPlan.ToAnchor(FlipAnchor(lastFull.index, lastFull.key, 0))
    }
    return LazyFlipPlan.ByPixels(step.toFloat())
}

@Stable
class FlipAnchorStore<T> {
    private val stack = ArrayDeque<T>()
    var signature: Any? = null
        private set

    val size: Int get() = stack.size

    fun push(value: T) {
        stack.addLast(value)
        if (stack.size > MAX_ANCHORS) stack.removeFirst()
    }

    fun pop(): T? = stack.removeLastOrNull()

    fun clear() {
        stack.clear()
    }

    fun updateSignature(value: Any?): Boolean {
        if (value == signature) return false
        val hadAnchors = stack.isNotEmpty()
        signature = value
        stack.clear()
        return hadAnchors
    }

    private companion object {
        const val MAX_ANCHORS = 32
    }
}

@Stable
interface EinkFlipController {
    val canFlipUp: Boolean
    val canFlipDown: Boolean
    fun flipUp()
    fun flipDown()
    fun updateSignature(signature: Any?)
    fun clearHistory()
}

@Stable
class ScrollFlipController(
    private val scrollState: ScrollState,
    private val scope: CoroutineScope,
    private val overlapPx: Int,
) : EinkFlipController {
    private val anchors = FlipAnchorStore<Int>()
    private var job: Job? = null

    init {
        scope.launch {
            scrollState.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) anchors.clear()
            }
        }
    }

    override val canFlipUp: Boolean get() = scrollState.value > 0
    override val canFlipDown: Boolean get() = scrollState.value < scrollState.maxValue

    override fun flipUp() {
        // 快速连点时只让第一次生效：并发 scrollTo 会让位置跳来跳去。
        if (job?.isActive == true) return
        val from = scrollState.value
        val target = flipBackwardTarget(from, anchors.pop(), scrollState.viewportSize, overlapPx)
        if (target == from) return
        job = scope.launch { scrollState.scrollTo(target) }
    }

    override fun flipDown() {
        if (job?.isActive == true) return
        val from = scrollState.value
        val target = flipForwardTarget(
            from,
            scrollState.viewportSize,
            scrollState.maxValue,
            overlapPx,
        )
        if (target == from) return
        anchors.push(from)
        job = scope.launch { scrollState.scrollTo(target) }
    }

    override fun updateSignature(signature: Any?) {
        anchors.updateSignature(signature)
    }

    override fun clearHistory() {
        anchors.clear()
    }
}

@Stable
class LazyFlipController(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val overlapPx: Int,
) : EinkFlipController {
    private val anchors = FlipAnchorStore<FlipAnchor>()
    private var job: Job? = null

    init {
        scope.launch {
            listState.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) anchors.clear()
            }
        }
    }

    override val canFlipUp: Boolean get() = listState.canScrollBackward
    override val canFlipDown: Boolean get() = listState.canScrollForward

    override fun flipDown() {
        if (job?.isActive == true) return
        val info = listState.layoutInfo
        val items = info.visibleItemsInfo.map { FlipItem(it.index, it.key, it.offset, it.size) }
        val anchor = info.visibleItemsInfo.firstOrNull()?.let {
            FlipAnchor(it.index, it.key, it.offset)
        }
        when (val plan = planLazyForward(
            items = items,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset,
            overlapPx = overlapPx,
        )) {
            LazyFlipPlan.None -> Unit
            is LazyFlipPlan.ToAnchor -> {
                anchor?.let(anchors::push)
                job = scope.launch { listState.scrollToItem(plan.anchor.index) }
            }
            is LazyFlipPlan.ByPixels -> {
                anchor?.let(anchors::push)
                job = scope.launch { listState.scrollBy(plan.delta) }
            }
        }
    }

    override fun flipUp() {
        if (job?.isActive == true) return
        val anchor = anchors.pop()
        if (anchor == null) {
            val info = listState.layoutInfo
            val step = flipStep(
                info.viewportEndOffset - info.viewportStartOffset,
                overlapPx,
            )
            job = scope.launch { listState.scrollBy(-step.toFloat()) }
            return
        }
        job = scope.launch {
            // 锚点条目还在屏幕上：按像素精确回位，避免 index 因小幅更新漂移。
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchor.key }
            if (visible != null) {
                listState.scrollBy((anchor.offset - visible.offset).toFloat())
            } else {
                runCatching {
                    listState.scrollToItem(anchor.index)
                    val now = listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.key == anchor.key }
                    if (now != null) {
                        listState.scrollBy((anchor.offset - now.offset).toFloat())
                    }
                }
            }
        }
    }

    override fun updateSignature(signature: Any?) {
        anchors.updateSignature(signature)
    }

    override fun clearHistory() {
        anchors.clear()
    }
}

@Composable
fun rememberScrollFlipController(
    scrollState: ScrollState,
    signature: Any? = null,
): ScrollFlipController {
    val scope = rememberCoroutineScope()
    val overlapPx = with(LocalDensity.current) { FlipOverlap.roundToPx() }
    val controller = remember(scrollState, overlapPx) {
        ScrollFlipController(scrollState, scope, overlapPx)
    }
    LaunchedEffect(controller, signature) { controller.updateSignature(signature) }
    return controller
}

@Composable
fun rememberLazyFlipController(
    listState: LazyListState,
    signature: Any? = null,
): LazyFlipController {
    val scope = rememberCoroutineScope()
    val overlapPx = with(LocalDensity.current) { FlipOverlap.roundToPx() }
    val controller = remember(listState, overlapPx) {
        LazyFlipController(listState, scope, overlapPx)
    }
    LaunchedEffect(controller, signature) { controller.updateSignature(signature) }
    return controller
}

private val FlipOverlap = 40.dp
private val FlipBarHeight = 48.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EinkFlipFrame(
    controller: EinkFlipController,
    modifier: Modifier = Modifier,
    reportBottomObstruction: Boolean = true,
    wrapContent: Boolean = false,
    content: @Composable () -> Unit,
) {
    val policy = LocalEinkUi.current
    val scrollable = controller.canFlipUp || controller.canFlipDown
    val showBar = flipControlsShown(policy.enabled, scrollable, WindowInsets.isImeVisible)
    var barHeightPx by remember { mutableIntStateOf(0) }
    ReportBottomObstruction(
        layer = BottomObstructionLayer.FLIP_BAR,
        heightPx = barHeightPx,
        active = reportBottomObstruction && showBar,
    )
    if (!policy.enabled) {
        if (wrapContent) Box(modifier) { content() } else Box(modifier.fillMaxSize()) { content() }
        return
    }
    Column(if (wrapContent) modifier else modifier.fillMaxSize()) {
        Box(if (wrapContent) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) { content() }
        if (showBar) {
            EinkFlipBar(controller, Modifier.onSizeChanged { barHeightPx = it.height })
        }
    }
}

@Composable
private fun EinkFlipBar(controller: EinkFlipController, modifier: Modifier = Modifier) {
    val canUp = controller.canFlipUp
    val canDown = controller.canFlipDown
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().height(FlipBarHeight)) {
            FlipStepButton(true, canUp, Modifier.weight(1f).fillMaxHeight()) { controller.flipUp() }
            FlipStepButton(false, canDown, Modifier.weight(1f).fillMaxHeight()) { controller.flipDown() }
        }
    }
}

@Composable
private fun FlipStepButton(
    up: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val background = if (enabled && pressed) {
        MaterialTheme.colorScheme.onSurface
    } else {
        Color.Transparent
    }
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        pressed -> MaterialTheme.colorScheme.background
        else -> MaterialTheme.colorScheme.onSurface
    }
    val label = if (up) "上一屏" else "下一屏"
    Row(
        modifier
            .background(background)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppGlyph(
            kind = AppGlyphKind.ArrowUp,
            modifier = if (up) Modifier else Modifier.rotate(180f),
            size = 20.dp,
            tint = tint,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            color = tint,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EinkWebFlipBar(
    webViewProvider: () -> WebView?,
    modifier: Modifier = Modifier,
) {
    val policy = LocalEinkUi.current
    if (!policy.enabled) return
    if (WindowInsets.isImeVisible) return

    val view = webViewProvider()
    var canUp by remember { mutableStateOf(false) }
    var canDown by remember { mutableStateOf(false) }
    val refresh: () -> Unit = {
        canUp = view?.canScrollVertically(-1) == true
        canDown = view?.canScrollVertically(1) == true
    }
    DisposableEffect(view) {
        val listener = View.OnScrollChangeListener { _, _, _, _, _ -> refresh() }
        view?.setOnScrollChangeListener(listener)
        onDispose { view?.setOnScrollChangeListener(null) }
    }
    SideEffect { refresh() }

    if (!canUp && !canDown) return

    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().height(FlipBarHeight)) {
            FlipStepButton(true, canUp, Modifier.weight(1f).fillMaxHeight()) {
                view?.pageUp(false)
                view?.post { refresh() }
            }
            FlipStepButton(false, canDown, Modifier.weight(1f).fillMaxHeight()) {
                view?.pageDown(false)
                view?.post { refresh() }
            }
        }
    }
}
