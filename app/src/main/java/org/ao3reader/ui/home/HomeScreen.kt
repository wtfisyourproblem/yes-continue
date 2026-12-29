package org.ao3reader.ui.home

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.Work
import org.ao3reader.core.data.repository.ReadingStatsOverview
import org.ao3reader.ui.common.AppHeader
import org.ao3reader.ui.common.AuthorLine
import org.ao3reader.ui.common.CardMetaToTagsGap
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.EmptyPanel
import org.ao3reader.ui.common.FlipPager
import org.ao3reader.ui.common.FlipPagerArrows
import org.ao3reader.ui.common.EinkFlipController
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.JustifiedText
import org.ao3reader.ui.common.RelationshipLabel
import org.ao3reader.ui.common.TagValueList
import org.ao3reader.ui.common.TranslatedTitleText
import org.ao3reader.ui.common.TagGroupGap
import org.ao3reader.ui.common.TagVerticalGap
import org.ao3reader.ui.common.TranslateButton
import org.ao3reader.ui.common.buttonState
import org.ao3reader.ui.common.rememberScrollFlipController
import org.ao3reader.ui.common.WorkCardMetaLine
import org.ao3reader.ui.common.WorkRow
import org.ao3reader.ui.common.WorkRowData
import org.ao3reader.ui.common.WorkRowDivider
import org.ao3reader.ui.common.WorkSwipeActionRow
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.detailBodyStyle
import org.ao3reader.ui.common.metaLeftText
import org.ao3reader.ui.common.metaProgressText
import org.ao3reader.ui.common.metaRightText
import org.ao3reader.ui.common.workCardKey
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.library.DeleteDialog
import org.ao3reader.ui.library.GroupMembershipDialog

private const val MAX_RECENT = 6

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenWork: (Long) -> Unit,
    onOpenStats: () -> Unit,
    onContinueReading: (Long) -> Unit,
    onTagSearch: ((String, String) -> Unit)? = null,
) {
    val recent by viewModel.recentlyRead.collectAsStateWithLifecycle()
    val works by viewModel.works.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val statsEnabled by viewModel.statsEnabled.collectAsStateWithLifecycle()
    val translations by viewModel.cardTranslations.collectAsStateWithLifecycle()
    val translatedColor by viewModel.translationColor.collectAsStateWithLifecycle()
    val displayMode by viewModel.displayMode.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val groupMembership by viewModel.groupMembership.collectAsStateWithLifecycle()
    val recentOrAdded = recent.ifEmpty { works.take(MAX_RECENT + 1) }
    val continueWork = recentOrAdded.firstOrNull()
    val shortList = recentOrAdded.drop(1).take(MAX_RECENT)
    val pageCount = if (continueWork == null || shortList.isEmpty()) 1 else 2
    val pagerState = rememberPagerState(pageCount = { pageCount })
    var expandedIds by remember { mutableStateOf(emptySet<Long>()) }
    val recentScrollState = rememberScrollState()
    val overviewScrollState = rememberScrollState()
    val overviewFlip = rememberScrollFlipController(
        overviewScrollState,
        signature = continueWork?.id,
    )
    val recentFlip = rememberScrollFlipController(
        recentScrollState,
        signature = shortList.map { it.id },
    )

    var pendingDelete by remember { mutableStateOf<List<Long>?>(null) }
    var groupTargets by remember { mutableStateOf<List<Long>>(emptyList()) }
    var addToGroupOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        HomeHeader(pagerState)

        FlipPager(
            pageCount = pageCount,
            pagerState = pagerState,
            modifier = Modifier.weight(1f),
        ) { page ->
            Box(Modifier.fillMaxSize().padding(bottom = 2.dp)) {
                if (page == 0) {
                    HomeOverviewPage(
                        stats = stats,
                        statsEnabled = statsEnabled,
                        work = continueWork,
                        translation = continueWork?.let { translations[workCardKey(it.id)] },
                        displayMode = displayMode,
                        translatedColor = translatedColor.color(),
                        onTranslate = { continueWork?.let(viewModel::translateCard) },
                        onOpen = { continueWork?.let { onContinueReading(it.id) } },
                        onOpenStats = onOpenStats,
                        onTagSearch = onTagSearch,
                        scrollState = overviewScrollState,
                        flip = overviewFlip,
                    )
                } else {
                    RecentWorksPage(
                        works = shortList,
                        translations = translations,
                        translatedColor = translatedColor.color(),
                        displayMode = displayMode,
                        onTagSearch = onTagSearch,
                        expandedIds = expandedIds,
                        scrollState = recentScrollState,
                        flip = recentFlip,
                        onTranslate = { work ->
                            if (work.id !in expandedIds) {
                                expandedIds = expandedIds + work.id
                            }
                            viewModel.translateCard(work)
                        },
                        onToggleExpand = { id ->
                            expandedIds = if (id in expandedIds) expandedIds - id else expandedIds + id
                        },
                        onOpen = onOpenWork,
                        onDelete = { work -> pendingDelete = listOf(work.id) },
                        onGroup = { work ->
                            groupTargets = listOf(work.id)
                            viewModel.loadGroupMembership(groupTargets)
                            addToGroupOpen = true
                        },
                    )
                }
            }
        }
    }

    if (addToGroupOpen) {
        GroupMembershipDialog(
            groups = groups,
            membership = groupMembership,
            onDismiss = { addToGroupOpen = false },
            onToggle = { groupId, join ->
                viewModel.setGroupMembership(groupTargets, groupId, join)
            },
        )
    }
    pendingDelete?.let { ids ->
        DeleteDialog(
            count = ids.size,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                viewModel.delete(ids)
                pendingDelete = null
            },
        )
    }
}

