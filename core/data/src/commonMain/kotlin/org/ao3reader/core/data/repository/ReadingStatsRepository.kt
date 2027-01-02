package org.ao3reader.core.data.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.ao3reader.core.data.db.ReadingBucketRow
import org.ao3reader.core.data.db.ReadingDayRow
import org.ao3reader.core.data.db.ReadingWorkTagsRow
import org.ao3reader.core.data.db.dao.ReadingCompletionDao
import org.ao3reader.core.data.db.dao.ReadingStatsDao
import org.ao3reader.core.data.db.fromJson
import org.ao3reader.core.data.platform.CalendarDate
import org.ao3reader.core.data.platform.calendarDateStartMillis
import org.ao3reader.core.data.readingstats.ReadingSlice

data class ReadingStatsOverview(
    val todaySeconds: Int = 0,
    val weekSeconds: Int = 0,
    val monthSeconds: Int = 0,
    val totalSeconds: Int = 0,
    val streakDays: Int = 0,
    val hasHistory: Boolean = false,
)

enum class ReadingRange { WEEK, MONTH, YEAR, TOTAL }

/** 一个闭区间的日期范围（含首尾）。 */
data class ReadingPeriod(val start: CalendarDate, val end: CalendarDate)

data class ReadingBucket(
    val key: String,
    val label: String,
    val seconds: Int,
    val works: Int,
)

data class ReadingPeriodSummary(
    val seconds: Int = 0,
    val readingDays: Int = 0,
    val dailyAverageSeconds: Int = 0,
    val previousSeconds: Int? = null,
)

data class ReadingCalendarDay(val date: CalendarDate, val seconds: Int) {
    val valid: Boolean get() = seconds >= VALID_READING_DAY_SECONDS
}

data class ReadingStreakSummary(
    val currentDays: Int = 0,
    val longestDays: Int = 0,
    val recentDays: List<ReadingCalendarDay> = emptyList(),
)

data class ReadingPreference(
    val label: String,
    val seconds: Int,
    val share: Float,
)

data class ReadingPreferences(
    val fandoms: List<ReadingPreference> = emptyList(),
    val relationships: List<ReadingPreference> = emptyList(),
    val authors: List<ReadingPreference> = emptyList(),
    val additionalTags: List<ReadingPreference> = emptyList(),
    val languages: List<ReadingPreference> = emptyList(),
) {
    val isEmpty: Boolean
        get() = fandoms.isEmpty() && relationships.isEmpty() &&
            authors.isEmpty() && additionalTags.isEmpty() && languages.isEmpty()
}

/** 详情页一次组合好的周期数据，避免标题与图表错配。 */
data class ReadingPeriodStats(
    val range: ReadingRange = ReadingRange.WEEK,
    val anchorDate: CalendarDate = CalendarDate.now(),
    val periodLabel: String = "",
    val summary: ReadingPeriodSummary = ReadingPeriodSummary(),
    val chart: List<ReadingBucket> = emptyList(),
    val streak: ReadingStreakSummary = ReadingStreakSummary(),
    val topWorks: List<TopReadWork> = emptyList(),
    val preferences: ReadingPreferences? = null,
)

data class FinishedBook(
    val id: Long,
    val title: String,
    val author: String,
    val finishedAt: Long,
    val wordCount: Int,
)

data class FinishedStats(
    val total: Int = 0,
    val thisYear: Int = 0,
    val thisMonth: Int = 0,
    val caughtUp: Int = 0,
    val totalWords: Long = 0,
    val recent: List<FinishedBook> = emptyList(),
)

data class TopReadWork(
    val workId: Long,
    val title: String,
    val author: String,
    val seconds: Int,
    val workExists: Boolean = true,
)

const val VALID_READING_DAY_SECONDS = 60

private const val PREFERENCE_LIMIT = 3
private const val PREFERENCE_MIN_SECONDS = 30 * 60
private const val PREFERENCE_MIN_WORKS = 3
private const val STREAK_CALENDAR_DAYS = 28

