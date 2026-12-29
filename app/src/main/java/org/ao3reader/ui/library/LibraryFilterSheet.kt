package org.ao3reader.ui.library

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.ao3reader.core.model.LibraryFilter
import org.ao3reader.core.model.LibraryOrigin
import org.ao3reader.core.model.ReadingStatus
import org.ao3reader.core.model.ReadingStatusOptions
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.WordCountRange
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.FilterTabs
import org.ao3reader.ui.common.RelationshipLabel
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Spacing
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.rememberScrollFlipController

enum class FilterMode { Fixed, Searchable, RangeInput }

enum class FilterField(val label: String, val mode: FilterMode) {
    Rating("Rating", FilterMode.Fixed),
    Warnings("Warnings", FilterMode.Fixed),
    Category("Category", FilterMode.Fixed),
    Fandom("Fandom", FilterMode.Searchable),
    Relationship(RelationshipLabel, FilterMode.Searchable),
    Character("Character", FilterMode.Searchable),
    AdditionalTags("Tags", FilterMode.Searchable),
    WordCount("字数", FilterMode.RangeInput),
    Language("Language", FilterMode.Fixed),
    ReadingStatus("阅读状态", FilterMode.Fixed),
    Serialization("连载状态", FilterMode.Fixed),
    OnlineStatus("在线状态", FilterMode.Fixed),
}

val EXCLUDE_FIELDS: List<FilterField> = FilterField.entries.filter {
    it != FilterField.WordCount &&
        it != FilterField.Language &&
        it != FilterField.ReadingStatus &&
        it != FilterField.Serialization &&
        it != FilterField.OnlineStatus
}

data class FilterCandidates(private val byField: Map<FilterField, List<String>>) {
    fun options(field: FilterField): List<String> = byField[field].orEmpty()
}