/** 顶部标题随左右翻页切换，避免整页随 pager 状态重组。 */
@Composable
private fun HomeHeader(pagerState: PagerState) {
    AppHeader(
        if (pagerState.currentPage == 0) "继续阅读" else "最近阅读",
        titleColor = MaterialTheme.colorScheme.primary,
        dividerHorizontalPadding = 20.dp,
        actions = { FlipPagerArrows(pagerState) },
    )
}

@Composable
private fun HomeOverviewPage(
    stats: ReadingStatsOverview,
    statsEnabled: Boolean,
    work: Work?,
    translation: CardTranslation?,
    displayMode: TranslationDisplayMode,
    translatedColor: Color?,
    onTranslate: () -> Unit,
    onOpen: () -> Unit,
    onOpenStats: () -> Unit,
    onTagSearch: ((String, String) -> Unit)?,
    scrollState: ScrollState,
    flip: EinkFlipController,
) {
    EinkFlipFrame(flip, Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = Inset.Page),
        ) {
            ReadingStatsStrip(stats, statsEnabled, onOpenStats)
            if (work == null) {
                EmptyPanel(
                    "书库还是空的",
                    "到「书库」导入 EPUB、MOBI、PDF 或 HTML，或从「在线」加入 AO3 作品。",
                )
            } else {
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClickLabel = "继续阅读",
                            onClick = onOpen,
                        )
                        .background(
                            if (pressed) MaterialTheme.colorScheme.primary.copy(alpha = 0.05f)
                            else Color.Transparent,
                        ),
                ) {
                    ContinueWorkContent(
                        work = work,
                        translation = translation,
                        displayMode = displayMode,
                        translatedColor = translatedColor,
                        onTranslate = onTranslate,
                        onTagSearch = onTagSearch,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadingStatsStrip(
    stats: ReadingStatsOverview,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val line = when {
        !enabled -> "阅读统计已关闭"
        !stats.hasHistory -> "暂无阅读记录"
        else -> "今日阅读${homeDurationText(stats.todaySeconds)}，" +
            "连续阅读${stats.streakDays}天，" +
            "共阅读${homeDurationText(stats.totalSeconds)}"
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClickLabel = "阅读统计",
                    onClick = onOpen,
                )
                .background(
                    if (pressed) MaterialTheme.colorScheme.primary.copy(alpha = 0.05f)
                    else Color.Transparent,
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                line,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "›",
                Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun homeDurationText(seconds: Int): String {
    if (seconds <= 0) return "0分钟"
    if (seconds < 60) return "${seconds}秒"
    val minutes = seconds / 60
    if (minutes < 60) return "${minutes}分钟"
    val hours = minutes / 60
    val rest = minutes % 60
    return if (rest == 0) "${hours}小时" else "${hours}小时${rest}分钟"
}

@Composable
private fun ContinueWorkContent(
    work: Work,
    translation: CardTranslation?,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    translatedColor: Color? = null,
    onTranslate: () -> Unit,
    onTagSearch: ((String, String) -> Unit)? = null,
) {
    val translated = translation?.takeIf { it.showing }
    val translatedSummary = translated?.summary?.takeIf { it.isNotBlank() }
    val translatedTags = translated?.tags?.takeIf { it.isNotEmpty() }
    val translatedTitle = translated?.title?.takeIf { it.isNotBlank() }
    val translatedFandoms = translated?.fandoms?.takeIf { it.isNotEmpty() }
    val translatedRelationships = translated?.relationships?.takeIf { it.isNotEmpty() }
    val replace = displayMode == TranslationDisplayMode.REPLACE
    val metaLeft = work.metaLeftText()
    val metaRight = work.metaRightText()
    val metaProgress = work.metaProgressText()
    val hasMeta = metaLeft != null || metaRight != null || metaProgress != null

    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (replace) translatedTitle ?: work.title else work.title,
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!replace && translatedTitle != null) {
                        TranslatedTitleText(
                            translatedTitle,
                            color = translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 1,
                        )
                    }
                }
                TranslateButton(translation?.buttonState(), onTranslate)
            }
            AuthorLine(
                work.author,
                work.kudos,
                work.hits,
                onClick = onTagSearch?.let { search ->
                    { search("creator", work.author.trim()) }
                },
            )
            WorkCardMetaLine(metaLeft, metaRight, metaProgress)
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = if (hasMeta) CardMetaToTagsGap else TagVerticalGap),
            verticalArrangement = Arrangement.spacedBy(TagGroupGap),
        ) {
            TagValueList(
                "Fandoms",
                work.fandoms,
                translated = translatedFandoms,
                replace = replace,
                translatedColor = translatedColor,
                maxItems = 2,
                expandable = false,
                onTag = onTagSearch?.let { search -> { value -> search("fandom", value) } },
            )
            TagValueList(
                RelationshipLabel,
                work.relationships,
                translated = translatedRelationships,
                replace = replace,
                translatedColor = translatedColor,
                maxItems = 4,
                expandable = false,
                onTag = onTagSearch?.let { search -> { value -> search("relationship", value) } },
            )
            TagValueList(
                "Tags",
                work.additionalTags,
                translated = translatedTags,
                replace = replace,
                translatedColor = translatedColor,
                maxItems = 6,
                expandable = false,
                onTag = onTagSearch?.let { search -> { value -> search("freeform", value) } },
            )
        }

        if (work.summary.isNotBlank() || translatedSummary != null) {
            Column(Modifier.fillMaxWidth().padding(top = TagVerticalGap)) {
                val bodyStyle = detailBodyStyle()
                if (replace) {
                    JustifiedText(
                        text = translatedSummary ?: work.summary,
                        style = bodyStyle,
                    )
                } else {
                    JustifiedText(
                        text = work.summary,
                        style = bodyStyle,
                    )
                    if (translatedSummary != null) {
                        JustifiedText(
                            text = translatedSummary,
                            modifier = Modifier.padding(top = 6.dp),
                            style = bodyStyle,
                            color = translatedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentWorksPage(
    works: List<Work>,
    onTagSearch: ((String, String) -> Unit)? = null,
    translations: Map<String, CardTranslation>,
    translatedColor: Color? = null,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    expandedIds: Set<Long>,
    scrollState: ScrollState,
    flip: EinkFlipController,
    onTranslate: (Work) -> Unit,
    onToggleExpand: (Long) -> Unit,
    onOpen: (Long) -> Unit,
    onDelete: (Work) -> Unit,
    onGroup: (Work) -> Unit,
) {
    EinkFlipFrame(flip, Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
        works.forEachIndexed { index, work ->
            if (index > 0) {
                Box(Modifier.padding(horizontal = Inset.Page)) { WorkRowDivider() }
            }
            val translation = translations[workCardKey(work.id)]
            WorkSwipeActionRow(
                onDelete = { onDelete(work) },
                onGroup = { onGroup(work) },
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
                        translatedColor = translatedColor,
                        titleTrailing = {
                            TranslateButton(translation?.buttonState()) { onTranslate(work) }
                        },
                    ),
                    modifier = rowModifier.padding(horizontal = Inset.Page),
                    onClick = { onOpen(work.id) },
                    onTag = onTagSearch,
                    onAuthor = onTagSearch?.let { search ->
                        { name: String -> search("creator", name) }
                    },
                    expandable = work.summary.isNotBlank() || work.additionalTags.isNotEmpty(),
                    expanded = work.id in expandedIds,
                    onToggleExpand = { onToggleExpand(work.id) },
                    displayMode = displayMode,
                )
            }
        }
    }
    }
}
