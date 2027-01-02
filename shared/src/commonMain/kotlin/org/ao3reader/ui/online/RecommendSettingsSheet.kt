package org.ao3reader.ui.online

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ao3reader.platform.randomUuidString
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.InterestGroup
import org.ao3reader.core.model.InterestConflict
import org.ao3reader.core.model.RecommendLanguage
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendWorkInfo
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.WordCountRange
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.NoticeDialog
import org.ao3reader.ui.common.SheetShell
import org.ao3reader.ui.common.Sizes
import org.ao3reader.ui.common.Spacing
import org.ao3reader.ui.common.SwipeIconAction
import org.ao3reader.ui.common.SwipeRevealRow
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.compactTextStyle

/** 推荐设置：严格作品限制 + 兴趣组 + 画像开关。 */
@Composable
fun RecommendSettingsSheet(
    vm: OnlineViewModel,
    catalog: SearchCatalog,
    preferences: RecommendPreferences,
    profileEnabled: Boolean,
    onDismiss: () -> Unit,
) {
    var state by rememberSaveable(stateSaver = RecommendSheetStateSaver) {
        mutableStateOf(
            RecommendSheetState(
                draft = preferences.copy(profileEnabled = profileEnabled).normalized(),
            ),
        )
    }
    val reset by vm.profileReset.collectAsStateWithLifecycle()
    val draft = state.draft
    val editing = state.editingGroupId?.let { id -> draft.groups.firstOrNull { it.id == id } }
    val wine = MaterialTheme.colorScheme.primary
    var wordCountInput by rememberSaveable { mutableStateOf(draft.workInfo.wordCount.queryValue) }
    val parsedWordCount = WordCountRange.parseInput(wordCountInput)
    val wordCountError = if (parsedWordCount == null) "请输入 1000-5000、>1000 或 <5000" else null
    var pendingDeleteGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteGroup = draft.groups.firstOrNull { it.id == pendingDeleteGroupId }
    var showAnchorMissingHint by rememberSaveable { mutableStateOf(false) }

    fun editDraft(transform: (RecommendPreferences) -> RecommendPreferences) {
        state = state.copy(draft = transform(state.draft))
    }

    fun closeEditor() {
        state = state.copy(editingGroupId = null, editingIsNew = false, editingBackup = null)
    }

    fun startEditing(group: InterestGroup, isNew: Boolean) {
        state = state.copy(
            editingGroupId = group.id,
            editingIsNew = isNew,
            editingBackup = if (isNew) null else group,
        )
    }

    fun addGroup() {
        val current = state.draft
        if (current.groups.size >= RecommendPreferences.MAX_GROUPS) return
        val group = InterestGroup(
            id = "g-" + randomUuidString().take(8),
            name = "",
        )
        state = state.copy(draft = current.copy(groups = current.groups + group))
        startEditing(group, isNew = true)
    }

    fun cancelEditing() {
        val id = state.editingGroupId ?: return
        val current = state.draft
        val groups = if (state.editingIsNew) {
            current.groups.filterNot { it.id == id }
        } else {
            val backup = state.editingBackup
            if (backup == null) {
                current.groups
            } else {
                current.groups.map { if (it.id == id) backup else it }
            }
        }
        state = RecommendSheetState(draft = current.copy(groups = groups))
    }

    fun saveEditing() {
        val group = editing ?: return
        if (group.conflicts().isNotEmpty()) return
        if (!group.hasQueryAnchor) {
            showAnchorMissingHint = true
            return
        }
        val current = state.draft
        state = RecommendSheetState(
            draft = current.copy(
                groups = current.groups.map { if (it.id == group.id) group.normalized() else it },
            ),
        )
    }

    fun complete() {
        if (wordCountError != null) return
        vm.applyRecommendPreferences(state.draft, state.draft.profileEnabled)
        onDismiss()
    }

    val suggestTag: suspend (String, String) -> TagSuggestionResult = remember(vm) {
        { type, term -> vm.suggestions(type, term) }
    }

    SheetShell(
        title = if (editing != null) "编辑个人偏好" else "推荐设置",
        onDismiss = { if (editing != null) saveEditing() else complete() },
        completeLabel = if (editing != null) "保存" else "完成",
        completeEnabled = if (editing != null) editing.conflicts().isEmpty() else wordCountError == null,
        onBack = { if (editing != null) cancelEditing() else complete() },
        actions = {
            if (editing != null) {
                TopTextAction(
                    label = "取消",
                    onClick = { cancelEditing() },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    innerInset = 6.dp,
                )
            }
        },
    ) {
        if (editing != null) {
            GroupEditor(
                group = editing,
                isNew = state.editingIsNew,
                suggest = suggestTag,
                onGroupChange = { updated ->
                    editDraft { prefs ->
                        prefs.copy(groups = prefs.groups.map { if (it.id == updated.id) updated else it })
                    }
                },
                onDelete = {
                    editDraft { prefs -> prefs.copy(groups = prefs.groups.filterNot { it.id == editing.id }) }
                    closeEditor()
                },
            )
        } else {
            SectionHeader("作品限制")
            WorkLimitSection(
                info = draft.workInfo,
                catalog = catalog,
                wordCountInput = wordCountInput,
                onWordCountInput = { input ->
                    wordCountInput = input
                    WordCountRange.parseInput(input)?.let { range ->
                        editDraft { prefs -> prefs.copy(workInfo = prefs.workInfo.copy(wordCount = range)) }
                    }
                },
                onChange = { info -> editDraft { it.copy(workInfo = info) } },
            )

            SectionDivider()
            SectionHeader("个人偏好", trailing = "${draft.groups.size}/${RecommendPreferences.MAX_GROUPS}")
            draft.groups.forEachIndexed { index, group ->
                if (index > 0) RowDivider()
                SwipeRevealRow(
                    enabled = true,
                    actionWidth = 64.dp,
                    actionsArrangement = Arrangement.Center,
                    actions = {
                        SwipeIconAction(
                            AppGlyphKind.Trash,
                            "删除个人偏好",
                            onClick = { pendingDeleteGroupId = group.id },
                        )
                    },
                ) { dragModifier ->
                    GroupRow(
                        group = group,
                        accent = wine,
                        modifier = dragModifier,
                        onToggleEnabled = {
                            editDraft { prefs ->
                                prefs.copy(
                                    groups = prefs.groups.map {
                                        if (it.id == group.id) it.copy(enabled = !it.enabled) else it
                                    },
                                )
                            }
                        },
                        onEdit = { startEditing(group, isNew = false) },
                    )
                }
            }
            if (draft.groups.isNotEmpty()) RowDivider()
            AddGroupRow(
                enabled = draft.groups.size < RecommendPreferences.MAX_GROUPS,
                onClick = { addGroup() },
            )

            SectionDivider()
            SectionHeader("推荐方式")
            CompactToggleRow(
                label = "根据我的历史阅读文章、kudos、搜索记录等用户画像推荐",
                checked = draft.profileEnabled,
                accent = wine,
                fillLabel = true,
                modifier = Modifier.padding(vertical = Spacing.Md),
                onToggle = { editDraft { it.copy(profileEnabled = !it.profileEnabled) } },
            )
            RowDivider()
            Row(
                Modifier.padding(vertical = Spacing.Md).fillMaxWidth().heightIn(min = Sizes.TouchTarget)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = vm::requestProfileReset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("历史画像", Modifier.weight(1f), style = compactTextStyle(14.sp, FontWeight.SemiBold))
                Text("清理", style = compactTextStyle(14.sp), color = wine)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    when (reset) {
        ProfileResetState.Confirm, ProfileResetState.Clearing -> AppConfirmDialog(
            title = "清理历史画像？",
            message = "清除本机用于推荐的搜索记录、已展示作品记录和推荐缓存。以前的阅读、入库和点赞等行为不再影响推荐。\n\n" +
                "书库、阅读进度、笔记、书签、个人偏好和作品限制都会保留。\n\n确认后立即生效，无法撤销。",
            confirmLabel = "确认清理",
            confirmEnabled = reset == ProfileResetState.Confirm,
            onConfirm = vm::clearRecommendProfile,
            onDismiss = vm::dismissProfileReset,
        )
        ProfileResetState.Failed -> NoticeDialog(
            title = "清理失败",
            message = "历史画像未清理，请稍后重试。",
            onDismiss = vm::dismissProfileReset,
        )
        ProfileResetState.Idle -> Unit
    }

    if (pendingDeleteGroup != null) {
        AppConfirmDialog(
            title = "删除个人偏好",
            message = "「${pendingDeleteGroup.displayName}」会从推荐设置里移除。",
            confirmLabel = "删除",
            onConfirm = {
                editDraft { prefs ->
                    prefs.copy(groups = prefs.groups.filterNot { it.id == pendingDeleteGroup.id })
                }
                pendingDeleteGroupId = null
            },
            onDismiss = { pendingDeleteGroupId = null },
        )
    }

    if (showAnchorMissingHint) {
        NoticeDialog(
            title = "无法保存",
            message = "请至少选择一个 Fandom、Relationship、Character 或 Tag",
            onDismiss = { showAnchorMissingHint = false },
        )
    }
}

private val CompletionOptions = listOf(
    "全部" to CompletionFilter.ALL.name,
    "完结" to CompletionFilter.COMPLETE.name,
    "连载" to CompletionFilter.IN_PROGRESS.name,
)

private val CrossoverOptions = listOf(
    "全部" to CrossoverFilter.INCLUDE.name,
    "不含跨圈" to CrossoverFilter.EXCLUDE.name,
    "仅跨圈" to CrossoverFilter.ONLY.name,
)

/** 作品限制里可展开的四个多选字段。 */
private enum class WorkLimitField { Language, Rating, Warnings, Categories }

@Composable
private fun WorkLimitSection(
    info: RecommendWorkInfo,
    catalog: SearchCatalog,
    wordCountInput: String,
    onWordCountInput: (String) -> Unit,
    onChange: (RecommendWorkInfo) -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    var opened by remember { mutableStateOf<WorkLimitField?>(null) }

    CompactSegmentedRow(
        label = "完成状态",
        options = CompletionOptions,
        selected = info.completion.name,
        accent = wine,
        onSelect = { value ->
            onChange(
                info.copy(
                    completion = CompletionFilter.entries.firstOrNull { it.name == value }
                        ?: CompletionFilter.ALL,
                ),
            )
        },
    )
    RowDivider()
    CompactSegmentedRow(
        label = "跨圈作品",
        options = CrossoverOptions,
        selected = info.crossover.name,
        accent = wine,
        onSelect = { value ->
            onChange(
                info.copy(
                    crossover = CrossoverFilter.entries.firstOrNull { it.name == value }
                        ?: CrossoverFilter.INCLUDE,
                ),
            )
        },
    )
    RowDivider()
    CompactMultiChoiceRow(
        label = "语言",
        selectedLabels = languageSummary(catalog, info.languages),
        options = catalog.languages.prioritizeLanguages().map { it.label to it.value },
        selected = info.languages,
        accent = wine,
        onToggle = { value -> onChange(info.copy(languages = info.languages.toggled(value))) },
        onClear = { onChange(info.copy(languages = emptySet())) },
        expanded = opened == WorkLimitField.Language,
        onExpandedChange = { expand -> opened = if (expand) WorkLimitField.Language else null },
    )
    RowDivider()
    CompactTextFieldRow(
        label = "字数",
        value = wordCountInput,
        placeholder = "1000-5000",
        onValueChange = onWordCountInput,
    )
    RowDivider()
    CompactMultiChoiceRow(
        label = "Rating",
        selectedLabels = tagSummary(info.ratings.sorted()),
        options = catalog.ratings.map { it.label to it.label },
        selected = info.ratings,
        accent = wine,
        onToggle = { value -> onChange(info.copy(ratings = info.ratings.toggled(value))) },
        onClear = { onChange(info.copy(ratings = emptySet())) },
        expanded = opened == WorkLimitField.Rating,
        onExpandedChange = { expand -> opened = if (expand) WorkLimitField.Rating else null },
    )
    RowDivider()
    CompactMultiChoiceRow(
        label = "Warnings",
        selectedLabels = tagSummary(info.warnings.sorted()),
        options = catalog.warnings.map { it.label to it.label },
        selected = info.warnings,
        accent = wine,
        onToggle = { value -> onChange(info.copy(warnings = info.warnings.toggled(value))) },
        onClear = { onChange(info.copy(warnings = emptySet())) },
        expanded = opened == WorkLimitField.Warnings,
        onExpandedChange = { expand -> opened = if (expand) WorkLimitField.Warnings else null },
    )
    RowDivider()
    CompactMultiChoiceRow(
        label = "Categories",
        selectedLabels = tagSummary(info.categories.sorted()),
        options = catalog.categories.map { it.label to it.label },
        selected = info.categories,
        accent = wine,
        onToggle = { value -> onChange(info.copy(categories = info.categories.toggled(value))) },
        onClear = { onChange(info.copy(categories = emptySet())) },
        expanded = opened == WorkLimitField.Categories,
        onExpandedChange = { expand -> opened = if (expand) WorkLimitField.Categories else null },
    )
}

@Composable
private fun GroupRow(
    group: InterestGroup,
    accent: Color,
    modifier: Modifier = Modifier,
    onToggleEnabled: () -> Unit,
    onEdit: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clickable(interactionSource = interaction, indication = null, onClick = onToggleEnabled),
            contentAlignment = Alignment.Center,
        ) {
            StaticCheckMark(checked = group.enabled, tint = accent, size = 15.dp)
        }
        Column(
            Modifier
                .weight(1f)
                .clickable(onClick = onEdit)
                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Text(
                group.displayName,
                style = compactTextStyle(14.sp, FontWeight.SemiBold),
                color = if (group.enabled) MaterialTheme.colorScheme.onSurface else muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                groupSummary(group),
                Modifier.padding(top = 2.dp),
                style = compactTextStyle(12.sp),
                color = muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AppGlyph(
            AppGlyphKind.ArrowRight,
            modifier = Modifier.padding(start = 8.dp),
            size = 14.dp,
            tint = muted,
        )
    }
}

private fun groupSummary(group: InterestGroup): String {
    val parts = mutableListOf<String>()
    when (group.fandoms.size) {
        0 -> Unit
        1 -> parts += group.fandoms.first()
        else -> parts += "${group.fandoms.size} 个 Fandom"
    }
    if (group.relationships.isNotEmpty()) parts += "${group.relationships.size} 个关系"
    if (group.characters.isNotEmpty()) parts += "${group.characters.size} 个角色"
    if (group.tags.isNotEmpty()) parts += "${group.tags.size} 个标签"
    val excludes = group.excludeFandoms.size + group.excludeRelationships.size +
        group.excludeCharacters.size + group.excludeTags.size
    if (excludes > 0) parts += "排除 $excludes 项"
    if (group.validationError() != null) parts += "需补全"
    if (!group.enabled) parts += "已停用"
    return parts.joinToString(" · ")
}

@Composable
private fun AddGroupRow(enabled: Boolean, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.primary
    val color = if (enabled) tint else tint.copy(alpha = 0.35f)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppGlyph(AppGlyphKind.Plus, size = 14.dp, tint = color)
        Text(
            "新建个人偏好",
            Modifier.padding(start = 8.dp),
            style = compactTextStyle(14.sp, FontWeight.Medium),
            color = color,
            maxLines = 1,
        )
    }
}

private enum class GroupField {
    Fandom,
    Relationship,
    Character,
    Tag,
    ExcludeFandom,
    ExcludeRelationship,
    ExcludeCharacter,
    ExcludeTag,
}

private const val CONFLICT_FANDOM = "Fandom"
private const val CONFLICT_RELATIONSHIP = "Relationship"
private const val CONFLICT_CHARACTER = "Character"
private const val CONFLICT_TAG = "Tag"

@Composable
private fun GroupEditor(
    group: InterestGroup,
    isNew: Boolean,
    suggest: suspend (String, String) -> TagSuggestionResult,
    onGroupChange: (InterestGroup) -> Unit,
    onDelete: () -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    var expandedField by remember { mutableStateOf<GroupField?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val conflicts = group.conflicts()
    val fandomConflict = conflicts.firstOrNull { it.field == CONFLICT_FANDOM }

    fun update(block: (InterestGroup) -> InterestGroup) = onGroupChange(block(group))

    fun toggleField(field: GroupField) {
        expandedField = if (expandedField == field) null else field
    }

    SectionHeader("基本信息")
    CompactTextFieldRow(
        label = "名称",
        value = group.name,
        placeholder = "个人偏好名称",
        fieldStyle = CompactFieldStyle.Preference,
        onValueChange = { name -> update { it.copy(name = name) } },
    )
    RowDivider()
    CompactTagPickerRow(
        label = "Fandoms",
        values = group.fandoms,
        fieldStyle = CompactFieldStyle.Preference,
        expanded = expandedField == GroupField.Fandom,
        accent = wine,
        onExpand = { toggleField(GroupField.Fandom) },
        suggest = { term -> suggest("fandom", term) },
        onAdd = { name -> update { it.copy(fandoms = it.fandoms + name) } },
        onRemove = { name ->
            update { it.copy(fandoms = it.fandoms.filterNot { f -> f.equals(name, ignoreCase = true) }) }
        },
    )
    fandomConflict?.let {
        ErrorText("「${it.value}」同时出现在 Fandom 与组内排除里，需要删掉其中一侧")
    }

    SectionHeader("偏好条件", topSpacing = Spacing.Xl)
    TagSignalRow(
        label = "Relationships",
        values = group.relationships,
        expanded = expandedField == GroupField.Relationship,
        accent = wine,
        suggestType = "relationship",
        suggest = suggest,
        conflict = conflicts.firstOrNull { it.field == CONFLICT_RELATIONSHIP },
        onExpand = { toggleField(GroupField.Relationship) },
        onChange = { values -> update { it.copy(relationships = values) } },
    )
    RowDivider()
    TagSignalRow(
        label = "Characters",
        values = group.characters,
        expanded = expandedField == GroupField.Character,
        accent = wine,
        suggestType = "character",
        suggest = suggest,
        conflict = conflicts.firstOrNull { it.field == CONFLICT_CHARACTER },
        onExpand = { toggleField(GroupField.Character) },
        onChange = { values -> update { it.copy(characters = values) } },
    )
    RowDivider()
    TagSignalRow(
        label = "Tags",
        values = group.tags,
        expanded = expandedField == GroupField.Tag,
        accent = wine,
        suggestType = "freeform",
        suggest = suggest,
        conflict = conflicts.firstOrNull { it.field == CONFLICT_TAG },
        onExpand = { toggleField(GroupField.Tag) },
        onChange = { values -> update { it.copy(tags = values) } },
    )

    SectionHeader("组内排除", topSpacing = Spacing.Xl)
    CompactTagPickerRow(
        label = "Fandoms",
        values = group.excludeFandoms,
        fieldStyle = CompactFieldStyle.Preference,
        expanded = expandedField == GroupField.ExcludeFandom,
        accent = wine,
        onExpand = { toggleField(GroupField.ExcludeFandom) },
        suggest = { term -> suggest("fandom", term) },
        onAdd = { name -> update { it.copy(excludeFandoms = it.excludeFandoms + name) } },
        onRemove = { name ->
            update { it.copy(excludeFandoms = it.excludeFandoms.filterNot { f -> f.equals(name, true) }) }
        },
    )
    RowDivider()
    TagSignalRow(
        label = "Relationships",
        values = group.excludeRelationships,
        expanded = expandedField == GroupField.ExcludeRelationship,
        accent = wine,
        suggestType = "relationship",
        suggest = suggest,
        conflict = null,
        onExpand = { toggleField(GroupField.ExcludeRelationship) },
        onChange = { values -> update { it.copy(excludeRelationships = values) } },
    )
    RowDivider()
    TagSignalRow(
        label = "Characters",
        values = group.excludeCharacters,
        expanded = expandedField == GroupField.ExcludeCharacter,
        accent = wine,
        suggestType = "character",
        suggest = suggest,
        conflict = null,
        onExpand = { toggleField(GroupField.ExcludeCharacter) },
        onChange = { values -> update { it.copy(excludeCharacters = values) } },
    )
    RowDivider()
    TagSignalRow(
        label = "Tags",
        values = group.excludeTags,
        expanded = expandedField == GroupField.ExcludeTag,
        accent = wine,
        suggestType = "freeform",
        suggest = suggest,
        conflict = null,
        onExpand = { toggleField(GroupField.ExcludeTag) },
        onChange = { values -> update { it.copy(excludeTags = values) } },
    )

    if (!isNew) {
        Spacer(Modifier.height(Spacing.Xl))
        TopTextAction(
            label = "删除个人偏好",
            onClick = { confirmDelete = true },
            color = MaterialTheme.colorScheme.error,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
    }
    Spacer(Modifier.height(24.dp))

    if (confirmDelete) {
        AppConfirmDialog(
            title = "删除个人偏好",
            message = "「${group.displayName}」会从推荐设置里移除。",
            confirmLabel = "删除",
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun TagSignalRow(
    label: String,
    values: List<String>,
    expanded: Boolean,
    accent: Color,
    suggestType: String,
    suggest: suspend (String, String) -> TagSuggestionResult,
    conflict: InterestConflict?,
    onExpand: () -> Unit,
    onChange: (List<String>) -> Unit,
) {
    CompactTagPickerRow(
        label = label,
        values = values,
        fieldStyle = CompactFieldStyle.Preference,
        expanded = expanded,
        accent = accent,
        onExpand = onExpand,
        suggest = { term -> suggest(suggestType, term) },
        onAdd = { name ->
            if (values.none { it.equals(name, ignoreCase = true) }) onChange(values + name)
        },
        onRemove = { name ->
            onChange(values.filterNot { it.equals(name, ignoreCase = true) })
        },
    )
    conflict?.let {
        ErrorText("「${it.value}」同时出现在偏好条件与组内排除里，需要删掉其中一侧")
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
        style = compactTextStyle(12.sp, FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.error,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 分区标题：酒红 15sp SemiBold，与设置页段标题同一规格。 */
@Composable
private fun SectionHeader(text: String, trailing: String? = null, topSpacing: Dp = 14.dp) {
    Row(
        Modifier.fillMaxWidth().padding(top = topSpacing, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            Modifier.weight(1f),
            style = compactTextStyle(15.sp, FontWeight.SemiBold).copy(letterSpacing = 0.4.sp),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        if (trailing != null) {
            Text(
                trailing,
                style = compactTextStyle(12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** 行间细分隔线：与全站列表同一条 `outlineVariant`。 */
@Composable
private fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        Modifier.padding(top = 12.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

private fun languageSummary(catalog: SearchCatalog, selected: Set<String>): String {
    if (selected.isEmpty()) return "未选"
    val labels = selected.map { value ->
        catalog.languages.firstOrNull { it.value == value }?.label
            ?: catalog.languages.firstOrNull { RecommendLanguage.code(it.value) == value }?.label
            ?: RecommendLanguage.display(value)
    }.distinct().sorted()
    return tagSummary(labels)
}
