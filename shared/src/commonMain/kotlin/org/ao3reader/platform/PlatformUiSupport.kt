@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package org.ao3reader.platform

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.epochMillisToCalendarDate
import org.ao3reader.core.model.ReaderBodyFont
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.uuid.Uuid

val LocalPlatformContext = staticCompositionLocalOf<PlatformContext> {
    error("LocalPlatformContext not provided")
}

internal class BackEntry(
    enabled: Boolean,
    onBack: () -> Unit,
) {
    var enabled by mutableStateOf(enabled)
    var onBack: () -> Unit = onBack
}

internal object IosBackDispatcher {
    private val entries = mutableStateListOf<BackEntry>()

    fun register(entry: BackEntry) {
        if (entry !in entries) {
            entries.add(entry)
        }
    }

    fun unregister(entry: BackEntry) {
        entries.remove(entry)
    }

    fun hasEnabled(): Boolean = entries.any { it.enabled }

    fun dispatchTop(): Boolean {
        for (i in entries.lastIndex downTo 0) {
            val entry = entries[i]
            if (entry.enabled) {
                entry.onBack()
                return true
            }
        }
        return false
    }
}

internal fun Modifier.iosEdgeSwipeBack(
    enabled: Boolean = true,
    onSwipeBack: () -> Unit,
): Modifier {
    if (!isIosPlatform || !enabled) return this
    return this.pointerInput(enabled, onSwipeBack) {
        val edgeWidthPx = 22.dp.toPx()
        val thresholdPx = 64.dp.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x > edgeWidthPx) return@awaitEachGesture
            var totalDx = 0f
            var totalDy = 0f
            var trackingHorizontal = false
            var triggered = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (trackingHorizontal) change.consume()
                    break
                }
                val dx = change.position.x - change.previousPosition.x
                val dy = change.position.y - change.previousPosition.y
                totalDx += dx
                totalDy += dy
                if (!trackingHorizontal) {
                    if (abs(totalDx) > slop && totalDx > 0f && abs(totalDx) > abs(totalDy) * 1.2f) {
                        trackingHorizontal = true
                    } else if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) {
                        break
                    } else if (totalDx < -slop) {
                        break
                    }
                }
                if (trackingHorizontal) {
                    change.consume()
                    if (!triggered && totalDx >= thresholdPx) {
                        triggered = true
                        onSwipeBack()
                    }
                }
            }
        }
    }
}

@Composable
expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)

expect fun localHourMinute(epochMillis: Long): Pair<Int, Int>

/** 与 Android `DateFormat.getDateInstance(DateFormat.MEDIUM)` 同口径的本地化日期。 */
expect fun formatEpochMediumDate(epochMillis: Long): String

expect fun loadPlatformFontFamily(context: PlatformContext, font: ReaderBodyFont): FontFamily

fun formatEpochYmd(epochMillis: Long): String =
    epochMillisToCalendarDate(epochMillis).toString()

fun formatEpochMdHm(epochMillis: Long): String {
    val d = epochMillisToCalendarDate(epochMillis)
    val (h, m) = localHourMinute(epochMillis)
    return "${d.month.toString().padStart(2, '0')}-${d.day.toString().padStart(2, '0')} " +
        "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
}

fun formatEpochYmdHm(epochMillis: Long): String {
    val d = epochMillisToCalendarDate(epochMillis)
    val (h, m) = localHourMinute(epochMillis)
    return "$d ${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
}

fun formatEpochHm(epochMillis: Long): String {
    val (h, m) = localHourMinute(epochMillis)
    return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
}

fun formatIntWithCommas(value: Int): String = formatLongWithCommas(value.toLong())

fun formatLongWithCommas(value: Long): String {
    val negative = value < 0
    val digits = abs(value).toString()
    val sb = StringBuilder(digits.length + digits.length / 3 + 1)
    if (negative) sb.append('-')
    for (i in digits.indices) {
        if (i > 0 && (digits.length - i) % 3 == 0) sb.append(',')
        sb.append(digits[i])
    }
    return sb.toString()
}

fun formatFloatFixed(value: Float, decimals: Int = 1): String {
    if (value.isNaN() || value.isInfinite()) return "0"
    val factor = 10.0.pow(decimals).toLong()
    val scaled = (value.toDouble() * factor).roundToLong()
    val negative = scaled < 0
    val absScaled = abs(scaled)
    val whole = absScaled / factor
    val frac = absScaled % factor
    return buildString {
        if (negative) append('-')
        append(whole)
        if (decimals > 0) {
            append('.')
            append(frac.toString().padStart(decimals, '0'))
        }
    }
}

fun urlEncodeSegment(input: String): String {
    val bytes = input.encodeToByteArray()
    val hex = "0123456789ABCDEF"
    return buildString(bytes.size * 2) {
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) {
                append(c.toChar())
            } else {
                append('%')
                append(hex[c ushr 4])
                append(hex[c and 0x0F])
            }
        }
    }
}

fun randomUuidString(): String = Uuid.random().toString()
