package org.ao3reader.ui.common

import org.ao3reader.platform.IosBackDispatcher
import org.ao3reader.platform.PlatformBackHandler
import org.ao3reader.platform.iosEdgeSwipeBack
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SheetShell(
    title: String,
    onDismiss: () -> Unit,
    imePadding: Boolean = false,
    completeLabel: String = "完成",
    completeEnabled: Boolean = true,
    onBack: () -> Unit = onDismiss,
    actions: @Composable RowScope.() -> Unit = {},
    subHeader: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PlatformBackHandler { onBack() }
    Surface(
        Modifier.fillMaxSize().iosEdgeSwipeBack { IosBackDispatcher.dispatchTop() },
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .then(if (imePadding) Modifier.imePadding() else Modifier),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = Inset.Page, end = Inset.Page, top = 16.dp, bottom = 10.dp)
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    actions()
                    // 「重置」「完成」同为 14sp / 20sp Medium，同一行垂直居中，基线一致。
                    TopTextAction(
                        completeLabel,
                        onClick = onDismiss,
                        enabled = completeEnabled,
                        trailing = true,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                subHeader?.invoke()
                val scrollState = rememberScrollState()
                val flip = rememberScrollFlipController(scrollState)
                EinkFlipFrame(flip, Modifier.weight(1f)) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = Inset.Page, vertical = 6.dp),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}
