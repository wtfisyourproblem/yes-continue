package org.ao3reader.ui.online

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.ReadingStatus
import org.ao3reader.core.model.ReadingStatusOptions
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchOption
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.SortColumn
import org.ao3reader.core.model.SortDirection
import org.ao3reader.core.model.excludeConditionCount
import org.ao3reader.core.model.includeConditionCount
import org.ao3reader.ui.common.ChoiceRow
import org.ao3reader.ui.common.FilterTabs
import org.ao3reader.ui.common.SheetShell
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.compactTextStyle

private val PINNED_LANGUAGES = listOf("en", "zh")

internal fun List<SearchOption>.prioritizeLanguages(): List<SearchOption> {
    val pinned = PINNED_LANGUAGES.mapNotNull { value -> firstOrNull { it.value == value } }
    return pinned + filterNot { it.value in PINNED_LANGUAGES }
}

/** 多选模式下由外部托管的取值。 */
class MultiSelect(
    val values: Set<String>,
    val onChange: (Set<String>) -> Unit,
)

internal enum class ConditionField {
    WorkInfo,
    ReadingStatus,
    Rating,
    Warnings,
    Categories,
    Fandoms,
    Characters,
    Relationships,
    AdditionalTags,
    Sort,
}

enum class WorkInfoItem {
    Title,
    Creator,
    Date,
    Completion,
    Crossover,
    SingleChapter,
    WordCount,
    Language,
    WorkCode,
}

