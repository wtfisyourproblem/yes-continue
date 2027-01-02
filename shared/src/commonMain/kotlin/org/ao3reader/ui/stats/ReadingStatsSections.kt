package org.ao3reader.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.ao3reader.core.data.repository.FinishedBook
import org.ao3reader.core.data.repository.FinishedStats
import org.ao3reader.core.data.repository.ReadingPreference
import org.ao3reader.core.data.repository.ReadingPreferences
import org.ao3reader.core.data.repository.TopReadWork
import org.ao3reader.ui.common.StatItem
import org.ao3reader.ui.common.readingDurationText
import org.ao3reader.ui.common.relativeTime

@Composable
fun ReadingTopWorks(
    works: List<TopReadWork>,
    onOpenWork: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val max = works.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    Column(modifier.fillMaxWidth()) {
        works.forEachIndexed { index, work ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (work.workExists) {
                            Modifier.clickable { onOpenWork(work.workId) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(top = if (index == 0) 4.dp else 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${index + 1}.",
                        Modifier.width(20.dp),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        work.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        readingDurationText(work.seconds),
                        Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
                Box(
                    Modifier
                        .padding(start = 20.dp, top = 5.dp)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(work.seconds.toFloat() / max)
                            .height(3.dp)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)),
                    )
                }
            }
        }
    }
}

@Composable
fun ReadingFinishedSummary(
    finished: FinishedStats,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        val labelStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatItem(
                "${finished.total} 篇",
                "读完",
                Modifier.weight(1f),
                labelStyle = labelStyle,
                horizontalAlignment = Alignment.CenterHorizontally,
            )
            StatItem(
                "${finished.thisYear} 篇",
                "今年",
                Modifier.weight(1f),
                labelStyle = labelStyle,
                horizontalAlignment = Alignment.CenterHorizontally,
            )
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatItem(
                "${finished.thisMonth} 篇",
                "本月",
                Modifier.weight(1f),
                labelStyle = labelStyle,
                horizontalAlignment = Alignment.CenterHorizontally,
            )
            StatItem(
                "${finished.caughtUp} 篇",
                "追平",
                Modifier.weight(1f),
                labelStyle = labelStyle,
                horizontalAlignment = Alignment.CenterHorizontally,
            )
        }
    }
}

@Composable
fun ReadingRecentFinished(
    books: List<FinishedBook>,
    onOpenWork: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        books.forEach { book ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpenWork(book.id) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    book.title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    relativeTime(book.finishedAt),
                    Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun ReadingPreferencesSection(
    preferences: ReadingPreferences,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        PreferenceGroup("Fandom", preferences.fandoms)
        PreferenceGroup("Relationship", preferences.relationships)
        PreferenceGroup("作者", preferences.authors)
        PreferenceGroup("Additional Tags", preferences.additionalTags)
        PreferenceGroup("语言", preferences.languages)
    }
}

@Composable
private fun PreferenceGroup(label: String, items: List<ReadingPreference>) {
    if (items.isEmpty()) return
    Text(
        label,
        Modifier.padding(top = 10.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Bold,
        ),
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
    )
    items.forEach { item ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                item.label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .padding(start = 10.dp)
                    .width(72.dp)
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(item.share.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)),
                )
            }
            Text(
                "${(item.share * 100).roundToInt()}%",
                Modifier.width(40.dp),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
    }
}
