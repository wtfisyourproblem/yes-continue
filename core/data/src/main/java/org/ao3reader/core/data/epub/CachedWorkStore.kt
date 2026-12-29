package org.ao3reader.core.data.epub

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class CachedWorkFormat(val extension: String, val label: String) {
    EPUB("epub", "EPUB"),
    HTML("html", "HTML"),
}

data class StagedCacheFile(
    val workId: Long,
    val versionToken: String,
    val format: CachedWorkFormat,
    val file: File,
    val size: Long,
)

class CachedWorkStore(private val root: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, DIR))

    fun file(workId: Long, format: CachedWorkFormat): File = File(root, "$workId.${format.extension}")

    private fun tempFile(workId: Long, format: CachedWorkFormat): File =
        File(root, "$workId.${format.extension}.tmp")

    fun workDir(workId: Long): File = File(root, workId.toString())

    private fun pointerFile(workId: Long): File = File(workDir(workId), ACTIVE_POINTER)

    private val committed = java.util.concurrent.ConcurrentHashMap<Long, File>()

    private data class Review(val key: String, val staged: StagedCacheFile, val created: Long)
    private val reviews = mutableMapOf<Long, Review>()

    @Synchronized
    internal fun holdForReview(workId: Long, key: String, bytes: ByteArray, format: CachedWorkFormat) {
        discardReview(workId)
        val staged = stage(workId, "review-${java.util.UUID.randomUUID()}", bytes, format) ?: return
        reviews[workId] = Review(key, staged, System.currentTimeMillis())
    }

    @Synchronized
    internal fun takeReview(workId: Long, key: String?): Pair<CachedWorkFormat, ByteArray>? {
        val review = reviews.remove(workId) ?: return null
        val file = review.staged.file
        try {
            if (key != review.key || System.currentTimeMillis() - review.created !in 0L..REVIEW_LIFETIME_MS ||
                file.length() != review.staged.size) return null
            return runCatching { review.staged.format to file.readBytes() }.getOrNull()
        } finally {
            file.delete()
        }
    }

    @Synchronized
    internal fun expireReview(workId: Long, key: String) {
        val current = reviews[workId] ?: return
        if (System.currentTimeMillis() - current.created >= REVIEW_LIFETIME_MS) discardReview(workId, key)
    }

    @Synchronized
    internal fun discardReview(workId: Long, key: String? = null) {
        val review = reviews[workId] ?: return
        if (key != null && key != review.key) return
        reviews.remove(workId)
        review.staged.file.delete()
    }

    @Synchronized
    internal fun pruneAbandonedReviews() {
        val pattern = Regex("""review-[a-f0-9-]{36}[.](epub|html)([.]tmp)?""")
        root.listFiles()?.forEach { dir ->
            val id = dir.name.toLongOrNull() ?: return@forEach
            if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return@forEach
            dir.listFiles()?.filter { pattern.matches(it.name) && it != reviews[id]?.staged?.file }
                ?.forEach { it.delete() }
        }
    }

    fun restoreCommitted(workId: Long, name: String) {
        if (name.isBlank() || File(name).name != name || name.contains('\\')) return
        val file = File(workDir(workId), name)
        committed[workId] = file
        if (!file.isFile || file.length() == 0L || runCatching { pointerFile(workId).readText() }.getOrNull() == name) return
        val format = CachedWorkFormat.entries.firstOrNull { it.extension == file.extension } ?: return
        runCatching { activate(StagedCacheFile(workId, file.nameWithoutExtension, format, file, file.length())) }
    }

    /** 当前活动的整本缓存文件：优先版本化目录的 active 指针，回退旧布局。 */
    fun activeFile(workId: Long): File? {
        if (workId <= 0L) return null
        committed[workId]?.let { return it.takeIf { f -> f.isFile && f.length() > 0 } }
        val pointer = pointerFile(workId)
        if (pointer.isFile) {
            val name = runCatching { pointer.readText().trim() }.getOrNull()
            if (!name.isNullOrBlank() && !name.contains('/') && !name.contains('\\')) {
                val candidate = File(workDir(workId), name)
                if (candidate.isFile && candidate.length() > 0L) return candidate
            }
        }
        return CachedWorkFormat.entries.firstOrNull { format ->
            val legacy = file(workId, format)
            legacy.isFile && legacy.length() > 0L
        }?.let { file(workId, it) }
    }

    fun activeVersionFileName(workId: Long): String? {
        if (committed.containsKey(workId)) return activeFile(workId)?.name
        val pointer = pointerFile(workId)
        if (!pointer.isFile) return null
        val name = runCatching { pointer.readText().trim() }.getOrNull() ?: return null
        val candidate = File(workDir(workId), name)
        return name.takeIf { it.isNotBlank() && candidate.isFile && candidate.length() > 0L }
    }

    fun hasFreeSpace(requiredBytes: Long): Boolean {
        val dir = if (root.exists()) root else root.parentFile ?: return true
        return dir.usableSpace >= requiredBytes
    }

    fun isCached(workId: Long): Boolean = activeFile(workId) != null

    fun cachedWorkIds(): Set<Long> {
        val result = HashSet<Long>()
        root.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                file.name.toLongOrNull()?.let { id ->
                    val pointer = File(file, ACTIVE_POINTER)
                    if (pointer.isFile) {
                        val name = runCatching { pointer.readText().trim() }.getOrNull()
                        val target = name?.let { File(file, it) }
                        if (target != null && target.isFile && target.length() > 0L) result += id
                    }
                }
            } else if (file.isFile && file.length() > 0L) {
                val name = file.name
                val id = when {
                    name.endsWith(".${CachedWorkFormat.EPUB.extension}") ->
                        name.removeSuffix(".${CachedWorkFormat.EPUB.extension}")
                    name.endsWith(".${CachedWorkFormat.HTML.extension}") ->
                        name.removeSuffix(".${CachedWorkFormat.HTML.extension}")
                    else -> return@forEach
                }
                id.toLongOrNull()?.let { result += it }
            }
        }
        committed.keys.forEach { if (isCached(it)) result.add(it) else result.remove(it) }
        return result
    }

    fun cachedFormat(workId: Long): CachedWorkFormat? {
        if (workId <= 0L) return null
        val active = activeFile(workId) ?: return null
        return CachedWorkFormat.entries.firstOrNull { active.name.endsWith(".${it.extension}") }
            ?: CachedWorkFormat.entries.firstOrNull { format ->
                val legacy = file(workId, format)
                legacy.isFile && legacy.length() > 0L
            }
    }

    fun cachedAt(workId: Long): Long? {
        val active = activeFile(workId) ?: return null
        return active.lastModified().takeIf { it > 0L }
    }

    fun save(workId: Long, bytes: ByteArray, format: CachedWorkFormat): File? {
        if (workId <= 0L || bytes.isEmpty()) return null
        if (!root.exists() && !root.mkdirs()) return null
        val target = file(workId, format)
        val temp = tempFile(workId, format)
        val written = runCatching {
            temp.writeBytes(bytes)
            temp.length() == bytes.size.toLong()
        }.getOrDefault(false)
        if (!written) {
            runCatching { temp.delete() }
            return null
        }
        val moved = runCatching {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess || runCatching {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!moved) {
            runCatching { temp.delete() }
            return null
        }
        CachedWorkFormat.entries.filter { it != format }.forEach { other ->
            runCatching { file(workId, other).delete() }
            runCatching { tempFile(workId, other).delete() }
        }
        return target
    }

    fun stage(
        workId: Long,
        versionToken: String,
        bytes: ByteArray,
        format: CachedWorkFormat,
    ): StagedCacheFile? {
        if (workId <= 0L || bytes.isEmpty() || versionToken.isBlank()) return null
        val dir = workDir(workId)
        if (!dir.exists() && !dir.mkdirs()) return null
        val safeToken = versionToken.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "$safeToken.${format.extension}")
        val temp = File(dir, "$safeToken.${format.extension}.tmp")
        val written = runCatching {
            temp.writeBytes(bytes)
            temp.length() == bytes.size.toLong()
        }.getOrDefault(false)
        if (!written) {
            runCatching { temp.delete() }
            return null
        }
        val moved = runCatching {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess || runCatching {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!moved || !target.isFile || target.length() != bytes.size.toLong()) {
            runCatching { temp.delete() }
            runCatching { target.delete() }
            return null
        }
        return StagedCacheFile(workId, safeToken, format, target, target.length())
    }

    /** 原子切换活动指针到已经校验过的版本文件（在数据库提交成功后调用）。 */
    fun activate(staged: StagedCacheFile): Boolean {
        val dir = workDir(staged.workId)
        if (!dir.exists() && !dir.mkdirs()) return false
        val pointer = pointerFile(staged.workId)
        val temp = File(dir, "$ACTIVE_POINTER.tmp")
        val written = runCatching {
            temp.writeText(staged.file.name)
            temp.length() > 0L
        }.getOrDefault(false)
        if (!written) {
            runCatching { temp.delete() }
            return false
        }
        val moved = runCatching {
            Files.move(
                temp.toPath(),
                pointer.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess || runCatching {
            Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!moved) runCatching { temp.delete() }
        return moved
    }

    fun discard(staged: StagedCacheFile) {
        val active = activeFile(staged.workId)
        if (active?.absolutePath == staged.file.absolutePath) return
        runCatching { staged.file.delete() }
    }

    /** 持有作品写锁且 Room 与磁盘指针一致时，仅回收已确认过期的版本。 */
    internal fun pruneVersions(workId: Long, active: String, referenced: Set<String>) {
        val pointer = runCatching { pointerFile(workId).readText().trim() }.getOrNull()
        if (activeFile(workId)?.name != active || pointer != active) return
        val generated = Regex("""v[0-9]+-[0-9]+[.](epub|html)""")
        workDir(workId).listFiles()?.forEach { file ->
            if (file.name != active && file.name !in referenced && generated.matches(file.name) && file.isFile) {
                file.delete()
            }
        }
    }

    fun delete(workId: Long) {
        discardReview(workId)
        committed.remove(workId)
        if (workId <= 0L) return
        CachedWorkFormat.entries.forEach { format ->
            runCatching { file(workId, format).delete() }
            runCatching { tempFile(workId, format).delete() }
        }
        runCatching { workDir(workId).deleteRecursively() }
    }

    companion object {
        private const val DIR = "online-epub"
        internal const val REVIEW_LIFETIME_MS = 15 * 60 * 1000L
        private const val ACTIVE_POINTER = "active"
    }
}
