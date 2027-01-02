package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.toDomain
import org.ao3reader.core.data.db.toEntity
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3ChapterCounts
import org.ao3reader.core.data.online.Ao3ChapterOutline
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.Ao3WorkBundle
import org.ao3reader.core.data.online.Ao3WorkOutline
import org.ao3reader.core.model.CacheStatus
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.Work
import org.ao3reader.core.parsing.TagSanitizer

data class OnlineWorkPreview(
    val work: Work,
    val chapters: List<Chapter>,
    val inShelf: Boolean,
    val hasRow: Boolean = true,
    val bundle: Ao3WorkBundle? = null,
)

sealed interface ShadowWriteResult {
    data class Written(val workId: Long) : ShadowWriteResult
    data class ExistingInShelf(val workId: Long) : ShadowWriteResult
    data object SkippedIncomplete : ShadowWriteResult
    data class Failed(val reason: String?) : ShadowWriteResult
}

data class ImportOutcome(
    val remoteId: String,
    val localId: Long? = null,
    val skipped: Boolean = false,
    val needsAdultConsent: Boolean = false,
    val adultConsentUrl: String? = null,
    val error: String? = null,
) {
    val ok: Boolean get() = localId != null
}

class ImportAbortedException(val done: List<ImportOutcome>) : Exception("AO3 需要人工验证")

