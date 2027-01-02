package org.ao3reader.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.compactWordCount
import org.ao3reader.core.model.readingStatusOf

data class WorkRowData(
    val title: String,
    val author: String,
    val kudos: Int? = null,
    val hits: Int? = null,
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val language: String = "",
    val wordCount: Int = 0,
    val metaLeft: String? = null,
    val metaRight: String? = null,
    val progress: String? = null,
    val summary: String? = null,
    val additionalTags: List<String> = emptyList(),
    val newChapters: Boolean = false,
    val pendingCheck: Boolean = false,
    val translatedSummary: String? = null,
    val translatedTitle: String? = null,
    val translatedFandoms: List<String>? = null,
    val translatedRelationships: List<String>? = null,
    val translatedAdditionalTags: List<String>? = null,
    val translatedColor: Color? = null,
    val titleTrailing: (@Composable () -> Unit)? = null,
    val inLibrary: Boolean = false,
)

/** 展开态的标签上限：超出只留一个「…」。 */
private const val RelationshipCardLimit = 3
private const val TagCardLimit = 5

@Composable
fun WorkRowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private val RowMetaStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 16.sp)

val CardMetaToTagsGap = 6.dp

fun Work.metaLeftText(): String? = listOfNotNull(
    rating.takeIf { it.isNotBlank() },
    completion.label.takeIf { completion != WorkCompletion.UNKNOWN },
).joinToString(" · ").ifBlank { null }

fun Work.metaRightText(): String? =
    readingStatusOf(completion, finishedAt, lastReadAt, progress).label

fun Work.metaProgressText(): String? = progress?.label

