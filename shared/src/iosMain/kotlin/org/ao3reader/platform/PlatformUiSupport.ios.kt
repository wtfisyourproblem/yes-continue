@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import kotlinx.cinterop.ExperimentalForeignApi
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.ReaderBodyFont
import platform.Foundation.NSBundle
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dateWithTimeIntervalSince1970

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val entry = remember { BackEntry(enabled = enabled, onBack = onBack) }
    SideEffect {
        entry.enabled = enabled
        entry.onBack = onBack
    }
    DisposableEffect(Unit) {
        IosBackDispatcher.register(entry)
        onDispose {
            IosBackDispatcher.unregister(entry)
        }
    }
}

actual fun formatEpochMediumDate(epochMillis: Long): String {
    val formatter = platform.Foundation.NSDateFormatter().apply {
        dateStyle = platform.Foundation.NSDateFormatterMediumStyle
        timeStyle = platform.Foundation.NSDateFormatterNoStyle
    }
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
}

actual fun localHourMinute(epochMillis: Long): Pair<Int, Int> {
    val cal = NSCalendar.currentCalendar
    val date = NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0)
    val comps = cal.components(NSCalendarUnitHour or NSCalendarUnitMinute, fromDate = date)
    return comps.hour.toInt() to comps.minute.toInt()
}

private val fontLock = PlatformLock()
private val cachedFontFamilies = mutableMapOf<ReaderBodyFont, FontFamily>()

private fun loadBundledFont(fileName: String, weight: FontWeight, style: FontStyle): androidx.compose.ui.text.font.Font? {
    val root = NSBundle.mainBundle.resourcePath ?: return null
    val data = NSData.dataWithContentsOfFile("$root/$fileName") ?: return null
    val bytes = data.toByteArray()
    if (bytes.isEmpty()) return null
    return runCatching { Font(identity = fileName, data = bytes, weight = weight, style = style) }.getOrNull()
}

actual fun loadPlatformFontFamily(context: PlatformContext, font: ReaderBodyFont): FontFamily =
    fontLock.withSync {
        cachedFontFamilies.getOrPut(font) {
            val fonts = when (font) {
                ReaderBodyFont.SOURCE_HAN_SERIF -> listOfNotNull(
                    loadBundledFont("source_han_serif_cn_regular.otf", FontWeight.Normal, FontStyle.Normal),
                )
                ReaderBodyFont.SOURCE_HAN_SANS -> listOfNotNull(
                    loadBundledFont("source_han_sans_cn_regular.otf", FontWeight.Normal, FontStyle.Normal),
                )
                ReaderBodyFont.CHARIS_SIL -> listOfNotNull(
                    loadBundledFont("charissil_regular.ttf", FontWeight.Normal, FontStyle.Normal),
                    loadBundledFont("charissil_bold.ttf", FontWeight.Bold, FontStyle.Normal),
                    loadBundledFont("charissil_italic.ttf", FontWeight.Normal, FontStyle.Italic),
                    loadBundledFont("charissil_bolditalic.ttf", FontWeight.Bold, FontStyle.Italic),
                )
                ReaderBodyFont.YRSA -> listOfNotNull(
                    loadBundledFont("yrsa_regular.ttf", FontWeight.Normal, FontStyle.Normal),
                    loadBundledFont("yrsa_bold.ttf", FontWeight.Bold, FontStyle.Normal),
                    loadBundledFont("yrsa_italic.ttf", FontWeight.Normal, FontStyle.Italic),
                    loadBundledFont("yrsa_bolditalic.ttf", FontWeight.Bold, FontStyle.Italic),
                )
                ReaderBodyFont.SYSTEM -> emptyList()
            }
            if (fonts.isNotEmpty()) FontFamily(fonts)
            else if (font == ReaderBodyFont.SOURCE_HAN_SANS) FontFamily.SansSerif
            else FontFamily.Serif
        }
    }
