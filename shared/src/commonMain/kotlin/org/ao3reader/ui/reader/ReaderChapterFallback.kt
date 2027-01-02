package org.ao3reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.ui.common.Sizes

@Composable
fun ReaderChapterPlaceholder(
    chapterNumber: Int,
    loading: Boolean,
    errorTitle: String?,
    errorDetail: String?,
    retryable: Boolean,
    /** 登录墙 / 人工验证的入口；非空时取代「重试」。 */
    primaryAction: (@Composable () -> Unit)? = null,
    onRetry: () -> Unit,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onToggleChrome: () -> Unit,
    footerHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val previousAction by rememberUpdatedState(onPrevious)
    val nextAction by rememberUpdatedState(onNext)
    val toggleAction by rememberUpdatedState(onToggleChrome)
    Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val width = size.width.toFloat()
                    when {
                        offset.x < width * 0.3f -> previousAction?.invoke()
                        offset.x > width * 0.7f -> nextAction?.invoke()
                        else -> toggleAction()
                    }
                }
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 56.dp, start = 24.dp, end = 24.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (loading || errorTitle != null) {
                    Box(
                        Modifier
                            .width(24.dp)
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = if (loading) "第 $chapterNumber 章加载中" else errorTitle.orEmpty(),
                        fontSize = 16.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!loading && !errorDetail.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = errorDetail,
                            Modifier.widthIn(max = 280.dp),
                            fontSize = 13.sp,
                            lineHeight = 21.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    when {
                        loading -> Unit
                        primaryAction != null -> {
                            Spacer(Modifier.height(16.dp))
                            primaryAction()
                        }
                        retryable -> {
                            Spacer(Modifier.height(16.dp))
                            ReaderChapterGateAction("重试", onRetry)
                        }
                        else -> Unit
                    }
                }
            }
            Text(
                text = "轻点左右两侧，翻到相邻章节",
                Modifier.fillMaxWidth(),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(
                Modifier.height(
                    footerHeight + 14.dp,
                ),
            )
        }
    }
}

/** 占位页上的唯一动作（重试 / 登录 / 继续验证）。 */
@Composable
fun ReaderChapterGateAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = Sizes.TouchTarget)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}