@Composable
fun WorkCardMetaLine(
    left: String?,
    right: String?,
    progress: String? = null,
    topPadding: Dp = 2.dp,
) {
    val trailing = listOfNotNull(progress, right).joinToString(" · ").ifBlank { null }
    if (left == null && trailing == null) return
    Row(
        Modifier.fillMaxWidth().padding(top = topPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (left != null) {
            Text(
                left,
                Modifier.weight(1f),
                style = RowMetaStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (trailing != null) {
            Text(
                trailing,
                Modifier.padding(start = 8.dp),
                style = RowMetaStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WorkRow(
    data: WorkRowData,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    expandable: Boolean = false,
    expanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onTag: ((String, String) -> Unit)? = null,
    onAuthor: ((String) -> Unit)? = null,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
) {
    val wine = MaterialTheme.colorScheme.primary
    val replace = displayMode == TranslationDisplayMode.REPLACE
    val translatedTitle = data.translatedTitle?.takeIf { it.isNotBlank() }
    val interaction = remember { MutableInteractionSource() }
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            onLongClick = onLongClick,
            onClick = onClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
        )
    }

    Column(
        modifier
            .fillMaxWidth()
            .drawBehind {
                if (selectionMode && selected) {
                    drawRect(color = wine, size = Size(2.dp.toPx(), size.height))
                }
            }
            .then(clickModifier)
            .padding(
                start = if (selectionMode) 10.dp else 0.dp,
                top = 13.dp,
                bottom = 14.dp,
            ),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (replace) translatedTitle ?: data.title else data.title,
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = wine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!replace && translatedTitle != null) {
                    TranslatedTitleText(
                        translatedTitle,
                        color = data.translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                    )
                }
            }
            if (data.newChapters || data.pendingCheck) {
                Box(
                    Modifier
                        .padding(start = 6.dp)
                        .widthIn(min = 30.dp)
                        .height(22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "NEW",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        fontWeight = FontWeight.Bold,
                        color = wine,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            data.titleTrailing?.invoke()
            if (selectionMode && !data.inLibrary) {
                AppGlyph(
                    if (selected) AppGlyphKind.CircleFilled else AppGlyphKind.Circle,
                    modifier = Modifier.padding(start = 8.dp, end = 12.dp),
                    size = 14.dp,
                    tint = if (selected) wine else MaterialTheme.colorScheme.outline,
                )
            }
            if (expandable && !selectionMode) {
                Box(
                    Modifier.size(width = 40.dp, height = 22.dp).clickable(onClick = onToggleExpand),
                    contentAlignment = Alignment.Center,
                ) {
                    AppGlyph(
                        kind = AppGlyphKind.ChevronDown,
                        modifier = Modifier.rotate(if (expanded) 180f else 0f),
                        size = 16.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        val authorTrailing: (@Composable () -> Unit)? = if (selectionMode && data.inLibrary) {
            {
                Text(
                    "已在书库",
                    Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        } else {
            null
        }
        AuthorLine(
            author = data.author,
            kudos = data.kudos,
            hits = data.hits,
            trailing = authorTrailing,
            // 选择态里点作者会把正在勾的列表换掉，只在浏览态开放。
            onClick = if (!selectionMode && data.author.isNotBlank()) {
                onAuthor?.let { search -> { search(data.author.trim()) } }
            } else {
                null
            },
        )

        WorkCardMetaLine(data.metaLeft, data.metaRight, data.progress)

        val showTags = expanded && data.additionalTags.isNotEmpty()
        val language = data.language.trim().ifBlank { "—" }
        val words = data.wordCount.takeIf { it > 0 }?.let(::compactWordCount)
        Column(
            Modifier.fillMaxWidth().padding(top = CardMetaToTagsGap),
            // 带小标题的标签行之间用组间距，与「同一标题下的多条值」区分开。
            verticalArrangement = Arrangement.spacedBy(TagGroupGap),
        ) {
            val compact = !expanded
            if (data.fandoms.isNotEmpty()) {
                CardTagRow(
                    label = "Fandoms",
                    values = data.fandoms,
                    translated = data.translatedFandoms,
                    maxItems = if (expanded) Int.MAX_VALUE else 1,
                    compact = compact,
                    onTag = onTag,
                    kind = "fandom",
                    translatedColor = data.translatedColor,
                    replace = replace,
                )
            }
            if (data.relationships.isNotEmpty()) {
                CardTagRow(
                    label = RelationshipLabel,
                    values = data.relationships,
                    translated = data.translatedRelationships,
                    maxItems = if (expanded) RelationshipCardLimit else 1,
                    compact = compact,
                    onTag = onTag,
                    kind = "relationship",
                    translatedColor = data.translatedColor,
                    replace = replace,
                )
            }
            InfoLine("Language", language)
            if (words != null) InfoLine("Words", words)
            if (showTags) {
                CardTagRow(
                    label = "Tags",
                    values = data.additionalTags,
                    translated = data.translatedAdditionalTags,
                    maxItems = TagCardLimit,
                    compact = false,
                    onTag = onTag,
                    kind = "freeform",
                    translatedColor = data.translatedColor,
                    replace = replace,
                )
            }
        }

        if (expanded) {
            if (replace) {
                val shown = data.translatedSummary?.takeIf { it.isNotBlank() }
                    ?: data.summary?.takeIf { it.isNotBlank() }
                shown?.let {
                    Text(
                        it,
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                data.summary?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                data.translatedSummary?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = data.translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun WorkSwipeActionRow(
    onDelete: () -> Unit,
    onGroup: () -> Unit,
    enabled: Boolean = true,
    content: @Composable (Modifier) -> Unit,
) {
    SwipeRevealRow(
        enabled = enabled,
        verticalActions = true,
        actions = {
            SwipeIconAction(AppGlyphKind.Plus, "分组", onClick = onGroup)
            SwipeIconAction(AppGlyphKind.Trash, "删除", onClick = onDelete)
        },
        content = content,
    )
}

@Composable
private fun CardTagRow(
    label: String,
    values: List<String>,
    translated: List<String>?,
    maxItems: Int,
    compact: Boolean,
    replace: Boolean,
    onTag: ((String, String) -> Unit)?,
    kind: String,
    translatedColor: Color?,
) {
    if (compact) {
        TagRow(
            label = label,
            values = displayTags(values, translated),
            replace = replace,
            max = maxItems,
            onTag = onTag,
            kind = kind,
            maxLines = 1,
            translatedColor = translatedColor,
        )
        return
    }
    TagValueList(
        label = label,
        values = values,
        translated = translated,
        replace = replace,
        maxItems = maxItems,
        expandable = false,
        onTag = onTag?.let { callback -> { value -> callback(kind, value) } },
        translatedColor = translatedColor,
    )
}

@Composable
private fun TagRow(
    label: String,
    values: List<DisplayTag>,
    replace: Boolean,
    max: Int,
    onTag: ((String, String) -> Unit)?,
    kind: String,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
    maxLines: Int = 1,
    valueColor: Color? = null,
    translatedColor: Color? = null,
) {
    if (values.isEmpty()) return
    val labelStyle = tagTextStyle(weight = FontWeight.SemiBold)
    val valueStyle = tagTextStyle()
    val translatedTextColor = translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant
    if (onTag == null) {
        val rowHeight = with(LocalDensity.current) { TagRowHeight.toDp() }
        val singleLine = maxLines == 1
        val shown = values.take(max)
        val translatedLine = compactTranslatedLine(shown, replace)
        Column(Modifier.fillMaxWidth().padding(top = topPadding)) {
            val joined = shown.joinToString("/") { it.label(replace) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = rowHeight),
                verticalAlignment = if (translatedLine != null) {
                    Alignment.Top
                } else if (singleLine) {
                    Alignment.CenterVertically
                } else {
                    Alignment.Top
                },
            ) {
                Text(
                    label,
                    Modifier.width(LabelColumnOuterWidth).padding(end = LabelValueGap),
                    style = labelStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    if (values.size > max) "$joined…" else joined,
                    Modifier.weight(1f),
                    style = valueStyle,
                    color = valueColor ?: MaterialTheme.colorScheme.onSurface,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (translatedLine != null) {
                Text(
                    translatedLine,
                    Modifier
                        .padding(start = LabelColumnOuterWidth, top = 1.dp)
                        .fillMaxWidth(),
                    style = valueStyle,
                    color = translatedTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        val rowHeight = with(LocalDensity.current) { TagRowHeight.toDp() }
        Column(Modifier.fillMaxWidth().padding(top = topPadding)) {
            values.take(max).forEachIndexed { index, value ->
                val translatedLine = compactTranslatedLine(listOf(value), replace)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = if (index == 0) 0.dp else TagVerticalGap)
                        .heightIn(min = rowHeight),
                    verticalAlignment = if (translatedLine != null) Alignment.Top else Alignment.CenterVertically,
                ) {
                    if (index == 0) {
                        Text(
                            label,
                            Modifier.width(LabelColumnOuterWidth).padding(end = LabelValueGap),
                            style = labelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    } else {
                        Spacer(Modifier.width(LabelColumnOuterWidth))
                    }
                    Box(Modifier.weight(1f)) {
                        Column {
                            Text(
                                value.label(replace),
                                Modifier
                                    .clickable { onTag(kind, value.original) }
                                    .padding(vertical = 2.dp),
                                style = valueStyle,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (translatedLine != null) {
                                Text(
                                    translatedLine,
                                    Modifier.padding(top = 1.dp),
                                    style = valueStyle,
                                    color = translatedTextColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            if (values.size > max) {
                Text(
                    "…",
                    Modifier.padding(start = LabelColumnOuterWidth, top = TagVerticalGap),
                    style = valueStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 折叠态标签行的译文文本：按 [displayTags] 配对后的 [DisplayTag] 取值，避免过滤/去重导致错位。 */
internal fun compactTranslatedLine(shown: List<DisplayTag>, replace: Boolean): String? {
    if (replace || shown.isEmpty()) return null
    val translations = shown.map { it.translation ?: return null }
    return translations.joinToString("/").takeIf { it.isNotEmpty() }
}