/** workInfoItems 为 null 时显示全部作品信息。 */
@Composable
fun SearchConditionSheet(
    editor: QueryEditor,
    catalog: SearchCatalog,
    query: SearchQuery,
    onDismiss: () -> Unit,
    title: String = "搜索条件",
    showSort: Boolean = true,
    showLanguage: Boolean = true,
    showWorkCode: Boolean = false,
    workCode: String = "",
    onWorkCodeChange: ((String) -> Unit)? = null,
    name: String? = null,
    onNameChange: ((String) -> Unit)? = null,
    pinned: Boolean? = null,
    onPinnedChange: ((Boolean) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** 只在「包含 / 偏好」页签底部渲染的内容（推荐侧：画像开关、迁移明细）。 */
    includeOnlyTrailing: (@Composable () -> Unit)? = null,
    workInfoItems: Set<WorkInfoItem>? = null,
    showSortDirection: Boolean = true,
    defaultSort: SortColumn = SortColumn.BEST_MATCH,
    sortLabel: String = "排序",
    sortFieldLabel: String = "排序字段",
    sortHelper: String? = null,
    sortLabels: Map<SortColumn, String> = emptyMap(),
    excludeSorts: Set<SortColumn> = emptySet(),
    includeTabLabel: String = "包含",
    excludeTabLabel: String = "排除",
    sectioned: Boolean = false,
    excludeLanguages: Set<String>? = null,
    onExcludeLanguagesChange: ((Set<String>) -> Unit)? = null,
    multiRating: MultiSelect? = null,
    multiWarnings: MultiSelect? = null,
    multiCategories: MultiSelect? = null,
    multiLanguage: MultiSelect? = null,
    readingStatuses: Set<ReadingStatus> = emptySet(),
    onReadingStatusesChange: ((Set<ReadingStatus>) -> Unit)? = null,
) {
    val wine = MaterialTheme.colorScheme.primary
    var excludeTab by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<ConditionField?>(null) }
    val accent = wine

    fun toggle(field: ConditionField) {
        expanded = if (expanded == field) null else field
    }

    val canReset = if (excludeTab) {
        query.excludeConditionCount() > 0 || (excludeLanguages?.isNotEmpty() == true)
    } else {
        query.includeConditionCount(defaultSort) > 0 ||
            (showWorkCode && workCode.isNotBlank()) ||
            (onReadingStatusesChange != null && readingStatuses.isNotEmpty())
    }

    SheetShell(
        title = title,
        onDismiss = onDismiss,
        imePadding = true,
        actions = {
            if (canReset) {
                TopTextAction(
                    "重置",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    innerInset = 6.dp,
                    onClick = {
                        if (excludeTab) {
                            editor.update {
                                it.copy(
                                    excludedRatings = emptySet(),
                                    excludedWarnings = emptySet(),
                                    excludedCategories = emptySet(),
                                    excludedFandoms = "",
                                    excludedCharacters = "",
                                    excludedRelationships = "",
                                    excludedAdditionalTags = "",
                                )
                            }
                            onExcludeLanguagesChange?.invoke(emptySet())
                        } else {
                            editor.update {
                                it.copy(
                                    title = "",
                                    creator = "",
                                    date = "",
                                    completion = CompletionFilter.ALL,
                                    crossovers = CrossoverFilter.INCLUDE,
                                    singleChapter = false,
                                    wordCount = "",
                                    language = "",
                                    fandoms = "",
                                    rating = "",
                                    warnings = emptySet(),
                                    categories = emptySet(),
                                    characters = "",
                                    relationships = "",
                                    additionalTags = "",
                                    sort = defaultSort,
                                    direction = SortDirection.DESCENDING,
                                )
                            }
                            onWorkCodeChange?.invoke("")
                            onReadingStatusesChange?.invoke(emptySet())
                        }
                        expanded = null
                    },
                )
            }
        },
        subHeader = {
            FilterTabs(excludeTab, includeTabLabel, excludeTabLabel) { selected ->
                excludeTab = selected
                expanded = null
            }
        },
    ) {
        if (onNameChange != null) {
            CompactTextFieldRow(
                label = "名称",
                value = name.orEmpty(),
                placeholder = "",
                onValueChange = onNameChange,
            )
        }
        val pinNow = pinned
        val pinToggle = onPinnedChange
        if (pinNow != null && pinToggle != null) {
            CompactToggleRow(
                label = "置顶",
                checked = pinNow,
                accent = wine,
                onToggle = { pinToggle(!pinNow) },
            )
        }
        if (excludeTab) {
            ExcludeConditions(
                editor = editor,
                catalog = catalog,
                query = query,
                expanded = expanded,
                onExpand = ::toggle,
                accent = wine,
                sectioned = sectioned,
                excludeLanguages = excludeLanguages,
                onExcludeLanguagesChange = onExcludeLanguagesChange,
            )
        } else {
            IncludeConditions(
                editor = editor,
                catalog = catalog,
                query = query,
                expanded = expanded,
                onExpand = ::toggle,
                accent = accent,
                showSort = showSort,
                showLanguage = showLanguage,
                showWorkCode = showWorkCode,
                workCode = workCode,
                onWorkCodeChange = onWorkCodeChange,
                workInfoItems = workInfoItems,
                showSortDirection = showSortDirection,
                defaultSort = defaultSort,
                sortLabel = sortLabel,
                sortFieldLabel = sortFieldLabel,
                sortHelper = sortHelper,
                sortLabels = sortLabels,
                excludeSorts = excludeSorts,
                sectioned = sectioned,
                multiRating = multiRating,
                multiWarnings = multiWarnings,
                multiCategories = multiCategories,
                multiLanguage = multiLanguage,
                readingStatuses = readingStatuses,
                onReadingStatusesChange = onReadingStatusesChange,
            )
            includeOnlyTrailing?.invoke()
        }
        trailing?.invoke()
    }
}

