package org.ao3reader.core.data.online

import io.ktor.http.URLBuilder
import org.ao3reader.core.data.platform.CalendarDate

private val relativeTime = Regex(
    """(?:[<>]\s*[0-9]+|[0-9]+(?:\s*-\s*[0-9]+)?)\s*(?:hour|day|week|month|year)s?(?:\s*ago)?""",
    RegexOption.IGNORE_CASE,
)

internal fun URLBuilder.addUpdatedDate(input: String) {
    val value = input.trim().replace('＞', '>').replace('＜', '<').replace('＝', '=')
    if (value.isBlank()) return
    if (relativeTime.matches(value)) {
        parameters.append("work_search[revised_at]", value)
        return
    }
    val range = dateRange(value)
    range.from?.let { parameters.append("work_search[date_from]", it.toString()) }
    range.to?.let { parameters.append("work_search[date_to]", it.toString()) }
}

private data class DateRange(val from: CalendarDate?, val to: CalendarDate?)

private val calendarDate = Regex("""([0-9]{4})(?:[-/]([0-9]{1,2})(?:[-/]([0-9]{1,2}))?)?""")
private val comparison = Regex("""(>=|<=|>|<|=|≥|≤)?\s*(.+)""")

/** 统一为包含首尾的日历日期，避免按设备时区换算或把严格大于误当作含当天。 */
private fun dateRange(input: String): DateRange {
    val error = "更新日期无效，请填 < 7 days、2024-01-01 或 2024-01-01~2024-12-31"
    fun period(text: String): ClosedRange<CalendarDate> {
        val match = requireNotNull(calendarDate.matchEntire(text.trim())) { error }
        val (year, month, day) = match.destructured
        val y = year.toInt()
        require(y in 1..9999) { error }
        if (month.isEmpty()) return CalendarDate.of(y, 1, 1)..CalendarDate.of(y, 12, 31)
        val m = month.toInt()
        require(m in 1..12) { error }
        val endDay = CalendarDate.lengthOfMonth(y, m)
        if (day.isEmpty()) return CalendarDate.of(y, m, 1)..CalendarDate.of(y, m, endDay)
        val d = day.toInt()
        require(d in 1..endDay) { error }
        val date = CalendarDate.of(y, m, d)
        return date..date
    }

    try {
        val parts = input.split("~", "～", "至", "..", limit = 2)
        if (parts.size == 2) {
            val from = period(parts.first()).start
            val to = period(parts.last()).endInclusive
            require(from <= to) { "更新日期的起始日不能晚于截止日" }
            return DateRange(from, to)
        }
        val (operator, value) = requireNotNull(comparison.matchEntire(parts.single())) { error }.destructured
        val dates = period(value)
        val from = dates.start
        val to = dates.endInclusive
        return when (operator) {
            ">" -> DateRange(to.plusDays(1).also { require(it.year <= 9999) { error } }, null)
            "<" -> DateRange(null, from.minusDays(1).also { require(it.year > 0) { error } })
            ">=", "≥" -> DateRange(from, null)
            "<=", "≤" -> DateRange(null, to)
            else -> DateRange(from, to)
        }
    } catch (invalid: IllegalArgumentException) {
        throw invalid
    } catch (invalid: Exception) {
        throw IllegalArgumentException(error, invalid)
    }
}
