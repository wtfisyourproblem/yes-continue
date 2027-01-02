package org.ao3reader.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.LocalEinkUi
import org.ao3reader.ui.common.rememberScrollFlipController

private val SelectionTranslationSecondary = Color(0xFF6B6B6B)
private val SelectionTranslationDivider = Color(0xFFDDDDDD)
private val SelectionTranslationInk = Color(0xFF1C1C1C)

internal fun translationParagraphs(text: String): List<String> =
    text.replace("\r\n", "\n").replace('\r', '\n')
        .split(Regex("\\n+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }

@Composable
internal fun ReaderSelectionTranslationSheet(
    state: SelectionTranslationState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.isOpen) return
    ReaderThoughtOverlay(onDismiss = onDismiss) {
        val maxHeight = (with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp().value.toInt() } * 0.7f).dp
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
            Row(
                Modifier.fillMaxWidth().height(50.dp).padding(start = 18.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "翻译",
                    Modifier.weight(1f),
                    color = ThoughtWine,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onDismiss) { Text("关闭", color = SelectionTranslationSecondary) }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = SelectionTranslationDivider)
            val scrollState = rememberScrollState()
            val flip = rememberScrollFlipController(scrollState, signature = state)
            val body: @Composable () -> Unit = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(scrollState)
                        .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp),
                ) {
                    SelectionTranslationBody(state, onRetry)
                }
            }
            if (LocalEinkUi.current.enabled) {
                EinkFlipFrame(flip, Modifier.fillMaxWidth().weight(1f, fill = false), wrapContent = true) { body() }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f, fill = false)) { body() }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = SelectionTranslationDivider)
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 12.dp)) {
                Text(
                    "译文来自当前设置的翻译源",
                    style = MaterialTheme.typography.bodySmall,
                    color = SelectionTranslationSecondary,
                )
            }
        }
    }
}

@Composable
private fun SelectionTranslationBody(
    state: SelectionTranslationState,
    onRetry: () -> Unit,
) {
    when (state) {
        SelectionTranslationState.Idle -> Unit
        is SelectionTranslationState.Loading -> {
            Column(Modifier.fillMaxWidth().heightIn(min = 80.dp)) {
                Text(
                    "正在翻译…",
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = SelectionTranslationSecondary,
                )
            }
        }
        is SelectionTranslationState.Error -> {
            Column(Modifier.fillMaxWidth().heightIn(min = 80.dp)) {
                Text(
                    state.message,
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = SelectionTranslationInk,
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) { Text("重试", color = ThoughtWine) }
            }
        }
        is SelectionTranslationState.Success -> {
            Text(
                "原文",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = SelectionTranslationSecondary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                state.text,
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = SelectionTranslationSecondary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            HorizontalDivider(
                Modifier.padding(top = 10.dp, bottom = 12.dp),
                color = SelectionTranslationDivider,
            )
            Text(
                "译文",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = SelectionTranslationSecondary,
            )
            Spacer(Modifier.height(4.dp))
            val paragraphs = translationParagraphs(state.translation)
            SelectionContainer {
                Column(Modifier.fillMaxWidth()) {
                    paragraphs.forEachIndexed { index, paragraph ->
                        if (index > 0) Spacer(Modifier.height(10.dp))
                        Text(
                            paragraph,
                            fontSize = 16.sp,
                            lineHeight = 27.sp,
                            color = SelectionTranslationInk,
                        )
                    }
                }
            }
        }
    }
}
