package org.ao3reader.core.model

internal fun unicodeCodePointAt(text: CharSequence, index: Int): Int {
    val first = text[index]
    if (first.isHighSurrogate() && index + 1 < text.length) {
        val second = text[index + 1]
        if (second.isLowSurrogate()) {
            return 0x10000 + ((first.code - 0xD800) shl 10) + (second.code - 0xDC00)
        }
    }
    return first.code
}

internal fun unicodeCharCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

/** Parses `YYYY-MM-DD` to civil days since 1970-01-01 (Howard Hinnant algorithm). */
internal fun isoDateToEpochDay(iso: String): Long? {
    if (iso.length < 10 || iso[4] != '-' || iso[7] != '-') return null
    val y = iso.substring(0, 4).toIntOrNull() ?: return null
    val m = iso.substring(5, 7).toIntOrNull() ?: return null
    val d = iso.substring(8, 10).toIntOrNull() ?: return null
    if (m !in 1..12 || d !in 1..31) return null
    val maxDay = when (m) {
        2 -> if ((y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    if (d > maxDay) return null
    val yr = if (m <= 2) y - 1 else y
    val era = (if (yr >= 0) yr else yr - 399) / 400
    val yoe = yr - era * 400
    val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era.toLong() * 146097L + doe.toLong() - 719468L
}

internal fun daysBetweenIsoDates(startIso: String, endIso: String): Long? {
    val start = isoDateToEpochDay(startIso) ?: return null
    val end = isoDateToEpochDay(endIso) ?: return null
    return end - start
}

internal data class ParsedUrlParts(
    val scheme: String?,
    val host: String?,
    val rawPath: String?,
    val rawQuery: String?,
)

internal fun parseUrlParts(raw: String): ParsedUrlParts? {
    if (raw.isBlank() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
    val withoutFragment = raw.substringBefore('#')
    val schemeEnd = withoutFragment.indexOf("://")
    if (schemeEnd > 0) {
        val scheme = withoutFragment.substring(0, schemeEnd)
        if (!scheme.first().isLetter() || !scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) {
            return null
        }
        val afterScheme = withoutFragment.substring(schemeEnd + 3)
        val pathStart = afterScheme.indexOfFirst { it == '/' || it == '?' }
        val authority = if (pathStart >= 0) afterScheme.substring(0, pathStart) else afterScheme
        val rest = if (pathStart >= 0) afterScheme.substring(pathStart) else ""
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').takeIf { hostPort.contains(']') }?.plus("]")
        } else {
            hostPort.substringBefore(':')
        }?.takeIf { it.isNotBlank() }
        val qIdx = rest.indexOf('?')
        val path = if (qIdx >= 0) rest.substring(0, qIdx) else rest
        val query = if (qIdx >= 0) rest.substring(qIdx + 1) else null
        return ParsedUrlParts(scheme.lowercase(), host, path, query)
    }
    val qIdx = withoutFragment.indexOf('?')
    val path = if (qIdx >= 0) withoutFragment.substring(0, qIdx) else withoutFragment
    val query = if (qIdx >= 0) withoutFragment.substring(qIdx + 1) else null
    return ParsedUrlParts(null, null, path, query)
}

internal fun urlEncodeUtf8(value: String): String {
    val bytes = value.encodeToByteArray()
    val hex = "0123456789ABCDEF"
    return buildString(bytes.size * 2) {
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            when {
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '*'.code -> append(c.toChar())
                c == ' '.code -> append('+')
                else -> {
                    append('%')
                    append(hex[c ushr 4])
                    append(hex[c and 0x0F])
                }
            }
        }
    }
}

internal fun urlDecodeUtf8(value: String): String {
    val out = ByteArray(value.length)
    var outLen = 0
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        when (ch) {
            '+' -> {
                out[outLen++] = ' '.code.toByte()
                i++
            }
            '%' -> {
                require(i + 2 < value.length) { "Incomplete percent escape" }
                val hi = value[i + 1].digitToInt(16)
                val lo = value[i + 2].digitToInt(16)
                out[outLen++] = ((hi shl 4) or lo).toByte()
                i += 3
            }
            else -> {
                val utf = ch.toString().encodeToByteArray()
                for (b in utf) out[outLen++] = b
                i++
            }
        }
    }
    return out.decodeToString(0, outLen)
}
