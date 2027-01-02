package org.ao3reader.ui.online

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.data.platform.CalendarDate
import kotlinx.coroutines.delay
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.readingStatus
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.ChoiceLabelWidth
import org.ao3reader.ui.common.TranslateButton
import org.ao3reader.ui.common.buttonState
import org.ao3reader.ui.common.WorkRow
import org.ao3reader.ui.common.WorkRowData
import org.ao3reader.ui.common.compactTextStyle
import org.ao3reader.ui.common.formatDate
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Sizes
import org.ao3reader.ui.common.Spacing

private fun shortRating(value: String): String = when {
    value.isBlank() -> "未分级"
    value.startsWith("Teen", ignoreCase = true) -> "Teen"
    value.startsWith("General", ignoreCase = true) -> "General"
    value.startsWith("Mature", ignoreCase = true) -> "Mature"
    value.startsWith("Explicit", ignoreCase = true) -> "Explicit"
    else -> value
}

private val AO3_MONTHS = mapOf(
    "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
    "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
    "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
)
private val AO3_DMY = Regex("""^(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})$""")

private fun normalizeUpdateDate(raw: String): String {
    val value = formatDate(raw).trim()
    if (value.isBlank()) return ""
    if (value.length > 10 && value[4] == '-') return value.substring(0, 10)
    val match = AO3_DMY.matchEntire(value) ?: return value
    val day = match.groupValues[1].toIntOrNull() ?: return value
    val month = AO3_MONTHS[match.groupValues[2].lowercase()] ?: return value
    val year = match.groupValues[3].toIntOrNull() ?: return value
    return runCatching { CalendarDate.of(year, month, day).toString() }.getOrDefault(value)
}

@Composable
fun OnlineWorkCard(
    work: OnlineWork,
    expanded: Boolean = false,
    newChapters: Boolean = false,
    pendingCheck: Boolean = false,
    translationState: CardTranslation? = null,
    translatedColor: Color? = null,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    onTranslate: (() -> Unit)? = null,
    onToggleExpand: () -> Unit = {},
    onTag: ((String, String) -> Unit)? = null,
    onAuthor: ((String) -> Unit)? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    inLibrary: Boolean = false,
    /** 阅读进度：只有已入库且读过才有，未入库的在线作品天然为 null。 */
    progress: ReadProgress? = null,
    finished: Boolean = false,
    onToggleSelected: (() -> Unit)? = null,
    onEnterSelection: (() -> Unit)? = null,
    onOpenDetail: () -> Unit,
) {
    val status = work.readingStatus(progress, finished).label
    val progressText = progress?.label
    val updateDate = normalizeUpdateDate(work.updated)
    val metaRight = listOfNotNull(progressText, status, updateDate.ifBlank { "日期未知" })
        .joinToString("·")
    WorkRow(
        data = WorkRowData(
            title = work.title,
            author = work.author,
            kudos = work.kudos,
            hits = work.hits,
            fandoms = work.fandoms,
            relationships = work.relationships,
            language = work.language,
            wordCount = work.words,
            metaLeft = "${shortRating(work.rating)} · ${work.completion.label}",
            metaRight = metaRight,
            progress = null,
            summary = work.summary,
            additionalTags = work.additionalTags,
            newChapters = newChapters,
            pendingCheck = pendingCheck || (work.pendingCheck && !newChapters),
            translatedSummary = translationState?.summary?.takeIf { it.isNotBlank() && translationState.showing },
            translatedTitle = translationState?.title?.takeIf { it.isNotBlank() && translationState.showing },
            translatedFandoms = translationState?.fandoms?.takeIf { it.isNotEmpty() && translationState.showing },
            translatedRelationships = translationState?.relationships?.takeIf { it.isNotEmpty() && translationState.showing },
            translatedAdditionalTags = translationState?.tags?.takeIf { it.isNotEmpty() && translationState.showing },
            translatedColor = translatedColor,
            titleTrailing = if (selectionMode) null else onTranslate?.let { translate ->
                {
                    TranslateButton(translationState?.buttonState(), translate)
                }
            },
            inLibrary = inLibrary,
        ),
        onClick = if (selectionMode) (onToggleSelected ?: onOpenDetail) else onOpenDetail,
        onLongClick = if (selectionMode) null else onEnterSelection,
        selected = selected,
        selectionMode = selectionMode,
        expandable = work.summary.isNotBlank() || work.additionalTags.isNotEmpty(),
        expanded = expanded,
        onToggleExpand = onToggleExpand,
        onTag = onTag,
        onAuthor = onAuthor,
        displayMode = displayMode,
    )
}

private val ConditionLabelWidth = ChoiceLabelWidth

private val ConditionSegmentedLabelWidth = 96.dp