class ReadingStatsRepository(
    private val completionDao: ReadingCompletionDao,
    private val statsDao: ReadingStatsDao,
    private val scope: CoroutineScope,
) {
    fun record(workId: Long, slices: List<ReadingSlice>) {
        if (slices.isEmpty()) return
        scope.launch {
            slices.forEach { slice -> statsDao.recordReading(workId, slice.day, slice.seconds) }
        }
    }

    fun observeHomeOverview(): Flow<ReadingStatsOverview> =
        statsDao.observeAllReadingDays().map { rows -> summarizeHome(rows, CalendarDate.now()) }

    fun observePeriod(range: ReadingRange, anchor: CalendarDate): Flow<ReadingPeriodStats> {
        val period = periodOf(range, anchor)
        val startDay = period.start.toString()
        val endDay = period.end.toString()
        val queryStart = if (range == ReadingRange.TOTAL) "0000-01-01" else startDay
        val queryEnd = if (range == ReadingRange.TOTAL) "9999-12-31" else endDay
        val chartRows: Flow<List<ReadingBucketRow>> = when (range) {
            ReadingRange.WEEK, ReadingRange.MONTH -> statsDao.observeDayBuckets(startDay, endDay)
            ReadingRange.YEAR -> statsDao.observeMonthBuckets(startDay, endDay)
            ReadingRange.TOTAL -> statsDao.observeYearBuckets()
        }
        return combine(
            statsDao.observeAllReadingDays(),
            chartRows,
            statsDao.observeTopReadWorks(queryStart, queryEnd, TOP_WORK_LIMIT),
            statsDao.observeReadingWorkTags(queryStart, queryEnd),
            observeFinished(),
        ) { allDays, buckets, topRows, tagRows, _ ->
            val today = CalendarDate.now()
            ReadingPeriodStats(
                range = range,
                anchorDate = anchor,
                periodLabel = periodLabel(range, period),
                summary = summarizePeriod(range, period, allDays, today),
                chart = buildChart(range, period, buckets),
                streak = buildStreak(allDays, today),
                topWorks = topRows.map {
                    TopReadWork(
                        workId = it.workId,
                        title = it.title.ifBlank { DELETED_WORK_TITLE },
                        author = it.author,
                        seconds = it.seconds,
                        workExists = it.workExists,
                    )
                },
                preferences = buildPreferences(tagRows),
            )
        }
    }

    fun observeFinished(): Flow<FinishedStats> {
        val today = CalendarDate.now()
        val yearStart = calendarDateStartMillis(CalendarDate.of(today.year, 1, 1))
        val monthStart = calendarDateStartMillis(today.withDayOfMonth(1))
        return combine(
            completionDao.observeFinishedSummary(yearStart, monthStart),
            completionDao.observeCaughtUpCount(),
            completionDao.observeRecentFinished(RECENT_FINISHED_LIMIT),
        ) { summary, caughtUp, recent ->
            FinishedStats(
                total = summary.total,
                thisYear = summary.thisYear,
                thisMonth = summary.thisMonth,
                caughtUp = caughtUp,
                totalWords = summary.totalWords,
                recent = recent.map {
                    FinishedBook(
                        id = it.id,
                        title = it.title,
                        author = it.author,
                        finishedAt = it.finishedAt,
                        wordCount = it.wordCount,
                    )
                },
            )
        }
    }

    suspend fun clearDurationHistory() = statsDao.clearReadingSessions()

    private fun buildChart(
        range: ReadingRange,
        period: ReadingPeriod,
        rows: List<ReadingBucketRow>,
    ): List<ReadingBucket> = when (range) {
        ReadingRange.WEEK -> {
            val byDay = rows.associateBy { it.bucket }
            (0L..6L).map { offset ->
                val date = period.start.plusDays(offset)
                val row = byDay[date.toString()]
                ReadingBucket(
                    key = date.toString(),
                    label = WEEKDAY_LABELS[date.dayOfWeekValue - 1],
                    seconds = row?.seconds ?: 0,
                    works = row?.works ?: 0,
                )
            }
        }

        ReadingRange.MONTH -> {
            val byDay = rows.associateBy { it.bucket }
            (1..period.end.day).map { day ->
                val date = period.start.withDayOfMonth(day)
                val row = byDay[date.toString()]
                ReadingBucket(
                    key = date.toString(),
                    label = day.toString(),
                    seconds = row?.seconds ?: 0,
                    works = row?.works ?: 0,
                )
            }
        }

        ReadingRange.YEAR -> {
            val byMonth = rows.associateBy { it.bucket }
            (1..12).map { month ->
                val key = "${period.start.year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}"
                val row = byMonth[key]
                ReadingBucket(
                    key = key,
                    label = month.toString(),
                    seconds = row?.seconds ?: 0,
                    works = row?.works ?: 0,
                )
            }
        }

        ReadingRange.TOTAL -> if (rows.isEmpty()) {
            emptyList()
        } else {
            val byYear = rows.associateBy { it.bucket }
            val years = rows.mapNotNull { it.bucket.toIntOrNull() }
            val from = years.minOrNull() ?: period.end.year
            val to = years.maxOrNull() ?: period.end.year
            (from..to).map { year ->
                val key = year.toString()
                val row = byYear[key]
                ReadingBucket(
                    key = key,
                    label = key,
                    seconds = row?.seconds ?: 0,
                    works = row?.works ?: 0,
                )
            }
        }
    }

    private fun buildStreak(rows: List<ReadingDayRow>, today: CalendarDate): ReadingStreakSummary {
        val validDays = rows.filter { it.seconds >= VALID_READING_DAY_SECONDS }
            .map { it.day }
            .distinct()
            .sorted()
        val validSet = validDays.toHashSet()

        var cursor = if (today.toString() in validSet) today else today.minusDays(1)
        var current = 0
        while (cursor.toString() in validSet) {
            current += 1
            cursor = cursor.minusDays(1)
        }

        var longest = 0
        var run = 0
        var previous: CalendarDate? = null
        validDays.forEach { day ->
            val date = CalendarDate.parse(day)
            run = if (previous != null && previous.plusDays(1) == date) run + 1 else 1
            if (run > longest) longest = run
            previous = date
        }

        val byDay = rows.associate { it.day to it.seconds }
        val recent = (STREAK_CALENDAR_DAYS - 1 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            ReadingCalendarDay(date, byDay[date.toString()] ?: 0)
        }

        return ReadingStreakSummary(
            currentDays = current,
            longestDays = longest,
            recentDays = recent,
        )
    }

    private fun buildPreferences(rows: List<ReadingWorkTagsRow>): ReadingPreferences? {
        val totalSeconds = rows.sumOf { it.seconds }
        if (totalSeconds < PREFERENCE_MIN_SECONDS || rows.size < PREFERENCE_MIN_WORKS) {
            return null
        }
        val fandoms = aggregate(rows) { row -> row.fandomsJson.fromJson() }
        val relationships = aggregate(rows) { row -> row.relationshipsJson.fromJson() }
        val authors = aggregate(rows) { row -> listOfNotNull(row.author.takeIf { it.isNotBlank() }) }
        val additionalTags = aggregate(rows) { row -> row.additionalTagsJson.fromJson() + row.uncategorizedTagsJson.fromJson() }
        val languages = aggregate(rows) { row -> listOfNotNull(row.language.takeIf { it.isNotBlank() }) }
        val preferences = ReadingPreferences(fandoms, relationships, authors, additionalTags, languages)
        return preferences.takeUnless { it.isEmpty }
    }

    private fun aggregate(
        rows: List<ReadingWorkTagsRow>,
        labelsOf: (ReadingWorkTagsRow) -> List<String>,
    ): List<ReadingPreference> {
        val byLabel = LinkedHashMap<String, Int>()
        rows.forEach { row ->
            labelsOf(row).filter { it.isNotBlank() }.distinct().forEach { label ->
                byLabel[label] = (byLabel[label] ?: 0) + row.seconds
            }
        }
        val total = byLabel.values.sum()
        if (total <= 0) return emptyList()
        return byLabel.entries
            .sortedByDescending { it.value }
            .take(PREFERENCE_LIMIT)
            .map { ReadingPreference(it.key, it.value, it.value.toFloat() / total) }
    }

    private companion object {
        const val RECENT_FINISHED_LIMIT = 5
        const val TOP_WORK_LIMIT = 5
        const val DELETED_WORK_TITLE = "已删除作品"
        val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")
    }
}

