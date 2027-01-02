package org.ao3reader.core.data.repository

import org.ao3reader.core.data.platform.withSync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.GroupEntity
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.ProgressEntity
import org.ao3reader.core.data.db.toRetainedDomain
import org.ao3reader.core.data.db.ThoughtEntity
import org.ao3reader.core.data.db.WorkWithProgress
import org.ao3reader.core.data.db.WorkGroupEntity
import org.ao3reader.core.data.db.ChapterImageEntity
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.data.db.WorkContentStateEntity
import org.ao3reader.core.data.db.dao.LibraryGroupDao
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.db.dao.ReadingCompletionDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.toChapterEntities
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.image.ImageStore
import org.ao3reader.core.data.db.toDomain
import org.ao3reader.core.data.db.toWorkEntity
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.DETACHED_CHAPTER_BASE
import org.ao3reader.core.model.NOTE_JUMP_STATE_INACCESSIBLE
import org.ao3reader.core.model.NOTE_JUMP_STATE_CHAPTER_REMOVED
import org.ao3reader.core.model.ImportResult
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.core.model.NOTE_KIND_HIGHLIGHT
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.parsing.BookParserRegistry
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class LibraryRepository(
    private val workDao: WorkDao,
    private val completionDao: ReadingCompletionDao,
    private val notesDao: NotesDao,
    private val accountDao: OnlineAccountDao,
    private val groupDao: LibraryGroupDao,
    private val images: ImageStore,
    private val cacheStore: CachedWorkStore,
) {
    /** 本进程内已经重试过的失败图片（`workId:chapter:ord`）。 */
    private val retriedLock = PlatformLock()
    private val retriedImageFailures: MutableSet<String> = HashSet()

    val works: Flow<List<Work>> = workDao.observeWorksWithProgress()
        .map { list -> list.map(WorkWithProgress::toDomain) }
    val recentlyRead: Flow<List<Work>> = workDao.observeRecentlyReadWithProgress()
        .map { list -> list.map(WorkWithProgress::toDomain) }

    val progressByRemoteId: Flow<Map<String, ReadProgress>> = workDao.observeProgressByRemoteId()
        .map { rows ->
            rows.mapNotNull { row ->
                row.remoteId?.let { it to ReadProgress(row.chapterIndex, row.total, row.currentVersionRead) }
            }.toMap()
        }

    val finishedRemoteIds: Flow<Set<String>> = completionDao.observeFinishedRemoteIds()
        .map { it.toSet() }

    suspend fun markFinished(workId: Long, total: Int, completed: Boolean, expectedVersion: Long? = null): Int =
        withContext(Dispatchers.IO) {
            WorkLocks.forWork(workId).withLock {
                if (expectedVersion != null && contentVersion(workId) != expectedVersion) return@withLock -1
                completionDao.markWorkFinished(workId, org.ao3reader.core.model.currentTimeMillis(), total, completed)
                completionDao.countFinished()
            }
        }
    val groups: Flow<List<LibraryGroup>> = groupDao.observeGroups().map { list ->
        list.map { LibraryGroup(it.id, it.name, it.pinned, it.createdAt) }
    }

    suspend fun work(id: Long): Work? = withContext(Dispatchers.IO) { workDao.work(id)?.toDomain() }

    suspend fun markKudosGiven(workId: Long) = withContext(Dispatchers.IO) {
        workDao.markKudosGiven(workId)
    }

    suspend fun markKudosGivenAndIncrement(workId: Long) = withContext(Dispatchers.IO) {
        workDao.markKudosGivenAndIncrement(workId)
    }

    suspend fun setMarkedForLater(workId: Long, marked: Boolean) = withContext(Dispatchers.IO) {
        accountDao.setMarkedForLater(workId, marked)
    }

    suspend fun setSubscribed(workId: Long, subscribed: Boolean) = withContext(Dispatchers.IO) {
        if (workId > 0L) accountDao.setSubscribed(workId, subscribed)
    }

    /** 跳过空文档后按列表位置重编章节索引，保证阅读器与译文映射一致。 */
    suspend fun chapterList(workId: Long): List<Chapter> = withContext(Dispatchers.IO) {
        workDao.chapters(workId).mapIndexed { position, entity ->
            entity.toDomain().copy(index = position)
        }
    }

    /** 只取章节索引（正文为空串），用于在线阅读器与详情页，避免整本正文常驻内存。 */
    suspend fun chapterListLite(workId: Long): List<Chapter> = withContext(Dispatchers.IO) {
        workDao.chapterListLite(workId).mapIndexed { position, entity ->
            entity.toDomain().copy(index = position)
        }
    }

    fun observeChapterListLite(workId: Long): Flow<List<Chapter>> =
        workDao.observeChapterListLite(workId).map { rows ->
            rows.mapIndexed { position, entity -> entity.toDomain().copy(index = position) }
        }.flowOn(Dispatchers.Default)

    fun observeChapterChanges(workId: Long, version: Long): Flow<Map<String, ChapterChange>> =
        combine(workDao.observeContentState(workId, version), workDao.observeReadIdentities(workId)) { state, read ->
            val changes = state?.changesByIdentity().orEmpty()
            if (changes.isEmpty()) emptyMap()
            else (changes - read.toSet()).mapValues { it.value.kind }
        }.flowOn(Dispatchers.Default)

    suspend fun detachedChapterTitles(workId: Long): Map<Int, String> = withContext(Dispatchers.IO) {
        workDao.detachedChapterTitles(workId).associate { it.detachedIndex to it.title }
    }

    suspend fun missingBodyCount(workId: Long, summary: String): Int = withContext(Dispatchers.IO) {
        workDao.missingBodyCount(workId, summary)
    }

    class ReadingVersion internal constructor(
        val workId: Long, val version: Long, val chapters: List<Chapter>,
    ) {
        internal var cacheFile: String? = null
        internal var images: Map<Int, List<ChapterImageEntity>>? = null
        internal var frozen: List<org.ao3reader.core.data.db.ChapterEntity>? = null
    }
    private val sessionsLock = org.ao3reader.core.data.platform.PlatformLock()
    private val sessions = mutableListOf<org.ao3reader.core.data.platform.PlatformWeakRef<ReadingVersion>>()

    private fun activeSessions(predicate: (ReadingVersion) -> Boolean): List<ReadingVersion> =
        sessionsLock.withSync {
            val alive = mutableListOf<ReadingVersion>()
            val it = sessions.iterator()
            while (it.hasNext()) {
                val value = it.next().get()
                if (value == null) {
                    it.remove()
                } else if (predicate(value)) {
                    alive += value
                }
            }
            alive
        }

    suspend fun openReadingVersion(id: Long): ReadingVersion = withContext(Dispatchers.IO) {
        WorkLocks.forWork(id).withLock {
            val work = requireNotNull(workDao.work(id))
            val chapters = chapterListLite(id)
            val state = workDao.contentStateRow(id) ?: org.ao3reader.core.data.db.WorkContentStateEntity(
                id, if (chapters.isEmpty()) 0L else 1L, workDetailsKey(work), downloadedAt = work.cachedAt,
                // 书库层不持有当前账号作用域，不能从未分区的保存列表推断 unread；
                // 账号同步会在自己的 accountKey 分区内更新这类状态。
                acknowledgedRevision = work.initialAcknowledgement(chapters.size, unread = false),
                updatedAt = org.ao3reader.core.model.currentTimeMillis(),
            ).also { workDao.upsertContentStateInternal(it) }
            ReadingVersion(id, state.contentVersion, chapters).also {
                it.cacheFile = state.activeCacheFile
                sessionsLock.withSync {
                    sessions += org.ao3reader.core.data.platform.PlatformWeakRef(it)
                }
            }
        }
    }

    /** 在写锁内等事务提交后再回收闲置文件。 */
    internal suspend fun pruneCommittedVersions(workId: Long) {
        try {
            val readers = activeSessions { it.workId == workId }
            val active = workDao.contentStateRow(workId)?.activeCacheFile
            if (active != null) {
                val pinned = readers.mapNotNullTo(mutableSetOf()) { it.cacheFile }
                pinned += workDao.retainedCacheFiles(workId)
                cacheStore.pruneVersions(workId, active, pinned)
            }
            val paths = workDao.allImages(workId).mapNotNullTo(mutableSetOf()) { it.localPath }
            readers.forEach { reader ->
                reader.images?.values?.forEach { chapter -> chapter.mapNotNullTo(paths) { it.localPath } }
            }
            images.pruneVersions(workId, paths)
            // 旧版本地导入图片可能位于作品根目录，不在 vN-* 子目录中；同样按数据库和
            // 活动阅读会话的引用集合回收，避免替换成功后留下永久孤儿文件。
            images.pruneOrphanFiles(paths)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 旧文件可在下次回收时重试。
        }
    }

    internal suspend fun pinBeforeUpdate(id: Long) {
        val version = contentVersion(id)
        val readers = activeSessions { it.workId == id && it.version == version }
        if (readers.isEmpty()) return
        val rows = workDao.chapters(id)
        val images = workDao.allImages(id).groupBy { it.chapterOrder }
        readers.forEach { it.frozen = rows; it.images = images }
    }

    suspend fun notesForSession(reader: ReadingVersion, rows: List<ReaderNote>): List<ReaderNote> =
        withContext(Dispatchers.IO) {
            WorkLocks.forWork(reader.workId).withLock {
                if (contentVersion(reader.workId) == reader.version) return@withLock rows
                val frozen = reader.frozen.orEmpty().filter { it.remoteChapterId != null }.associateBy { it.remoteChapterId }
                val indexes = rows.mapNotNull { it.chapterIndex }.distinct().filter { it < DETACHED_CHAPTER_BASE }
                    .associateWith { index ->
                        val current = workDao.chapter(reader.workId, index)
                        frozen[current?.remoteChapterId]?.takeIf { it.body == current?.body }?.orderIndex
                    }
                rows.mapNotNull { note ->
                    val index = note.chapterIndex
                    if (index == null || index >= DETACHED_CHAPTER_BASE) note
                    else indexes[index]?.let { note.copy(chapterIndex = it) }
                }
            }
        }

    suspend fun imagesForSession(reader: ReadingVersion, index: Int): List<ChapterImageEntity> = withContext(Dispatchers.IO) {
        WorkLocks.forWork(reader.workId).withLock {
            val snapshot = reader.images
            if (contentVersion(reader.workId) == reader.version) workDao.chapterImages(reader.workId, index)
            else snapshot?.get(index).orEmpty()
        }
    }

    suspend fun cachedTextLoader(reader: ReadingVersion): suspend (Int) -> String? {
        val orders = workDao.chapterListLite(reader.workId).map { it.orderIndex }
        return { index ->
            WorkLocks.forWork(reader.workId).withLock {
                val expected = reader.chapters.getOrNull(index) ?: return@withLock null
                if (contentVersion(reader.workId) == reader.version) {
                    val order = orders.getOrNull(index) ?: return@withLock null
                    workDao.cachedChapterText(reader.workId, order, expected.remoteChapterId)
                } else {
                    reader.frozen?.getOrNull(index)?.takeIf {
                        it.remoteChapterId == expected.remoteChapterId
                    }?.body
                }
            }
        }
    }

    suspend fun chapterForSession(reader: ReadingVersion, index: Int): Chapter? = withContext(Dispatchers.IO) {
        WorkLocks.forWork(reader.workId).withLock {
            val expected = reader.chapters.getOrNull(index) ?: return@withLock null
            val frozen = reader.frozen
            val chapter = if (contentVersion(reader.workId) == reader.version) chapterAt(reader.workId, index)
                else frozen?.getOrNull(index)?.toDomain()?.copy(index = index)
            chapter?.takeIf { it.remoteChapterId == expected.remoteChapterId }
        }
    }

    suspend fun chapterAt(workId: Long, index: Int): Chapter? = withContext(Dispatchers.IO) {
        workDao.chapterListLite(workId).getOrNull(index)?.let { row ->
            workDao.chapter(workId, row.orderIndex)?.toDomain()?.copy(index = index)
        }
    }

    suspend fun progress(workId: Long): Triple<Int, Int, Int>? = withContext(Dispatchers.IO) {
        workDao.progress(workId)?.let { Triple(it.chapterIndex, it.paragraphIndex, it.scrollOffset) }
    }

    suspend fun chapterCharCounts(workId: Long): List<Int> = withContext(Dispatchers.IO) {
        workDao.chapterCharCounts(workId)
    }

    suspend fun saveProgress(workId: Long, chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int) =
        withContext(Dispatchers.IO) {
            workDao.saveProgressIfActive(ProgressEntity(workId, chapterIndex, paragraphIndex, scrollOffset))
        }

    /** 仅目录重排时按章节身份映射进度，正文已替换时丢弃旧回调。 */
    suspend fun saveProgressChecked(
        workId: Long,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int,
        remoteChapterId: String?,
        contentHash: Int,
        workVersion: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        WorkLocks.forWork(workId).withLock {
            workDao.saveProgressChecked(
                workId = workId,
                chapterIndex = chapterIndex,
                paragraphIndex = paragraphIndex,
                scrollOffset = scrollOffset,
                remoteChapterId = remoteChapterId,
                contentHash = contentHash,
                workVersion = workVersion,
            )
        }
    }

    suspend fun contentVersion(workId: Long): Long = withContext(Dispatchers.IO) {
        workDao.contentStateRow(workId)?.contentVersion ?: 0L
    }

    suspend fun isRemoteInaccessible(workId: Long): Boolean = withContext(Dispatchers.IO) {
        val state = workDao.contentStateRow(workId)
        state != null && !state.remoteAccessible
    }

    suspend fun retainedChapters(workId: Long): List<org.ao3reader.core.model.RetainedChapter> =
        withContext(Dispatchers.IO) {
            workDao.detachedChapters(workId).map { it.toRetainedDomain() }
        }

    fun observeRetainedToc(workId: Long): Flow<List<org.ao3reader.core.data.db.DetachedChapterTocRow>> =
        workDao.observeDetachedChapterToc(workId)

    suspend fun retainedChapter(workId: Long, detachedIndex: Int): org.ao3reader.core.model.RetainedChapter? =
        withContext(Dispatchers.IO) {
            workDao.detachedChapter(workId, detachedIndex)?.toRetainedDomain()
        }

    suspend fun deleteRetainedChapterContent(workId: Long, detachedIndex: Int): Boolean =
        withContext(Dispatchers.IO) {
            WorkLocks.forWork(workId).withLock {
                val row = workDao.detachedChapter(workId, detachedIndex) ?: return@withLock false
                if (row.body.isBlank() && row.jumpDisabled) return@withLock false
                val imagePaths = workDao.chapterImages(workId, detachedIndex).mapNotNull { it.localPath }
                workDao.clearRetainedChapterContent(workId, detachedIndex)
                workDao.deleteChapterImages(workId, detachedIndex)
                workDao.setChapterNoteAnchorState(
                    workId,
                    detachedIndex,
                    org.ao3reader.core.model.NOTE_JUMP_STATE_CHAPTER_REMOVED,
                )
                if (imagePaths.isNotEmpty()) clearChapterImageFiles(imagePaths)
                pruneCommittedVersions(workId)
                true
            }
        }

    /** 导入串行化：本仓库是 `AppContainer` 里的单例，三个写库入口（本地批量、替换、Wi-Fi） 共用这一把锁，因此全进程同一时刻只有一本书在「解析 + 查重 + 写库」。 */
    private val importSerialization = ImportSerialization()

    suspend fun importFile(
        fileName: String,
        bytes: ByteArray,
        replace: Boolean = false,
    ): ImportResult = importSerialization.run {
        withContext(Dispatchers.IO) {
            val parsed = BookParserRegistry.parse(fileName, bytes)
            // Mutex 只允许获取一次，持锁时直接调用内部实现。
            importParsedLocked(parsed, replace)
        }
    }

    suspend fun importParsed(
        parsed: ParsedBook,
        replace: Boolean = false,
    ): ImportResult = importSerialization.run { importParsedLocked(parsed, replace) }

    /** 调用前须持有 importSerialization 锁。 */
    private suspend fun importParsedLocked(
        parsed: ParsedBook,
        replace: Boolean,
    ): ImportResult = withContext(Dispatchers.IO) {
        val existing = workDao.localWorkBySourceName(parsed.sourceName)
        if (existing == null) {
            val id = workDao.insertBook(parsed.toWorkEntity(), parsed.toChapterEntities())
            saveImages(id, parsed)
            return@withContext ImportResult.Added(id)
        }

        val incoming = parsed.toWorkEntity()
        val sameBook = incoming.wordCount > 0 &&
            existing.wordCount == incoming.wordCount &&
            (
                existing.chapterCount == null ||
                    incoming.chapterCount == null ||
                    existing.chapterCount == incoming.chapterCount
                )
        if (sameBook) return@withContext ImportResult.Duplicate(existing.id, existing.title)
        if (!replace) return@withContext ImportResult.Conflict(existing.id, existing.title)

        val updated = incoming.copy(id = existing.id, createdAt = existing.createdAt)
        // 新版本图片先落到独立目录。只有下面的 Room 事务成功后，旧目录才允许回收。
        // 目录名使用时间戳而不是预估的 contentVersion，避免网络更新在暂存期间推进版本后冲突。
        val imageVersion = "v${org.ao3reader.core.model.currentTimeMillis()}-${@OptIn(ExperimentalUuidApi::class) Uuid.random()}"
        val stagedImages = try {
            parsed.chapters.flatMap { chapter ->
                images.save(existing.id, chapter.index, chapter.images, imageVersion)
            }
        } catch (failure: Throwable) {
            images.clearVersion(existing.id, imageVersion)
            throw failure
        }
        try {
            WorkLocks.forWork(existing.id).withLock {
                val fresh = workDao.localWorkBySourceName(parsed.sourceName)
                    ?: error("本地作品已被删除，请重新导入。")
                check(fresh.id == existing.id) { "本地作品已被替换，请重新导入。" }
                pinBeforeUpdate(existing.id)
                val oldChapters = workDao.chapters(existing.id)
                val oldNotes = notesDao.notesForWork(existing.id)
                val previousState = workDao.contentStateRow(existing.id)
                val nextVersion = (previousState?.contentVersion ?: 0L) + 1L
                val state = (previousState ?: WorkContentStateEntity(
                    workId = existing.id,
                    detailsKey = workDetailsKey(updated),
                )).copy(
                    workId = existing.id,
                    contentVersion = nextVersion,
                    detailsKey = workDetailsKey(updated),
                    activeImageVersion = imageVersion,
                    updatedAt = org.ao3reader.core.model.currentTimeMillis(),
                )
                val newChapters = parsed.toChapterEntities(existing.id)
                val newByTitle = newChapters.groupBy { it.title.trim() }
                val newByBody = newChapters.groupBy { it.body }
                val moveByPosition = oldChapters.mapNotNull { old ->
                    val titleMatches = newByTitle[old.title.trim()].orEmpty()
                    val bodyMatches = newByBody[old.body].orEmpty()
                    val target = when {
                        titleMatches.size == 1 -> titleMatches.single()
                        bodyMatches.size == 1 -> bodyMatches.single()
                        oldChapters.size == 1 && newChapters.size == 1 -> newChapters.single()
                        else -> null
                    }
                    target?.let { old.orderIndex to it.orderIndex }
                }.toMap()
                val noteRelocations = planNoteRelocations(
                    oldRows = oldChapters,
                    newRows = newChapters,
                    notes = oldNotes,
                    // 本地 HTML 没有稳定的远端章 ID；只有唯一摘录命中时才迁移划线，
                    // 整章感想和不确定的坐标保留文字但解除跳转绑定。
                    diff = WorkUpdateDiff(
                        identityUncertain = true,
                        identityUncertainOldIndexes = oldChapters.map { it.orderIndex },
                    ),
                    moveByPosition = moveByPosition,
                    oldVersion = previousState?.contentVersion ?: 0L,
                )
                val oldIndexes = oldChapters
                    .map { it.orderIndex }
                    .filter { it < DETACHED_CHAPTER_BASE }
                    .distinct()
                val affectedIndexes = (oldIndexes + newChapters.map { it.orderIndex }).distinct()
                workDao.applyOutlineUpdate(
                    work = updated,
                    chapters = newChapters,
                    noteMoves = emptyList(),
                    imageMoves = emptyList(),
                    droppedChapters = emptyList(),
                    removedChapters = oldIndexes,
                    lostNoteIds = emptyList(),
                    progress = ProgressEntity(
                        workId = existing.id,
                        chapterIndex = 0,
                        paragraphIndex = 0,
                        scrollOffset = 0,
                        workVersion = nextVersion,
                    ),
                    progressResetParagraph = false,
                    contentState = state,
                    readVersions = emptyList<ChapterReadVersionEntity>(),
                    clearPendingDiff = true,
                    notePolicy = org.ao3reader.core.data.db.OutlineNotePolicy.RETAIN,
                    noteRelocations = noteRelocations,
                    changedChapterIndexes = affectedIndexes,
                    replaceImageChapters = newChapters.map { it.orderIndex },
                    replacementImages = stagedImages,
                    fullReplacement = true,
                    preserveReadingCompletion = false,
                )
            }
        } catch (failure: Throwable) {
            images.clearVersion(existing.id, imageVersion)
            throw failure
        }
        pruneCommittedVersions(existing.id)
        ImportResult.Replaced(existing.id)
    }

    suspend fun delete(workId: Long) = withContext(Dispatchers.IO) {
        workDao.clearTranslationCache(workId)
        val work = workDao.work(workId)
        if (work != null && work.sourceType == SourceType.ONLINE.name && work.remoteId != null) {
            // 与章节抓取 / 目录同步互斥：否则在途的抓取会在清理之后把正文写回来。
            WorkLocks.forWork(workId).withLock {
                workDao.unshelveAndPurge(workId)
            }
            images.clearWork(workId)
            cacheStore.delete(workId)
            return@withContext
        }
        workDao.deleteWork(workId)
        images.clearWork(workId)
        cacheStore.delete(workId)
    }

    suspend fun deleteMany(ids: List<Long>) = withContext(Dispatchers.IO) {
        ids.forEach { id -> delete(id) }
    }

    suspend fun chapterImages(workId: Long, chapterIndex: Int): List<ChapterImageEntity> =
        withContext(Dispatchers.IO) { workDao.chapterImages(workId, chapterIndex) }

    suspend fun saveChapterImages(
        workId: Long,
        chapterIndex: Int,
        parsed: List<org.ao3reader.core.model.ParsedImage>,
        versionToken: String = "live",
    ) = withContext(Dispatchers.IO) {
        if (workId <= 0 || parsed.isEmpty()) return@withContext
        runCatching {
            workDao.deleteChapterImages(workId, chapterIndex)
            images.clearChapter(workId, chapterIndex, versionToken)
            workDao.insertImages(images.save(workId, chapterIndex, parsed, versionToken))
        }
    }

    suspend fun stageChapterImages(
        workId: Long,
        chapterIndex: Int,
        parsed: List<org.ao3reader.core.model.ParsedImage>,
        versionToken: String,
    ): List<org.ao3reader.core.data.db.ChapterImageEntity> = withContext(Dispatchers.IO) {
        if (workId <= 0 || parsed.isEmpty()) return@withContext emptyList()
        runCatching { images.save(workId, chapterIndex, parsed, versionToken) }
            .getOrDefault(emptyList())
    }

    suspend fun discardStagedImageFiles(rows: List<org.ao3reader.core.data.db.ChapterImageEntity>) =
        withContext(Dispatchers.IO) {
            rows.forEach { row -> images.deletePath(row.localPath) }
        }

    suspend fun clearImages(workId: Long) = withContext(Dispatchers.IO) {
        workDao.deleteImages(workId)
        images.clearWork(workId)
    }

    /** 章节重排后章号可能复用，事务提交后按原文件路径清理。 */
    suspend fun clearChapterImageFiles(paths: List<String>) = withContext(Dispatchers.IO) {
        paths.forEach { images.deletePath(it) }
    }

    suspend fun pruneOrphanChapterImages(): Int = withContext(Dispatchers.IO) {
        val referenced = workDao.allImagePaths().mapTo(HashSet()) { it }
        images.pruneOrphanFiles(referenced)
    }

    suspend fun downloadChapterImages(
        workId: Long,
        chapterIndex: Int,
        referer: String?,
    ): Boolean = withContext(Dispatchers.IO) {
        val all = runCatching { workDao.chapterImages(workId, chapterIndex) }
            .getOrDefault(emptyList())
        val pending = all.filter { it.localPath == null }
        if (pending.isEmpty()) return@withContext false
        var changed = false
        pending.forEach { row ->
            if (row.status == ImageStore.FAILED) {
                val key = "$workId:$chapterIndex:${row.ord}"
                if (!retriedLock.withSync { retriedImageFailures.add(key) }) return@forEach
            }
            val stored = images.downloadAndStore(workId, chapterIndex, row.ord, row.sourceUrl, referer, "live")
            if (stored != null) {
                workDao.updateImage(
                    workId, chapterIndex, row.ord,
                    stored.path, stored.width, stored.height, ImageStore.OK,
                )
                changed = true
            } else {
                workDao.updateImage(workId, chapterIndex, row.ord, null, 0, 0, ImageStore.FAILED)
            }
        }
        changed
    }

    private suspend fun saveImages(workId: Long, parsed: ParsedBook) {
        if (parsed.chapters.all { it.images.isEmpty() }) return
        runCatching {
            val rows = parsed.chapters.flatMap { chapter ->
                images.save(workId, chapter.index, chapter.images)
            }
            if (rows.isNotEmpty()) workDao.insertImages(rows)
        }
    }

    suspend fun createGroup(name: String, pinned: Boolean): Long = withContext(Dispatchers.IO) {
        val order = if (pinned) groupDao.minPinnedGroupOrder() - 1 else groupDao.maxNormalGroupOrder() + 1
        groupDao.createGroup(GroupEntity(name = name.trim(), pinned = pinned, sortOrder = order))
    }

    suspend fun reorderGroups(orderedIds: List<Long>, movedId: Long) = withContext(Dispatchers.IO) {
        if (orderedIds.size < 2) return@withContext
        val current = groupDao.groupsOnce().associate { it.id to it.pinned }
        val plan = planGroupOrder(current, orderedIds, movedId)
        if (plan.isNotEmpty()) groupDao.applyGroupOrder(plan)
    }

    suspend fun setGroupPinned(groupId: Long, pinned: Boolean) = withContext(Dispatchers.IO) {
        groupDao.setGroupPinned(groupId, pinned)
    }

    suspend fun renameGroup(groupId: Long, name: String) = withContext(Dispatchers.IO) {
        groupDao.renameGroup(groupId, name.trim())
    }

    suspend fun deleteGroup(groupId: Long) = withContext(Dispatchers.IO) { groupDao.deleteGroup(groupId) }

    suspend fun deleteGroups(groupIds: List<Long>) = withContext(Dispatchers.IO) {
        if (groupIds.isNotEmpty()) groupDao.deleteGroups(groupIds)
    }

    fun workIdsInGroup(groupId: Long): Flow<List<Long>> = groupDao.observeWorkIdsInGroup(groupId)

    suspend fun addToGroup(workId: Long, groupId: Long) = withContext(Dispatchers.IO) {
        groupDao.addWorkToGroup(WorkGroupEntity(workId, groupId))
    }

    suspend fun removeFromGroup(workId: Long, groupId: Long) = withContext(Dispatchers.IO) {
        groupDao.removeWorkFromGroup(workId, groupId)
    }

    suspend fun groupsForWork(workId: Long): List<Long> = withContext(Dispatchers.IO) {
        groupDao.groupsForWork(workId)
    }

    fun notes(workId: Long): Flow<List<ReaderNote>> =
        combine(notesDao.observeNotesWithThoughts(workId), notesDao.observeAccessible(workId)) { rows, accessible ->
            rows.map { row ->
                val note = row.toDomain()
                if (accessible) note else note.copy(anchorState = NOTE_JUMP_STATE_INACCESSIBLE)
            }
        }

    suspend fun countChapterNotes(workId: Long, indexes: List<Int>): Int =
        indexes.distinct().chunked(500).sumOf { notesDao.countChapterNotes(workId, it) }

    data class NoteSource(val version: Long, val chapter: Chapter)
    private data class NoteTarget(
        val index: Int?,
        val state: String = "",
        val originChapterIndex: Int? = null,
        val originChapterTitle: String = "",
        val originChapterId: String = "",
        val originVersion: Long = 0,
    )

    private suspend fun noteTarget(workId: Long, index: Int?, source: NoteSource?): NoteTarget {
        if (source == null || index == null) return NoteTarget(index)
        val old = source.chapter
        val sameVersion = contentVersion(workId) == source.version
        val id = old.remoteChapterId
        if (sameVersion && id == null && workDao.work(workId)?.sourceType != SourceType.ONLINE.name) {
            return NoteTarget(index)
        }
        val current = when {
            id != null -> workDao.chapterByRemoteId(workId, id)
            sameVersion -> workDao.chapter(workId, index)
            else -> null
        }
        if (current != null && current.remoteChapterId == id &&
            (current.body == old.body || sameVersion && old.body.isBlank())
        ) return NoteTarget(current.orderIndex)

        val uncertain = runCatching {
            workDao.updateDiffRow(workId)?.diffJson?.toWorkUpdateDiff()?.identityUncertain == true
        }.getOrDefault(false)
        val reason = if (uncertain) {
            org.ao3reader.core.model.NOTE_JUMP_STATE_IDENTITY_UNCERTAIN
        } else {
            NOTE_JUMP_STATE_CHAPTER_REMOVED
        }
        return NoteTarget(
            index = null,
            state = reason,
            originChapterIndex = index,
            originChapterTitle = old.title,
            originChapterId = id.orEmpty(),
            originVersion = source.version,
        )
    }

    suspend fun saveNote(workId: Long, chapterIndex: Int?, text: String, source: NoteSource? = null): Long =
        withContext(Dispatchers.IO) {
            WorkLocks.forWork(workId).withLock {
                val target = noteTarget(workId, chapterIndex, source)
                notesDao.saveNote(NoteEntity(
                    workId = workId, chapterIndex = target.index,
                    text = text.trim(), anchorState = target.state,
                    originChapterIndex = target.originChapterIndex,
                    originChapterTitle = target.originChapterTitle,
                    originChapterId = target.originChapterId,
                    originVersion = target.originVersion,
                ))
            }
        }

    suspend fun saveHighlight(
        workId: Long,
        chapterIndex: Int,
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        quote: String,
        note: String? = null,
        endParagraphIndex: Int? = null,
        source: NoteSource? = null,
        anchorLayer: String = "ORIGINAL",
        translationProfile: String = "",
        translationQuote: String? = null,
        translationStartOffset: Int? = null,
        translationEndOffset: Int? = null,
        translationKey: String = "",
        pieces: List<org.ao3reader.core.model.HighlightPiece> = emptyList(),
    ): Long = withContext(Dispatchers.IO) {
        WorkLocks.forWork(workId).withLock {
            val target = noteTarget(workId, chapterIndex, source)
            if (pieces.isNotEmpty()) {
                val entity = NoteEntity(
                    workId = workId, chapterIndex = target.index, text = "", kind = NOTE_KIND_HIGHLIGHT,
                    anchorState = target.state, paragraphIndex = paragraphIndex, startOffset = startOffset,
                    endParagraphIndex = endParagraphIndex, endOffset = endOffset, quote = quote,
                    anchorLayer = anchorLayer, translationProfile = translationProfile,
                    translationQuote = translationQuote, translationStartOffset = translationStartOffset,
                    translationEndOffset = translationEndOffset, translationKey = translationKey,
                    originChapterIndex = target.originChapterIndex,
                    originChapterTitle = target.originChapterTitle,
                    originChapterId = target.originChapterId,
                    originVersion = target.originVersion,
                )
                return@withLock notesDao.savePieces(entity, pieces, note)
            }
            saveHighlightLocked(workId, target.index, paragraphIndex, startOffset,
                endOffset, quote, note, endParagraphIndex, target.state, anchorLayer,
                translationProfile, translationQuote, translationStartOffset,
                translationEndOffset, translationKey, target)
        }
    }

    private suspend fun saveHighlightLocked(
        workId: Long, chapterIndex: Int?, paragraphIndex: Int, startOffset: Int, endOffset: Int,
        quote: String, note: String?, endParagraphIndex: Int?, anchorState: String,
        anchorLayer: String = "ORIGINAL",
        translationProfile: String = "",
        translationQuote: String? = null,
        translationStartOffset: Int? = null,
        translationEndOffset: Int? = null,
        translationKey: String = "",
        target: NoteTarget? = null,
    ): Long {
        val tailParagraph = endParagraphIndex?.takeIf { it > paragraphIndex }
        val existing = notesDao.findHighlight(
            workId,
            chapterIndex,
            paragraphIndex,
            startOffset,
            endOffset,
            tailParagraph,
            quote,
            anchorState,
            anchorLayer,
            translationProfile,
            translationQuote,
        )
        if (existing != null) {
            if (!note.isNullOrBlank()) {
                notesDao.insertThought(ThoughtEntity(noteId = existing.id, text = note.trim()))
            }
            return existing.id
        }
        val id = notesDao.saveNote(
            NoteEntity(
                workId = workId,
                chapterIndex = chapterIndex,
                text = "",
                kind = NOTE_KIND_HIGHLIGHT,
                anchorState = anchorState,
                paragraphIndex = paragraphIndex,
                startOffset = startOffset,
                endParagraphIndex = tailParagraph,
                endOffset = endOffset,
                quote = quote,
                anchorLayer = anchorLayer,
                translationProfile = translationProfile,
                translationQuote = translationQuote,
                translationStartOffset = translationStartOffset,
                translationEndOffset = translationEndOffset,
                translationKey = translationKey,
                originChapterIndex = target?.originChapterIndex,
                originChapterTitle = target?.originChapterTitle.orEmpty(),
                originChapterId = target?.originChapterId.orEmpty(),
                originVersion = target?.originVersion ?: 0,
            ),
        )
        if (!note.isNullOrBlank()) {
            notesDao.insertThought(ThoughtEntity(noteId = id, text = note.trim()))
        }
        return id
    }

    suspend fun addThought(noteId: Long, text: String): Long = withContext(Dispatchers.IO) {
        notesDao.insertThought(ThoughtEntity(noteId = noteId, text = text.trim()))
    }

    suspend fun updateThought(thoughtId: Long, text: String) = withContext(Dispatchers.IO) {
        notesDao.updateThought(thoughtId, text.trim())
    }

    suspend fun deleteThought(thoughtId: Long) = withContext(Dispatchers.IO) {
        notesDao.deleteThought(thoughtId)
    }

    suspend fun updateNoteText(noteId: Long, text: String) = withContext(Dispatchers.IO) {
        notesDao.updateNoteText(noteId, text.trim())
    }

    suspend fun deleteNote(noteId: Long) = withContext(Dispatchers.IO) { notesDao.deleteNote(noteId) }

    suspend fun deleteNotes(noteIds: List<Long>): Int = withContext(Dispatchers.IO) {
        notesDao.deleteNotes(noteIds)
    }

    suspend fun deleteThoughts(thoughtIds: List<Long>): Int = withContext(Dispatchers.IO) {
        notesDao.deleteThoughts(thoughtIds)
    }
}
