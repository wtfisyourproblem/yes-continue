package org.ao3reader.ui.common

fun readingDurationText(seconds: Int): String {
    if (seconds <= 0) return "0 分"
    return when {
        seconds < 60 -> "$seconds 秒"
        seconds < 3600 -> "${seconds / 60} 分"
        else -> {
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            if (minutes == 0) "$hours 小时" else "$hours 小时 $minutes 分"
        }
    }
}
