package org.ao3reader.ui.common

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.TranslationTextColor
import java.util.Locale

private val LabelColumnWidth = 88.dp
internal val LabelValueGap = 10.dp
internal val LabelColumnOuterWidth = LabelColumnWidth + LabelValueGap

val TagVerticalGap = 6.dp

val TagGroupGap = TagVerticalGap + 4.dp

val TagRowHeight = 16.sp

internal val ChoiceLabelWidth = 150.dp

const val RelationshipLabel = "Relationship"

class SimpleFactory<T : ViewModel>(private val create: () -> T) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = create() as VM
}

@Composable
fun AppHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    dividerHorizontalPadding: Dp = 0.dp,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                .heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = titleColor,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        Modifier.padding(top = 2.dp, end = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        HorizontalDivider(
            Modifier.padding(horizontal = dividerHorizontalPadding),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
fun FlipPager(
    pageCount: Int,
    modifier: Modifier = Modifier,
    pagerState: PagerState = rememberPagerState(pageCount = { pageCount.coerceAtLeast(1) }),
    swipeEnabled: Boolean = true,
    minPage: Int = 0,
    content: @Composable (page: Int) -> Unit,
) {
    val safeCount = pageCount.coerceAtLeast(1)
    val floor = minPage.coerceIn(0, safeCount - 1)
    val state = pagerState
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }

    Box(modifier.fillMaxSize()) {
        HorizontalPager(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state.currentPage, safeCount, swipeEnabled) {
                    if (!swipeEnabled || safeCount <= 1) return@pointerInput
                    var drag = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            drag += amount
                        },
                        onDragEnd = {
                            val target = when {
                                drag <= -threshold -> state.currentPage + 1
                                drag >= threshold -> state.currentPage - 1
                                else -> state.currentPage
                            }.coerceIn(floor, safeCount - 1)
                            if (target != state.currentPage) {
                                scope.launch { state.scrollToPage(target) }
                            }
                        },
                    )
                },
            userScrollEnabled = false,
        ) { page ->
            content(page)
        }
    }
}

@Composable
fun FlipPagerArrows(
    pagerState: PagerState,
    modifier: Modifier = Modifier,
    minPage: Int = 0,
) {
    val pageCount = pagerState.pageCount
    val floor = minPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    if (pageCount - floor <= 1) return
    val scope = rememberCoroutineScope()
    val current = pagerState.currentPage
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        PagerArrowButton(
            label = "上一页",
            enabled = current > floor,
            rotate = 90f,
        ) {
            scope.launch {
                pagerState.scrollToPage((pagerState.currentPage - 1).coerceAtLeast(floor))
            }
        }
        PagerArrowButton(
            label = "下一页",
            enabled = current < pageCount - 1,
            rotate = -90f,
        ) {
            scope.launch {
                pagerState.scrollToPage((pagerState.currentPage + 1).coerceAtMost(pageCount - 1))
            }
        }
    }
}

@Composable
private fun PagerArrowButton(
    label: String,
    enabled: Boolean,
    rotate: Float,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        pressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        Modifier
            .size(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            kind = AppGlyphKind.ChevronDown,
            modifier = Modifier.rotate(rotate),
            size = 20.dp,
            tint = tint,
        )
    }
}

