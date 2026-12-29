package org.ao3reader.core.data.image

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.ao3reader.core.data.db.ChapterImageEntity
import org.ao3reader.core.model.ParsedImage
import java.io.File
import java.util.concurrent.TimeUnit

class ImageStore(context: Context) {
    private val root = File(context.applicationContext.filesDir, "chapter_images")

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(org.ao3reader.core.data.online.SiteEndpoint.interceptor)
        .addNetworkInterceptor(org.ao3reader.core.data.online.SiteEndpoint.interceptor)
        .build()

    fun save(
        workId: Long,
        chapterOrder: Int,
        images: List<ParsedImage>,
        versionToken: String? = null,
    ): List<ChapterImageEntity> {
        if (images.isEmpty()) return emptyList()
        val dir = imageDir(workId, versionToken)
        if (!dir.exists() && !dir.mkdirs()) {
            return images.map { it.toEntity(workId, chapterOrder, localPath = null, width = 0, height = 0, status = FAILED) }
        }
        return images.map { image ->
            val bytes = image.bytes ?: dataUriBytes(image.sourceUrl)
            if (bytes == null) {
                image.toEntity(workId, chapterOrder, null, 0, 0, MISSING)
            } else {
                val ext = image.ext.ifBlank { "bin" }
                val file = File(dir, "$chapterOrder-${image.ord}.$ext")
                val written = runCatching { file.writeBytes(bytes) }.isSuccess
                if (!written) {
                    image.toEntity(workId, chapterOrder, null, 0, 0, FAILED)
                } else {
                    val size = readBounds(bytes)
                    if (size == null) {
                        runCatching { file.delete() }
                        image.toEntity(workId, chapterOrder, null, 0, 0, FAILED)
                    } else {
                        image.toEntity(
                            workId,
                            chapterOrder,
                            file.absolutePath,
                            size.first,
                            size.second,
                            OK,
                        )
                    }
                }
            }
        }
    }

    fun clearWork(workId: Long) {
        runCatching { File(root, workId.toString()).deleteRecursively() }
    }

    /** 删除作品下指定版本目录；不会触碰其它版本或当前阅读会话正在使用的文件。 */
    fun clearVersion(workId: Long, versionToken: String) {
        if (versionToken.isBlank()) return
        runCatching { imageDir(workId, versionToken).deleteRecursively() }
    }

    /** 清理一章的旧图片文件。传入 [versionToken] 时只清理该版本目录， 避免删除旧版本 / 本地保留章仍在引用的文件。 */
    fun clearChapter(workId: Long, chapterOrder: Int, versionToken: String? = null) {
        val dir = imageDir(workId, versionToken)
        val prefix = "$chapterOrder-"
        runCatching {
            dir.listFiles()?.forEach { if (it.name.startsWith(prefix)) it.delete() }
        }
    }

    internal fun pruneVersions(workId: Long, paths: Set<String>) {
        val generated = Regex("""(v[0-9]+|manual)-[0-9]+""")
        File(root, workId.toString()).listFiles()?.forEach { dir ->
            if (generated.matches(dir.name) && dir.isDirectory && !java.nio.file.Files.isSymbolicLink(dir.toPath())) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && file.absolutePath !in paths) file.delete()
                }
                dir.delete() // 仅空目录可删除
            }
        }
    }

    private fun imageDir(workId: Long, versionToken: String?): File {
        val base = File(root, workId.toString())
        return if (versionToken.isNullOrBlank()) {
            base
        } else {
            val safe = versionToken.replace(Regex("[^A-Za-z0-9._-]"), "_")
            File(base, safe)
        }
    }

    fun deletePath(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    internal fun pruneOrphanFiles(referencedPaths: Set<String>): Int {
        if (!root.isDirectory) return 0
        var deleted = 0
        fun sweep(dir: File): Boolean {
            var keep = false
            dir.listFiles()?.forEach { entry ->
                when {
                    entry.isDirectory -> {
                        if (java.nio.file.Files.isSymbolicLink(entry.toPath())) {
                            if (entry.absolutePath in referencedPaths) keep = true
                        } else if (sweep(entry)) {
                            keep = true
                        } else {
                            runCatching { entry.delete() }
                        }
                    }
                    entry.isFile -> {
                        if (entry.absolutePath in referencedPaths) {
                            keep = true
                        } else if (runCatching { entry.delete() }.getOrDefault(false)) {
                            deleted++
                        }
                    }
                }
            }
            return keep
        }
        root.listFiles()?.forEach { workDir ->
            if (workDir.isDirectory && !java.nio.file.Files.isSymbolicLink(workDir.toPath())) {
                if (!sweep(workDir)) runCatching { workDir.delete() }
            }
        }
        return deleted
    }

    fun file(path: String?): File? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        return file.takeIf { it.isFile }
    }

    private fun readBounds(bytes: ByteArray): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        return options.outWidth.takeIf { it > 0 && options.outHeight > 0 }
            ?.let { it to options.outHeight }
    }

    fun downloadAndStore(
        workId: Long,
        chapterOrder: Int,
        ord: Int,
        url: String,
        referer: String?,
        versionToken: String? = null,
    ): StoredImage? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            return null
        }
        val bytes = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use null
                }
                val body = response.body ?: return@use null
                if (body.contentLength() > MAX_IMAGE_BYTES) return@use null
                body.bytes().takeIf { it.size <= MAX_IMAGE_BYTES }
            }
        }.getOrNull()
            ?: return null

        val ext = sniffExtension(bytes)
        val dir = imageDir(workId, versionToken)
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, "$chapterOrder-$ord.$ext")
        if (!runCatching { file.writeBytes(bytes) }.isSuccess) return null
        val size = readBounds(bytes) ?: run {
            runCatching { file.delete() }
            return null
        }
        return StoredImage(file.absolutePath, size.first, size.second)
    }

    data class StoredImage(val path: String, val width: Int, val height: Int)

    private fun sniffExtension(bytes: ByteArray): String {
        fun at(i: Int): Int = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 -> "jpg"
            at(0) == 0x89 && at(1) == 0x50 -> "png"
            at(0) == 0x47 && at(1) == 0x49 -> "gif"
            at(0) == 0x52 && at(8) == 0x57 -> "webp"
            else -> "bin"
        }
    }

    private fun dataUriBytes(url: String): ByteArray? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma)
        if (!meta.contains("base64", ignoreCase = true)) return null
        return runCatching {
            Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
        }.getOrNull()
    }

    private fun ParsedImage.toEntity(
        workId: Long,
        chapterOrder: Int,
        localPath: String?,
        width: Int,
        height: Int,
        status: String,
    ) = ChapterImageEntity(
        workId = workId,
        chapterOrder = chapterOrder,
        ord = ord,
        // 内嵌图片已经物化为本地文件，Room 不再重复保存完整 Base64 data URI。
        // 外链地址必须保留，阅读器才能在本地文件缺失时重试下载。
        sourceUrl = sourceUrl.takeUnless { it.startsWith("data:", ignoreCase = true) }.orEmpty(),
        localPath = localPath,
        width = width,
        height = height,
        alt = alt,
        status = status,
    )

    companion object {
        const val OK = "OK"
        const val MISSING = "MISSING"
        const val FAILED = "FAILED"

        private const val MAX_IMAGE_BYTES = 8L * 1024 * 1024

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
