package org.ao3reader.core.data.epub

import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.appFilesDirPath
import org.ao3reader.core.data.platform.usableSpaceBytes
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.currentTimeMillis
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

enum class CachedWorkFormat(val extension: String, val label: String) {
    EPUB("epub", "EPUB"),
    HTML("html", "HTML"),
}

data class CachedFileRef(val path: Path) {
    val name: String get() = path.name
    val absolutePath: String get() = path.toString()
    val extension: String get() = path.name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = path.name.substringBeforeLast('.')

    fun readBytes(): ByteArray = FileSystem.SYSTEM.read(path) { readByteArray() }
    fun length(): Long = FileSystem.SYSTEM.metadataOrNull(path)?.size ?: 0L
    fun isFile(): Boolean = FileSystem.SYSTEM.metadataOrNull(path)?.isRegularFile == true
    fun lastModified(): Long = FileSystem.SYSTEM.metadataOrNull(path)?.lastModifiedAtMillis ?: 0L
    fun delete(): Boolean = runCatching { FileSystem.SYSTEM.delete(path, mustExist = false); true }.getOrDefault(false)
}

data class StagedCacheFile(
    val workId: Long,
    val versionToken: String,
    val format: CachedWorkFormat,
    val file: CachedFileRef,
    val size: Long,
)

class CachedWorkStore(private val root: Path) {
    constructor(context: PlatformContext) : this("${appFilesDirPath(context)}/$DIR".toPath())

    private val fs = FileSystem.SYSTEM
    private val lock = PlatformLock()

    fun file(workId: Long, format: CachedWorkFormat): CachedFileRef = CachedFileRef(root / "$workId.${format.extension}")

    private fun tempFile(workId: Long, format: CachedWorkFormat): Path = root / "$workId.${format.extension}.tmp"

    fun workDir(workId: Long): Path = root / workId.toString()

    private fun pointerFile(workId: Long): Path = workDir(workId) / ACTIVE_POINTER

    private val committed = HashMap<Long, CachedFileRef>()

    private data class Review(val key: String, val staged: StagedCacheFile, val created: Long)
    private val reviews = mutableMapOf<Long, Review>()

    @OptIn(ExperimentalUuidApi::class)
    internal fun holdForReview(workId: Long, key: String, bytes: ByteArray, format: CachedWorkFormat) = lock.withSync {
        discardReview(workId)
        val staged = stage(workId, "review-${Uuid.random()}", bytes, format) ?: return@withSync
        reviews[workId] = Review(key, staged, currentTimeMillis())
    }

    internal fun takeReview(workId: Long, key: String?): Pair<CachedWorkFormat, ByteArray>? = lock.withSync {
        val review = reviews.remove(workId) ?: return@withSync null
        val file = review.staged.file
        try {
            if (key != review.key || currentTimeMillis() - review.created !in 0L..REVIEW_LIFETIME_MS ||
                file.length() != review.staged.size
            ) return@withSync null
            runCatching { review.staged.format to file.readBytes() }.getOrNull()
        } finally {
            file.delete()
        }
    }

    internal fun expireReview(workId: Long, key: String) = lock.withSync {
        val current = reviews[workId] ?: return@withSync
        if (currentTimeMillis() - current.created >= REVIEW_LIFETIME_MS) discardReview(workId, key)
    }

    internal fun discardReview(workId: Long, key: String? = null) = lock.withSync {
        val review = reviews[workId] ?: return@withSync
        if (key != null && key != review.key) return@withSync
        reviews.remove(workId)
        review.staged.file.delete()
    }

    internal fun pruneAbandonedReviews() = lock.withSync {
        val pattern = Regex("""review-[a-f0-9-]{36}[.](epub|html)([.]tmp)?""")
        if (!fs.exists(root)) return@withSync
        fs.listOrNull(root)?.forEach { dir ->
            val id = dir.name.toLongOrNull() ?: return@forEach
            val meta = fs.metadataOrNull(dir) ?: return@forEach
            if (!meta.isDirectory || meta.symlinkTarget != null) return@forEach
            fs.listOrNull(dir)?.filter { pattern.matches(it.name) && it != reviews[id]?.staged?.file?.path }
                ?.forEach { runCatching { fs.delete(it, mustExist = false) } }
        }
    }