fun periodOf(range: ReadingRange, anchor: CalendarDate): ReadingPeriod = when (range) {
    ReadingRange.WEEK -> {
        val start = anchor.startOfWeekMonday()
        ReadingPeriod(start, start.plusDays(6))
    }

    ReadingRange.MONTH -> ReadingPeriod(
        anchor.withDayOfMonth(1),
        anchor.withDayOfMonth(anchor.lengthOfMonth()),
    )

    ReadingRange.YEAR -> ReadingPeriod(
        CalendarDate.of(anchor.year, 1, 1),
        CalendarDate.of(anchor.year, 12, 31),
    )

    ReadingRange.TOTAL -> ReadingPeriod(anchor, anchor)
}

fun periodLabel(range: ReadingRange, period: ReadingPeriod): String = when (range) {
    ReadingRange.WEEK -> {
        val start = period.start
        val end = period.end
        if (start.year == end.year) {
            "${start.month}月${start.day}日—${end.month}月${end.day}日"
        } else {
            "${start.year}年${start.month}月${start.day}日—" +
                "${end.year}年${end.month}月${end.day}日"
        }
    }

    ReadingRange.MONTH -> "${period.start.year}年${period.start.month}月"
    ReadingRange.YEAR -> "${period.start.year}年"
    ReadingRange.TOTAL -> "总计"
}

