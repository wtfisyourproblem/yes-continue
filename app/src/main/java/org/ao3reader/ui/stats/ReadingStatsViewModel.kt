package org.ao3reader.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import org.ao3reader.core.data.platform.CalendarDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.ao3reader.core.data.repository.FinishedStats
import org.ao3reader.core.data.repository.ReadingBucket
import org.ao3reader.core.data.repository.ReadingPeriodSummary
import org.ao3reader.core.data.repository.ReadingPeriodStats
import org.ao3reader.core.data.repository.ReadingPreferences
import org.ao3reader.core.data.repository.ReadingRange
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.data.repository.ReadingStreakSummary
import org.ao3reader.core.data.repository.TopReadWork
import org.ao3reader.core.data.repository.hasNextPeriod
import org.ao3reader.core.data.repository.periodOf
import org.ao3reader.core.data.settings.SettingsRepository

data class ReadingStatsUiState(
    val range: ReadingRange = ReadingRange.WEEK,
    val anchorDate: CalendarDate = CalendarDate.now(),
    val periodLabel: String = "",
    val summary: ReadingPeriodSummary = ReadingPeriodSummary(),
    val chart: List<ReadingBucket> = emptyList(),
    val selectedBucket: ReadingBucket? = null,
    val streak: ReadingStreakSummary = ReadingStreakSummary(),
    val topWorks: List<TopReadWork> = emptyList(),
    val finished: FinishedStats = FinishedStats(),
    val preferences: ReadingPreferences? = null,
    val enabled: Boolean = true,
    val canGoNext: Boolean = false,
    val loading: Boolean = true,
) {
    val isEmpty: Boolean get() = !loading && summary.seconds == 0
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingStatsViewModel(
    private val stats: ReadingStatsRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val range = MutableStateFlow(ReadingRange.WEEK)
    private val anchor = MutableStateFlow(CalendarDate.now())
    private val selectedKey = MutableStateFlow<String?>(null)

    private val period: Flow<ReadingPeriodStats> =
        combine(range, anchor) { range, anchor -> range to anchor }
            .flatMapLatest { (range, anchor) -> stats.observePeriod(range, anchor) }

    val state: StateFlow<ReadingStatsUiState> = combine(
        period,
        stats.observeFinished(),
        settings.readingStatsEnabled,
        selectedKey,
    ) { period, finished, enabled, selected ->
        val today = CalendarDate.now()
        ReadingStatsUiState(
            range = period.range,
            anchorDate = period.anchorDate,
            periodLabel = period.periodLabel,
            summary = period.summary,
            chart = period.chart,
            selectedBucket = period.chart.firstOrNull { it.key == selected },
            streak = period.streak,
            topWorks = period.topWorks,
            finished = finished,
            preferences = period.preferences,
            enabled = enabled,
            canGoNext = hasNextPeriod(period.range, period.anchorDate, today),
            loading = false,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ReadingStatsUiState(),
    )

    fun setRange(value: ReadingRange) {
        if (value == range.value) return
        range.value = value
        selectedKey.value = null
    }

    fun previousPeriod() {
        anchor.value = periodOf(range.value, anchor.value).start.minusDays(1)
        selectedKey.value = null
    }

    fun nextPeriod() {
        if (!hasNextPeriod(range.value, anchor.value, CalendarDate.now())) return
        anchor.value = periodOf(range.value, anchor.value).end.plusDays(1)
        selectedKey.value = null
    }

    fun selectBucket(bucket: ReadingBucket) {
        when (range.value) {
            ReadingRange.YEAR -> {
                range.value = ReadingRange.MONTH
                anchor.value = CalendarDate.parse("${bucket.key}-01")
            }

            ReadingRange.TOTAL -> {
                range.value = ReadingRange.YEAR
                anchor.value = CalendarDate.of(bucket.key.toInt(), 1, 1)
            }

            else -> selectedKey.value = bucket.key
        }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { settings.setReadingStatsEnabled(value) }
    }

    fun clearDurationHistory() {
        viewModelScope.launch { stats.clearDurationHistory() }
    }
}
