package org.ao3reader.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.data.platform.CalendarDate
import org.ao3reader.core.data.repository.ReadingBucket
import org.ao3reader.core.data.repository.ReadingCalendarDay
import org.ao3reader.ui.common.readingDurationText

private fun dataInk(alpha: Float): Color = Color(0xFF121212).copy(alpha = alpha)

@Composable
fun ReadingStatsBarChart(
    buckets: List<ReadingBucket>,
    selectedKey: String?,
    onSelect: (ReadingBucket) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return
    val max = buckets.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val today = CalendarDate.now().toString()
    val rows = if (buckets.size > 7) splitEvenly(buckets, 2) else listOf(buckets)
    val columns = rows.maxOf { it.size }.coerceAtLeast(1)
    val rowHeight = if (rows.size == 1) 132.dp else 104.dp
    val maxBarHeight = if (rows.size == 1) 96f else 62f

    Column(
        modifier.fillMaxWidth().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (rows.size == 1) 0.dp else 12.dp),
    ) {
        rows.forEach { rowBuckets ->
            Row(
                Modifier.fillMaxWidth().height(rowHeight),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowBuckets.forEach { bucket ->
                    BarCell(
                        bucket = bucket,
                        highlighted = bucket.seconds > 0 && (
                            bucket.key == selectedKey ||
                                (selectedKey == null && bucket.key == today)
                            ),
                        max = max,
                        maxBarHeight = maxBarHeight,
                        onSelect = onSelect,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - rowBuckets.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BarCell(
    bucket: ReadingBucket,
    highlighted: Boolean,
    max: Int,
    maxBarHeight: Float,
    onSelect: (ReadingBucket) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxHeight()
            .clickable { onSelect(bucket) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Box(
            Modifier
                .width(24.dp)
                .height(
                    if (bucket.seconds <= 0) {
                        1.dp
                    } else {
                        (maxBarHeight * bucket.seconds / max).coerceAtLeast(3f).dp
                    },
                )
                .background(
                    when {
                        bucket.seconds <= 0 -> dataInk(0.18f)
                        highlighted -> MaterialTheme.colorScheme.primary
                        else -> dataInk(0.35f)
                    },
                ),
        )
        Text(
            bucket.label,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun <T> splitEvenly(items: List<T>, parts: Int): List<List<T>> {
    val perRow = (items.size + parts - 1) / parts
    return items.chunked(perRow.coerceAtLeast(1))
}

@Composable
fun ReadingStatsMonthHeatmap(
    buckets: List<ReadingBucket>,
    selectedKey: String?,
    onSelect: (ReadingBucket) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return
    val firstDate = runCatching { CalendarDate.parse(buckets.first().key) }.getOrNull() ?: return
    val leading = firstDate.dayOfWeekValue - 1
    val cells: List<ReadingBucket?> = List(leading) { null } + buckets
    val rows = (cells.size + 6) / 7
    val max = buckets.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val today = CalendarDate.now().toString()

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
                Text(
                    label,
                    Modifier.weight(1f),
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
        }
        Column(
            Modifier.padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(rows) { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    repeat(7) { column ->
                        val bucket = cells.getOrNull(row * 7 + column)
                        if (bucket == null) {
                            Spacer(Modifier.weight(1f).height(36.dp))
                        } else {
                            val selected = bucket.key == selectedKey
                            val isToday = bucket.key == today
                            val filledWine = bucket.seconds > 0 && (
                                selected || (selectedKey == null && isToday)
                                )
                            val outlinedWine = !filledWine && (selected || isToday)
                            val intensity = if (bucket.seconds > 0) {
                                intensity(bucket.seconds, max)
                            } else {
                                0f
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clickable { onSelect(bucket) }
                                    .background(
                                        when {
                                            filledWine -> MaterialTheme.colorScheme.primary
                                            intensity > 0f -> dataInk(intensity)
                                            else -> dataInk(0.08f)
                                        },
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (outlinedWine) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.Transparent
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun intensity(seconds: Int, max: Int): Float {
    val ratio = seconds.toFloat() / max.coerceAtLeast(1)
    return when {
        ratio < 0.34f -> 0.15f
        ratio < 0.67f -> 0.30f
        else -> 0.50f
    }
}

@Composable
fun ReadingBucketCaption(bucket: ReadingBucket?, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(22.dp).padding(top = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (bucket != null) {
            Text(
                "${bucketDateLabel(bucket.key)} · ${readingDurationText(bucket.seconds)} · " +
                    "${bucket.works} 篇",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun bucketDateLabel(key: String): String = runCatching {
    when (key.length) {
        10 -> {
            val date = CalendarDate.parse(key)
            "${date.month}月${date.day}日"
        }

        7 -> "${key.substring(0, 4)}年${key.substring(5, 7).trimStart('0')}月"
        else -> "${key}年"
    }
}.getOrDefault(key)

@Composable
fun ReadingStreakCalendar(days: List<ReadingCalendarDay>, modifier: Modifier = Modifier) {
    if (days.isEmpty()) return
    val leading = days.first().date.dayOfWeekValue - 1
    val cells: List<ReadingCalendarDay?> = List(leading) { null } + days
    val rows = (cells.size + 6) / 7
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
                Text(
                    label,
                    Modifier.weight(1f),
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
        }
        Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(rows) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(7) { column ->
                        val day = cells.getOrNull(row * 7 + column)
                        Box(
                            Modifier
                                .weight(1f)
                                .height(8.dp)
                                .background(
                                    when {
                                        day == null -> Color.Transparent
                                        day.valid -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                        else -> dataInk(0.15f)
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}
