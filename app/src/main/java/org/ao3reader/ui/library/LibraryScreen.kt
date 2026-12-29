package org.ao3reader.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ao3reader.AppContainer
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.EmptyPanel
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.IconAction
import org.ao3reader.ui.common.SegmentText
import org.ao3reader.ui.common.SelectionBar
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.TranslateButton
import org.ao3reader.ui.common.buttonState
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.rememberLazyFlipController
import org.ao3reader.ui.common.ScrollToTopOnChange
import org.ao3reader.ui.common.WorkRow
import org.ao3reader.ui.common.WorkRowData
import org.ao3reader.ui.common.WorkRowDivider
import org.ao3reader.ui.common.WorkSwipeActionRow
import org.ao3reader.ui.common.metaLeftText
import org.ao3reader.ui.common.metaProgressText
import org.ao3reader.ui.common.metaRightText
import org.ao3reader.ui.common.segmentTextStyle
import org.ao3reader.ui.common.workCardKey
import org.ao3reader.ui.common.Inset

@Composable
fun LibraryScreen(
    container: AppContainer,
    onOpenWork: (Long) -> Unit,
    onImport: () -> Unit,
    runLongTask: (action: () -> Unit) -> Unit,
    onTagSearch: ((String, String) -> Unit)? = null,
    onMessage: (String) -> Unit = {},
) {
    val vm: LibraryViewModel = viewModel(
        factory = SimpleFactory {
            LibraryViewModel(
                container.library,
                container.cardTranslations,
                container.online,
                container.translationCache,
            )
        },
    )
    val works by vm.works.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val filtered by vm.filteredWorks.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val activeGroup by vm.activeGroup.collectAsStateWithLifecycle()
    val cardTranslations by vm.cardTranslations.collectAsStateWithLifecycle()
    val translationSettings by container.settings.translationSettings
        .collectAsStateWithLifecycle(initialValue = TranslationSettings())
    val groupMembership by vm.groupMembership.collectAsStateWithLifecycle()
    val cachePlan by vm.cachePlan.collectAsStateWithLifecycle()
    val batchCache by container.online.batchCache.collectAsStateWithLifecycle()

    val candidates = remember(works) { buildFilterCandidates(works) }
    val activeCount = filter.effectiveActiveCount(candidates)

    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    // rememberSaveable：搜索词存在 ViewModel 里，进详情再返回时搜索 UI 也必须一起恢复， 否则列表仍被关键词过滤、搜索框和条件条却消失了。
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var addToGroupOpen by remember { mutableStateOf(false) }
    var groupTargets by remember { mutableStateOf<List<Long>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<List<Long>?>(null) }
    var expandedIds by remember { mutableStateOf(emptySet<Long>()) }

    val listState = rememberLazyListState()

    LaunchedEffect(activeGroup) {
        expandedIds = emptySet()
    }
    LaunchedEffect(selectionMode) {
        if (selectionMode) {
            expandedIds = emptySet()
        }
    }

    // 改关键词、换筛选条件、切分组：去看的是另一批作品，必须从第一条开始。
    ScrollToTopOnChange(listState, signature = listOf(filter, activeGroup))
    val flipController = rememberLazyFlipController(
        listState,
        signature = listOf(filter, activeGroup, filtered.map { it.id }),
    )

    LaunchedEffect(cachePlan) {
        val plan = cachePlan ?: return@LaunchedEffect
        if (plan.eligibleIds.isEmpty()) {
            onMessage(plan.emptyMessage())
            vm.dismissCachePlan()
        }
    }

    val closeSearch = {
        searchOpen = false
        vm.setQuery("")
    }
    val toggleSelection = {
        selectionMode = !selectionMode
        if (!selectionMode) selected = emptySet()
    }

    LaunchedEffect(filtered) {
        if (selected.isEmpty()) return@LaunchedEffect
        val visibleIds = filtered.mapTo(HashSet()) { it.id }
        val kept = selected.filterTo(HashSet()) { it in visibleIds }
        if (kept != selected) selected = kept
    }

    BackHandler(enabled = searchOpen) { closeSearch() }

    Column(Modifier.fillMaxSize()) {
        LibraryTopBar(
            searching = searchOpen,
            selecting = selectionMode,
            query = filter.query,
            selectedCount = selected.size,
            filterActiveCount = activeCount,
            onQueryChange = vm::setQuery,
            onOpenSearch = { searchOpen = true },
            onCloseSearch = closeSearch,
            onOpenFilter = { filterOpen = true },
            onImport = onImport,
            onToggleSelect = toggleSelection,
        )
        HorizontalDivider(
            Modifier.padding(horizontal = Inset.Page),
            color = MaterialTheme.colorScheme.outlineVariant,
        )

        LibraryScopeRow(
            groups = groups,
            activeGroup = activeGroup,
            onSelectGroup = vm::selectGroup,
            onCreateGroup = { name, pinned -> vm.createGroup(name, pinned) },
            onRenameGroup = { id, name -> vm.renameGroup(id, name) },
            onDeleteGroup = { id -> vm.deleteGroup(id) },
            onDeleteGroups = vm::deleteGroups,
            onReorderGroups = vm::reorderGroups,
            enabled = !selectionMode,
        )

        if (searchOpen) {
            LibraryConditionRow(
                includeCount = filter.activeIncludeCount(candidates),
                excludeCount = filter.activeExcludeCount(),
                shown = filtered.size,
                total = works.size,
                onOpenFilter = { filterOpen = true },
                enabled = !selectionMode,
            )
        }

        if (filtered.isEmpty()) {
            if (works.isEmpty() && !loaded) {
                Spacer(Modifier.weight(1f))
            } else {
                EmptyPanel(
                    title = if (works.isEmpty()) "书库为空" else "没有符合条件的作品",
                    detail = if (works.isEmpty()) "点右上角「＋」添加 EPUB、MOBI、PDF 或 HTML，或从在线页加入 AO3 作品。"
                    else "调整搜索词或筛选条件后再试。",
                    action = if (works.isEmpty()) "导入作品" else null,
                    onAction = if (works.isEmpty()) onImport else null,
                )
                Spacer(Modifier.weight(1f))
            }
        } else {
            EinkFlipFrame(
                flipController,
                Modifier.weight(1f).fillMaxWidth(),
            ) {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(filtered, key = { _, work -> work.id }) { index, work ->
                    if (index > 0) {
                        Box(Modifier.padding(horizontal = Inset.Page)) { WorkRowDivider() }
                    }
                    val translation = cardTranslations[workCardKey(work.id)]
                    // 左滑拉出「删除 / 分组」两个动作；选择态禁用左滑，避免和勾选打架。
                    WorkSwipeActionRow(
                        enabled = !selectionMode,
                        onDelete = { pendingDelete = listOf(work.id) },
                        onGroup = {
                            if (groups.isEmpty()) {
                                onMessage("还没有分组，先在顶部「文件夹」里新建一个。")
                            } else {
                                groupTargets = listOf(work.id)
                                vm.loadGroupMembership(groupTargets)
                                addToGroupOpen = true
                            }
                        },
                    ) { rowModifier ->
                        WorkRow(
                        data = WorkRowData(
                            title = work.title,
                            author = work.author,
                            kudos = work.kudos,
                            hits = work.hits,
                            fandoms = work.fandoms,
                            relationships = work.relationships,
                            language = work.language,
                            wordCount = work.wordCount,
                            summary = work.summary,
                            additionalTags = work.additionalTags,
                            metaLeft = work.metaLeftText(),
                            metaRight = work.metaRightText(),
                            progress = work.metaProgressText(),
                            translatedSummary = translation
                                ?.takeIf { it.showing }
                                ?.summary
                                ?.takeIf { it.isNotBlank() },
                            translatedTitle = translation
                                ?.takeIf { it.showing }
                                ?.title
                                ?.takeIf { it.isNotBlank() },
                            translatedFandoms = translation
                                ?.takeIf { it.showing }
                                ?.fandoms
                                ?.takeIf { it.isNotEmpty() },
                            translatedRelationships = translation
                                ?.takeIf { it.showing }
                                ?.relationships
                                ?.takeIf { it.isNotEmpty() },
                            translatedAdditionalTags = translation
                                ?.takeIf { it.showing }
                                ?.tags
                                ?.takeIf { it.isNotEmpty() },
                            translatedColor = translationSettings.textColor.color(),
                            titleTrailing = if (selectionMode) {
                                null
                            } else {
                                {
                                    TranslateButton(translation?.buttonState()) {
                                        if (work.id !in expandedIds) {
                                            expandedIds = expandedIds + work.id
                                        }
                                        vm.translateCard(work)
                                    }
                                }
                            },
                        ),
                        modifier = rowModifier.padding(horizontal = Inset.Page),
                        displayMode = translationSettings.displayMode,
                        onClick = {
                            if (selectionMode) {
                                selected = if (work.id in selected) selected - work.id else selected + work.id
                            } else {
                                onOpenWork(work.id)
                            }
                        },
                        onLongClick = if (selectionMode) {
                            null
                        } else {
                            {
                                selectionMode = true
                                selected = selected + work.id
                            }
                        },
                        selected = work.id in selected,
                        selectionMode = selectionMode,
                        expandable = work.summary.isNotBlank() || work.additionalTags.isNotEmpty(),
                        onTag = onTagSearch?.takeIf { !selectionMode },
                        onAuthor = onTagSearch?.takeIf { !selectionMode }?.let { search ->
                            { name: String -> search("creator", name) }
                        },
                        expanded = work.id in expandedIds,
                        onToggleExpand = if (selectionMode) {
                            {}
                        } else {
                            {
                                expandedIds = if (work.id in expandedIds) {
                                    expandedIds - work.id
                                } else {
                                    expandedIds + work.id
                                }
                            }
                        },
                        )
                    }
                }
            }
            }
        }

        if (selectionMode) {
            val allVisible = filtered.isNotEmpty() && filtered.all { it.id in selected }
            SelectionBar(
                allSelected = allVisible,
                onToggleAll = {
                    selected = if (allVisible) emptySet() else filtered.map { it.id }.toSet()
                },
                allEnabled = filtered.isNotEmpty(),
            ) {
                activeGroup?.let { groupId ->
                    TopTextAction(
                        label = "移出分组",
                        onClick = {
                            vm.removeFromGroup(selected.toList(), groupId)
                            selected = emptySet()
                        },
                        modifier = Modifier.padding(start = 6.dp),
                        enabled = selected.isNotEmpty(),
                        trailing = true,
                    )
                }
                if (groups.isNotEmpty()) {
                    TopTextAction(
                        label = "分组",
                        onClick = {
                            groupTargets = selected.toList()
                            vm.loadGroupMembership(groupTargets)
                            addToGroupOpen = true
                        },
                        modifier = if (activeGroup != null) Modifier.padding(start = 6.dp) else Modifier,
                        enabled = selected.isNotEmpty(),
                        trailing = true,
                    )
                }
                TopTextAction(
                    label = "下载",
                    onClick = { vm.prepareCache(selected.toList()) },
                    modifier = Modifier.padding(start = 6.dp),
                    enabled = selected.isNotEmpty() && batchCache?.running != true,
                    trailing = true,
                )
                // 6dp + 组件自身的 12dp 热区空白 = 18dp 视觉间隙；最后一个动作右缘落在内容线。
                TopTextAction(
                    label = "移除",
                    onClick = { pendingDelete = selected.toList() },
                    modifier = Modifier.padding(start = 6.dp),
                    enabled = selected.isNotEmpty(),
                    trailing = true,
                )
            }
        }
    }

    if (filterOpen) {
        LibraryFilterSheet(
            candidates = candidates,
            filter = filter,
            onFilterChange = vm::setFilter,
            onDismiss = { filterOpen = false },
        )
    }
    if (addToGroupOpen) {
        GroupMembershipDialog(
            groups = groups,
            membership = groupMembership,
            onDismiss = { addToGroupOpen = false },
            onToggle = { groupId, join -> vm.setGroupMembership(groupTargets, groupId, join) },
        )
    }
    pendingDelete?.let { ids ->
        DeleteDialog(
            count = ids.size,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                vm.delete(ids)
                selected = emptySet()
                selectionMode = false
                pendingDelete = null
            },
        )
    }
    cachePlan?.takeIf { it.eligibleIds.isNotEmpty() }?.let { plan ->
        BatchCacheDialog(
            plan = plan,
            onDismiss = vm::dismissCachePlan,
            onConfirm = { withTranslation ->
                vm.dismissCachePlan()
                runLongTask { vm.startBatchCache(plan.eligibleIds, withTranslation) }
                selectionMode = false
                selected = emptySet()
            },
        )
    }
}

