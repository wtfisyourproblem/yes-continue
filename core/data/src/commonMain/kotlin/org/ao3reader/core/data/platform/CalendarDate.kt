package org.ao3reader.core.data.platform

/** Pure Kotlin proleptic Gregorian calendar date (`YYYY-MM-DD`), replacing `java.time.LocalDate`. */
data class CalendarDate(
    val year: Int,
    val month: Int,
    val day: Int,
) : Comparable<CalendarDate> {
    init {
        require(year in 1..9999 && month in 1..12 && day in 1..lengthOfMonth(year, month)) {
            "Invalid date: $year-$month-$day"
        }
    }

    /** ISO-8601 day of week: 1 = Monday .. 7 = Sunday. */
    val dayOfWeekValue: Int
        get() = (((toEpochDay() + 3L).mod(7L)).toInt()) + 1

    fun lengthOfMonth(): Int = lengthOfMonth(year, month)

    fun withDayOfMonth(newDay: Int): CalendarDate = CalendarDate(year, month, newDay)

    fun plusDays(days: Long): CalendarDate = fromEpochDay(toEpochDay() + days)

    fun minusDays(days: Long): CalendarDate = fromEpochDay(toEpochDay() - days)

    fun plusWeeks(weeks: Long): CalendarDate = plusDays(weeks * 7L)

    fun minusWeeks(weeks: Long): CalendarDate = minusDays(weeks * 7L)

    fun plusMonths(months: Long): CalendarDate {
        val total = year.toLong() * 12L + (month - 1).toLong() + months
        val newYear = total.floorDiv(12L).toInt()
        val newMonth = total.mod(12L).toInt() + 1
        val newDay = minOf(day, lengthOfMonth(newYear, newMonth))
        return CalendarDate(newYear, newMonth, newDay)
    }

    fun minusMonths(months: Long): CalendarDate = plusMonths(-months)

    fun plusYears(years: Long): CalendarDate {
        val newYear = (year.toLong() + years).toInt()
        val newDay = minOf(day, lengthOfMonth(newYear, month))
        return CalendarDate(newYear, month, newDay)
    }

    fun minusYears(years: Long): CalendarDate = plusYears(-years)

    fun startOfWeekMonday(): CalendarDate = minusDays((dayOfWeekValue - 1).toLong())

    fun daysUntil(other: CalendarDate): Long = other.toEpochDay() - toEpochDay()

    fun toEpochDay(): Long {
        val yr = if (month <= 2) year - 1 else year
        val era = (if (yr >= 0) yr else yr - 399) / 400
        val yoe = yr - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era.toLong() * 146097L + doe.toLong() - 719468L
    }

    override fun compareTo(other: CalendarDate): Int {
        if (year != other.year) return year.compareTo(other.year)
        if (month != other.month) return month.compareTo(other.month)
        return day.compareTo(other.day)
    }

    override fun toString(): String =
        "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    companion object {
        fun now(): CalendarDate = currentCalendarDate()

        fun of(year: Int, month: Int, day: Int): CalendarDate = CalendarDate(year, month, day)

        fun parse(iso: String): CalendarDate {
            val trimmed = iso.trim()
            require(trimmed.length >= 10 && trimmed[4] == '-' && trimmed[7] == '-') { "Invalid ISO date: $iso" }
            val y = trimmed.substring(0, 4).toInt()
            val m = trimmed.substring(5, 7).toInt()
            val d = trimmed.substring(8, 10).toInt()
            return CalendarDate(y, m, d)
        }

        fun isLeapYear(year: Int): Boolean =
            (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

        fun lengthOfMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (isLeapYear(year)) 29 else 28
            4, 6, 9, 11 -> 30
            1, 3, 5, 7, 8, 10, 12 -> 31
            else -> throw IllegalArgumentException("Invalid month: $month")
        }

        fun fromEpochDay(epochDay: Long): CalendarDate {
            val z = epochDay + 719468L
            val era = (if (z >= 0) z else z - 146096L) / 146097L
            val doe = (z - era * 146097L).toInt()
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val y = yoe + era.toInt() * 400
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = doy - (153 * mp + 2) / 5 + 1
            val m = mp + if (mp < 10) 3 else -9
            val finalYear = y + if (m <= 2) 1 else 0
            return CalendarDate(finalYear, m, d)
        }
    }
}