    fun restoreCommitted(workId: Long, name: String) {
        if (name.isBlank() || name.contains('/') || name.contains('\\')) return
        val ref = CachedFileRef(workDir(workId) / name)
        lock.withSync { committed[workId] = ref }
        if (!ref.isFile() || ref.length() == 0L || readTextOrNull(pointerFile(workId)) == name) return
        val format = CachedWorkFormat.entries.firstOrNull { it.extension == ref.extension } ?: return
        runCatching { activate(StagedCacheFile(workId, ref.nameWithoutExtension, format, ref, ref.length())) }
    }

    /** 当前活动的整本缓存文件：优先版本化目录的 active 指针，回退旧布局。 */
    fun activeFile(workId: Long): CachedFileRef? {
        if (workId <= 0L) return null
        lock.withSync { committed[workId] }?.let { return it.takeIf { f -> f.isFile() && f.length() > 0L } }
        val pointer = pointerFile(workId)
        if (fs.metadataOrNull(pointer)?.isRegularFile == true) {
            val name = readTextOrNull(pointer)?.trim()
            if (!name.isNullOrBlank() && !name.contains('/') && !name.contains('\\')) {
                val candidate = CachedFileRef(workDir(workId) / name)
                if (candidate.isFile() && candidate.length() > 0L) return candidate
            }
        }
        return CachedWorkFormat.entries.firstOrNull { format ->
            val legacy = file(workId, format)
            legacy.isFile() && legacy.length() > 0L
        }?.let { file(workId, it) }
    }

    fun activeVersionFileName(workId: Long): String? {
        if (lock.withSync { committed.containsKey(workId) }) return activeFile(workId)?.name
        val pointer = pointerFile(workId)
        if (fs.metadataOrNull(pointer)?.isRegularFile != true) return null
        val name = readTextOrNull(pointer)?.trim() ?: return null
        val candidate = CachedFileRef(workDir(workId) / name)
        return name.takeIf { it.isNotBlank() && candidate.isFile() && candidate.length() > 0L }
    }

    fun hasFreeSpace(requiredBytes: Long): Boolean = usableSpaceBytes(root.toString()) >= requiredBytes

    fun isCached(workId: Long): Boolean = activeFile(workId) != null