/** 从当前书库一次性抽取候选值，避免每帧重组都重新 flatMap + distinct + sorted。 */
fun buildFilterCandidates(works: List<Work>): FilterCandidates {
    fun clean(values: List<String>): List<String> = values
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()

    fun languageRank(value: String): Int {
        val lower = value.lowercase()
        return when {
            lower.contains("中文") || lower.contains("chinese") || lower.startsWith("zh") -> 0
            lower == "en" || lower.startsWith("english") -> 1
            else -> 2
        }
    }

    return FilterCandidates(
        mapOf(
            FilterField.Rating to clean(works.map { it.rating }),
            FilterField.Warnings to clean(works.flatMap { it.warnings }),
            FilterField.Category to clean(works.flatMap { it.category.split(',').map { part -> part.trim() } }),
            FilterField.Fandom to clean(works.flatMap { it.fandoms }),
            FilterField.Relationship to clean(works.flatMap { it.relationships }),
            FilterField.Character to clean(works.flatMap { it.characters }),
            FilterField.AdditionalTags to clean(works.flatMap { it.additionalTags }),
            FilterField.Language to works.map { it.language.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedWith(compareBy({ languageRank(it) }, { it })),
            FilterField.ReadingStatus to ReadingStatusOptions.map { it.label },
            FilterField.Serialization to listOf(
                WorkCompletion.IN_PROGRESS.label,
                WorkCompletion.COMPLETE.label,
            ),
            FilterField.OnlineStatus to LibraryOrigin.entries.map { it.label },
        ),
    )
}

fun LibraryFilter.selectedOf(field: FilterField, excluded: Boolean = false): Set<String> {
    if (excluded) {
        return when (field) {
            FilterField.Rating -> excludedRatings
            FilterField.Warnings -> excludedWarnings
            FilterField.Category -> excludedCategories
            FilterField.Fandom -> excludedFandoms
            FilterField.Relationship -> excludedRelationships
            FilterField.Character -> excludedCharacters
            FilterField.AdditionalTags -> excludedAdditionalTags
            FilterField.WordCount -> emptySet()
            FilterField.Language -> emptySet()
            FilterField.ReadingStatus -> emptySet()
            FilterField.Serialization -> emptySet()
            FilterField.OnlineStatus -> emptySet()
        }
    }
    return when (field) {
        FilterField.Rating -> ratings
        FilterField.Warnings -> warnings
        FilterField.Category -> categories
        FilterField.Fandom -> fandoms
        FilterField.Relationship -> relationships
        FilterField.Character -> characters
        FilterField.AdditionalTags -> additionalTags
        FilterField.WordCount -> if (wordCount.isBlank()) emptySet() else setOf(wordCount)
        FilterField.Language -> languages
        FilterField.ReadingStatus -> readingStatuses.map { it.label }.toSet()
        FilterField.Serialization -> completions.map { it.label }.toSet()
        FilterField.OnlineStatus -> origins.map { it.label }.toSet()
    }
}

fun LibraryFilter.withSelection(
    field: FilterField,
    values: Set<String>,
    excluded: Boolean = false,
): LibraryFilter {
    if (excluded) {
        return when (field) {
            FilterField.Rating -> copy(excludedRatings = values)
            FilterField.Warnings -> copy(excludedWarnings = values)
            FilterField.Category -> copy(excludedCategories = values)
            FilterField.Fandom -> copy(excludedFandoms = values)
            FilterField.Relationship -> copy(excludedRelationships = values)
            FilterField.Character -> copy(excludedCharacters = values)
            FilterField.AdditionalTags -> copy(excludedAdditionalTags = values)
            FilterField.WordCount -> this
            FilterField.Language -> this
            FilterField.ReadingStatus -> this
            FilterField.Serialization -> this
            FilterField.OnlineStatus -> this
        }
    }
    return when (field) {
        FilterField.Rating -> copy(ratings = values)
        FilterField.Warnings -> copy(warnings = values)
        FilterField.Category -> copy(categories = values)
        FilterField.Fandom -> copy(fandoms = values)
        FilterField.Relationship -> copy(relationships = values)
        FilterField.Character -> copy(characters = values)
        FilterField.AdditionalTags -> copy(additionalTags = values)
        FilterField.WordCount -> copy(wordCount = values.firstOrNull().orEmpty())
        FilterField.Language -> copy(languages = values)
        FilterField.ReadingStatus -> copy(
            readingStatuses = values.mapNotNull { label ->
                ReadingStatusOptions.firstOrNull { it.label == label }
            }.toSet(),
        )
        FilterField.Serialization -> copy(
            completions = values.mapNotNull { label ->
                WorkCompletion.entries.firstOrNull { it.label == label }
            }.toSet(),
        )
        FilterField.OnlineStatus -> copy(
            origins = values.mapNotNull { label ->
                LibraryOrigin.entries.firstOrNull { it.label == label }
            }.toSet(),
        )
    }
}

fun LibraryFilter.toggleValue(
    field: FilterField,
    value: String,
    excluded: Boolean = false,
): LibraryFilter {
    val current = selectedOf(field, excluded)
    val next = if (value in current) current - value else current + value
    return withSelection(field, next, excluded)
}

fun LibraryFilter.activeIncludeCount(candidates: FilterCandidates): Int =
    FilterField.entries.count { field ->
        if (field == FilterField.WordCount) {
            WordCountRange.parseInput(wordCount)?.let { !it.isAll } ?: false
        } else {
            val selected = selectedOf(field)
            val options = candidates.options(field)
            selected.isNotEmpty() && (options.isEmpty() || selected.size < options.size)
        }
    }

fun LibraryFilter.activeExcludeCount(): Int =
    EXCLUDE_FIELDS.count { selectedOf(it, excluded = true).isNotEmpty() }

fun LibraryFilter.effectiveActiveCount(candidates: FilterCandidates): Int =
    activeIncludeCount(candidates) + activeExcludeCount()

fun LibraryFilter.clearedConditions(): LibraryFilter =
    LibraryFilter(query = query, groupId = groupId)

@Composable
fun LibraryFilterSheet(
    candidates: FilterCandidates,
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    val scroll = rememberScrollState()
    var excludedTab by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<FilterField?>(null) }
    var wordCountInput by rememberSaveable { mutableStateOf(filter.wordCount) }

    fun finish() {
        if (WordCountRange.parseInput(wordCountInput) == null) wordCountInput = filter.wordCount
        onDismiss()
    }

    val accent = wine
    val fields = if (excludedTab) EXCLUDE_FIELDS else FilterField.entries
    val anySelected = FilterField.entries.any { filter.selectedOf(it).isNotEmpty() } ||
        EXCLUDE_FIELDS.any { filter.selectedOf(it, excluded = true).isNotEmpty() } ||
        wordCountInput.isNotBlank()
    val fieldSelected = expanded?.let { field ->
        if (field == FilterField.WordCount) {
            wordCountInput.isNotBlank()
        } else {
            filter.selectedOf(field, excludedTab).isNotEmpty()
        }
    } == true
    val clearAll = expanded == null
    val clearEnabled = if (clearAll) anySelected else fieldSelected

    Dialog(
        onDismissRequest = { finish() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "筛选",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        color = wine,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TopTextAction(
                        label = "清空",
                        onClick = {
                            val field = expanded
                            if (field == null) {
                                onFilterChange(filter.clearedConditions())
                                wordCountInput = ""
                            } else {
                                onFilterChange(filter.withSelection(field, emptySet(), excludedTab))
                                if (field == FilterField.WordCount) wordCountInput = ""
                            }
                        },
                        enabled = clearEnabled,
                        innerInset = 6.dp,
                    )
                    TopTextAction(
                        label = "完成",
                        onClick = { finish() },
                        trailing = true,
                    )
                }

                HorizontalDivider(color = line)
                FilterTabs(
                    excludeTab = excludedTab,
                    includeLabel = "包含",
                    excludeLabel = "排除",
                    onSelect = { excluded ->
                        if (excludedTab != excluded) {
                            if (WordCountRange.parseInput(wordCountInput) == null) {
                                wordCountInput = filter.wordCount
                            }
                            excludedTab = excluded
                            expanded = null
                        }
                    },
                )

                val flip = rememberScrollFlipController(scroll, signature = excludedTab)
                EinkFlipFrame(flip, Modifier.weight(1f)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(horizontal = Inset.Page),
                ) {
                    fields.forEachIndexed { index, field ->
                        val options = candidates.options(field)
                        if (options.isEmpty() && field != FilterField.WordCount) return@forEachIndexed
                        FieldRow(
                            field = field,
                            options = options,
                            selected = filter.selectedOf(field, excludedTab),
                            wordCountInput = wordCountInput,
                            onWordCountInput = { input ->
                                wordCountInput = input
                                WordCountRange.parseInput(input)?.let {
                                    onFilterChange(filter.copy(wordCount = if (it.isAll) "" else input))
                                }
                            },
                            accent = accent,
                            expanded = expanded == field,
                            onToggleExpand = {
                                expanded = if (expanded == field) {
                                    if (field == FilterField.WordCount &&
                                        WordCountRange.parseInput(wordCountInput) == null
                                    ) {
                                        wordCountInput = filter.wordCount
                                    }
                                    null
                                } else {
                                    field
                                }
                            },
                            onToggleValue = { onFilterChange(filter.toggleValue(field, it, excludedTab)) },
                        )
                        if (index < fields.lastIndex) {
                            HorizontalDivider(color = line)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
                }
            }
        }
    }
}

