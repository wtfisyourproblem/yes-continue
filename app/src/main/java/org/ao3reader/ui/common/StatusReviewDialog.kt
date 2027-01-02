package org.ao3reader.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

data class StatusReviewSection(
    val title: String,
    val summary: String,
    val lines: List<String> = emptyList(),
    val risk: Boolean = false,
    val initiallyExpanded: Boolean = false,
)

data class StatusReviewState(
    val title: String,
    val sections: List<StatusReviewSection>,
    val notices: List<String> = emptyList(),
    val confirmLabel: String = "确认",
    val dismissLabel: String? = "暂不处理",
    val confirmDanger: Boolean = false,
    val secondaryDangerLabel: String? = null,
    val onSecondaryDanger: (() -> Unit)? = null,
    val requireAckText: String? = null,
    val needsNotificationPermission: Boolean = false,
    val onConfirm: (() -> Unit)? = null,
)

@Composable
fun StatusReviewDialog(
    state: StatusReviewState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasConfirm = state.onConfirm != null
    val hasSecondary = state.secondaryDangerLabel != null && state.onSecondaryDanger != null
    var ackChecked by remember(state) { mutableStateOf(false) }
    val confirmEnabled = !hasConfirm || state.requireAckText == null || ackChecked

    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val dialogWidth = minOf(screenWidth * 0.92f, 400.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .width(dialogWidth)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .border(
                        Spacing.Hair,
                        MaterialTheme.colorScheme.outlineVariant,
                        MaterialTheme.shapes.extraLarge,
                    )
                    .pointerInput(Unit) { detectTapGestures { } },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp,
            ) {
                Column(
                    Modifier.padding(
                        start = Inset.Page,
                        end = Inset.Page,
                        top = 18.dp,
                        bottom = 12.dp,
                    ),
                ) {
                    DialogHeading(state.title)
                    Box(Modifier.height(10.dp))

                    val reviewSections = remember(state.sections) {
                        state.sections.map {
                            UpdateReviewSection(
                                title = it.title,
                                summary = it.summary,
                                lines = it.lines,
                                risk = it.risk,
                                initiallyExpanded = it.initiallyExpanded,
                            )
                        }
                    }
                    var expanded by remember(state) {
                        mutableStateOf(reviewSections.filter { it.initiallyExpanded }.map { it.title }.toSet())
                    }
                    BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                        val noticeLimit = maxHeight * 0.5f
                        Column {
                            LazyColumn(Modifier.weight(1f, fill = false)) {
                                reviewSections.forEach { section ->
                                    val open = section.title in expanded
                                    item(key = section.title) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        ReviewHeader(section, open) {
                                            expanded = if (open) expanded - section.title else expanded + section.title
                                        }
                                    }
                                    if (open) {
                                        items(section.lines.size, key = { "${section.title}-$it" }) { index ->
                                            Text(
                                                section.lines[index],
                                                modifier = Modifier.padding(horizontal = 8.dp)
                                                    .padding(bottom = if (index == section.lines.lastIndex) 12.dp else 4.dp),
                                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 21.sp),
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                                item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
                            }
                            if (state.notices.isNotEmpty()) {
                                Column(
                                    Modifier
                                        .heightIn(max = noticeLimit)
                                        .verticalScroll(rememberScrollState())
                                        .padding(top = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    state.notices.forEach { text ->
                                        Text(
                                            text = text,
                                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            state.requireAckText?.let { ackText ->
                                Box(Modifier.padding(top = 8.dp)) {
                                    DialogCheckRow(
                                        label = ackText,
                                        checked = ackChecked,
                                        onCheckedChange = { ackChecked = it },
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = if (hasSecondary) Arrangement.SpaceBetween else Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasSecondary) {
                            TextButton(
                                onClick = { state.onSecondaryDanger?.invoke() },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                            ) {
                                Text(
                                    state.secondaryDangerLabel.orEmpty(),
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (hasConfirm && state.dismissLabel != null) {
                                TextButton(
                                    onClick = onDismiss,
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                ) {
                                    Text(state.dismissLabel)
                                }
                            }
                            TextButton(
                                onClick = if (hasConfirm) onConfirm else onDismiss,
                                enabled = confirmEnabled,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = if (state.confirmDanger) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                ),
                            ) {
                                Text(if (hasConfirm) state.confirmLabel else "知道了")
                            }
                        }
                    }
                }
            }
        }
    }
}