    fun cachedWorkIds(): Set<Long> {
        val result = HashSet<Long>()
        fs.listOrNull(root)?.forEach { entry ->
            val meta = fs.metadataOrNull(entry) ?: return@forEach
            if (meta.isDirectory) {
                entry.name.toLongOrNull()?.let { id ->
                    val pointer = entry / ACTIVE_POINTER
                    if (fs.metadataOrNull(pointer)?.isRegularFile == true) {
                        val name = readTextOrNull(pointer)?.trim()
                        val target = name?.let { CachedFileRef(entry / it) }
                        if (target != null && target.isFile() && target.length() > 0L) result += id
                    }
                }
            } else if (meta.isRegularFile && (meta.size ?: 0L) > 0L) {
                val name = entry.name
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
        val keys = lock.withSync { committed.keys.toList() }
        keys.forEach { if (isCached(it)) result.add(it) else result.remove(it) }
        return result
    }

    fun cachedFormat(workId: Long): CachedWorkFormat? {
        if (workId <= 0L) return null
        val active = activeFile(workId) ?: return null
        return CachedWorkFormat.entries.firstOrNull { active.name.endsWith(".${it.extension}") }
            ?: CachedWorkFormat.entries.firstOrNull { format ->
                val legacy = file(workId, format)
                legacy.isFile() && legacy.length() > 0L
            }
    }

    fun cachedAt(workId: Long): Long? {
        val active = activeFile(workId) ?: return null
        return active.lastModified().takeIf { it > 0L }
    }

    fun save(workId: Long, bytes: ByteArray, format: CachedWorkFormat): CachedFileRef? {
        if (workId <= 0L || bytes.isEmpty()) return null
        runCatching { fs.createDirectories(root) }.onFailure { return null }
        val target = file(workId, format)
        val temp = tempFile(workId, format)
        val written = runCatching {
            fs.write(temp) { write(bytes) }
            (fs.metadataOrNull(temp)?.size ?: -1L) == bytes.size.toLong()
        }.getOrDefault(false)
        if (!written) {
            runCatching { fs.delete(temp, mustExist = false) }
            return null
        }
        val moved = moveAtomic(temp, target.path)
        if (!moved) {
            runCatching { fs.delete(temp, mustExist = false) }
            return null
        }
        CachedWorkFormat.entries.filter { it != format }.forEach { other ->
            file(workId, other).delete()
            runCatching { fs.delete(tempFile(workId, other), mustExist = false) }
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
        runCatching { fs.createDirectories(dir) }.onFailure { return null }
        val safeToken = versionToken.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = CachedFileRef(dir / "$safeToken.${format.extension}")
        val temp = dir / "$safeToken.${format.extension}.tmp"
        val written = runCatching {
            fs.write(temp) { write(bytes) }
            (fs.metadataOrNull(temp)?.size ?: -1L) == bytes.size.toLong()
        }.getOrDefault(false)
        if (!written) {
            runCatching { fs.delete(temp, mustExist = false) }
            return null
        }
        val moved = moveAtomic(temp, target.path)
        if (!moved || !target.isFile() || target.length() != bytes.size.toLong()) {
            runCatching { fs.delete(temp, mustExist = false) }
            target.delete()
            return null
        }
        return StagedCacheFile(workId, safeToken, format, target, target.length())
    }

    /** 原子切换活动指针到已经校验过的版本文件（在数据库提交成功后调用）。 */
    fun activate(staged: StagedCacheFile): Boolean {
        val dir = workDir(staged.workId)
        runCatching { fs.createDirectories(dir) }.onFailure { return false }
        val pointer = pointerFile(staged.workId)
        val temp = dir / "$ACTIVE_POINTER.tmp"
        val written = runCatching {
            fs.write(temp) { writeUtf8(staged.file.name) }
            (fs.metadataOrNull(temp)?.size ?: 0L) > 0L
        }.getOrDefault(false)
        if (!written) {
            runCatching { fs.delete(temp, mustExist = false) }
            return false
        }
        val moved = moveAtomic(temp, pointer)
        if (!moved) runCatching { fs.delete(temp, mustExist = false) }
        return moved
    }

    fun discard(staged: StagedCacheFile) {
        val active = activeFile(staged.workId)
        if (active?.absolutePath == staged.file.absolutePath) return
        staged.file.delete()
    }

    internal fun pruneVersions(workId: Long, active: String, referenced: Set<String>) {
        val pointer = readTextOrNull(pointerFile(workId))?.trim()
        if (activeFile(workId)?.name != active || pointer != active) return
        val generated = Regex("""v[0-9]+-[0-9]+[.](epub|html)""")
        fs.listOrNull(workDir(workId))?.forEach { entry ->
            if (entry.name != active && entry.name !in referenced && generated.matches(entry.name) &&
                fs.metadataOrNull(entry)?.isRegularFile == true
            ) {
                runCatching { fs.delete(entry, mustExist = false) }
            }
        }
    }

    fun delete(workId: Long) {
        discardReview(workId)
        lock.withSync { committed.remove(workId) }
        if (workId <= 0L) return
        CachedWorkFormat.entries.forEach { format ->
            file(workId, format).delete()
            runCatching { fs.delete(tempFile(workId, format), mustExist = false) }
        }
        runCatching { fs.deleteRecursively(workDir(workId), mustExist = false) }
    }

    private fun readTextOrNull(path: Path): String? =
        runCatching { fs.read(path) { readUtf8() } }.getOrNull()

    private fun moveAtomic(source: Path, target: Path): Boolean =
        runCatching {
            fs.atomicMove(source, target)
            true
        }.getOrElse {
            runCatching {
                fs.delete(target, mustExist = false)
                fs.atomicMove(source, target)
                true
            }.getOrDefault(false)
        }

    companion object {
        private const val DIR = "online-epub"
        internal const val REVIEW_LIFETIME_MS = 15 * 60 * 1000L
        private const val ACTIVE_POINTER = "active"
    }
}
