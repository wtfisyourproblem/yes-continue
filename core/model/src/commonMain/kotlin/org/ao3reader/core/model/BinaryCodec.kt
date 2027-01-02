package org.ao3reader.core.model

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Pure Kotlin big-endian binary writer/reader wire-compatible with
 * `java.io.DataOutputStream` / `java.io.DataInputStream` (including Modified UTF-8 `writeUTF`/`readUTF`).
 */
internal class BinaryWriter(initialCapacity: Int = 256) {
    private var buffer = ByteArray(initialCapacity)
    var size: Int = 0
        private set

    private fun ensureCapacity(additional: Int) {
        val needed = size + additional
        if (needed <= buffer.size) return
        var next = buffer.size.coerceAtLeast(64)
        while (next < needed) next *= 2
        buffer = buffer.copyOf(next)
    }

    fun writeByte(value: Int) {
        ensureCapacity(1)
        buffer[size++] = value.toByte()
    }

    fun writeBoolean(value: Boolean) = writeByte(if (value) 1 else 0)

    fun writeInt(value: Int) {
        ensureCapacity(4)
        buffer[size++] = (value ushr 24).toByte()
        buffer[size++] = (value ushr 16).toByte()
        buffer[size++] = (value ushr 8).toByte()
        buffer[size++] = value.toByte()
    }

    fun writeFloat(value: Float) = writeInt(value.toBits())

    fun writeUTF(value: String) {
        var utfLen = 0
        for (i in value.indices) {
            val c = value[i].code
            utfLen += when {
                c in 0x0001..0x007F -> 1
                c > 0x07FF -> 3
                else -> 2
            }
        }
        require(utfLen <= 65535) { "UTF string too long: $utfLen" }
        ensureCapacity(2 + utfLen)
        buffer[size++] = (utfLen ushr 8).toByte()
        buffer[size++] = utfLen.toByte()
        for (i in value.indices) {
            val c = value[i].code
            when {
                c in 0x0001..0x007F -> buffer[size++] = c.toByte()
                c > 0x07FF -> {
                    buffer[size++] = (0xE0 or ((c shr 12) and 0x0F)).toByte()
                    buffer[size++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
                    buffer[size++] = (0x80 or (c and 0x3F)).toByte()
                }
                else -> {
                    buffer[size++] = (0xC0 or ((c shr 6) and 0x1F)).toByte()
                    buffer[size++] = (0x80 or (c and 0x3F)).toByte()
                }
            }
        }
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)
}

internal class BinaryReader(private val data: ByteArray) {
    private var pos = 0

    fun available(): Int = data.size - pos

    private fun readUnsignedByte(): Int {
        require(pos < data.size) { "Unexpected EOF" }
        return data[pos++].toInt() and 0xFF
    }

    fun readBoolean(): Boolean = readUnsignedByte() != 0

    fun readInt(): Int {
        require(pos + 4 <= data.size) { "Unexpected EOF" }
        val b0 = data[pos++].toInt() and 0xFF
        val b1 = data[pos++].toInt() and 0xFF
        val b2 = data[pos++].toInt() and 0xFF
        val b3 = data[pos++].toInt() and 0xFF
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    fun readFloat(): Float = Float.fromBits(readInt())

    fun readUTF(): String {
        val len = (readUnsignedByte() shl 8) or readUnsignedByte()
        require(pos + len <= data.size) { "Unexpected EOF in UTF string" }
        val end = pos + len
        val out = StringBuilder(len)
        while (pos < end) {
            val c = data[pos].toInt() and 0xFF
            when (c shr 4) {
                0, 1, 2, 3, 4, 5, 6, 7 -> {
                    pos++
                    out.append(c.toChar())
                }
                12, 13 -> {
                    require(pos + 2 <= end) { "Malformed UTF-8" }
                    val c2 = data[pos + 1].toInt() and 0xFF
                    require((c2 and 0xC0) == 0x80) { "Malformed UTF-8" }
                    pos += 2
                    out.append((((c and 0x1F) shl 6) or (c2 and 0x3F)).toChar())
                }
                14 -> {
                    require(pos + 3 <= end) { "Malformed UTF-8" }
                    val c2 = data[pos + 1].toInt() and 0xFF
                    val c3 = data[pos + 2].toInt() and 0xFF
                    require((c2 and 0xC0) == 0x80 && (c3 and 0xC0) == 0x80) { "Malformed UTF-8" }
                    pos += 3
                    out.append((((c and 0x0F) shl 12) or ((c2 and 0x3F) shl 6) or (c3 and 0x3F)).toChar())
                }
                else -> error("Malformed UTF-8")
            }
        }
        return out.toString()
    }
}

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeBase64(bytes: ByteArray): String = Base64.encode(bytes)

@OptIn(ExperimentalEncodingApi::class)
internal fun decodeBase64(value: String): ByteArray = Base64.decode(value)
