package org.ao3reader.core.data.image

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.ao3reader.core.data.db.ChapterImageEntity
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.appFilesDirPath
import org.ao3reader.core.data.platform.createDataHttpClient
import org.ao3reader.core.data.platform.decodeImageBounds
import org.ao3reader.core.model.Ao3Hosts
import org.ao3reader.core.model.ParsedImage
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class ImageStore(context: PlatformContext) {
    private val fs = FileSystem.SYSTEM
    private val root: Path = "${appFilesDirPath(context)}/chapter_images".toPath()

    private val httpClient = createDataHttpClient(
        connectTimeoutMs = 15_000L,
        readTimeoutMs = 20_000L,
        followRedirects = true,
    )

    fun save(
        workId: Long,
        chapterOrder: Int,
        images: List<ParsedImage>,
        versionToken: String? = null,
    ): List<ChapterImageEntity> {
        if (images.isEmpty()) return emptyList()
        val dir = imageDir(workId, versionToken)
        if (runCatching { fs.createDirectories(dir) }.isFailure) {
            return images.map { it.toEntity(workId, chapterOrder, localPath = null, width = 0, height = 0, status = FAILED) }
        }
        return images.map { image ->
            val bytes = image.bytes ?: dataUriBytes(image.sourceUrl)
            if (bytes == null) {
                image.toEntity(workId, chapterOrder, null, 0, 0, MISSING)
            } else {
                val ext = image.ext.ifBlank { "bin" }
                val file = dir / "$chapterOrder-${image.ord}.$ext"
                val written = runCatching { fs.write(file) { write(bytes) } }.isSuccess
                if (!written) {
                    image.toEntity(workId, chapterOrder, null, 0, 0, FAILED)
                } else {
                    val size = decodeImageBounds(bytes)
                    if (size == null) {
                        runCatching { fs.delete(file, mustExist = false) }
                        image.toEntity(workId, chapterOrder, null, 0, 0, FAILED)
                    } else {
                        image.toEntity(
                            workId,
                            chapterOrder,
                            file.toString(),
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
        runCatching { fs.deleteRecursively(root / workId.toString(), mustExist = false) }
    }

    /** 删除作品下指定版本目录；不会触碰其它版本或当前阅读会话正在使用的文件。 */
    fun clearVersion(workId: Long, versionToken: String) {
        if (versionToken.isBlank()) return
        runCatching { fs.deleteRecursively(imageDir(workId, versionToken), mustExist = false) }
    }

    /** 清理一章的旧图片文件。传入 [versionToken] 时只清理该版本目录。 */
    fun clearChapter(workId: Long, chapterOrder: Int, versionToken: String? = null) {
        val dir = imageDir(workId, versionToken)
        val prefix = "$chapterOrder-"
        runCatching {
            fs.listOrNull(dir)?.forEach { if (it.name.startsWith(prefix)) fs.delete(it, mustExist = false) }
        }
    }

    internal fun pruneVersions(workId: Long, paths: Set<String>) {
        val generated = Regex("""(v[0-9]+|manual)-[0-9]+""")
        fs.listOrNull(root / workId.toString())?.forEach { dir ->
            val meta = fs.metadataOrNull(dir) ?: return@forEach
            if (generated.matches(dir.name) && meta.isDirectory && meta.symlinkTarget == null) {
                fs.listOrNull(dir)?.forEach { file ->
                    if (fs.metadataOrNull(file)?.isRegularFile == true && file.toString() !in paths) {
                        runCatching { fs.delete(file, mustExist = false) }
                    }
                }
                if (fs.listOrNull(dir)?.isEmpty() == true) {
                    runCatching { fs.delete(dir, mustExist = false) }
                }
            }
        }
    }

    private fun imageDir(workId: Long, versionToken: String?): Path {
        val base = root / workId.toString()
        return if (versionToken.isNullOrBlank()) {
            base
        } else {
            val safe = versionToken.replace(Regex("[^A-Za-z0-9._-]"), "_")
            base / safe
        }
    }

    fun deletePath(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { fs.delete(path.toPath(), mustExist = false) }
    }

    internal fun pruneOrphanFiles(referencedPaths: Set<String>): Int {
        if (fs.metadataOrNull(root)?.isDirectory != true) return 0
        var deleted = 0
        fun sweep(dir: Path): Boolean {
            var keep = false
            fs.listOrNull(dir)?.forEach { entry ->
                val meta = fs.metadataOrNull(entry) ?: return@forEach
                when {
                    meta.isDirectory -> {
                        if (meta.symlinkTarget != null) {
                            if (entry.toString() in referencedPaths) keep = true
                        } else if (sweep(entry)) {
                            keep = true
                        } else {
                            runCatching { fs.delete(entry, mustExist = false) }
                        }
                    }
                    meta.isRegularFile -> {
                        if (entry.toString() in referencedPaths) {
                            keep = true
                        } else if (runCatching { fs.delete(entry, mustExist = false); true }.getOrDefault(false)) {
                            deleted++
                        }
                    }
                }
            }
            return keep
        }
        fs.listOrNull(root)?.forEach { workDir ->
            val meta = fs.metadataOrNull(workDir) ?: return@forEach
            if (meta.isDirectory && meta.symlinkTarget == null) {
                if (!sweep(workDir)) runCatching { fs.delete(workDir, mustExist = false) }
            }
        }
        return deleted
    }

    fun exists(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return fs.metadataOrNull(path.toPath())?.isRegularFile == true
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
        val targetUrl = if (Ao3Hosts.isKnownAo3Url(url)) SiteEndpoint.toTransport(url) else url
        val targetReferer = referer?.takeIf { it.isNotBlank() }?.let {
            if (Ao3Hosts.isKnownAo3Url(it)) SiteEndpoint.toTransport(it) else it
        }
        val bytes = runCatching {
            runBlocking {
                val response = httpClient.get(targetUrl) {
                    header("User-Agent", USER_AGENT)
                    if (!targetReferer.isNullOrBlank()) header("Referer", targetReferer)
                }
                if (!response.status.isSuccess()) return@runBlocking null
                val len = response.contentLength() ?: -1L
                if (len > MAX_IMAGE_BYTES) return@runBlocking null
                response.bodyAsBytes().takeIf { it.size <= MAX_IMAGE_BYTES }
            }
        }.getOrNull() ?: return null

        val ext = sniffExtension(bytes)
        val dir = imageDir(workId, versionToken)
        if (runCatching { fs.createDirectories(dir) }.isFailure) return null
        val file = dir / "$chapterOrder-$ord.$ext"
        if (runCatching { fs.write(file) { write(bytes) } }.isFailure) return null
        val size = decodeImageBounds(bytes) ?: run {
            runCatching { fs.delete(file, mustExist = false) }
            return null
        }
        return StoredImage(file.toString(), size.first, size.second)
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

    @OptIn(ExperimentalEncodingApi::class)
    private fun dataUriBytes(url: String): ByteArray? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma)
        if (!meta.contains("base64", ignoreCase = true)) return null
        val payload = url.substring(comma + 1).filterNot { it.isWhitespace() }
        return runCatching { Base64.decode(payload) }.getOrNull()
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
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    }
}
