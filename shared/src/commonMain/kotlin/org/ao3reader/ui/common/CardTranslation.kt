package org.ao3reader.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class CardTranslation(
    val summary: String? = null,
    val tags: List<String>? = null,
    val title: String? = null,
    val fandoms: List<String>? = null,
    val relationships: List<String>? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val showing: Boolean = true,
) {
    val hasResult: Boolean
        get() = summary != null || !tags.isNullOrEmpty() || title != null ||
            !fandoms.isNullOrEmpty() || !relationships.isNullOrEmpty()
}

fun workCardKey(workId: Long): String = "work:$workId"

data class TranslateButtonState(
    val loading: Boolean = false,
    val error: String? = null,
    val hasResult: Boolean = false,
    val showing: Boolean = true,
)

fun CardTranslation?.buttonState(): TranslateButtonState? = this?.let {
    TranslateButtonState(
        loading = it.loading,
        error = it.error,
        hasResult = it.hasResult,
        showing = it.showing,
    )
}

@Composable
fun TranslateButton(state: TranslateButtonState?, onClick: () -> Unit) {
    val loading = state?.loading == true
    val showingTranslation = state?.let { it.hasResult && it.showing } == true
    val label = when {
        loading -> "译中"
        state?.error != null -> "翻译失败"
        else -> "译"
    }
    val color = if (showingTranslation) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier
            .size(width = 40.dp, height = 22.dp)
            .clickable(enabled = !loading, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            ).copy(color = color),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(
                minFontSize = 8.sp,
                maxFontSize = 11.sp,
                stepSize = 0.5.sp,
            ),
        )
    }
}
