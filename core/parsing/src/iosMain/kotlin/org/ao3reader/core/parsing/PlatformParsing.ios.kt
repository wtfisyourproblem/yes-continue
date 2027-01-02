@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.ao3reader.core.parsing

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFStringConvertEncodingToNSStringEncoding
import platform.CoreFoundation.CFStringConvertIANACharSetNameToEncoding
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFStringEncodingInvalidId
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.NSData
import platform.Foundation.NSISOLatin1StringEncoding
import platform.Foundation.NSString
import platform.Foundation.NSUTF16BigEndianStringEncoding
import platform.Foundation.NSUTF16LittleEndianStringEncoding
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSWindowsCP1252StringEncoding
import platform.Foundation.create
import platform.zlib.MAX_WBITS
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

internal actual fun decodeBytesWithCharset(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charsetName: String,
    strict: Boolean,
): String? {
    if (offset < 0 || length < 0 || offset + length > bytes.size) return null
    if (length == 0) return ""
    val key = charsetName.trim().lowercase()
    if (key == "utf-8" || key == "utf8") {
        return runCatching {
            bytes.decodeToString(offset, offset + length, throwOnInvalidSequence = strict)
        }.getOrNull()
    }
    if (key == "utf-16le" || key == "utf16le" || key == "utf-16be" || key == "utf16be") {
        val littleEndian = key.endsWith("le")
        return decodeUtf16(bytes, offset, length, littleEndian, strict)
    }
    val nsEncoding = when (key) {
        "iso-8859-1", "iso8859-1", "latin1", "latin-1" -> NSISOLatin1StringEncoding
        "windows-1252", "cp1252" -> NSWindowsCP1252StringEncoding
        else -> {
            val cfName = CFStringCreateWithCString(kCFAllocatorDefault, charsetName.trim(), kCFStringEncodingUTF8)
                ?: return null
            try {
                val cfEnc = CFStringConvertIANACharSetNameToEncoding(cfName)
                if (cfEnc == kCFStringEncodingInvalidId) return null
                CFStringConvertEncodingToNSStringEncoding(cfEnc)
            } finally {
                CFRelease(cfName)
            }
        }
    }
    fun decodeSlice(start: Int, len: Int): String? = bytes.usePinned { pinned ->
        val data = NSData.create(bytes = pinned.addressOf(start), length = len.toULong())
        NSString.create(data = data, encoding = nsEncoding)?.toString()
    }
    val whole = decodeSlice(offset, length)
    if (whole != null || strict) return whole
    // Linear forward scanner for lenient decoding: avoids splitting multi-byte chars at arbitrary midpoints.
    val end = offset + length
    val out = StringBuilder(length)
    var cursor = offset
    while (cursor < end) {
        val remaining = end - cursor
        if (remaining > 1) {
            var chunkEnd = minOf(cursor + 512, end)
            if (chunkEnd < end) {
                var asciiPos = chunkEnd - 1
                while (asciiPos > cursor && (bytes[asciiPos].toInt() and 0xFF) >= 0x80) asciiPos--
                if (asciiPos >= cursor && (bytes[asciiPos].toInt() and 0xFF) < 0x80) {
                    chunkEnd = asciiPos + 1
                }
            }
            val chunkLen = chunkEnd - cursor
            val chunk = decodeSlice(cursor, chunkLen)
            if (chunk != null) {
                out.append(chunk)
                cursor = chunkEnd
                continue
            }
        }
        val b = bytes[cursor].toInt() and 0xFF
        if (b < 0x80) {
            val s = decodeSlice(cursor, 1)
            out.append(s ?: b.toChar())
            cursor += 1
            continue
        }
        var decoded: String? = null
        var consumed = 0
        for (cand in intArrayOf(2, 4, 3, 1)) {
            if (cand <= remaining) {
                val s = decodeSlice(cursor, cand)
                if (s != null) {
                    decoded = s
                    consumed = cand
                    break
                }
            }
        }
        if (decoded != null) {
            out.append(decoded)
            cursor += consumed
        } else {
            out.append('\uFFFD')
            cursor += 1
        }
    }
    return out.toString()
}

