package org.ao3reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.AutoPageSpeed
import org.ao3reader.core.model.PageMode
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.rememberScrollFlipController

private val FONT_SIZES = listOf(16f, 17f, 18f, 19f, 20f, 21f, 22f, 24f, 26f, 28f)
private val LINE_HEIGHTS = listOf(1.40f, 1.55f, 1.70f, 1.85f, 2.00f)
private val MARGINS = listOf(16, 24, 32, 40)
private val BRIGHTNESS = listOf<Float?>(null, 0.2f, 0.4f, 0.6f, 0.8f, 1f)

private fun nearestIndex(values: List<Float>, current: Float): Int {
    var best = 0
    var bestGap = Float.MAX_VALUE
    values.forEachIndexed { index, value ->
        val gap = kotlin.math.abs(value - current)
        if (gap < bestGap) {
            bestGap = gap
            best = index
        }
    }
    return best
}

@Composable
internal fun ReaderSettingsSheet(
    settings: ReaderSettings,
    onChange: (ReaderSettings) -> Unit,
    onDismiss: () -> Unit,
    eink: Boolean = false,
    translationSettings: TranslationSettings = TranslationSettings(),
    onTranslationChange: (TranslationSettings) -> Unit = {},
    syncReaderBackground: Boolean = false,
) {
    val wine = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    val chineseFonts = remember { ReaderFonts.available(BodyFontScript.CHINESE) }
    val englishFonts = remember { ReaderFonts.available(BodyFontScript.LATIN) }

    BackHandler { onDismiss() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "阅读设置",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        color = wine,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TopTextAction(
                        label = "完成",
                        onClick = onDismiss,
                        trailing = true,
                    )
                }

                HorizontalDivider(color = line)

                val settingsScroll = rememberScrollState()
                val settingsFlip = rememberScrollFlipController(settingsScroll)
                EinkFlipFrame(settingsFlip, Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(settingsScroll)) {
                    TierRow(
                        label = "翻页方式",
                        value = if (settings.pageMode == PageMode.PAGED) "左右翻页" else "上下滚动",
                        options = listOf(PageMode.PAGED, PageMode.SCROLL),
                        selected = if (settings.pageMode == PageMode.PAGED) 0 else 1,
                        optionLabel = { if (it == PageMode.PAGED) "左右翻页" else "上下滚动" },
                        columns = 2,
                        onSelect = {
                            onChange(settings.copy(pageMode = if (it == 0) PageMode.PAGED else PageMode.SCROLL))
                        },
                    )
                    if (settings.pageMode == PageMode.PAGED && !eink) {
                        TierRow(
                            label = "翻页动效",
                            value = if (settings.pageTurnEffect == PageTurnEffect.NONE) "无" else "滑动",
                            options = listOf(PageTurnEffect.NONE, PageTurnEffect.PARALLEL),
                            selected = if (settings.pageTurnEffect == PageTurnEffect.NONE) 0 else 1,
                            optionLabel = { if (it == PageTurnEffect.NONE) "无" else "滑动" },
                            columns = 2,
                            onSelect = {
                                onChange(
                                    settings.copy(
                                        pageTurnEffect = if (it == 0) {
                                            PageTurnEffect.NONE
                                        } else {
                                            PageTurnEffect.PARALLEL
                                        },
                                    ),
                                )
                            },
                        )
                    }
                    if (settings.pageMode == PageMode.PAGED) {
                        TierRow(
                            label = "自动翻页",
                            value = if (settings.autoPageEnabled) "开启" else "关闭",
                            options = listOf(false, true),
                            selected = if (settings.autoPageEnabled) 1 else 0,
                            optionLabel = { if (it) "开启" else "关闭" },
                            columns = 2,
                            onSelect = { onChange(settings.copy(autoPageEnabled = it == 1)) },
                        )
                        if (settings.autoPageEnabled) {
                            val speed = AutoPageSpeed.fromSeconds(settings.autoPageIntervalSeconds)
                            TierRow(
                                label = "翻页速度",
                                value = "${speed.seconds} 秒/页",
                                options = AutoPageSpeed.entries,
                                selected = AutoPageSpeed.entries.indexOf(speed),
                                optionLabel = { it.label },
                                columns = 5,
                                onSelect = {
                                    onChange(
                                        settings.copy(
                                            autoPageIntervalSeconds = AutoPageSpeed.entries[it].seconds,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    TierRow(
                        label = "字号",
                        value = "${settings.fontSizeSp.toInt()}",
                        options = FONT_SIZES,
                        selected = nearestIndex(FONT_SIZES, settings.fontSizeSp),
                        optionLabel = { it.toInt().toString() },
                        columns = 5,
                        onSelect = { onChange(settings.copy(fontSizeSp = FONT_SIZES[it])) },
                    )
                    TierRow(
                        label = "行距",
                        value = String.format("%.2f×", settings.lineHeight),
                        options = LINE_HEIGHTS,
                        selected = nearestIndex(LINE_HEIGHTS, settings.lineHeight),
                        optionLabel = { String.format("%.2f", it) },
                        onSelect = { onChange(settings.copy(lineHeight = LINE_HEIGHTS[it])) },
                    )
                    TierRow(
                        label = "页边距",
                        value = "${settings.marginDp}",
                        options = MARGINS.map { it.toFloat() },
                        selected = nearestIndex(MARGINS.map { it.toFloat() }, settings.marginDp.toFloat()),
                        optionLabel = { it.toInt().toString() },
                            onSelect = { onChange(settings.copy(marginDp = MARGINS[it])) },
                        )
                        val selectedChinese = chineseFonts.indexOf(settings.chineseFont).takeIf { it >= 0 } ?: 0
                        TierRow(
                            label = "中文字体",
                            value = chineseFonts[selectedChinese].label,
                            options = chineseFonts,
                            selected = selectedChinese,
                            optionLabel = { it.label },
                            columns = if (chineseFonts.size <= 4) 2 else 3,
                            onSelect = { onChange(settings.copy(chineseFont = chineseFonts[it])) },
                        )
                        val selectedEnglish = englishFonts.indexOf(settings.englishFont).takeIf { it >= 0 } ?: 0
                        TierRow(
                            label = "英文字体",
                            value = englishFonts[selectedEnglish].label,
                            options = englishFonts,
                            selected = selectedEnglish,
                            optionLabel = { it.label },
                            onSelect = { onChange(settings.copy(englishFont = englishFonts[it])) },
                        )
                    TierRow(
                        label = "笔画粗细",
                        value = settings.ink.label,
                        options = ReaderInk.entries,
                        selected = settings.ink.ordinal,
                        optionLabel = { it.label },
                        onSelect = { onChange(settings.copy(ink = ReaderInk.entries[it])) },
                    )
                    TierRow(
                        label = "亮度",
                        value = settings.brightness?.let { "${(it * 100).toInt()}%" } ?: "跟随系统",
                        options = BRIGHTNESS.map { it ?: 0f },
                        selected = nearestBrightness(settings.brightness),
                        optionLabel = { if (it == 0f) "跟随" else "${(it * 100).toInt()}%" },
                        onSelect = { onChange(settings.copy(brightness = BRIGHTNESS[it])) },
                    )
                    TierRow(
                        label = "保留书籍样式", value = if (settings.preserveStyles) "开" else "关",
                        options = listOf(false, true), selected = if (settings.preserveStyles) 1 else 0,
                        optionLabel = { if (it) "开启" else "关闭" }, columns = 2,
                        onSelect = { onChange(settings.copy(preserveStyles = it == 1)) },
                    )
                    TierRow(
                        label = "首行缩进", value = if (settings.paragraphIndent) "开" else "关",
                        options = listOf(false, true), selected = if (settings.paragraphIndent) 1 else 0,
                        optionLabel = { if (it) "开启" else "关闭" }, columns = 2,
                        onSelect = { onChange(settings.copy(paragraphIndent = it == 1)) },
                    )
                    if (!syncReaderBackground) {
                        TierColorRow(
                            label = "阅读背景",
                            selected = settings.background,
                            options = ReaderBackground.entries,
                            optionLabel = { it.label },
                            optionColor = { it.color() },
                            onSelect = { onChange(settings.copy(background = it)) },
                            // 四字色名在 4 列时每格约 74dp，系统字号放大后会溢出；三列两行是安全上限。
                            columns = 3,
                        )
                    }
                    TierColorRow(
                        label = "正文颜色",
                        selected = settings.bodyTextColor,
                        options = TranslationTextColor.entries,
                        optionLabel = { it.label },
                        optionColor = { it.color() },
                        onSelect = { onChange(settings.copy(bodyTextColor = it)) },
                    )
                    if (!translationSettings.syncReaderColor) {
                        TierColorRow(
                            label = "译文颜色",
                            selected = translationSettings.readerTextColor,
                            options = TranslationTextColor.entries,
                            optionLabel = { it.label },
                            optionColor = { it.color() },
                            onSelect = {
                                onTranslationChange(translationSettings.copy(readerTextColor = it))
                            },
                        )
                        TierRow(
                            label = "译文显示",
                            value = translationSettings.readerDisplayMode.label,
                            options = TranslationDisplayMode.entries,
                            selected = TranslationDisplayMode.entries.indexOf(translationSettings.readerDisplayMode),
                            optionLabel = { it.label },
                            columns = 2,
                            onSelect = {
                                onTranslationChange(
                                    translationSettings.copy(
                                        readerDisplayMode = TranslationDisplayMode.entries[it],
                                    ),
                                )
                            },
                        )
                    }
                }
                }
            }
        }
    }
}

private fun nearestBrightness(value: Float?): Int {
    if (value == null) return 0
    val floats = BRIGHTNESS.map { it ?: 0f }
    val index = nearestIndex(floats.drop(1), value) + 1
    return index
}

/** 一行设置：左侧标签 + 右侧当前值（基线对齐），下一行是全部档位。 */
@Composable
private fun <T> TierRow(
    label: String,
    value: String,
    options: List<T>,
    selected: Int,
    optionLabel: (T) -> String,
    columns: Int = options.size,
    onSelect: (Int) -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 14.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                label,
                Modifier.alignByBaseline(),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                value,
                Modifier.alignByBaseline(),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Serif,
                    fontFeatureSettings = "tnum",
                ),
                color = wine,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            (options.indices).chunked(columns).forEach { rowIndices ->
                Row(Modifier.fillMaxWidth()) {
                    rowIndices.forEach { index ->
                        TierCell(
                            text = optionLabel(options[index]),
                            active = index == selected,
                            onClick = { onSelect(index) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - rowIndices.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun TierCell(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .height(40.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            Modifier.alpha(if (pressed) 0.45f else 1f),
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                fontFeatureSettings = "tnum",
            ),
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun <T> TierColorRow(
    label: String,
    selected: T,
    options: List<T>,
    optionLabel: (T) -> String,
    optionColor: (T) -> Color,
    onSelect: (T) -> Unit,
    columns: Int = options.size,
) {
    val wine = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 14.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                label,
                Modifier.alignByBaseline(),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                optionLabel(selected),
                Modifier.alignByBaseline(),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Serif,
                ),
                color = wine,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            options.indices.chunked(columns).forEach { rowIndices ->
                Row(Modifier.fillMaxWidth()) {
                    rowIndices.forEach { index ->
                        val option = options[index]
                        TierColorCell(
                            label = optionLabel(option),
                            color = optionColor(option),
                            active = option == selected,
                            onClick = { onSelect(option) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - rowIndices.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun TierColorCell(
    label: String,
    color: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .height(40.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.alpha(if (pressed) 0.45f else 1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}
