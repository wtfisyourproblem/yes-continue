package org.ao3reader.core.parsing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

internal actual fun decodeBytesWithCharset(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charsetName: String,
    strict: Boolean,
): String? = runCatching {
    val charset = Charset.forName(charsetName)
    if (!strict) return@runCatching String(bytes, offset, length, charset)
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, offset, length))
        .toString()
}.getOrNull()

internal actual fun readZipEntries(
    bytes: ByteArray,
    maxEntryBytes: (normalizedName: String) -> Int?,
    onEntry: (normalizedName: String, data: ByteArray) -> Unit,
) {
    val buffered = try {
        readZipEntriesWithCharset(bytes, Charsets.UTF_8, maxEntryBytes)
    } catch (_: MalformedZipEntryNameException) {
        readZipEntriesWithCharset(bytes, Charset.forName("GB18030"), maxEntryBytes)
    }
    for ((name, data) in buffered) {
        onEntry(name, data)
    }
}

private class MalformedZipEntryNameException(cause: Throwable) : RuntimeException(cause)

private fun readZipEntriesWithCharset(
    bytes: ByteArray,
    charset: Charset,
    maxEntryBytes: (normalizedName: String) -> Int?,
): List<Pair<String, ByteArray>> {
    val entries = mutableListOf<Pair<String, ByteArray>>()
    ZipInputStream(ByteArrayInputStream(bytes), charset).use { zip ->
        while (true) {
            val entry = try {
                zip.nextEntry
            } catch (e: IllegalArgumentException) {
                throw MalformedZipEntryNameException(e)
            } ?: break
            val name = entry.name.replace('\\', '/')
            if (!entry.isDirectory) {
                val limit = maxEntryBytes(name)
                if (limit != null) {
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        total += read
                        require(total <= limit) { "EPUB 中的单个文件过大。" }
                        output.write(buffer, 0, read)
                    }
                    entries += name to output.toByteArray()
                }
            }
            zip.closeEntry()
        }
    }
    return entries
}