private fun decodeUtf16(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    littleEndian: Boolean,
    strict: Boolean,
): String? {
    if (strict && (length % 2 != 0)) return null
    val end = offset + length
    val pairEnd = end - (length % 2)
    val out = StringBuilder(length / 2 + 1)
    fun readUnit(pos: Int): Int {
        val b0 = bytes[pos].toInt() and 0xFF
        val b1 = bytes[pos + 1].toInt() and 0xFF
        return if (littleEndian) (b0 or (b1 shl 8)) else ((b0 shl 8) or b1)
    }
    var pos = offset
    while (pos < pairEnd) {
        val u = readUnit(pos).toChar()
        pos += 2
        when {
            u.isHighSurrogate() -> {
                if (pos < pairEnd) {
                    val low = readUnit(pos).toChar()
                    if (low.isLowSurrogate()) {
                        out.append(u)
                        out.append(low)
                        pos += 2
                    } else if (strict) {
                        return null
                    } else {
                        out.append('\uFFFD')
                    }
                } else if (strict) {
                    return null
                } else {
                    out.append('\uFFFD')
                }
            }
            u.isLowSurrogate() -> {
                if (strict) return null
                out.append('\uFFFD')
            }
            else -> out.append(u)
        }
    }
    if (pairEnd < end) {
        if (strict) return null
        out.append('\uFFFD')
    }
    return out.toString()
}

internal actual fun readZipEntries(
    bytes: ByteArray,
    maxEntryBytes: (normalizedName: String) -> Int?,
    onEntry: (normalizedName: String, data: ByteArray) -> Unit,
) {
    // Locate End of Central Directory (EOCD: 0x06054b50) scanning backward up to 64 KiB + 22 bytes.
    val minPos = (bytes.size - 65557).coerceAtLeast(0)
    var eocd = -1
    for (i in (bytes.size - 22) downTo minPos) {
        if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4B.toByte() &&
            bytes[i + 2] == 0x05.toByte() && bytes[i + 3] == 0x06.toByte()
        ) {
            eocd = i
            break
        }
    }
    require(eocd >= 0) { "无效的 EPUB 压缩包。" }
    var totalEntriesLong = zipU16(bytes, eocd + 10).toLong()
    var cdOffsetLong = zipU32(bytes, eocd + 16)
    // ZIP64 EOCD locator sits immediately before EOCD when 16/32-bit fields hit sentinel values.
    if ((totalEntriesLong == 0xFFFFL || cdOffsetLong == 0xFFFFFFFFL) &&
        eocd >= 20 && zipU32(bytes, eocd - 20) == 0x07064B50L
    ) {
        val z64Offset = zipU64(bytes, eocd - 12)
        require(z64Offset in 0L..(eocd - 20).toLong() && z64Offset + 56L <= bytes.size.toLong()) {
            "无效的 ZIP64 目录定位信息。"
        }
        val z64 = z64Offset.toInt()
        require(zipU32(bytes, z64) == 0x06064B50L) { "无效的 ZIP64 目录记录。" }
        totalEntriesLong = zipU64(bytes, z64 + 32)
        cdOffsetLong = zipU64(bytes, z64 + 48)
    }
    require(totalEntriesLong in 0L..Int.MAX_VALUE.toLong()) { "无效的 EPUB 目录表。" }
    require(cdOffsetLong in 0L..eocd.toLong()) { "无效的 EPUB 目录表。" }
    val totalEntries = totalEntriesLong.toInt()
    var cursor = cdOffsetLong.toInt()

    repeat(totalEntries) {
        require(cursor + 46 <= bytes.size) { "无效的 EPUB 目录表。" }
        require(zipU32(bytes, cursor) == 0x02014B50L) { "无效的 EPUB 目录表。" }
        val gpFlags = zipU16(bytes, cursor + 8)
        val method = zipU16(bytes, cursor + 10)
        val compressedSize32 = zipU32(bytes, cursor + 20)
        val uncompressedSize32 = zipU32(bytes, cursor + 24)
        val nameLen = zipU16(bytes, cursor + 28)
        val extraLen = zipU16(bytes, cursor + 30)
        val commentLen = zipU16(bytes, cursor + 32)
        val localHeaderOffset32 = zipU32(bytes, cursor + 42)
        val nameStart = cursor + 46
        require(nameStart + nameLen <= bytes.size) { "EPUB 文件名损坏。" }
        val extraStart = nameStart + nameLen
        require(extraStart + extraLen + commentLen <= bytes.size) { "无效的 EPUB 目录表。" }
        val rawName = decodeZipEntryName(bytes, nameStart, nameLen, utf8Flag = (gpFlags and 0x0800) != 0)

        var uncompressedSize = uncompressedSize32
        var compressedSize = compressedSize32
        var localHeaderOffset = localHeaderOffset32
        if (uncompressedSize32 == 0xFFFFFFFFL ||
            compressedSize32 == 0xFFFFFFFFL ||
            localHeaderOffset32 == 0xFFFFFFFFL
        ) {
            var ep = extraStart
            val extraEnd = extraStart + extraLen
            while (ep + 4 <= extraEnd) {
                val headerId = zipU16(bytes, ep)
                val fieldSize = zipU16(bytes, ep + 2)
                val dataPos = ep + 4
                val next = dataPos + fieldSize
                if (next > extraEnd) break
                if (headerId == 0x0001) {
                    var fp = dataPos
                    if (uncompressedSize32 == 0xFFFFFFFFL && fp + 8 <= next) {
                        uncompressedSize = zipU64(bytes, fp)
                        fp += 8
                    }
                    if (compressedSize32 == 0xFFFFFFFFL && fp + 8 <= next) {
                        compressedSize = zipU64(bytes, fp)
                        fp += 8
                    }
                    if (localHeaderOffset32 == 0xFFFFFFFFL && fp + 8 <= next) {
                        localHeaderOffset = zipU64(bytes, fp)
                    }
                    break
                }
                ep = next
            }
        }
        cursor = extraStart + extraLen + commentLen

        val name = rawName.replace('\\', '/')
        if (name.endsWith("/")) return@repeat
        val limit = maxEntryBytes(name) ?: return@repeat
        require(uncompressedSize in 0L..limit.toLong()) { "EPUB 中的单个文件过大。" }
        require(localHeaderOffset in 0L..(bytes.size - 30).toLong()) { "EPUB 本地头损坏。" }
        val lhOffset = localHeaderOffset.toInt()
        require(zipU32(bytes, lhOffset) == 0x04034B50L) { "EPUB 本地头标识错误。" }
        val lhNameLen = zipU16(bytes, lhOffset + 26)
        val lhExtraLen = zipU16(bytes, lhOffset + 28)
        val dataStartLong = localHeaderOffset + 30L + lhNameLen + lhExtraLen
        require(dataStartLong >= 0L && compressedSize >= 0L && dataStartLong + compressedSize <= bytes.size.toLong()) {
            "EPUB 条目数据越界。"
        }
        val dataStart = dataStartLong.toInt()
        val compSize = compressedSize.toInt()
        val decoded = when (method) {
            0 -> bytes.copyOfRange(dataStart, dataStart + compSize)
            8 -> inflateRawDeflate(bytes, dataStart, compSize, limit)
            else -> error("不支持的 EPUB 压缩方式：$method")
        }
        onEntry(name, decoded)
    }
}