@Composable
internal fun CompactSearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onImeAction: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val wine = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier) {
        Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = compactTextStyle(15.sp),
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = compactTextStyle(15.sp).copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(wine),
                    interactionSource = interaction,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { onImeAction?.invoke() },
                        onDone = { onImeAction?.invoke() },
                    ),
                )
            }
            if (value.isNotEmpty()) {
                Box(
                    Modifier.size(30.dp).clickable { onValueChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    AppGlyph(AppGlyphKind.Close, size = 11.dp, tint = muted)
                }
            }
        }
        HorizontalDivider(color = if (focused) wine else MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun ChallengeBanner(
    justConfirmed: Boolean,
    onVerify: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (justConfirmed) {
                "AO3 仍在拦截 · 验证可能没真正通过，或当前网络被判定为风险"
            } else {
                "AO3 请求已暂停：需要人工验证"
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        TextButton(onClick = onVerify) { Text("继续验证") }
    }
}

internal enum class CompactFieldStyle(
    val labelWeight: FontWeight,
    val placeholderSize: TextUnit,
    val arrowSize: TextUnit,
    val showUnderline: Boolean,
) {
    Default(FontWeight.SemiBold, 14.sp, 12.sp, showUnderline = true),
    Preference(FontWeight.Medium, 13.sp, 15.sp, showUnderline = false),
}

@Composable
internal fun CompactFieldRow(
    label: String,
    summary: String,
    expanded: Boolean,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fieldStyle: CompactFieldStyle = CompactFieldStyle.Default,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val normal = MaterialTheme.colorScheme.onSurface
    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ConditionLabelWidth),
            style = compactTextStyle(14.sp, fieldStyle.labelWeight),
            color = if (active) accent else normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            summary,
            Modifier.weight(1f),
            style = compactTextStyle(if (active) 14.sp else fieldStyle.placeholderSize),
            color = if (active) accent else muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (expanded) "▴" else "▾",
            Modifier.width(20.dp),
            textAlign = TextAlign.End,
            style = compactTextStyle(fieldStyle.arrowSize),
            color = if (active) accent else muted,
            maxLines = 1,
        )
    }
}