class OnlineWorkRepository(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val accountDao: OnlineAccountDao,
    private val library: LibraryRepository,
    private val sync: WorkSyncCoordinator,
) {
    private val client: Ao3Client get() = session.client

    private suspend fun isMarkedForLater(remoteId: String): Boolean =
        session.accountKey?.let { accountDao.isMarkedForLater(remoteId, it) } ?: false

    private suspend fun isSubscribed(remoteId: String): Boolean =
        session.accountKey?.let { accountDao.isSubscribed(remoteId, it) } ?: false

    private fun workWriteLock(workId: Long): Mutex = sync.workWriteLock(workId)

    suspend fun subscriptionState(remoteId: String): Boolean? = withContext(Dispatchers.IO) {
        runCatching { client.workSubscriptionState(remoteId) }.getOrNull()
    }

    suspend fun preview(remoteId: String, force: Boolean = false): OnlineWorkPreview =
        withContext(Dispatchers.IO) {
            val existing = workDao.workByRemoteId(remoteId)
            val localChapters = existing?.let { library.chapterListLite(it.id) }.orEmpty()
            // 历史正文和笔记必须跟随本地快照展示，远端变动由详情页发起只读核对。
            if (existing != null && (existing.shelfState == 1 ||
                    localChapters.isNotEmpty() && workDao.hasUserContent(existing))
            ) {
                if (force) sync.checkWorkUpdate(existing.id, bypassCache = true)
                return@withContext OnlineWorkPreview(
                    work = existing.toDomain(),
                    chapters = localChapters,
                    inShelf = existing.shelfState == 1,
                    hasRow = true,
                )
            }
            val bundle = try {
                client.loadWorkBundle(remoteId)
            } catch (failure: Exception) {
                session.noteFailure(failure)
                if (force) throw failure
                if (existing != null && localChapters.isNotEmpty()) {
                    return@withContext OnlineWorkPreview(
                        work = existing.toDomain(),
                        chapters = localChapters,
                        inShelf = false,
                        hasRow = true,
                    )
                }
                throw failure
            }
            OnlineWorkPreview(
                work = bundle.toPreviewWork().copy(
                    id = existing?.id ?: 0L,
                    kudosGiven = existing?.kudosGiven ?: false,
                    markedForLater = isMarkedForLater(remoteId),
                    subscribed = isSubscribed(remoteId),
                ),
                chapters = bundle.toPreviewChapters(),
                inShelf = existing?.shelfState == 1,
                hasRow = existing != null,
                bundle = bundle,
            )
        }

    suspend fun ensureShadow(remoteId: String, bundle: Ao3WorkBundle): ShadowWriteResult =
        withContext(Dispatchers.IO) {
            try {
                val outline = bundle.toOutline()
                if (outline.summary.remoteId != remoteId || remoteSnapshotError(outline) != null) {
                    return@withContext ShadowWriteResult.SkippedIncomplete
                }
                val existing = workDao.workByRemoteId(remoteId)
                if (existing != null && existing.shelfState == 1) {
                    return@withContext ShadowWriteResult.ExistingInShelf(existing.id)
                }
                val base = bundle.toPreviewWork().toEntity().copy(
                    markedForLater = isMarkedForLater(remoteId),
                    subscribed = isSubscribed(remoteId),
                )
                val write = workDao.writeShadowSnapshot(
                    remoteId = remoteId,
                    base = base,
                    chapters = bundle.toPreviewChapters().map { it.toEntity() },
                )
                when {
                    write.inShelf -> ShadowWriteResult.ExistingInShelf(write.workId)
                    write.needsMerge -> {
                        sync.checkOutline(write.workId, false, outline)
                        ShadowWriteResult.Written(write.workId)
                    }
                    write.workId > 0L -> ShadowWriteResult.Written(write.workId)
                    else -> ShadowWriteResult.Failed(null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ShadowWriteResult.Failed(failure.message)
            }
        }

    private fun Ao3WorkBundle.toPreviewWork(): Work {
        val counts = Ao3ChapterCounts.parse(summary.chapters)
        return Work(
            id = 0,
            remoteId = summary.remoteId,
            sourceType = SourceType.ONLINE,
            title = summary.title.ifBlank { "未命名作品" },
            author = summary.author,
            rating = summary.rating,
            warnings = TagSanitizer.cleanWarnings(summary.warnings),
            category = summary.category,
            fandoms = summary.fandoms,
            relationships = summary.relationships,
            characters = summary.characters,
            additionalTags = summary.additionalTags,
            language = summary.language,
            wordCount = summary.words,
            publishedChapters = storedPublishedChapters(
                published = counts.published,
                parsedCount = chapters.size,
            ),
            chapterCount = counts.total ?: if (summary.chapters.contains("/?")) null else chapters.size,
            completion = summary.completion,
            summary = summary.summary,
            summaryLinks = summary.summaryLinks,
            sourceName = "AO3 ${summary.remoteId}",
            sourceUrl = summary.url,
            publishedAt = summary.published.ifBlank { null },
            remoteUpdatedAt = summary.updated,
            kudos = summary.kudos,
            hits = summary.hits,
            cacheStatus = CacheStatus.NONE,
        )
    }

    private fun Ao3WorkBundle.toPreviewChapters(): List<Chapter> = chapters.mapIndexed { position, item ->
        Chapter(
            workId = 0,
            index = position,
            title = item.title,
            body = "",
            remoteChapterId = item.remoteChapterId,
        )
    }

    suspend fun libraryRemoteIds(): Set<String> = withContext(Dispatchers.IO) {
        workDao.onlineRemoteIds().toSet()
    }

    fun libraryRemoteIdFlow(): Flow<Set<String>> = workDao.observeOnlineRemoteIds().map { it.toSet() }

    /** 批量入库：严格串行，一次只处理一本。 */
    suspend fun addManyToLibrary(
        works: List<OnlineWork>,
        skip: Set<String> = emptySet(),
        onProgress: (
            done: Int,
            total: Int,
            current: OnlineWork,
            chapterDone: Int,
            chapterTotal: Int,
        ) -> Unit = { _, _, _, _, _ -> },
    ): List<ImportOutcome> = withContext(Dispatchers.IO) {
        _importRunning.value = true
        try {
            val out = ArrayList<ImportOutcome>(works.size)
            works.forEachIndexed { index, work ->
                if (work.remoteId in skip) {
                    out += ImportOutcome(work.remoteId, skipped = true)
                } else {
                    onProgress(index + 1, works.size, work, 0, 0)
                    runCatching {
                        addToLibrary(work.remoteId, summaryHint = work) { chapterDone, chapterTotal ->
                            onProgress(index + 1, works.size, work, chapterDone, chapterTotal)
                        }
                    }
                        .onSuccess { out += ImportOutcome(work.remoteId, localId = it) }
                        .onFailure { failure ->
                            // runCatching 会连 CancellationException 一起吞掉，必须手动放行， 否则取消后还会继续跑下一本。
                            if (failure is CancellationException) throw failure
                            when (failure) {
                                is Ao3ChallengeRequiredException ->
                                    throw ImportAbortedException(out.toList())
                                is Ao3AdultConsentRequired -> out += ImportOutcome(
                                    work.remoteId,
                                    needsAdultConsent = true,
                                    adultConsentUrl = failure.workUrl,
                                    error = "需要成人内容确认",
                                )
                                else -> out += ImportOutcome(
                                    work.remoteId,
                                    error = failure.message ?: "入库失败",
                                )
                            }
                        }
                }
                yield()
            }
            out
        } finally {
            _importRunning.value = false
        }
    }

    suspend fun addToLibrary(
        remoteId: String,
        summaryHint: OnlineWork? = null,
        bundle: Ao3WorkBundle? = null,
        onChapterProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        val existing = workDao.workByRemoteId(remoteId)
        try {
            val outline = if (bundle != null && !bundle.indexIncomplete) {
                bundle.toOutline()
            } else {
                client.loadWorkOutline(remoteId, summaryHint ?: bundle?.summary)
            }
            require(outline.summary.remoteId == remoteId) { "作品身份不符。" }
            if (existing != null && workDao.chapterCount(existing.id) > 0 &&
                (existing.shelfState == 1 || workDao.hasUserContent(existing))
            ) {
                workWriteLock(existing.id).withLock {
                    val fresh = requireNotNull(workDao.work(existing.id))
                    if (fresh.shelfState != 1) workDao.updateWork(fresh.copy(shelfState = 1))
                }
                sync.checkOutline(existing.id, false, outline)
                return@withContext existing.id
            }
            val summary = outline.summary
            // x = 已发布章数（可读），y = 计划总章数（仅展示）；"?" 时 y 为 null。
            val counts = Ao3ChapterCounts.parse(summary.chapters)
            val now = org.ao3reader.core.model.currentTimeMillis()
            val work = Work(
                id = existing?.id ?: 0,
                remoteId = remoteId,
                sourceType = SourceType.ONLINE,
                title = summary.title,
                author = summary.author,
                rating = summary.rating,
                warnings = TagSanitizer.cleanWarnings(summary.warnings),
                category = summary.category,
                fandoms = summary.fandoms,
                relationships = summary.relationships,
                characters = summary.characters,
                additionalTags = summary.additionalTags,
                language = summary.language,
                wordCount = summary.words,
                publishedChapters = storedPublishedChapters(
                    published = outline.publishedChapters ?: counts.published,
                    parsedCount = outline.chapters.size,
                ),
                chapterCount = counts.total
                    ?: if (summary.chapters.contains("/?")) null else outline.chapters.size,
                completion = summary.completion,
                summary = summary.summary,
                summaryLinks = summary.summaryLinks,
                sourceName = "AO3 ${summary.remoteId}",
                sourceUrl = summary.url,
                publishedAt = summary.published.ifBlank { null },
                remoteUpdatedAt = summary.updated,
                kudos = summary.kudos,
                hits = summary.hits,
                // 续写元数据时保留本地的 Kudos / Marked for Later / 订阅记录，避免被刷新覆盖。
                kudosGiven = existing?.kudosGiven ?: false,
                markedForLater = isMarkedForLater(remoteId),
                subscribed = isSubscribed(remoteId),
                cachedAt = now,
                cacheStatus = if (existing?.cacheStatus == CacheStatus.CACHED.name) {
                    CacheStatus.CACHED
                } else {
                    CacheStatus.ONLINE
                },
                createdAt = existing?.createdAt ?: now,
                lastReadAt = existing?.lastReadAt,
                finishedAt = existing?.finishedAt,
                finishedTotal = existing?.finishedTotal,
                finishedCompleted = existing?.finishedCompleted,
            )
            val entity = work.toEntity().copy(
                shelfState = 1,
                cacheChapters = existing?.cacheChapters ?: 0,
                cacheWords = existing?.cacheWords ?: 0,
            )
            val summaryBody = summary.summary.trim()
            fun hasBody(body: String): Boolean = body.isNotBlank() && body.trim() != summaryBody

            val prefetch = prefetchChapterIndexes(outline.chapters.size)
            if (prefetch.isNotEmpty()) onChapterProgress(1, prefetch.size)
            // 写库前先取得第一章正文，确保入库后可以阅读。
            val previewFirst = outline.firstChapter?.takeIf { it.index == 0 && hasBody(it.body) }
            val firstRemoteId = outline.chapters.first().remoteChapterId
            val localFirstBody = existing?.let { workDao.chapter(it.id, 0) }
                ?.takeIf { it.remoteChapterId == firstRemoteId }?.body.orEmpty()
            val fetchedFirst = if (previewFirst == null && !hasBody(localFirstBody)) {
                loadChapterForImport(remoteId, outline.chapters.first())
            } else {
                null
            }
            val firstParsed = previewFirst ?: fetchedFirst
            require(firstParsed?.remoteChapterId == null || firstParsed.remoteChapterId == firstRemoteId) {
                "首章身份不符，请重新获取目录。"
            }
            val firstBody = firstParsed?.body ?: localFirstBody

            fun chapterRow(item: Ao3ChapterOutline, parsed: ParsedChapter?, body: String) = ChapterEntity(
                workId = existing?.id ?: 0,
                orderIndex = item.index,
                title = item.title,
                body = body,
                audioData = parsed?.let { org.ao3reader.core.model.AudioCodec.encode(it.audios) }.orEmpty(),
                formattingData = parsed?.let {
                    org.ao3reader.core.model.ChapterFormatCodec.encode(
                        it.formatting,
                        if (item.title.trim() == it.title.trim()) {
                            it.titleAlignment
                        } else {
                            org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
                        },
                        it.noteLinks,
                        it.endNoteLinks,
                        it.summaryLinks,
                        it.afterwordLinks,
                        if (item.title.trim() == it.title.trim()) it.titleLanguageTag else null,
                        it.noteFormatting,
                        it.endNoteFormatting,
                        it.summaryFormatting,
                        it.afterwordFormatting,
                    )
                }.orEmpty(),
                notes = parsed?.notes.orEmpty(),
                endNotes = parsed?.endNotes.orEmpty(),
                afterword = parsed?.afterword.orEmpty(),
                remoteChapterId = item.remoteChapterId,
                chapterSummary = parsed?.chapterSummary,
            )

            val chapters = outline.chapters.map { item ->
                val parsed = firstParsed?.takeIf { it.index == item.index }
                chapterRow(item, parsed, if (item.index == 0) firstBody else "")
            }
            val workId = if (existing == null) {
                val inserted = workDao.insertOnlineIfAbsent(entity, chapters)
                if (inserted <= 0) {
                    val raced = requireNotNull(workDao.workByRemoteId(remoteId))
                    check(raced.shelfState == 1) { "作品详情已变化，请重新入库。" }
                    sync.checkOutline(raced.id, false, outline)
                    return@withContext raced.id
                }
                inserted
            } else {
                val restoredId = workWriteLock(existing.id).withLock {
                    val fresh = requireNotNull(workDao.work(existing.id))
                    val empty = workDao.chapterCount(fresh.id) == 0
                    check((fresh.shelfState != 1 || empty) && !workDao.hasReattachBlockingContent(fresh)) {
                        "本地作品已变化，请重新打开详情。"
                    }
                    workDao.replaceBookContent(entity.copy(id = fresh.id), chapters.map { it.copy(workId = fresh.id) })
                    existing.id
                }
                library.pruneCommittedVersions(restoredId)
                restoredId
            }
            firstParsed?.takeIf { it.images.isNotEmpty() }?.let { parsed ->
                workWriteLock(workId).withLock {
                    val firstId = outline.chapters.firstOrNull()?.remoteChapterId
                    val target = if (firstId != null) {
                        workDao.chapterListLite(workId).firstOrNull { it.remoteChapterId == firstId }
                    } else {
                        workDao.chapterListLite(workId).firstOrNull()
                    }
                    if (target != null) library.saveChapterImages(workId, target.orderIndex, parsed.images)
                }
            }
            prefetch.forEachIndexed { position, index ->
                if (position == 0) return@forEachIndexed
                onChapterProgress(position + 1, prefetch.size)
                if (hasBody(workDao.chapter(workId, index)?.body.orEmpty())) return@forEachIndexed
                val item = outline.chapters.getOrNull(index) ?: return@forEachIndexed
                try {
                    val parsed = loadChapterForImport(remoteId, item)
                    if (parsed.remoteChapterId != null && parsed.remoteChapterId != item.remoteChapterId) {
                        return@forEachIndexed
                    }
                    // 网络在锁外；写回前按 remoteChapterId 重新定位，避免目录已被同步重排。
                    workWriteLock(workId).withLock {
                        val fresh = workDao.work(workId) ?: return@withLock
                        if (fresh.shelfState != 1 || workDao.updateDiffRow(workId) != null) return@withLock
                        val freshLite = workDao.chapterListLite(workId)
                        val target = if (item.remoteChapterId != null) {
                            freshLite.firstOrNull { it.remoteChapterId == item.remoteChapterId }
                        } else {
                            freshLite.getOrNull(index)?.takeIf { freshLite.size == outline.chapters.size }
                        } ?: return@withLock
                        if (hasBody(workDao.chapter(workId, target.orderIndex)?.body.orEmpty())) {
                            return@withLock
                        }
                        workDao.updateChapter(
                            chapterRow(item, parsed, parsed.body)
                                .copy(workId = workId, orderIndex = target.orderIndex),
                        )
                        if (parsed.images.isNotEmpty()) {
                            library.saveChapterImages(workId, target.orderIndex, parsed.images)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // 作品与索引已提交，失败只影响这一章能否离线读；阅读器会按需重试。
                }
            }
            workId
        } catch (failure: Exception) {
            session.noteFailure(failure)
            throw failure
        }
    }

    private fun loadChapterForImport(remoteId: String, item: Ao3ChapterOutline): ParsedChapter =
        client.loadChapter(
            remoteId = remoteId,
            remoteChapterId = item.remoteChapterId,
            index = item.index,
            title = item.title,
        )

    private val _importRunning = MutableStateFlow(false)

    val importRunning: StateFlow<Boolean> = _importRunning.asStateFlow()
}
