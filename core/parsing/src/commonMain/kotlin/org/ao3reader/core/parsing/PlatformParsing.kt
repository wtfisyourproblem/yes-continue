package org.ao3reader.core.parsing

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.TextNode
import com.fleeksoft.ksoup.select.Elements

internal val Element.allElements: Elements get() = getAllElements()
internal val TextNode.wholeText: String get() = getWholeText()

internal expect fun decodeBytesWithCharset(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charsetName: String,
    strict: Boolean,
): String?

internal expect fun readZipEntries(
    bytes: ByteArray,
    maxEntryBytes: (normalizedName: String) -> Int?,
    onEntry: (normalizedName: String, data: ByteArray) -> Unit,
)

internal class IdentityBox<T : Any>(val value: T) {
    override fun equals(other: Any?): Boolean = other is IdentityBox<*> && other.value === value
    override fun hashCode(): Int = value.hashCode()
}

internal class ByteBufferOut(initialCapacity: Int = 4096) {
    private var buf = ByteArray(initialCapacity)
    var size: Int = 0
        private set

    fun write(src: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val needed = size + length
        if (needed > buf.size) {
            var next = buf.size.coerceAtLeast(64)
            while (next < needed) next *= 2
            buf = buf.copyOf(next)
        }
        src.copyInto(buf, destinationOffset = size, startIndex = offset, endIndex = offset + length)
        size = needed
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

internal fun asciiString(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
    val end = (offset + length).coerceAtMost(bytes.size)
    val len = (end - offset).coerceAtLeast(0)
    val chars = CharArray(len)
    for (i in 0 until len) {
        chars[i] = (bytes[offset + i].toInt() and 0xFF).toChar()
    }
    return chars.concatToString()
}

internal fun codePointAt(text: CharSequence, index: Int): Int {
    val first = text[index]
    if (first.isHighSurrogate() && index + 1 < text.length) {
        val second = text[index + 1]
        if (second.isLowSurrogate()) {
            return 0x10000 + ((first.code - 0xD800) shl 10) + (second.code - 0xDC00)
        }
    }
    return first.code
}

internal fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

internal fun urlDecodePercent(value: String): String {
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

internal fun resolveRelativeUrl(baseUrl: String, relative: String): String? {
    val rel = relative.trim()
    if (rel.isEmpty()) return baseUrl
    if (rel.startsWith("http://", true) || rel.startsWith("https://", true)) return rel
    val schemeEnd = baseUrl.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = baseUrl.substring(0, schemeEnd)
    if (rel.startsWith("//")) return "$scheme:$rel"
    val afterScheme = baseUrl.substring(schemeEnd + 3)
    val pathStart = afterScheme.indexOf('/')
    val authority = if (pathStart >= 0) afterScheme.substring(0, pathStart) else afterScheme
    val basePath = if (pathStart >= 0) {
        afterScheme.substring(pathStart).substringBefore('#').substringBefore('?')
    } else {
        "/"
    }
    val origin = "$scheme://$authority"
    if (rel.startsWith("/")) return "$origin$rel"
    if (rel.startsWith("?")) return "$origin$basePath$rel"
    if (rel.startsWith("#")) return "${baseUrl.substringBefore('#')}$rel"

    val relPath = rel.substringBefore('#').substringBefore('?')
    val suffix = rel.substring(relPath.length)
    val baseDir = basePath.substringBeforeLast('/', "")
    val combined = "$baseDir/$relPath".split('/')
    val stack = mutableListOf<String>()
    for (seg in combined) {
        when (seg) {
            "", "." -> Unit
            ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            else -> stack += seg
        }
    }
    val trailingSlash = if (relPath.endsWith("/") && stack.isNotEmpty()) "/" else ""
    return "$origin/${stack.joinToString("/")}$trailingSlash$suffix"
}