@Composable
private fun LibraryTopBar(
    searching: Boolean,
    selecting: Boolean,
    query: String,
    selectedCount: Int,
    filterActiveCount: Int,
    onQueryChange: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onOpenFilter: () -> Unit,
    onImport: () -> Unit,
    onToggleSelect: () -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    val focusRequester = remember { FocusRequester() }

    // 只在用户主动打开搜索时抢焦点。从详情/其他页返回时搜索态是 rememberSaveable 恢复出来的，此时自动拉起输入法会挡住列表。
    var wasSearching by remember { mutableStateOf(searching) }
    LaunchedEffect(searching) {
        if (searching && !wasSearching) runCatching { focusRequester.requestFocus() }
        wasSearching = searching
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 10.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searching && !selecting) {
            AppGlyph(AppGlyphKind.Search, size = 17.dp, tint = wine)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(wine),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) {
                                Text(
                                    "搜索作品、作者、标签",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 15.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            inner()
                        }
                    },
                )
                HorizontalDivider(
                    Modifier.padding(top = 5.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            IconAction(AppGlyphKind.Close, wine, onCloseSearch)
        } else {
            Text(
                if (selecting) "已选 $selectedCount 部" else "书库",
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
                color = wine,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selecting) {
                IconAction(AppGlyphKind.CircleFilled, wine, onToggleSelect)
            } else {
                IconAction(AppGlyphKind.Search, wine, onOpenSearch)
                IconAction(
                    AppGlyphKind.Filter,
                    wine,
                    onOpenFilter,
                    contentDescription = "筛选",
                    badgeCount = filterActiveCount,
                )
                IconAction(AppGlyphKind.Plus, wine, onImport)
                IconAction(AppGlyphKind.Circle, wine, onToggleSelect)
            }
        }
    }
}

