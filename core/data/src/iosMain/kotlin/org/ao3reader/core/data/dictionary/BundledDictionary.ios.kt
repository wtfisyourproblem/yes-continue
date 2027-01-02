@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.core.data.dictionary

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import okio.FileSystem
import okio.Path.Companion.toPath
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.iosAppDataDir
import org.ao3reader.core.data.platform.withSync
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.Foundation.NSBundle
import platform.Foundation.NSInputStream
import platform.Foundation.NSOutputStream
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.zlib.MAX_WBITS
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

private const val IO_CHUNK_SIZE = 64 * 1024

internal actual class BundledDictionary actual constructor(private val context: PlatformContext) {
    private val lock = PlatformLock()
    private var connection: SQLiteConnection? = null

    actual fun prepare() {
        lock.withSync {
            if (connection != null) return@withSync
        val shaPath = NSBundle.mainBundle.pathForResource("en-zh", ofType = "sha256")
            ?: error("Missing bundled dictionary manifest en-zh.sha256")
        val binPath = NSBundle.mainBundle.pathForResource("en-zh", ofType = "bin")
            ?: error("Missing bundled dictionary en-zh.bin")
        val digest = NSString.stringWithContentsOfFile(shaPath, encoding = NSUTF8StringEncoding, error = null)
            ?.trim().orEmpty()
        require(digest.matches(Regex("[0-9a-f]{64}"))) { "Invalid dictionary manifest" }

        val folder = "${iosAppDataDir()}/dictionary".toPath()
        FileSystem.SYSTEM.createDirectories(folder)
        val target = folder / "en-zh-$digest.sqlite"
        val targetPath = target.toString()
        if (!FileSystem.SYSTEM.exists(target) || sha256File(targetPath) != digest) {
            val pending = folder / "install.tmp"
            val pendingPath = pending.toString()
            try {
                val actual = gunzipFileWithSha256(binPath, pendingPath)
                require(actual == digest) { "Invalid dictionary data" }
                FileSystem.SYSTEM.atomicMove(pending, target)
            } finally {
                runCatching { FileSystem.SYSTEM.delete(pending, mustExist = false) }
            }
        }
        val conn = BundledSQLiteDriver().open(targetPath)
        try {
            val verStmt = conn.prepare("PRAGMA user_version")
            val version = try {
                if (verStmt.step()) verStmt.getLong(0).toInt() else 0
            } finally {
                verStmt.close()
            }
            require(version == 1) { "Unknown dictionary format" }
            connection = conn
        } finally {
            if (connection == null) runCatching { conn.close() }
        }
        // Clean up superseded dictionary versions.
        runCatching {
            FileSystem.SYSTEM.list(folder)
                .filter { it != target && it.name.startsWith("en-zh-") && it.name.endsWith(".sqlite") }
                .forEach { FileSystem.SYSTEM.delete(it, mustExist = false) }
        }
        }
    }

    actual fun find(key: String): List<DictionaryHit> = lock.withSync {
        prepare()
        val conn = checkNotNull(connection)
        try {
            val stmt = conn.prepare(
                """SELECT e.word, e.ipa, e.senses, k.alias
                   FROM lookup_keys k JOIN entries e ON e.id = k.entry_id
                   WHERE k.key = ? ORDER BY k.alias, e.id""",
            )
            try {
                stmt.bindText(1, key)
                buildList {
                    while (stmt.step()) {
                        val entry = DictionaryEntry(
                            headword = stmt.getText(0),
                            phonetic = stmt.getText(1),
                            senses = decodeSenses(stmt.getText(2)),
                        )
                        add(DictionaryHit(entry, alias = stmt.getLong(3) != 0L))
                    }
                }
            } finally {
                stmt.close()
            }
        } catch (error: SQLiteException) {
            // Force re-validation and reinstall from bundle on next query if the copy is corrupted.
            connection = null
            runCatching { conn.close() }
            throw error
        }
    }

    private fun sha256File(path: String): String? {
        val input = NSInputStream(uRL = NSURL.fileURLWithPath(path))
        input.open()
        return try {
            val buf = ByteArray(IO_CHUNK_SIZE)
            memScoped {
                val ctx = alloc<CC_SHA256_CTX>()
                CC_SHA256_Init(ctx.ptr)
                buf.usePinned { pinned ->
                    val raw = pinned.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>()
                    while (true) {
                        val read = input.read(raw, maxLength = buf.size.toULong()).toInt()
                        if (read < 0) return null
                        if (read == 0) break
                        CC_SHA256_Update(ctx.ptr, pinned.addressOf(0), read.toUInt())
                    }
                }
                val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
                CC_SHA256_Final(digest.refTo(0), ctx.ptr)
                digest.toHex()
            }
        } finally {
            input.close()
        }
    }

    private fun gunzipFileWithSha256(srcPath: String, dstPath: String): String {
        val input = NSInputStream(uRL = NSURL.fileURLWithPath(srcPath))
        val output = NSOutputStream(uRL = NSURL.fileURLWithPath(dstPath), append = false) ?: error("Cannot create $dstPath")
        input.open()
        output.open()
        return try {
            val inBuf = ByteArray(IO_CHUNK_SIZE)
            val outBuf = ByteArray(IO_CHUNK_SIZE)
            memScoped {
                val shaCtx = alloc<CC_SHA256_CTX>()
                CC_SHA256_Init(shaCtx.ptr)
                val stream = alloc<z_stream>()
                require(inflateInit2_(stream.ptr, MAX_WBITS + 16, "1.2.11", kotlinx.cinterop.sizeOf<z_stream>().toInt()) == Z_OK) {
                    "gunzip init failed"
                }
                try {
                    inBuf.usePinned { inPinned ->
                        outBuf.usePinned { outPinned ->
                            val inRaw = inPinned.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>()
                            var done = false
                            while (!done) {
                                val read = input.read(inRaw, maxLength = inBuf.size.toULong()).toInt()
                                if (read < 0) error("Failed reading dictionary archive")
                                if (read == 0) break
                                stream.next_in = inRaw
                                stream.avail_in = read.toUInt()
                                while (stream.avail_in > 0u) {
                                    stream.next_out = outPinned.addressOf(0).reinterpret()
                                    stream.avail_out = outBuf.size.toUInt()
                                    val rc = inflate(stream.ptr, 0)
                                    val produced = outBuf.size - stream.avail_out.toInt()
                                    if (produced > 0) {
                                        CC_SHA256_Update(shaCtx.ptr, outPinned.addressOf(0), produced.toUInt())
                                        var writtenTotal = 0
                                        while (writtenTotal < produced) {
                                            val w = output.write(
                                                outPinned.addressOf(writtenTotal).reinterpret(),
                                                maxLength = (produced - writtenTotal).toULong(),
                                            ).toInt()
                                            if (w <= 0) error("Failed writing dictionary file")
                                            writtenTotal += w
                                        }
                                    }
                                    when (rc) {
                                        Z_STREAM_END -> {
                                            done = true
                                            break
                                        }
                                        Z_OK -> Unit
                                        Z_BUF_ERROR -> break
                                        else -> error("gunzip failed: $rc")
                                    }
                                }
                            }
                            if (!done) error("Truncated dictionary archive")
                        }
                    }
                } finally {
                    inflateEnd(stream.ptr)
                }
                val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
                CC_SHA256_Final(digest.refTo(0), shaCtx.ptr)
                digest.toHex()
            }
        } finally {
            input.close()
            output.close()
        }
    }

    private fun UByteArray.toHex(): String {
        val hex = "0123456789abcdef"
        return buildString(size * 2) {
            for (b in this@toHex) {
                val v = b.toInt() and 0xFF
                append(hex[v ushr 4])
                append(hex[v and 0x0F])
            }
        }
    }
}
