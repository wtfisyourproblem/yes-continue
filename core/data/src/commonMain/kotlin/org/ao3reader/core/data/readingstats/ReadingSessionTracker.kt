package org.ao3reader.core.data.readingstats

import org.ao3reader.core.data.platform.calendarDateStartMillis
import org.ao3reader.core.data.platform.elapsedRealtimeMs
import org.ao3reader.core.data.platform.epochMillisToCalendarDate
import org.ao3reader.core.model.currentTimeMillis

data class ReadingSlice(val day: String, val seconds: Int)

class ReadingSessionTracker(
    private val nowWall: () -> Long = ::currentTimeMillis,
    private val nowElapsed: () -> Long = ::elapsedRealtimeMs,
) {
    private companion object {
        const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L
        const val MIN_SEGMENT_SECONDS = 10
    }

    private var active = false
    private var segmentStartElapsed = 0L
    private var segmentStartWall = 0L
    private var lastActivityElapsed = 0L

    private val pending = LinkedHashMap<String, Int>()

    private var segmentPersisted = false

    val isActive: Boolean get() = active

    fun setActive(value: Boolean): List<ReadingSlice> {
        if (value == active) return emptyList()
        val nowE = nowElapsed()
        val nowW = nowWall()
        if (value) {
            active = true
            segmentStartElapsed = nowE
            segmentStartWall = nowW
            lastActivityElapsed = nowE
            pending.clear()
            segmentPersisted = false
            return emptyList()
        }
        accrue(nowE)
        active = false
        return takeSegmentEnd()
    }

    fun noteActivity(): List<ReadingSlice> {
        if (!active) return emptyList()
        val nowE = nowElapsed()
        val nowW = nowWall()
        val idle = nowE - lastActivityElapsed >= IDLE_TIMEOUT_MS
        accrue(nowE)
        if (!idle) {
            lastActivityElapsed = nowE
            return emptyList()
        }
        val out = takeSegmentEnd()
        segmentStartElapsed = nowE
        segmentStartWall = nowW
        lastActivityElapsed = nowE
        pending.clear()
        segmentPersisted = false
        return out
    }

    fun checkpoint(): List<ReadingSlice> {
        if (!active) return emptyList()
        accrue(nowElapsed())
        if (pending.values.sum() < MIN_SEGMENT_SECONDS) return emptyList()
        segmentPersisted = true
        return drain()
    }

    private fun accrue(limitElapsed: Long) {
        if (!active) return
        val capped = minOf(limitElapsed, lastActivityElapsed + IDLE_TIMEOUT_MS)
        val deltaMs = capped - segmentStartElapsed
        if (deltaMs < 1000L) return
        val seconds = (deltaMs / 1000L).toInt()
        val wallStart = segmentStartWall
        val wallEnd = wallStart + seconds * 1000L
        splitByDay(wallStart, wallEnd)
        segmentStartElapsed += seconds * 1000L
        segmentStartWall = wallEnd
    }

    private fun splitByDay(wallStart: Long, wallEnd: Long) {
        var cursor = wallStart
        while (cursor < wallEnd) {
            val date = epochMillisToCalendarDate(cursor)
            val nextMidnight = calendarDateStartMillis(date.plusDays(1))
            val chunkEnd = if (nextMidnight > cursor) minOf(wallEnd, nextMidnight) else wallEnd
            val seconds = ((chunkEnd - cursor) / 1000L).toInt()
            if (seconds > 0) {
                val key = date.toString()
                pending[key] = (pending[key] ?: 0) + seconds
            }
            if (chunkEnd <= cursor) break
            cursor = chunkEnd
        }
    }

    private fun takeSegmentEnd(): List<ReadingSlice> {
        val total = pending.values.sum()
        val out = if (total >= MIN_SEGMENT_SECONDS || segmentPersisted) {
            drain()
        } else {
            pending.clear()
            emptyList()
        }
        segmentPersisted = false
        return out
    }

    private fun drain(): List<ReadingSlice> {
        if (pending.isEmpty()) return emptyList()
        val out = pending.map { ReadingSlice(it.key, it.value) }
        pending.clear()
        return out
    }
}
