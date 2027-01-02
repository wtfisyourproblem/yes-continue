package org.ao3reader.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import org.ao3reader.AppContainer
import org.ao3reader.platform.isIosPlatform
import org.ao3reader.core.data.repository.ReadingPeriodSummary
import org.ao3reader.core.data.repository.ReadingRange
import org.ao3reader.core.data.repository.ReadingStreakSummary
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.SectionLabel
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.Sizes
import org.ao3reader.ui.common.LocalEinkUi
import org.ao3reader.ui.common.rememberScrollFlipController
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.readingDurationText

@Composable
fun ReadingStatsScreen(
    container: AppContainer,
    onOpenWork: (Long) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val vm: ReadingStatsViewModel = viewModel(
        factory = SimpleFactory { ReadingStatsViewModel(container.readingStats, container.settings) },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    var clearConfirm by remember { mutableStateOf(false) }
    var privacyExpanded by remember { mutableStateOf(false) }
    // 墨水屏：整页内容随周期 / 范围整体替换，翻屏锚点跟着失效，并回到内容顶部。
    val statsScrollState = rememberScrollState()
    val statsFlip = rememberScrollFlipController(
        statsScrollState,
        signature = state.range to state.periodLabel,
    )
    val einkUiEnabled = LocalEinkUi.current.enabled
    LaunchedEffect(state.range, state.periodLabel) {
        if (einkUiEnabled) {
            statsScrollState.scrollTo(0)
            statsFlip.clearHistory()
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        StatsHeader(onBack = onBack)
        EinkFlipFrame(statsFlip, Modifier.weight(1f)) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(statsScrollState)
                .padding(horizontal = Inset.Page),
        ) {
            if (state.loading) {
                Muted("加载中", Modifier.padding(top = 20.dp))
                return@Column
            }

            RangeTabs(range = state.range, onRange = vm::setRange)
            PeriodNavigator(
                label = state.periodLabel,
                showArrows = state.range != ReadingRange.TOTAL,
                canGoNext = state.canGoNext,
                onPrevious = vm::previousPeriod,
                onNext = vm::nextPeriod,
            )
            PeriodHeadline(state.summary, state.range)
            if (!state.isEmpty) {
                PeriodSummaryRow(state.summary, state.range)
            }

            if (state.chart.isNotEmpty()) {
                when (state.range) {
                    ReadingRange.MONTH -> ReadingStatsMonthHeatmap(
                        buckets = state.chart,
                        selectedKey = state.selectedBucket?.key,
                        onSelect = vm::selectBucket,
                        modifier = Modifier.padding(top = 12.dp),
                    )

                    else -> ReadingStatsBarChart(
                        buckets = state.chart,
                        selectedKey = state.selectedBucket?.key,
                        onSelect = vm::selectBucket,
                    )
                }
                if (state.range == ReadingRange.WEEK || state.range == ReadingRange.MONTH) {
                    ReadingBucketCaption(state.selectedBucket)
                }
            }

            if (state.topWorks.isNotEmpty()) {
                SectionDivider()
                SectionLabel(
                    "常读作品 · ${state.range.shortLabel()}",
                    fontSize = 15.sp,
                    topPadding = 18.dp,
                )
                ReadingTopWorks(state.topWorks, onOpenWork)
            }

            state.preferences?.let { preferences ->
                SectionDivider()
                SectionLabel(
                    "阅读偏好 · ${state.range.shortLabel()}",
                    fontSize = 15.sp,
                    topPadding = 18.dp,
                )
                ReadingPreferencesSection(preferences)
            }

            SectionDivider()
            SectionLabel("连续阅读", fontSize = 15.sp, topPadding = 18.dp)
            StreakSection(state.streak)

            SectionDivider()
            SectionLabel("阅读成果", fontSize = 15.sp, topPadding = 18.dp)
            ReadingFinishedSummary(state.finished)
            if (state.finished.recent.isNotEmpty()) {
                ReadingRecentFinished(
                    state.finished.recent,
                    onOpenWork,
                    Modifier.padding(top = 14.dp),
                )
            }

            SectionDivider()
            PrivacySection(
                expanded = privacyExpanded,
                enabled = state.enabled,
                onToggleExpanded = { privacyExpanded = !privacyExpanded },
                onEnabledChange = vm::setEnabled,
                onClear = { clearConfirm = true },
            )
            Spacer(Modifier.height(24.dp))
        }
        }
    }

    if (clearConfirm) {
        AppConfirmDialog(
            title = "清除时长记录",
            message = "只清除阅读时长、连续天数与时长排行，不改变阅读进度、读完状态、追平状态与笔记。",
            confirmLabel = "清除",
            onConfirm = {
                vm.clearDurationHistory()
                clearConfirm = false
            },
            onDismiss = { clearConfirm = false },
        )
    }
}

