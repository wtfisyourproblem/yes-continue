package org.ao3reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Sizes
import kotlin.math.roundToInt

val ReaderBottomBarHeight = 52.dp

enum class ReaderBarMode {
    Normal,

    Fresh,

    Saved,
}

@Immutable
data class ReaderPageInfo(
    val chapter: Int = -1,
    val page: Int = 0,
    val pageCount: Int = 0,
    val fraction: Float = 0f,
    val scrollMode: Boolean = false,
    /** 当前片下标（0 起）与本章总片数；单片章节 sliceCount == 1。 */
    val sliceIndex: Int = 0,
    val sliceCount: Int = 1,
) {
    val hasPage: Boolean get() = !scrollMode && pageCount > 0
}

@Composable
fun ReaderChrome(
    visible: Boolean,
    toolbar: @Composable () -> Unit,
    currentChapter: Int,
    translationEnabled: Boolean,
    translationFailed: Boolean = false,
    backgroundColor: Color = MaterialTheme.colorScheme.background,
    mode: ReaderBarMode = ReaderBarMode.Normal,
    tabsVisible: Boolean = true,
    pageState: State<ReaderPageInfo>,
    progressOpen: Boolean,
    audioController: ReaderAudioController? = null,
    audioProgressOpen: Boolean = false,
    onSeekAudio: (Float) -> Unit = {},
    onToggleAudioPlayback: () -> Unit = {},
    seekFraction: State<Float?>,
    onSeekDrag: (fraction: Float) -> Unit,
    onSeekEnd: (fraction: Float?) -> Unit,
    chapterTitleAt: (fraction: Float) -> String,
    currentChapterTitle: String,
    onToggleTranslation: () -> Unit,
    onToc: () -> Unit,
    onNotes: () -> Unit,
    onSettings: () -> Unit,
    onComments: (() -> Unit)? = null,
    onHighlight: () -> Unit = {},
    onSentenceNote: () -> Unit = {},
    onCopySelection: () -> Unit = {},
    onDeleteHighlight: () -> Unit = {},
    onCancelSelection: () -> Unit = {},
    onShowLinks: (() -> Unit)? = null,
) {
    if (!visible) return
    Box(Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.align(Alignment.TopCenter),
            color = backgroundColor,
        ) {
            Column {
                toolbar()
                if (audioProgressOpen && audioController?.active != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ReaderAudioProgressBar(audioController, onSeekAudio, onToggleAudioPlayback)
                } else if (progressOpen) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ReaderProgressBar(
                        currentChapter = currentChapter,
                        pageState = pageState,
                        seekFraction = seekFraction,
                        currentChapterTitle = currentChapterTitle,
                        chapterTitleAt = chapterTitleAt,
                        onSeekDrag = onSeekDrag,
                        onSeekEnd = onSeekEnd,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        if (tabsVisible) Surface(
            modifier = Modifier.align(Alignment.BottomCenter),
            color = backgroundColor,
        ) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ReaderTabRow(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()   // 必须在前：先加 inset，再定高
                        .height(ReaderBottomBarHeight),
                ) {
                    when (mode) {
                        ReaderBarMode.Normal -> {
                            ReaderTab("目录", selected = false, onClick = onToc)
                            ReaderTab("笔记", selected = false, onClick = onNotes)
                            ReaderTab(
                                when {
                                    translationFailed -> "翻译 · 失败"
                                    translationEnabled -> "翻译 · 开"
                                    else -> "翻译 · 关"
                                },
                                selected = translationEnabled,
                                emphasize = translationEnabled || translationFailed,
                                onClick = onToggleTranslation,
                            )
                            onComments?.let { open ->
                                ReaderTab("评论", selected = false, onClick = open)
                            }
                            ReaderTab("设置", selected = false, onClick = onSettings)
                        }
                        ReaderBarMode.Fresh -> {
                            ReaderTab("划线", selected = false, onClick = onHighlight)
                            ReaderTab("感想", selected = false, onClick = onSentenceNote)
                            ReaderTab("复制", selected = false, onClick = onCopySelection)
                            if (onShowLinks != null) {
                                ReaderTab("链接", selected = false, onClick = onShowLinks)
                            }
                            ReaderTab("取消", selected = false, onClick = onCancelSelection)
                        }
                        ReaderBarMode.Saved -> {
                            ReaderTab("感想", selected = false, onClick = onSentenceNote)
                            ReaderTab(
                                "删除",
                                selected = false,
                                onClick = onDeleteHighlight,
                            )
                            ReaderTab("取消", selected = false, onClick = onCancelSelection)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderProgressBar(
    currentChapter: Int,
    pageState: State<ReaderPageInfo>,
    seekFraction: State<Float?>,
    currentChapterTitle: String,
    chapterTitleAt: (Float) -> String,
    onSeekDrag: (Float) -> Unit,
    onSeekEnd: (Float?) -> Unit,
) {
    val info = pageState.value
    val dragging = seekFraction.value
    val shown = (dragging ?: info.fraction).coerceIn(0f, 1f)
    val title = when {
        dragging != null -> chapterTitleAt(shown)
        info.chapter == currentChapter && info.hasPage -> "$currentChapterTitle　${info.page + 1} / ${info.pageCount} 页"
        else -> currentChapterTitle
    }
    val track = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.background
    val dragCallback = rememberUpdatedState(onSeekDrag)
    val endCallback = rememberUpdatedState(onSeekEnd)

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = Inset.Page, end = Inset.Page, top = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${(shown * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Inset.Page)
                .height(40.dp),
        ) {
            val trackWidth = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .pointerInput(trackWidth) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var value = (down.position.x / trackWidth).coerceIn(0f, 1f)
                            dragCallback.value(value)
                            down.consume()
                            var landed: Float? = null
                            try {
                                while (true) {
                                    val change = awaitPointerEvent().changes
                                        .firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        break
                                    }
                                    if (change.positionChanged()) {
                                        value = (change.position.x / trackWidth).coerceIn(0f, 1f)
                                        dragCallback.value(value)
                                    }
                                    change.consume()
                                }
                                landed = value
                            } finally {
                                endCallback.value(landed)
                            }
                        }
                    },
            ) {
                val cy = size.height / 2f
                val stroke = 2.dp.toPx()
                val knob = 6.dp.toPx()
                drawLine(track, Offset(0f, cy), Offset(size.width, cy), stroke, StrokeCap.Round)
                if (shown > 0f) {
                    drawLine(
                        accent,
                        Offset(0f, cy),
                        Offset(size.width * shown, cy),
                        stroke,
                        StrokeCap.Round,
                    )
                }
                val cx = (size.width * shown).coerceIn(knob, size.width - knob)
                drawCircle(surface, knob + 2.dp.toPx(), Offset(cx, cy))
                drawCircle(accent, knob, Offset(cx, cy))
            }
        }
        Box(Modifier.height(4.dp))
    }
}

@Composable
private fun ReaderAudioProgressBar(
    controller: ReaderAudioController,
    onSeek: (Float) -> Unit,
    onToggle: () -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var target by remember { mutableFloatStateOf(0f) }
    val duration = controller.durationMs
    val fraction = if (dragging) target else if (duration > 0) controller.positionMs.toFloat() / duration else 0f
    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(when {
                controller.error -> "音频播放失败"
                controller.loading -> "音频加载中…"
                else -> controller.active?.title?.ifBlank { "音频" } ?: "音频"
            }, Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${audioTime(if (dragging) (target * duration).toInt() else controller.positionMs)} / ${audioTime(duration)}",
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary)
        }
        val seekCallback = rememberUpdatedState(onSeek)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Inset.Page).height(40.dp)) {
            val trackWidth = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val track = MaterialTheme.colorScheme.outlineVariant
            val accent = MaterialTheme.colorScheme.primary
            val surface = MaterialTheme.colorScheme.background
            Canvas(Modifier.fillMaxWidth().height(40.dp).pointerInput(trackWidth, duration) {
                if (duration <= 0) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    target = (down.position.x / trackWidth).coerceIn(0f, 1f)
                    dragging = true
                    down.consume()
                    var landed = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) { change.consume(); landed = true; break }
                            if (change.positionChanged()) target = (change.position.x / trackWidth).coerceIn(0f, 1f)
                            change.consume()
                        }
                    } finally {
                        if (landed) seekCallback.value(target)
                        dragging = false
                    }
                }
            }) {
                val cy = size.height / 2f
                val knob = 6.dp.toPx()
                drawLine(track, Offset(0f, cy), Offset(size.width, cy), 2.dp.toPx(), StrokeCap.Round)
                drawLine(accent, Offset(0f, cy), Offset(size.width * fraction.coerceIn(0f, 1f), cy), 2.dp.toPx(), StrokeCap.Round)
                val cx = (size.width * fraction.coerceIn(0f, 1f)).coerceIn(knob, size.width - knob)
                drawCircle(surface, knob + 2.dp.toPx(), Offset(cx, cy))
                drawCircle(accent, knob, Offset(cx, cy))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Inset.Page),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
            TextButton(onClick = onToggle, enabled = !controller.loading) {
                Text(if (controller.error) "重试" else if (controller.playing) "暂停" else if (controller.loading) "加载中" else "播放")
            }
            TextButton(onClick = controller::toggleLoop) {
                Text(if (controller.loopEnabled) "循环 · 开" else "循环 · 关")
            }
        }
    }
}