@Composable
private fun LibraryScopeRow(
    groups: List<LibraryGroup>,
    activeGroup: Long?,
    onSelectGroup: (Long?) -> Unit,
    onCreateGroup: (String, Boolean) -> Unit,
    onRenameGroup: (Long, String) -> Unit,
    onDeleteGroup: (Long) -> Unit,
    onDeleteGroups: (List<Long>) -> Unit,
    onReorderGroups: (List<Long>, Long) -> Unit,
    enabled: Boolean = true,
) {
    val scopeTextStyle = segmentTextStyle()
    Row(
        Modifier.fillMaxWidth().padding(start = Inset.Page, end = Inset.Page, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SegmentText(
            label = "全部",
            selected = activeGroup == null,
            onClick = { onSelectGroup(null) },
            enabled = enabled,
        )
        LibraryGroupSelector(
            modifier = Modifier.weight(1f).padding(start = 16.dp),
            groups = groups,
            activeGroup = activeGroup,
            textStyle = scopeTextStyle,
            onSelect = { onSelectGroup(it) },
            onCreate = onCreateGroup,
            onRename = onRenameGroup,
            onDelete = onDeleteGroup,
            onDeleteMany = onDeleteGroups,
            onReorder = onReorderGroups,
            enabled = enabled,
        )
    }
}

@Composable
private fun LibraryConditionRow(
    includeCount: Int,
    excludeCount: Int,
    shown: Int,
    total: Int,
    onOpenFilter: () -> Unit,
    enabled: Boolean = true,
) {
    val wine = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val actionAlpha = if (enabled) 1f else 0.45f
    val summary = listOfNotNull(
        if (includeCount > 0) "包含 $includeCount" else null,
        if (excludeCount > 0) "排除 $excludeCount" else null,
    ).joinToString(" · ")

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .clickable(enabled = enabled, onClick = onOpenFilter)
            .padding(start = Inset.Page, end = Inset.Page),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppGlyph(AppGlyphKind.Filter, size = 13.dp, tint = wine.copy(alpha = actionAlpha))
        Text(
            "筛选",
            Modifier.padding(start = 5.dp),
            style = MaterialTheme.typography.labelLarge.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            color = wine.copy(alpha = actionAlpha),
            maxLines = 1,
        )
        if (summary.isNotEmpty()) {
            Text(
                summary,
                Modifier.weight(1f).padding(start = 8.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        Text(
            "$shown / $total",
            Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = muted,
            maxLines = 1,
        )
    }
}