@Composable
internal fun CompactTextFieldRow(
    label: String,
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    fieldStyle: CompactFieldStyle = CompactFieldStyle.Default,
    onValueChange: (String) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ConditionLabelWidth),
            style = compactTextStyle(14.sp, fieldStyle.labelWeight),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Column(Modifier.weight(1f)) {
            Box(Modifier.height(36.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = compactTextStyle(fieldStyle.placeholderSize),
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = compactTextStyle(14.sp).copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                )
            }
            if (fieldStyle.showUnderline) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
internal fun CompactSegmentedRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    accent: Color,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ConditionSegmentedLabelWidth),
            style = compactTextStyle(14.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { (text, value) ->
                val active = value == selected
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .border(
                            1.dp,
                            if (active) accent else line,
                            RoundedCornerShape(4.dp),
                        )
                        .clickable { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text,
                        style = compactTextStyle(13.sp, if (active) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (active) accent else muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CompactToggleRow(
    label: String,
    checked: Boolean,
    accent: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    fillLabel: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget).clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            if (fillLabel) Modifier.weight(1f) else Modifier.width(ConditionLabelWidth),
            style = compactTextStyle(14.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (fillLabel) 2 else 1,
        )
        if (fillLabel) Spacer(Modifier.width(12.dp)) else Spacer(Modifier.weight(1f))
        StaticCheckMark(checked, accent, size = 13.dp)
    }
}

@Composable
internal fun CompactOptionRow(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = compactTextStyle(13.sp, if (selected) FontWeight.Medium else FontWeight.Normal),
            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        StaticCheckMark(selected, accent, size = 13.dp)
    }
}

@Composable
internal fun CompactMultiChoiceRow(
    label: String,
    selectedLabels: String,
    options: List<Pair<String, String>>,
    selected: Set<String>,
    accent: Color,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
) {
    var selfExpanded by remember { mutableStateOf(false) }
    val opened = expanded ?: selfExpanded
    fun setOpened(next: Boolean) {
        if (expanded == null) selfExpanded = next else onExpandedChange?.invoke(next)
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Sizes.TouchTarget)
                .clickable { setOpened(!opened) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.width(ChoiceLabelWidth),
                style = compactTextStyle(14.sp, FontWeight.SemiBold),
                color = if (selected.isNotEmpty()) accent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                selectedLabels,
                Modifier.weight(1f),
                style = compactTextStyle(14.sp),
                color = if (selected.isNotEmpty()) accent else muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (opened) "▴" else "▾",
                Modifier.width(20.dp),
                textAlign = TextAlign.End,
                style = compactTextStyle(12.sp),
                color = muted,
                maxLines = 1,
            )
        }
        if (opened) {
            // 将 heightIn 放在 verticalScroll 外层，让滚动区域获得有限高度。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 2.dp, bottom = 6.dp),
            ) {
                CompactOptionRow("任意", selected = selected.isEmpty(), accent = accent, onClick = onClear)
                options.forEach { (display, value) ->
                    CompactOptionRow(
                        display,
                        selected = value in selected,
                        accent = accent,
                        onClick = { onToggle(value) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun CompactTagPickerRow(
    label: String,
    values: List<String>,
    expanded: Boolean,
    accent: Color,
    onExpand: () -> Unit,
    suggest: suspend (String) -> TagSuggestionResult,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
    fieldStyle: CompactFieldStyle = CompactFieldStyle.Default,
) {
    CompactFieldRow(
        label = label,
        summary = tagSummary(values),
        expanded = expanded,
        accent = accent,
        active = values.isNotEmpty(),
        onClick = onExpand,
        modifier = modifier,
        fieldStyle = fieldStyle,
    )
    if (expanded) {
        TagPickerField(
            selected = values,
            accent = accent,
            suggest = suggest,
            onAdd = onAdd,
            onRemove = onRemove,
        )
    }
}

internal fun Set<String>.toggled(value: String): Set<String> =
    if (value in this) this - value else this + value

internal fun tagSummary(values: List<String>): String = when {
    values.isEmpty() -> "未选"
    values.size <= 2 -> values.joinToString(" · ")
    else -> values.take(2).joinToString(" · ") + " …"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagPickerField(
    selected: List<String>,
    accent: Color,
    suggest: suspend (String) -> TagSuggestionResult,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    placeholder: String = "搜索标签",
) {
    var input by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val selectedScroll = rememberScrollState()
    val suggestionScroll = rememberScrollState()

    LaunchedEffect(input) {
        val term = input.trim()
        suggestions = emptyList()
        error = null
        loading = false
        if (term.length < 2) return@LaunchedEffect
        delay(350)
        loading = true
        val outcome = try {
            suggest(term)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            TagSuggestionResult(error = failure.message ?: "无法获取 AO3 标签建议。")
        }
        suggestions = outcome.items.take(30)
        error = outcome.error
        loading = false
    }

    val addTyped = {
        val name = input.trim()
        if (name.isNotEmpty()) {
            onAdd(name)
            input = ""
            suggestions = emptyList()
            error = null
        }
    }
    val visibleSuggestions = suggestions.filter { name ->
        selected.none { it.equals(name, ignoreCase = true) }
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        if (selected.isNotEmpty()) {
            // 将 heightIn 放在 verticalScroll 外层，让滚动区域获得有限高度。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 96.dp)
                    .verticalScroll(selectedScroll),
            ) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    selected.forEach { name ->
                        SelectedTagChip(name, accent) { onRemove(name) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (input.isEmpty()) {
                    Text(
                        placeholder,
                        style = compactTextStyle(14.sp),
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = compactTextStyle(14.sp).copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { addTyped() },
                        onSearch = { addTyped() },
                    ),
                )
            }
            if (input.isNotEmpty()) {
                Box(
                    Modifier.size(28.dp).clickable { input = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    AppGlyph(AppGlyphKind.Close, size = 10.dp, tint = muted)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (loading) {
            Text(
                "正在获取建议…",
                Modifier.padding(top = 4.dp),
                style = compactTextStyle(12.sp),
                color = muted,
            )
        }
        error?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                Modifier.padding(top = 4.dp),
                style = compactTextStyle(12.sp),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (visibleSuggestions.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(suggestionScroll),
            ) {
                visibleSuggestions.forEach { name ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .clickable {
                                onAdd(name)
                                input = ""
                                suggestions = emptyList()
                                error = null
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            name,
                            style = compactTextStyle(14.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedTagChip(text: String, tint: Color, onRemove: () -> Unit) {
    Row(
        Modifier
            .height(22.dp)
            .widthIn(max = 260.dp)
            .border(Spacing.Hair, tint, RoundedCornerShape(11.dp))
            .padding(start = 8.dp, end = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            Modifier.widthIn(max = 230.dp),
            style = compactTextStyle(12.sp),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier.size(20.dp).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            AppGlyph(AppGlyphKind.Close, size = 9.dp, tint = tint)
        }
    }
}

@Composable
internal fun StaticCheckMark(
    checked: Boolean,
    tint: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier,
) {
    val outline = MaterialTheme.colorScheme.outline
    val mark = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier.size(size)) {
        val side = this.size.width
        val corner = CornerRadius(2.dp.toPx())
        if (checked) {
            drawRoundRect(color = tint, cornerRadius = corner)
            val path = Path().apply {
                moveTo(side * 0.22f, side * 0.52f)
                lineTo(side * 0.42f, side * 0.72f)
                lineTo(side * 0.78f, side * 0.30f)
            }
            drawPath(
                path = path,
                color = mark,
                style = Stroke(
                    width = side * 0.15f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        } else {
            drawRoundRect(
                color = outline,
                cornerRadius = corner,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}
