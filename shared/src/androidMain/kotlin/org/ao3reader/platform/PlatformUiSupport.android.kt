package org.ao3reader.platform

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ReaderBodyFont
import java.util.Calendar

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}

actual fun formatEpochMediumDate(epochMillis: Long): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(epochMillis))

actual fun localHourMinute(epochMillis: Long): Pair<Int, Int> {
    val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
}

actual fun loadPlatformFontFamily(context: PlatformContext, font: ReaderBodyFont): FontFamily =
    when (font) {
        ReaderBodyFont.SOURCE_HAN_SANS -> FontFamily.SansSerif
        ReaderBodyFont.SYSTEM -> FontFamily.Default
        else -> FontFamily.Serif
    }