@Composable
fun FlipPage(
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    flipSignature: Any? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val controller = rememberScrollFlipController(scrollState, flipSignature)
    EinkFlipFrame(controller, modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = Inset.Page, vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
fun LazyFlipPage(
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    flipSignature: Any? = null,
    reportBottomObstruction: Boolean = true,
    flipController: EinkFlipController? = null,
    content: LazyListScope.() -> Unit,
) {
    val controller = flipController ?: rememberLazyFlipController(listState, flipSignature)
    EinkFlipFrame(
        controller = controller,
        modifier = modifier,
        reportBottomObstruction = reportBottomObstruction,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(horizontal = Inset.Page, vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
fun ScrollToTopOnChange(
    listState: LazyListState,
    signature: Any?,
    requestTick: Int = 0,
) {
    var seenSignature by remember { mutableStateOf(signature) }
    var seenTick by remember { mutableStateOf(requestTick) }
    LaunchedEffect(signature, requestTick) {
        val contentChanged = signature != seenSignature
        val tickChanged = requestTick != seenTick
        seenSignature = signature
        seenTick = requestTick
        if (contentChanged || tickChanged) {
            listState.requestScrollToItem(0)
        }
    }
}

@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    topPadding: Dp = 10.dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Text(
        text,
        modifier.fillMaxWidth().padding(top = topPadding, bottom = 6.dp),
        style = MaterialTheme.typography.titleSmall.copy(
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
        ),
        color = color,
    )
}

@Composable
fun segmentTextStyle(): TextStyle =
    MaterialTheme.typography.labelLarge.copy(
        lineHeight = 20.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )

@Composable
fun SegmentText(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .heightIn(min = 36.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .wrapContentHeight(Alignment.CenterVertically)
            .padding(horizontal = 2.dp),
    ) {
        Text(
            text = label,
            style = segmentTextStyle(),
            fontWeight = FontWeight.Medium,
            color = when {
                selected -> MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.45f)
                enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            },
            maxLines = 1,
        )
    }
}

@Composable
fun Muted(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 4,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    fontWeight: FontWeight? = null,
) {
    Text(
        text = text,
        modifier = modifier,
        style = style,
        color = color,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

fun joinTags(values: List<String>): String =
    values.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")

private const val DETAIL_BODY_FONT_SP = 12f

private const val DETAIL_BODY_LINE_EM = 1.56f

/** 详情页正文统一字号：原文、译文、Additional Tags 共用，保证字号一致。 */
@Composable
fun detailBodyStyle(): TextStyle {
    return MaterialTheme.typography.bodySmall.copy(
        fontSize = DETAIL_BODY_FONT_SP.sp,
        lineHeight = (DETAIL_BODY_FONT_SP * DETAIL_BODY_LINE_EM).sp,
    )
}

private val tagFieldNames = setOf("additional tags", "tags", "warnings", "archive warnings")
private val whitespaceRegex = Regex("\\s+")

internal data class DisplayTag(val original: String, val translation: String?) {
    fun label(replace: Boolean): String = if (replace) translation ?: original else original
}

internal fun displayTags(values: List<String>, translated: List<String>?): List<DisplayTag> {
    val seen = mutableSetOf<String>()
    return values.mapIndexedNotNull { index, raw ->
        val value = raw.trim().replace(whitespaceRegex, " ")
        if (value.isEmpty() || value.lowercase() in tagFieldNames || !seen.add(value)) {
            return@mapIndexedNotNull null
        }
        DisplayTag(value, translated?.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() })
    }
}

@Composable
fun TagValueList(
    label: String?,
    values: List<String>,
    modifier: Modifier = Modifier,
    translated: List<String>? = null,
    maxItems: Int = Int.MAX_VALUE,
    expandable: Boolean = true,
    /** 点某条值：详情页用来按该标签发起搜索；为 null 时是纯文本。 */
    onTag: ((String) -> Unit)? = null,
    translatedColor: Color? = null,
    replace: Boolean = false,
) {
    val cleaned = remember(values, translated) { displayTags(values, translated) }
    if (cleaned.isEmpty()) return
    var expanded by remember(values) { mutableStateOf(false) }
    val collapsible = cleaned.size > maxItems
    val shown = if (!collapsible || (expandable && expanded)) cleaned else cleaned.take(maxItems)
    val valueStyle = tagTextStyle(lineHeight = TagRowHeight)
    val labelStyle = tagTextStyle(weight = FontWeight.SemiBold, lineHeight = TagRowHeight)
    val rowHeight = with(LocalDensity.current) { TagRowHeight.toDp() }

    val content: @Composable ColumnScope.() -> Unit = {
        shown.forEachIndexed { index, tag ->
            Text(
                tag.label(replace),
                Modifier
                    .padding(top = if (index == 0) 0.dp else TagVerticalGap)
                    .heightIn(min = rowHeight)
                    .then(if (onTag != null) Modifier.clickable { onTag(tag.original) } else Modifier),
                style = valueStyle,
                color = if (onTag != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = Int.MAX_VALUE,
            )
            tag.translation?.takeUnless { replace }?.let {
                Text(
                    it,
                    Modifier.padding(top = 1.dp),
                    style = valueStyle,
                    color = translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = Int.MAX_VALUE,
                )
            }
        }
        if (collapsible) {
            if (expandable) {
                Text(
                    if (expanded) "收起" else "展开全部 ${cleaned.size} 条",
                    Modifier
                        .clickable { expanded = !expanded }
                        .padding(top = 4.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            } else {
                Text(
                    "…",
                    Modifier.padding(top = 1.dp),
                    style = valueStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }

    if (label == null) {
        Column(modifier.fillMaxWidth(), content = content)
    } else {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(
                label,
                Modifier
                    .width(LabelColumnOuterWidth)
                    .padding(end = LabelValueGap),
                style = labelStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
            Column(Modifier.weight(1f), content = content)
        }
    }
}

@Composable
fun InfoLine(label: String, value: String) {
    if (value.isBlank()) return
    val rowHeight = with(LocalDensity.current) { TagRowHeight.toDp() }
    var lineCount by remember(value) { mutableIntStateOf(1) }
    val singleLine = lineCount <= 1
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
    ) {
        Text(
            label,
            Modifier.width(LabelColumnOuterWidth).padding(end = LabelValueGap),
            style = tagTextStyle(weight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            value,
            Modifier.weight(1f),
            style = tagTextStyle(),
            color = MaterialTheme.colorScheme.onSurface,
            onTextLayout = { lineCount = it.lineCount },
        )
    }
}

@Composable
fun EmptyPanel(title: String, detail: String = "", action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        if (detail.isNotBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = 6.dp)) { Text(action) }
        }
    }
}

/** 统计单元格：标签在上、数值在下，长文本以省略号收尾，保证列对齐。 */
@Composable
fun StatItem(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueStyle: TextStyle = MaterialTheme.typography.titleMedium,
    labelStyle: TextStyle = MaterialTheme.typography.labelSmall,
    height: Dp? = null,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
) {
    Column(
        modifier.then(if (height != null) Modifier.height(height) else Modifier),
        verticalArrangement = if (height != null) Arrangement.SpaceBetween else Arrangement.Top,
        horizontalAlignment = horizontalAlignment,
    ) {
        Text(
            label,
            style = labelStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            value,
            Modifier.padding(top = if (height == null) 2.dp else 0.dp),
            style = valueStyle,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

fun compactCount(value: Int): String = when {
    value >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000f)
    value >= 1_000 -> String.format(Locale.US, "%.1fk", value / 1_000f)
    else -> value.toString()
}

@Composable
fun StatBadges(
    kudos: Int?,
    hits: Int?,
    modifier: Modifier = Modifier,
    topPadding: Dp = 4.dp,
) {
    if (kudos == null && hits == null) return
    Row(
        modifier.padding(top = topPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        kudos?.let { BadgeText("Kudos ${compactCount(it)}") }
        hits?.let { BadgeText("Hits ${compactCount(it)}") }
    }
}

@Composable
internal fun BadgeText(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(
        text,
        Modifier
            .border(Spacing.Hair, color, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 6.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
    )
}

@Composable
fun AuthorLine(
    author: String,
    kudos: Int? = null,
    hits: Int? = null,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    maxLines: Int = 1,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val name = author.trim()
    Row(
        modifier.fillMaxWidth().padding(top = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name.ifEmpty { "未知作者" },
                Modifier.then(
                    if (onClick != null && name.isNotEmpty()) Modifier.clickable(onClick = onClick)
                    else Modifier,
                ),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = fontSize,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (name.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            trailing()
        } else {
            StatBadges(kudos, hits, topPadding = 0.dp)
        }
    }
}

@Composable
fun IconAction(
    kind: AppGlyphKind,
    tint: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    contentDescription: String? = null,
    badgeCount: Int? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .size(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            kind,
            modifier = Modifier.alpha(if (pressed && enabled) 0.45f else 1f),
            size = 20.dp,
            tint = tint,
        )
        if (badgeCount != null && badgeCount > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 1.dp, y = 1.dp)
                    .size(14.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeCount.toString(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.sp,
                        lineHeight = 9.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun TopTextAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailing: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
    fontSize: TextUnit = 14.sp,
    lineHeight: TextUnit = 20.sp,
    fontWeight: FontWeight = FontWeight.Medium,
    innerInset: Dp = 12.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .heightIn(min = Sizes.TouchTarget)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = if (trailing) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            label,
            Modifier
                .padding(start = if (trailing) innerInset else 0.dp, end = if (trailing) 0.dp else innerInset)
                .alpha(
                    when {
                        !enabled -> 0.35f
                        pressed -> 0.45f
                        else -> 1f
                    },
                ),
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = fontSize,
                lineHeight = lineHeight,
            ),
            fontWeight = fontWeight,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun tagTextStyle(
    size: TextUnit = 11.sp,
    weight: FontWeight = FontWeight.Normal,
    lineHeight: TextUnit? = null,
): TextStyle = MaterialTheme.typography.bodySmall.copy(
    fontSize = size,
    fontWeight = weight,
).let { if (lineHeight != null) it.copy(lineHeight = lineHeight) else it }

fun relativeTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    val diff = (now - timestamp).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        else -> "${diff / 86_400_000L} 天前"
    }
}

@Composable
internal fun compactTextStyle(size: TextUnit, weight: FontWeight = FontWeight.Normal): TextStyle =
    MaterialTheme.typography.bodyMedium.copy(
        fontSize = size,
        fontWeight = weight,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )

/** 译文颜色的实际取值。 */
fun TranslationTextColor.argb(): Int = when (this) {
    TranslationTextColor.GRAY -> 0xFF444444.toInt()
    TranslationTextColor.BLACK -> 0xFF000000.toInt()
    TranslationTextColor.DARK_RED -> 0xFF8B1A1A.toInt()
}

fun TranslationTextColor.color(): Color = Color(argb())

/** 阅读背景色的实际取值。 */
fun ReaderBackground.argb(): Int = when (this) {
    ReaderBackground.IVORY -> 0xFFFFFFFF.toInt()
    ReaderBackground.CREAM -> 0xFFF5EEDC.toInt()
    ReaderBackground.WHEAT -> 0xFFEFE6D3.toInt()
    ReaderBackground.CELADON -> 0xFFE3EDDF.toInt()
    ReaderBackground.MIST -> 0xFFE5EAE8.toInt()
    ReaderBackground.BLUE_GRAY -> 0xFFE8EDF2.toInt()
}

fun ReaderBackground.color(): Color = Color(argb())

@Composable
fun ChoiceRow(
    label: String,
    selectedLabel: String,
    options: List<Pair<String, String>>,
    placeholder: String = "",
    selectedValue: String? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    textSize: TextUnit = 14.sp,
    optionIndent: Dp = 0.dp,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Sizes.TouchTarget)
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.width(ChoiceLabelWidth),
                style = compactTextStyle(textSize, FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Text(
                selectedLabel.ifBlank { placeholder },
                Modifier.weight(1f),
                style = compactTextStyle(textSize),
                color = if (selectedValue == null || selectedValue.isNotBlank()) accent else muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (expanded) "▴" else "▾",
                Modifier.width(20.dp),
                textAlign = TextAlign.End,
                style = compactTextStyle(12.sp),
                color = muted,
                maxLines = 1,
            )
        }

        if (expanded) {
            // 将 heightIn 放在 verticalScroll 外层，让滚动区域获得有限高度。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 2.dp, bottom = 6.dp),
            ) {
                options.forEach { (text, value) ->
                    val active = selectedValue != null && value == selectedValue
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .clickable {
                                onSelect(value)
                                expanded = false
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text,
                            Modifier.weight(1f).padding(start = optionIndent),
                            style = compactTextStyle(
                                13.sp,
                                if (active) FontWeight.Medium else FontWeight.Normal,
                            ),
                            color = if (active) accent else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (active) {
                            AppGlyph(
                                AppGlyphKind.Check,
                                modifier = Modifier.padding(start = 8.dp),
                                size = 16.dp,
                                tint = accent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TranslatedTitleText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    lineHeight: TextUnit = 16.sp,
    maxLines: Int = 1,
) {
    Text(
        text,
        modifier.fillMaxWidth(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = FontWeight.SemiBold,
        ),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun MetaTranslatedLine(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth()) {
        Spacer(Modifier.width(LabelColumnOuterWidth))
        Text(
            text,
            style = tagTextStyle(),
            color = color,
            maxLines = Int.MAX_VALUE,
        )
    }
}

fun isChineseLanguage(language: String): Boolean {
    val value = language.lowercase()
    return value.contains("中文") || value.contains("chinese") || value.startsWith("zh")
}

fun formatDate(value: String): String = value
    .replace("T", " ")
    .substringBefore("+")
    .substringBefore("Z")
    .trim()
