package org.ao3reader.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun WineBanner(
    text: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** 普通提示允许折行；任务进度保持单行 + 省略号，避免底栏高度抖动。 */
    maxLines: Int = 1,
    /** 0f..1f；非 null 时在圆角内底边画一条 3dp 的静态进度线。 */
    progress: Float? = null,
    /** 右侧功能动作位：进度条放「取消」，下载汇总放「查看」。关闭键始终排在它之后。 */
    action: (@Composable () -> Unit)? = null,
    closeContentDescription: String = "关闭提示",
) {
    val onWine = MaterialTheme.colorScheme.onPrimary
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.primary,
        contentColor = onWine,
        shadowElevation = 6.dp,
    ) {
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 16.dp, end = 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = text,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.Medium,
                    color = onWine,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                action?.invoke()
                WineBannerClose(
                    onClick = onClose,
                    description = closeContentDescription,
                )
            }
            if (progress != null) {
                val fraction = progress.coerceIn(0f, 1f)
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(onWine.copy(alpha = 0.25f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(onWine),
                    )
                }
            }
        }
    }
}

@Composable
private fun WineBannerClose(
    onClick: () -> Unit,
    description: String,
) {
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .clickable(
                role = Role.Button,
                onClickLabel = description,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AppGlyph(
            kind = AppGlyphKind.Close,
            size = 20.dp,
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}