@Composable
private fun IncludeConditions(
    editor: QueryEditor,
    catalog: SearchCatalog,
    query: SearchQuery,
    expanded: ConditionField?,
    onExpand: (ConditionField) -> Unit,
    accent: Color,
    showSort: Boolean = true,
    showLanguage: Boolean = true,
    showWorkCode: Boolean = false,
    workCode: String = "",
    onWorkCodeChange: ((String) -> Unit)? = null,
    workInfoItems: Set<WorkInfoItem>? = null,
    showSortDirection: Boolean = true,
    defaultSort: SortColumn = SortColumn.BEST_MATCH,
    sortLabel: String = "排序",
    sortFieldLabel: String = "排序字段",
    sortHelper: String? = null,
    sortLabels: Map<SortColumn, String> = emptyMap(),
    excludeSorts: Set<SortColumn> = emptySet(),
    sectioned: Boolean = false,
    multiRating: MultiSelect? = null,
    multiWarnings: MultiSelect? = null,
    multiCategories: MultiSelect? = null,
    multiLanguage: MultiSelect? = null,
    readingStatuses: Set<ReadingStatus> = emptySet(),
    onReadingStatusesChange: ((Set<ReadingStatus>) -> Unit)? = null,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    // null = 全要；非 null = 只显示列出来的子项。
    val shown = workInfoItems ?: WorkInfoItem.entries.toSet()
    val completionOptions = listOf(
        "全部" to CompletionFilter.ALL.name,
        "完结" to CompletionFilter.COMPLETE.name,
        "连载" to CompletionFilter.IN_PROGRESS.name,
    )
    val crossoverOptions = listOf(
        "全部" to CrossoverFilter.INCLUDE.name,
        "不含跨圈" to CrossoverFilter.EXCLUDE.name,
        "仅跨圈" to CrossoverFilter.ONLY.name,
    )

    val workInfoContent: @Composable () -> Unit = {
        Column {
            val codeChange = onWorkCodeChange
            if (showWorkCode && codeChange != null) {
                CompactTextFieldRow(
                    label = "作品编码",
                    value = workCode,
                    placeholder = "",
                    onValueChange = codeChange,
                )
            }
            if (WorkInfoItem.Title in shown) {
                CompactTextFieldRow("标题", query.title, "标题…") {
                    editor.update { q -> q.copy(title = it) }
                }
            }
            if (WorkInfoItem.Creator in shown) {
                CompactTextFieldRow("作者", query.creator, "作者…") {
                    editor.update { q -> q.copy(creator = it) }
                }
            }
            if (WorkInfoItem.Date in shown) {
                CompactTextFieldRow("更新日期", query.date, "< 7 days") {
                    editor.update { q -> q.copy(date = it) }
                }
            }
            if (WorkInfoItem.Completion in shown) {
                CompactSegmentedRow(
                    label = "完成",
                    options = completionOptions,
                    selected = query.completion.name,
                    accent = accent,
                    onSelect = { value ->
                        editor.update { it.copy(completion = CompletionFilter.valueOf(value)) }
                    },
                )
            }
            if (WorkInfoItem.Crossover in shown) {
                CompactSegmentedRow(
                    label = "跨圈",
                    options = crossoverOptions,
                    selected = query.crossovers.name,
                    accent = accent,
                    onSelect = { value ->
                        editor.update { it.copy(crossovers = CrossoverFilter.valueOf(value)) }
                    },
                )
            }
            if (WorkInfoItem.SingleChapter in shown) {
                CompactToggleRow(
                    label = "单章作品",
                    checked = query.singleChapter,
                    accent = accent,
                    onToggle = {
                        editor.update { it.copy(singleChapter = !it.singleChapter) }
                    },
                )
            }
            if (WorkInfoItem.WordCount in shown) {
                CompactTextFieldRow("字数", query.wordCount, "1000-5000") {
                    editor.update { q -> q.copy(wordCount = it) }
                }
            }
            if (showLanguage && WorkInfoItem.Language in shown) {
                val languageMulti = multiLanguage
                if (languageMulti != null) {
                    CompactMultiChoiceRow(
                        label = "语言",
                        selectedLabels = tagSummary(
                            languageMulti.values.mapNotNull { id ->
                                catalog.languages.firstOrNull { it.value == id }?.label
                            }.sorted(),
                        ),
                        options = catalog.languages.prioritizeLanguages().map { it.label to it.value },
                        selected = languageMulti.values,
                        accent = accent,
                        onToggle = { value -> languageMulti.onChange(languageMulti.values.toggled(value)) },
                        onClear = { languageMulti.onChange(emptySet()) },
                    )
                } else {
                    ChoiceRow(
                        label = "语言",
                        selectedLabel = catalog.languages.firstOrNull { it.value == query.language }?.label.orEmpty(),
                        placeholder = "任意",
                        options = listOf("任意" to "") +
                            catalog.languages.prioritizeLanguages().map { it.label to it.value },
                        selectedValue = query.language,
                        accent = accent,
                        onSelect = { value ->
                            editor.update { it.copy(language = value) }
                        },
                    )
                }
            }
        }
    }

    if (sectioned) {
        SectionHeader("作品信息", accent)
        workInfoContent()
    } else {
        val filled = workInfoCount(query, shown) + if (showWorkCode && workCode.isNotBlank()) 1 else 0
        CompactFieldRow(
            label = "作品信息",
            summary = if (filled > 0) "已填 $filled 项" else "全部",
            expanded = expanded == ConditionField.WorkInfo,
            accent = accent,
            active = filled > 0,
            onClick = { onExpand(ConditionField.WorkInfo) },
        )
        if (expanded == ConditionField.WorkInfo) workInfoContent()
    }
    HorizontalDivider(color = line)

    onReadingStatusesChange?.let { onReadingStatusChange ->
        CompactFieldRow(
            label = "阅读状态",
            summary = if (readingStatuses.isEmpty()) {
                "任意"
            } else {
                ReadingStatusOptions
                    .filter { it in readingStatuses }
                    .joinToString(" / ") { it.label }
            },
            expanded = expanded == ConditionField.ReadingStatus,
            accent = accent,
            active = readingStatuses.isNotEmpty(),
            onClick = { onExpand(ConditionField.ReadingStatus) },
        )
        if (expanded == ConditionField.ReadingStatus) {
            Column {
                ReadingStatusOptions.forEach { status ->
                    CompactOptionRow(
                        status.label,
                        selected = status in readingStatuses,
                        accent = accent,
                    ) {
                        onReadingStatusChange(
                            if (status in readingStatuses) readingStatuses - status else readingStatuses + status,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = line)
    }

        SectionHeader("标签", accent)

        val ratingMulti = multiRating
        if (ratingMulti != null) {
            CompactMultiChoiceRow(
                label = "Rating",
                selectedLabels = tagSummary(ratingMulti.values.sorted()),
                options = catalog.ratings.map { it.label to it.label },
                selected = ratingMulti.values,
                accent = accent,
                onToggle = { value ->
                    ratingMulti.onChange(if (value in ratingMulti.values) emptySet() else setOf(value))
                },
                onClear = { ratingMulti.onChange(emptySet()) },
            )
        } else {
            val ratingLabel = if (query.rating.isBlank()) {
                "任意"
            } else {
                catalog.ratings.firstOrNull { it.value == query.rating }?.label ?: query.rating
            }
            CompactFieldRow(
                label = "Rating",
                summary = ratingLabel,
                expanded = expanded == ConditionField.Rating,
                accent = accent,
                active = query.rating.isNotBlank(),
                onClick = { onExpand(ConditionField.Rating) },
            )
            if (expanded == ConditionField.Rating) {
                Column {
                    CompactOptionRow("任意", selected = query.rating.isBlank(), accent = accent) {
                        editor.update { it.copy(rating = "") }
                    }
                    catalog.ratings.forEach { option ->
                        CompactOptionRow(
                            option.label,
                            selected = query.rating == option.value,
                            accent = accent,
                        ) {
                            editor.update { it.copy(rating = option.value) }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = line)

        val warningsMulti = multiWarnings
        if (warningsMulti != null) {
            CompactMultiChoiceRow(
                label = "Warnings",
                selectedLabels = tagSummary(warningsMulti.values.sorted()),
                options = catalog.warnings.map { it.label to it.label },
                selected = warningsMulti.values,
                accent = accent,
                onToggle = { value -> warningsMulti.onChange(warningsMulti.values.toggled(value)) },
                onClear = { warningsMulti.onChange(emptySet()) },
            )
        } else {
            CompactFieldRow(
                label = "Warnings",
                summary = tagSummary(
                    query.warnings.mapNotNull { id -> catalog.warnings.firstOrNull { it.value == id }?.label }.sorted(),
                ),
                expanded = expanded == ConditionField.Warnings,
                accent = accent,
                active = query.warnings.isNotEmpty(),
                onClick = { onExpand(ConditionField.Warnings) },
            )
            if (expanded == ConditionField.Warnings) {
                Column {
                    catalog.warnings.forEach { option ->
                        CompactOptionRow(
                            option.label,
                            selected = option.value in query.warnings,
                            accent = accent,
                        ) {
                            editor.update {
                                it.copy(warnings = it.warnings.toggled(option.value))
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = line)

        val categoriesMulti = multiCategories
        if (categoriesMulti != null) {
            CompactMultiChoiceRow(
                label = "Categories",
                selectedLabels = tagSummary(categoriesMulti.values.sorted()),
                options = catalog.categories.map { it.label to it.label },
                selected = categoriesMulti.values,
                accent = accent,
                onToggle = { value -> categoriesMulti.onChange(categoriesMulti.values.toggled(value)) },
                onClear = { categoriesMulti.onChange(emptySet()) },
            )
        } else {
            CompactFieldRow(
                label = "Categories",
                summary = tagSummary(
                    query.categories
                        .mapNotNull { id -> catalog.categories.firstOrNull { it.value == id }?.label }
                        .sorted(),
                ),
                expanded = expanded == ConditionField.Categories,
                accent = accent,
                active = query.categories.isNotEmpty(),
                onClick = { onExpand(ConditionField.Categories) },
            )
            if (expanded == ConditionField.Categories) {
                Column {
                    catalog.categories.forEach { option ->
                        CompactOptionRow(
                            option.label,
                            selected = option.value in query.categories,
                            accent = accent,
                        ) {
                            editor.update {
                                it.copy(categories = it.categories.toggled(option.value))
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = line)

        TagConditionRow(
            label = "Fandoms",
            raw = query.fandoms,
            field = ConditionField.Fandoms,
            expanded = expanded,
            onExpand = onExpand,
            accent = accent,
            suggest = { term -> editor.suggest("fandom", term) },
            onChange = { value -> editor.update { it.copy(fandoms = value) } },
        )
        HorizontalDivider(color = line)

        TagConditionRow(
            label = "Characters",
            raw = query.characters,
            field = ConditionField.Characters,
            expanded = expanded,
            onExpand = onExpand,
            accent = accent,
            suggest = { term -> editor.suggest("character", term) },
            onChange = { value -> editor.update { it.copy(characters = value) } },
        )
        HorizontalDivider(color = line)

        TagConditionRow(
            label = "Relationships",
            raw = query.relationships,
            field = ConditionField.Relationships,
            expanded = expanded,
            onExpand = onExpand,
            accent = accent,
            suggest = { term -> editor.suggest("relationship", term) },
            onChange = { value -> editor.update { it.copy(relationships = value) } },
        )
        HorizontalDivider(color = line)

        TagConditionRow(
            label = "Tags",
            raw = query.additionalTags,
            field = ConditionField.AdditionalTags,
            expanded = expanded,
            onExpand = onExpand,
            accent = accent,
            suggest = { term -> editor.suggest("freeform", term) },
            onChange = { value -> editor.update { it.copy(additionalTags = value) } },
        )
        HorizontalDivider(color = line)

    if (showSort) {
        fun sortText(column: SortColumn): String = sortLabels[column] ?: column.label
        val sortActive = query.sort != defaultSort ||
            (showSortDirection && query.direction != SortDirection.DESCENDING)
        val sortSummary = if (query.sort == SortColumn.BEST_MATCH) {
            sortText(query.sort)
        } else {
            "${sortText(query.sort)} ${if (query.direction == SortDirection.ASCENDING) "↑" else "↓"}"
        }
        CompactFieldRow(
            label = sortLabel,
            summary = sortSummary,
            expanded = expanded == ConditionField.Sort,
            accent = accent,
            active = sortActive,
            onClick = { onExpand(ConditionField.Sort) },
        )
        if (expanded == ConditionField.Sort) {
            ChoiceRow(
                label = sortFieldLabel,
                selectedLabel = sortText(query.sort),
                placeholder = sortText(SortColumn.DATE_UPDATED),
                options = SortColumn.entries
                    .filterNot { it in excludeSorts }
                    .map { sortText(it) to it.name },
                selectedValue = query.sort.name,
                accent = accent,
                onSelect = { value ->
                    editor.update { it.copy(sort = SortColumn.valueOf(value)) }
                },
            )
            if (showSortDirection) {
                ChoiceRow(
                    label = "排序方向",
                    selectedLabel = query.direction.label,
                    placeholder = "降序",
                    options = SortDirection.entries.map { it.label to it.name },
                    selectedValue = query.direction.name,
                    accent = accent,
                    onSelect = { value ->
                        editor.update { it.copy(direction = SortDirection.valueOf(value)) }
                    },
                )
            }
            sortHelper?.let { hint ->
                Text(
                    hint,
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
                    style = compactTextStyle(12.sp, FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ExcludeConditions(
    editor: QueryEditor,
    catalog: SearchCatalog,
    query: SearchQuery,
    expanded: ConditionField?,
    onExpand: (ConditionField) -> Unit,
    accent: Color,
    sectioned: Boolean = false,
    excludeLanguages: Set<String>? = null,
    onExcludeLanguagesChange: ((Set<String>) -> Unit)? = null,
) {
    val line = MaterialTheme.colorScheme.outlineVariant

    val languageChange = onExcludeLanguagesChange
    if (sectioned && excludeLanguages != null && languageChange != null) {
        SectionHeader("作品信息", accent)
        CompactMultiChoiceRow(
            label = "语言",
            selectedLabels = tagSummary(
                excludeLanguages.mapNotNull { id ->
                    catalog.languages.firstOrNull { it.value == id }?.label
                }.sorted(),
            ),
            options = catalog.languages.prioritizeLanguages().map { it.label to it.value },
            selected = excludeLanguages,
            accent = accent,
            onToggle = { value -> languageChange(excludeLanguages.toggled(value)) },
            onClear = { languageChange(emptySet()) },
        )
        HorizontalDivider(color = line)
    }

    if (sectioned) SectionHeader("标签", accent)

    CompactFieldRow(
        label = "Ratings",
        summary = tagSummary(query.excludedRatings.toList().sorted()),
        expanded = expanded == ConditionField.Rating,
        accent = accent,
        active = query.excludedRatings.isNotEmpty(),
        onClick = { onExpand(ConditionField.Rating) },
    )
    if (expanded == ConditionField.Rating) {
        Column {
            catalog.ratings.forEach { option ->
                CompactOptionRow(
                    option.label,
                    selected = option.label in query.excludedRatings,
                    accent = accent,
                ) {
                    editor.update {
                        it.copy(excludedRatings = it.excludedRatings.toggled(option.label))
                    }
                }
            }
        }
    }
    HorizontalDivider(color = line)

    CompactFieldRow(
        label = "Warnings",
        summary = tagSummary(query.excludedWarnings.toList().sorted()),
        expanded = expanded == ConditionField.Warnings,
        accent = accent,
        active = query.excludedWarnings.isNotEmpty(),
        onClick = { onExpand(ConditionField.Warnings) },
    )
    if (expanded == ConditionField.Warnings) {
        Column {
            catalog.warnings.forEach { option ->
                CompactOptionRow(
                    option.label,
                    selected = option.label in query.excludedWarnings,
                    accent = accent,
                ) {
                    editor.update {
                        it.copy(excludedWarnings = it.excludedWarnings.toggled(option.label))
                    }
                }
            }
        }
    }
    HorizontalDivider(color = line)

    CompactFieldRow(
        label = "Categories",
        summary = tagSummary(query.excludedCategories.toList().sorted()),
        expanded = expanded == ConditionField.Categories,
        accent = accent,
        active = query.excludedCategories.isNotEmpty(),
        onClick = { onExpand(ConditionField.Categories) },
    )
    if (expanded == ConditionField.Categories) {
        Column {
            catalog.categories.forEach { option ->
                CompactOptionRow(
                    option.label,
                    selected = option.label in query.excludedCategories,
                    accent = accent,
                ) {
                    editor.update {
                        it.copy(excludedCategories = it.excludedCategories.toggled(option.label))
                    }
                }
            }
        }
    }
    HorizontalDivider(color = line)

    TagConditionRow(
        label = "Fandoms",
        raw = query.excludedFandoms,
        field = ConditionField.Fandoms,
        expanded = expanded,
        onExpand = onExpand,
        accent = accent,
        suggest = { term -> editor.suggest("fandom", term) },
        onChange = { value -> editor.update { it.copy(excludedFandoms = value) } },
    )
    HorizontalDivider(color = line)

    TagConditionRow(
        label = "Characters",
        raw = query.excludedCharacters,
        field = ConditionField.Characters,
        expanded = expanded,
        onExpand = onExpand,
        accent = accent,
        suggest = { term -> editor.suggest("character", term) },
        onChange = { value -> editor.update { it.copy(excludedCharacters = value) } },
    )
    HorizontalDivider(color = line)

    TagConditionRow(
        label = "Relationships",
        raw = query.excludedRelationships,
        field = ConditionField.Relationships,
        expanded = expanded,
        onExpand = onExpand,
        accent = accent,
        suggest = { term -> editor.suggest("relationship", term) },
        onChange = { value -> editor.update { it.copy(excludedRelationships = value) } },
    )
    HorizontalDivider(color = line)

    TagConditionRow(
        label = "Tags",
        raw = query.excludedAdditionalTags,
        field = ConditionField.AdditionalTags,
        expanded = expanded,
        onExpand = onExpand,
        accent = accent,
        suggest = { term -> editor.suggest("freeform", term) },
        onChange = { value -> editor.update { it.copy(excludedAdditionalTags = value) } },
    )
}

@Composable
internal fun TagConditionRow(
    label: String,
    raw: String,
    field: ConditionField,
    expanded: ConditionField?,
    onExpand: (ConditionField) -> Unit,
    accent: Color,
    suggest: suspend (String) -> org.ao3reader.core.data.online.TagSuggestionResult,
    onChange: (String) -> Unit,
) {
    val selected = splitTags(raw)
    CompactTagPickerRow(
        label = label,
        values = selected,
        expanded = expanded == field,
        accent = accent,
        onExpand = { onExpand(field) },
        suggest = suggest,
        onAdd = { name ->
            if (selected.none { it.equals(name, ignoreCase = true) }) {
                onChange(joinTags(selected + name))
            }
        },
        onRemove = { name ->
            onChange(joinTags(selected.filterNot { it.equals(name, ignoreCase = true) }))
        },
    )
}

@Composable
private fun SectionHeader(text: String, accent: Color) {
    Text(
        text,
        Modifier.padding(top = 8.dp, bottom = 2.dp),
        style = compactTextStyle(14.sp, FontWeight.SemiBold),
        color = accent,
    )
}

internal fun splitTags(raw: String): List<String> =
    raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

internal fun joinTags(values: List<String>): String =
    values.distinctBy { it.lowercase() }.joinToString(",")

private fun workInfoCount(query: SearchQuery, shown: Set<WorkInfoItem>): Int = listOf(
    WorkInfoItem.Title in shown && query.title.isNotBlank(),
    WorkInfoItem.Creator in shown && query.creator.isNotBlank(),
    WorkInfoItem.Date in shown && query.date.isNotBlank(),
    WorkInfoItem.Completion in shown && query.completion != CompletionFilter.ALL,
    WorkInfoItem.Crossover in shown && query.crossovers != CrossoverFilter.INCLUDE,
    WorkInfoItem.SingleChapter in shown && query.singleChapter,
    WorkInfoItem.WordCount in shown && query.wordCount.isNotBlank(),
    WorkInfoItem.Language in shown && query.language.isNotBlank(),
).count { it }