@Composable
private fun FieldRow(
    field: FilterField,
    options: List<String>,
    selected: Set<String>,
    wordCountInput: String,
    onWordCountInput: (String) -> Unit,
    accent: Color,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleValue: (String) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val picked = if (field == FilterField.WordCount) {
        WordCountRange.parseInput(wordCountInput)?.label?.let { listOf(it) }.orEmpty()
    } else {
        selected.sorted()
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable(onClick = onToggleExpand)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                field.label,
                Modifier.widthIn(min = 78.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Box(Modifier.weight(1f).padding(start = 10.dp)) {
                if (picked.isNotEmpty()) {
                    Text(
                        picked.joinToString(" / "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                if (expanded) "▴" else "▾",
                Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                color = muted,
                maxLines = 1,
            )
        }

        if (expanded) {
            when (field.mode) {
                FilterMode.Fixed -> Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    options.forEach { value ->
                        OptionRow(value, value in selected, accent) { onToggleValue(value) }
                    }
                }

                FilterMode.Searchable -> SearchableField(
                    options = options,
                    selected = selected,
                    accent = accent,
                    onToggleValue = onToggleValue,
                )

                FilterMode.RangeInput -> WordCountField(
                    value = wordCountInput,
                    accent = accent,
                    onValueChange = onWordCountInput,
                )
            }
        }
    }
}

@Composable
private fun WordCountField(
    value: String,
    accent: Color,
    onValueChange: (String) -> Unit,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val invalid = value.isNotBlank() && WordCountRange.parseInput(value) == null
    val ruleColor = if (invalid) MaterialTheme.colorScheme.error else line

    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(if (invalid) MaterialTheme.colorScheme.error else accent),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                "1000-5000",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = muted.copy(alpha = 0.6f),
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        HorizontalDivider(Modifier.padding(top = 2.dp), color = ruleColor)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchableField(
    options: List<String>,
    selected: Set<String>,
    accent: Color,
    onToggleValue: (String) -> Unit,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val listScroll = rememberScrollState()

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    val keyword = query.trim()
    LaunchedEffect(keyword) { listScroll.scrollTo(0) }
    val matched = remember(keyword, options) {
        if (keyword.isEmpty()) {
            options
        } else {
            val prefix = options.filter { it.startsWith(keyword, ignoreCase = true) }
            val contains = options.filter { !it.startsWith(keyword, ignoreCase = true) && it.contains(keyword, ignoreCase = true) }
            prefix + contains
        }
    }
    val ordered = remember(matched, selected) {
        val pinned = matched.filter { it in selected }
        val rest = matched.filterNot { it in selected }
        pinned + rest
    }
    val showAll = keyword.isNotEmpty() || options.size <= 8
    val visible = if (showAll) ordered.take(MAX_FILTER_OPTIONS) else emptyList()

    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        if (selected.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selected.sorted().forEach { value ->
                    Row(
                        Modifier
                            .heightIn(min = 22.dp)
                            .border(Spacing.Hair, line, RoundedCornerShape(3.dp))
                            .padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            value,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Box(
                            Modifier
                                .size(22.dp)
                                .clickable { onToggleValue(value) },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppGlyph(AppGlyphKind.Close, size = 10.dp, tint = accent)
                        }
                    }
                }
            }
        }

        Box(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(accent),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                "搜索标签",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = muted.copy(alpha = 0.6f),
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        HorizontalDivider(Modifier.padding(top = 2.dp), color = line)

        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                // 将 heightIn 放在 verticalScroll 外层，让滚动区域获得有限高度。
                .heightIn(max = OptionListMaxHeight)
                .verticalScroll(listScroll),
        ) {
            visible.forEach { value ->
                OptionRow(value, value in selected, accent) { onToggleValue(value) }
            }
        }
    }
}

@Composable
private fun OptionRow(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            AppGlyph(AppGlyphKind.Check, size = 13.dp, tint = accent)
        }
    }
}

private const val MAX_FILTER_OPTIONS = 30

/** 候选区的高度上限：36dp 行高 × 6 = 216dp，余下的 24dp 让第 7 行露出约三分之二。 */
private val OptionListMaxHeight = 240.dp