private fun audioTime(ms: Int): String = if (ms <= 0) "--:--" else {
    val seconds = ms / 1000
    "${(seconds / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
}

/** 底栏等距排布：左边距、相邻项间距、右边距是同一个 gap。 */
@Composable
private fun ReaderTabRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val width = if (constraints.maxWidth == Constraints.Infinity) {
            constraints.minWidth
        } else {
            constraints.maxWidth
        }
        val height = constraints.maxHeight
        val touchWidth = minOf(with(density) { Sizes.TouchTarget.roundToPx() }, width)
        val tabs = measurables.map { measurable ->
            measurable.measure(Constraints(minWidth = touchWidth, maxWidth = width, maxHeight = height))
        }
        val gap = ((width - tabs.sumOf { it.width }) / (tabs.size + 1)).coerceAtLeast(0)
        layout(width, height) {
            var x = gap
            tabs.forEach { tab ->
                tab.place(x, (height - tab.height) / 2)
                x += tab.width + gap
            }
        }
    }
}

@Composable
private fun ReaderTab(
    label: String,
    selected: Boolean,
    emphasize: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            Modifier.alpha(if (pressed) 0.45f else 1f),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
            fontWeight = if (selected || emphasize) FontWeight.SemiBold else FontWeight.Normal,
            color = if (emphasize) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