private fun decodeZipEntryName(bytes: ByteArray, offset: Int, length: Int, utf8Flag: Boolean): String {
    runCatching {
        return bytes.decodeToString(offset, offset + length, throwOnInvalidSequence = true)
    }
    if (!utf8Flag) {
        decodeBytesWithCharset(bytes, offset, length, "GB18030", strict = true)?.let { return it }
        decodeBytesWithCharset(bytes, offset, length, "windows-1252", strict = true)?.let { return it }
    }
    return bytes.decodeToString(offset, offset + length)
}

private fun inflateRawDeflate(src: ByteArray, offset: Int, length: Int, limit: Int): ByteArray {
    if (length == 0) return ByteArray(0)
    val out = ByteBufferOut(minOf(limit, maxOf(4096, length * 2)))
    val chunk = ByteArray(16 * 1024)
    memScoped {
        val stream = alloc<z_stream>()
        val initRc = inflateInit2_(stream.ptr, -MAX_WBITS, "1.2.11", kotlinx.cinterop.sizeOf<z_stream>().toInt())
        require(initRc == Z_OK) { "EPUB 解压初始化失败。" }
        try {
            src.usePinned { srcPinned ->
                stream.next_in = srcPinned.addressOf(offset).reinterpret()
                stream.avail_in = length.toUInt()
                chunk.usePinned { dstPinned ->
                    while (true) {
                        stream.next_out = dstPinned.addressOf(0).reinterpret()
                        stream.avail_out = chunk.size.toUInt()
                        val rc = inflate(stream.ptr, 0)
                        val produced = chunk.size - stream.avail_out.toInt()
                        if (produced > 0) {
                            require(out.size + produced <= limit) { "EPUB 中的单个文件过大。" }
                            out.write(chunk, 0, produced)
                        }
                        when (rc) {
                            Z_STREAM_END -> break
                            Z_OK -> if (produced == 0 && stream.avail_in == 0u) {
                                error("EPUB 条目解压数据不完整或已损坏。")
                            }
                            Z_BUF_ERROR -> error("EPUB 条目解压数据不完整或已损坏。")
                            else -> error("EPUB 解压失败（zlib=$rc）。")
                        }
                    }
                }
            }
        } finally {
            inflateEnd(stream.ptr)
        }
    }
    return out.toByteArray()
}

private fun zipU16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun zipU32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFF) or
        ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFF) shl 24)

private fun zipU64(bytes: ByteArray, offset: Int): Long =
    (zipU32(bytes, offset) and 0xFFFFFFFFL) or
        ((zipU32(bytes, offset + 4) and 0xFFFFFFFFL) shl 32)