@Composable
private fun StatsHeader(onBack: (() -> Unit)? = null) {
    Column {
        if (isIosPlatform) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 10.dp),
            ) {
                if (onBack != null) {
                    Text(
                        "‹ 返回",
                        Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = Inset.Page)
                            .clickable(role = Role.Button, onClick = onBack)
                            .padding(vertical = 4.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                Text(
                    "阅读统计",
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 76.dp),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Inset.Page, end = Inset.Page, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    Text(
                        "‹ 返回",
                        Modifier
                            .clickable(role = Role.Button, onClick = onBack)
                            .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                Text(
                    "阅读统计",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
        }
        HorizontalDivider(
            Modifier.padding(horizontal = Inset.Page),
            color = statsDividerColor(),
        )
    }
}

@Composable
private fun RangeTabs(range: ReadingRange, onRange: (ReadingRange) -> Unit) {
    val underlineColor = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ReadingRange.entries.forEach { value ->
            val selected = value == range
            Column(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Tab) { onRange(value) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    value.tabLabel(),
                    Modifier
                        .drawBehind {
                            if (selected) {
                                val stroke = 2.dp.toPx()
                                drawLine(
                                    color = underlineColor,
                                    start = Offset(0f, size.height - stroke),
                                    end = Offset(size.width, size.height - stroke),
                                    strokeWidth = stroke,
                                )
                            }
                        }
                        .padding(bottom = 7.dp),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PeriodNavigator(
    label: String,
    showArrows: Boolean,
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArrows) {
            Box(
                Modifier
                    .size(Sizes.TouchTarget)
                    .clickable(role = Role.Button) { onPrevious() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "‹",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        if (showArrows) {
            Box(
                Modifier
                    .size(Sizes.TouchTarget)
                    .clickable(enabled = canGoNext, role = Role.Button) { onNext() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "›",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                    color = if (canGoNext) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun PeriodHeadline(summary: ReadingPeriodSummary, range: ReadingRange) {
    if (summary.seconds <= 0) {
        Text(
            "还没有阅读记录",
            Modifier.fillMaxWidth().padding(top = 18.dp),
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 18.sp,
                lineHeight = 24.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        return
    }
    Text(
        readingDurationText(summary.seconds),
        Modifier.fillMaxWidth().padding(top = 4.dp),
        style = MaterialTheme.typography.headlineLarge.copy(
            fontSize = 34.sp,
            lineHeight = 42.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        color = MaterialTheme.colorScheme.primary,
        textAlign = TextAlign.Center,
    )
    Text(
        if (range == ReadingRange.TOTAL) "累计阅读时长" else "本周期阅读时长",
        Modifier.fillMaxWidth().padding(top = 2.dp),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Normal,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

@Composable
private fun PeriodSummaryRow(summary: ReadingPeriodSummary, range: ReadingRange) {
    val columns = buildList {
        add("阅读天数" to "${summary.readingDays} 天")
        add("阅读日均" to readingDurationText(summary.dailyAverageSeconds))
        if (range != ReadingRange.TOTAL) {
            add("较上期" to previousDeltaText(summary))
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        columns.forEachIndexed { index, (label, value) ->
            if (index > 0) {
                Box(
                    Modifier
                        .width(1.dp)
                        .height(30.dp)
                        .background(statsDividerColor()),
                )
            }
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    value,
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }
        }
    }
}

private fun previousDeltaText(summary: ReadingPeriodSummary): String {
    val previous = summary.previousSeconds ?: return "—"
    if (previous <= 0) return "—"
    val percent = ((summary.seconds - previous) * 100f / previous).roundToInt()
    return if (percent > 0) "+$percent%" else "$percent%"
}

@Composable
private fun StreakSection(streak: ReadingStreakSummary) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "当前",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                "${streak.currentDays} 天",
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
        Box(
            Modifier
                .width(1.dp)
                .height(30.dp)
                .background(statsDividerColor()),
        )
        Column(
            Modifier.weight(1f).padding(start = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "最长",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                "${streak.longestDays} 天",
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
    ReadingStreakCalendar(streak.recentDays, Modifier.padding(top = 12.dp))
}

@Composable
private fun PrivacySection(
    expanded: Boolean,
    enabled: Boolean,
    onToggleExpanded: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Sizes.TouchTarget)
                .clickable(role = Role.Button, onClick = onToggleExpanded),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "数据与隐私",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Text(
                if (expanded) "⌄" else "›",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (expanded) {
            StatsCheckRow(
                label = "记录阅读时长",
                checked = enabled,
                onCheckedChange = onEnabledChange,
            )
            TopTextAction(
                "清除时长记录",
                onClick = onClear,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        }
    }
}

@Composable
private fun StatsCheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(role = Role.Checkbox) { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 19.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .border(
                    width = 1.dp,
                    color = if (checked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape,
                )
                .background(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Text(
                    "✓",
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        Modifier.padding(top = 22.dp),
        color = statsDividerColor(),
    )
}

@Composable
private fun statsDividerColor(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)

private fun ReadingRange.tabLabel(): String = when (this) {
    ReadingRange.WEEK -> "周"
    ReadingRange.MONTH -> "月"
    ReadingRange.YEAR -> "年"
    ReadingRange.TOTAL -> "总计"
}

private fun ReadingRange.shortLabel(): String = when (this) {
    ReadingRange.TOTAL -> "总计"
    else -> "本周期"
}