fun hasNextPeriod(range: ReadingRange, anchor: CalendarDate, today: CalendarDate): Boolean {
    if (range == ReadingRange.TOTAL) return false
    return periodOf(range, anchor).end < periodOf(range, today).end
}

private fun summarizeHome(rows: List<ReadingDayRow>, today: CalendarDate): ReadingStatsOverview {
    if (rows.isEmpty()) {
        return ReadingStatsOverview()
    }
    val byDay = rows.associate { it.day to it.seconds }
    val monday = today.startOfWeekMonday()
    val weekEnd = monday.plusDays(6)
    val monthPrefix = today.toString().substring(0, 7)

    var week = 0
    var month = 0
    var total = 0
    rows.forEach { row ->
        total += row.seconds
        if (row.day in monday.toString()..weekEnd.toString()) week += row.seconds
        if (row.day.startsWith(monthPrefix)) month += row.seconds
    }

    val validDays = rows.filter { it.seconds >= VALID_READING_DAY_SECONDS }.map { it.day }.toHashSet()
    var cursor = if (today.toString() in validDays) today else today.minusDays(1)
    var streak = 0
    while (cursor.toString() in validDays) {
        streak += 1
        cursor = cursor.minusDays(1)
    }

    return ReadingStatsOverview(
        todaySeconds = byDay[today.toString()] ?: 0,
        weekSeconds = week,
        monthSeconds = month,
        totalSeconds = total,
        streakDays = streak,
        hasHistory = true,
    )
}

internal fun summarizePeriod(
    range: ReadingRange,
    period: ReadingPeriod,
    rows: List<ReadingDayRow>,
    today: CalendarDate,
): ReadingPeriodSummary {
    if (range == ReadingRange.TOTAL) {
        val seconds = rows.sumOf { it.seconds }
        val days = rows.count { it.seconds >= VALID_READING_DAY_SECONDS }
        return ReadingPeriodSummary(
            seconds = seconds,
            readingDays = days,
            dailyAverageSeconds = if (days > 0) seconds / days else 0,
            previousSeconds = null,
        )
    }

    val byDay = rows.associate { it.day to it.seconds }
    val start = period.start.toString()
    val end = period.end.toString()
    val seconds = byDay.filterKeys { it in start..end }.values.sum()
    val readingDays = byDay.count { (day, value) ->
        day in start..end && value >= VALID_READING_DAY_SECONDS
    }

    val observedEnd = minOf(today, period.end)
    val elapsedDays = if (observedEnd < period.start) {
        0L
    } else {
        period.start.daysUntil(observedEnd) + 1
    }
    val previous = periodOf(range, period.start.minusDays(1))
    val previousEnd = minOf(previous.start.plusDays(elapsedDays - 1), previous.end)
    val previousSeconds = if (elapsedDays <= 0) {
        0
    } else {
        byDay.filterKeys { it in previous.start.toString()..previousEnd.toString() }
            .values.sum()
    }

    return ReadingPeriodSummary(
        seconds = seconds,
        readingDays = readingDays,
        dailyAverageSeconds = if (readingDays > 0) seconds / readingDays else 0,
        previousSeconds = previousSeconds,
    )
}
