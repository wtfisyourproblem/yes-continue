package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ao3reader.core.data.db.ChapterAnchorUpdate
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.ChapterImageEntity
import org.ao3reader.core.data.db.ChapterOrderMove
import org.ao3reader.core.data.db.NoteChapterMove
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.TranslationDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.epub.CachedWorkFormat
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.online.AO3_BASE
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.Ao3IncompleteSnapshotException
import org.ao3reader.core.data.online.Ao3NetworkException
import org.ao3reader.core.model.CacheStatus
import org.ao3reader.core.model.DownloadTitleIssue
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.UpdateApproval
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.model.chapterBodyHash
import org.ao3reader.core.model.contentKey
import org.ao3reader.core.model.snapshotContentKey
import org.ao3reader.core.parsing.Ao3HtmlWorkParser
import org.ao3reader.core.parsing.BookParserRegistry

data class CachedChapterStats(
    val bodyChapters: Int,
    val translatedChapters: Int,
    val totalChapters: Int = 0,
    val cachedAt: Long? = null,
)

internal class CachedWorkService(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val notesDao: NotesDao,
    private val translationDao: TranslationDao,
    private val library: LibraryRepository,
    private val cacheStore: CachedWorkStore,
    private val onProgress: (DownloadProgress) -> Unit,
    private val recheckTarget: suspend (PreparedUpdate) -> org.ao3reader.core.model.UpdateCheck?,
    private val verifyBodies: suspend (PreparedUpdate, List<ParsedChapter>, List<DownloadTitleIssue>) -> BodyVerification,
    private val onCommitted: suspend (Long, WorkUpdateDiff?) -> Unit = { _, _ -> },
) {
    private val client: Ao3Client get() = session.client

    private fun workWriteLock(workId: Long): Mutex = WorkLocks.forWork(workId)

    private fun publishDownload(
        workId: Long,
        done: Int? = null,
        total: Int? = null,
        indeterminate: Boolean = false,
        phase: SyncPhase? = null,
        finished: Boolean = false,
        message: String? = null,
    ) {
        onProgress(DownloadProgress(workId, done, total, indeterminate, phase, finished, message))
    }

    internal suspend fun cacheWorkFile(
        workId: Long,
        remoteId: String,
        summary: String,
        chapterCount: Int,
        update: Boolean = false,
        prepared: PreparedUpdate,
        approval: UpdateApproval? = null,
        forceReplace: Boolean = false,
    ) {
        val held = if (forceReplace) null else cacheStore.takeReview(workId, approval?.confirmKey)
        if (held != null) {
            val (format, bytes) = held
            publishDownload(workId, indeterminate = true, phase = SyncPhase.PARSING)
            val book = try {
                when (format) {
                    CachedWorkFormat.EPUB -> BookParserRegistry.parse("ao3-$remoteId.epub", bytes)
                    CachedWorkFormat.HTML -> Ao3HtmlWorkParser.parse(
                        bytes.decodeToString(), "ao3-$remoteId.html", "$AO3_BASE/works/$remoteId",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (book != null) {
                if (!forceReplace) validateTarget(prepared)
                applyCachedBook(workId, book, summary, bytes, format, chapterCount, update, prepared, approval, forceReplace)
                return
            }
        }
        val links = client.workDownloadLinks(remoteId)
        val workUrl = "$AO3_BASE/works/$remoteId"
        var applying = false
        var epubFailure: Throwable? = null

        if (links.epub != null) {
            try {
                publishDownload(workId, indeterminate = true, phase = SyncPhase.EPUB)
                val bytes = client.downloadEpub(links.epub, workUrl)
                currentCoroutineContext().ensureActive()

                publishDownload(workId, indeterminate = true, phase = SyncPhase.PARSING)
                val book = BookParserRegistry.parse("ao3-$remoteId.epub", bytes)
                applying = true
                if (!forceReplace) validateTarget(prepared)
                applyCachedBook(
                    workId = workId,
                    book = book,
                    summary = summary,
                    bytes = bytes,
                    format = CachedWorkFormat.EPUB,
                    chapterCount = chapterCount,
                    update = update,
                    prepared = prepared,
                    approval = approval,
                    forceReplace = forceReplace,
                )
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (fatal: Ao3AuthenticationRequired) {
                throw fatal
            } catch (fatal: Ao3ChallengeRequiredException) {
                throw fatal
            } catch (fatal: Ao3AdultConsentRequired) {
                throw fatal
            } catch (failure: Throwable) {
                if (applying || failure is CommitRejectedException) throw failure
                epubFailure = failure
            }
        }

        val htmlUrl = links.html
            ?: throw (epubFailure ?: Ao3NetworkException("AO3 没有提供可用的下载格式。"))
        publishDownload(workId, indeterminate = true, phase = SyncPhase.HTML)
        val html = try {
            client.downloadHtml(htmlUrl, workUrl)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (fatal: Ao3AuthenticationRequired) {
            throw fatal
        } catch (fatal: Ao3ChallengeRequiredException) {
            throw fatal
        } catch (fatal: Ao3AdultConsentRequired) {
            throw fatal
        } catch (failure: Throwable) {
            val epubReason = epubFailure?.message?.takeIf(String::isNotBlank)
            throw Ao3NetworkException(
                buildString {
                    append("EPUB 与 HTML 都没能下载。")
                    if (epubReason != null) append("EPUB：").append(epubReason).append("；")
                    append("HTML：").append(failure.message ?: "下载失败")
                },
            )
        }
        currentCoroutineContext().ensureActive()

        publishDownload(workId, indeterminate = true, phase = SyncPhase.PARSING)
        val book = Ao3HtmlWorkParser.parse(html, "ao3-$remoteId.html", "$AO3_BASE/works/$remoteId")
        if (!forceReplace) validateTarget(prepared)
        applyCachedBook(
            workId = workId,
            book = book,
            summary = summary,
            bytes = html.encodeToByteArray(),
            format = CachedWorkFormat.HTML,
            chapterCount = chapterCount,
            update = update,
            prepared = prepared,
            approval = approval,
            forceReplace = forceReplace,
        )
    }

    private suspend fun validateTarget(prepared: PreparedUpdate) {
        val latest = recheckTarget(prepared) ?: return
        if (latest.errorKind == null && latest.confirmKey != null) throw ApprovalRequired(latest)
        throw CommitRejectedException(latest.errorMessage ?: "作品再次发生变化，已保留本地版本，请重新检查。")
    }

    internal class ApprovalRequired(val check: org.ao3reader.core.model.UpdateCheck) : IllegalStateException()
    internal class CommitRejectedException(
        message: String,
        val allowForceUpdate: Boolean = true,
    ) : IllegalStateException(message)

    /** 解析结果严格对齐目标快照，整本内容在一个事务中切换。 */
    private suspend fun applyCachedBook(
        workId: Long,
        book: ParsedBook,
        summary: String,
        bytes: ByteArray,
        format: CachedWorkFormat,
        chapterCount: Int,
        update: Boolean,
        prepared: PreparedUpdate,
        approval: UpdateApproval?,
        forceReplace: Boolean = false,
    ) = workWriteLock(workId).withLock {
        val work = workDao.work(workId)
            ?: throw CommitRejectedException("作品不存在，本次下载结果已丢弃。", allowForceUpdate = false)
        if (work.shelfState != 1) {
            throw CommitRejectedException("作品已从书库移除，本次下载结果已丢弃。", allowForceUpdate = false)
        }
        val observedTarget = prepared.target
            ?: throw CommitRejectedException("更新准备结果已失效，请重新检查更新。")
        if (observedTarget.remoteId != work.remoteId) {
            throw CommitRejectedException("作品信息不一致，请重新核对后重试。")
        }
        val state = workDao.contentStateRow(workId)
            ?: throw CommitRejectedException("内容版本状态缺失，请重新核对更新。")
        if (!forceReplace && state.contentVersion != prepared.localVersion) {
            throw CommitRejectedException("本地内容已变化，请重新核对更新。")
        }
        val diffRow = workDao.updateDiffRow(workId)
        if (!forceReplace) {
            if (prepared.requiresConfirmation) {
                if (approval == null ||
                    approval.workId != workId ||
                    approval.localVersion != prepared.localVersion ||
                    approval.confirmKey != prepared.confirmKey ||
                    approval.policy != prepared.policy ||
                    diffRow?.confirmKey != prepared.confirmKey
                ) {
                    throw CommitRejectedException("更新确认已失效，请重新核对差异。")
                }
            } else if (diffRow != null) {
                val storedDiff = diffRow.diffJson.toWorkUpdateDiff()
                if (storedDiff?.requiresReview == true) {
                    throw CommitRejectedException("发现新的实质更新，请重新确认。")
                }
            }
        }

        val oldRows = (if (forceReplace) workDao.chapters(workId) else prepared.identifiedOldChapters)
            .sortedBy { it.orderIndex }
        val forced = if (forceReplace) planForcedDownload(work, oldRows, observedTarget, book) else null
        val target = forced?.target ?: observedTarget
        val plan = forced?.plan ?: prepared.plan
            ?: throw CommitRejectedException("更新准备结果已失效，请重新检查更新。")
        val structurePlan = plan.structureChanged && plan.chapters != null
        val planRows = if (structurePlan) plan.chapters!! else oldRows
        if (planRows.isEmpty()) {
            throw CommitRejectedException("目标目录为空，已取消提交。", allowForceUpdate = false)
        }

        val aligned = forced?.chapters ?: book.chapters.sortedBy { it.index }
        val titleIssues = checkDownloadedChapters(aligned, planRows, if (forceReplace) aligned.size else chapterCount, summary)
        val normalized = aligned.mapIndexed { index, chapter ->
            chapter.copy(
                index = index,
                remoteChapterId = if (forceReplace) {
                    chapter.remoteChapterId
                } else {
                    planRows[index].remoteChapterId
                },
            )
        }
        val appliedDiff = if (forceReplace) {
            requireNotNull(forced).diff
        } else {
            when (val result = verifyBodies(prepared, normalized, titleIssues)) {
                is BodyVerification.Verified -> result.appliedDiff
                is BodyVerification.NeedsReview -> {
                    val key = result.check.confirmKey
                        ?: throw CommitRejectedException("远端内容再次变化，请重新检查。")
                    cacheStore.holdForReview(workId, key, bytes, format)
                    throw ApprovalRequired(result.check)
                }
            }
        }
        if (!forceReplace) {
            exceedsApprovedScope(oldRows, normalized, prepared.diff ?: WorkUpdateDiff())?.let {
                throw CommitRejectedException(it)
            }
        }
        val now = org.ao3reader.core.model.currentTimeMillis()
        val newVersion = state.contentVersion + 1
        val versionToken = "v$newVersion-$now"
        val imageVersionToken = versionToken
        val updatedWorkBase = plan.work ?: work
        val remoteVersion = updatedWorkBase.remoteVersionKey()

        val newRows = ArrayList<ChapterEntity>(planRows.size)
        val changedIndexes = ArrayList<Int>()
        val oldByIdentity = oldRows.associateBy { it.identityKey() }

        publishDownload(workId, phase = SyncPhase.CHAPTERS, done = 0, total = planRows.size)
        planRows.forEachIndexed { position, planned ->
            currentCoroutineContext().ensureActive()
            publishDownload(workId, phase = SyncPhase.CHAPTERS, done = position, total = planRows.size)
            val parsedChapter = aligned[position]
            val identity = planned.identityKey()
            val oldRow = oldByIdentity[identity]
            val oldBody = oldRow?.body.orEmpty()
            val titleUnchanged = planned.title.trim() == parsedChapter.title.trim()
            val row = planned.copy(
                orderIndex = position,
                title = planned.title.ifBlank { parsedChapter.title },
                body = parsedChapter.body,
                audioData = org.ao3reader.core.model.AudioCodec.encode(parsedChapter.audios),
                formattingData = org.ao3reader.core.model.ChapterFormatCodec.encode(
                    parsedChapter.formatting,
                    if (titleUnchanged) {
                        parsedChapter.titleAlignment
                    } else {
                        org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
                    },
                    parsedChapter.noteLinks,
                    parsedChapter.endNoteLinks,
                    parsedChapter.summaryLinks,
                    parsedChapter.afterwordLinks,
                    if (titleUnchanged) parsedChapter.titleLanguageTag else null,
                    parsedChapter.noteFormatting,
                    parsedChapter.endNoteFormatting,
                    parsedChapter.summaryFormatting,
                    parsedChapter.afterwordFormatting,
                ),
                notes = parsedChapter.notes,
                endNotes = parsedChapter.endNotes,
                afterword = parsedChapter.afterword,
                chapterSummary = parsedChapter.chapterSummary,
                remoteChapterId = parsedChapter.remoteChapterId ?: planned.remoteChapterId,
                remoteVersion = remoteVersion,
            )
            newRows += row
            if (oldRow != null && oldBody.isNotBlank() && oldBody != row.body) {
                changedIndexes += position
            }
        }

        val stagedImages = ArrayList<ChapterImageEntity>()
        val replaceImageChapters = ArrayList<Int>()
        if (forceReplace) replaceImageChapters.addAll((oldRows.map { it.orderIndex } + newRows.indices).distinct())
        aligned.forEachIndexed { position, parsedChapter ->
            if (parsedChapter.images.isNotEmpty()) {
                replaceImageChapters += position
                stagedImages += library.stageChapterImages(workId, position, parsedChapter.images, imageVersionToken)
            } else if (position in changedIndexes) {
                replaceImageChapters += position
            }
        }
        val stagedFile = cacheStore.stage(workId, versionToken, bytes, format)
        if (stagedFile == null) {
            library.discardStagedImageFiles(stagedImages)
            throw IllegalStateException("下载文件保存失败，请检查存储空间后重试。")
        }

        val moveByPosition = plan.noteMoves.associate { it.from to it.to }
        val removedSet = plan.removedChapters.toSet()
        val droppedSet = plan.droppedChapters.toSet()
        // 事务内读取最新旧章与最新笔记：准备期间用户新建 / 编辑的笔记按最新内容重新匹配。
        val oldFullRows = workDao.chapters(workId)
        val latestNotes = notesDao.notesForWork(workId)
        val translatedNoteIds = if (forceReplace) latestNotes.filter {
            it.anchorLayer == "TRANSLATION" && it.paragraphIndex != null
        }.mapTo(hashSetOf()) { it.id } else emptySet()
        val noteRelocations = planNoteRelocations(
            oldRows = oldFullRows,
            newRows = newRows,
            notes = latestNotes,
            diff = appliedDiff ?: prepared.diff,
            moveByPosition = moveByPosition,
            oldVersion = state.contentVersion,
        ).map { relocation ->
            // A forced replacement clears cached translations; their old offsets are no longer valid.
            if (relocation.noteId in translatedNoteIds && relocation.chapterIndex != null) {
                relocation.copy(startOffset = -1, endOffset = -1,
                    anchorState = org.ao3reader.core.model.NOTE_JUMP_STATE_CHANGED)
            } else relocation
        }

        val progressRow = workDao.progress(workId)
        val movedProgress = progressRow?.let { row ->
            if ((appliedDiff ?: prepared.diff)?.identityUncertain == true) {
                val firstRow = newRows.firstOrNull()
                return@let row.copy(
                    chapterIndex = 0,
                    remoteChapterId = firstRow?.remoteChapterId,
                    contentHash = firstRow?.let { chapterBodyHash(it.body) } ?: 0,
                    workVersion = newVersion,
                    paragraphIndex = 0,
                    scrollOffset = 0,
                )
            }
            val targetIndex = when {
                row.chapterIndex in removedSet -> {
                    val next = oldRows.indices
                        .drop(row.chapterIndex + 1)
                        .firstOrNull { it !in removedSet && it !in droppedSet }
                        ?.let { moveByPosition[it] ?: it }
                    val previous = oldRows.indices
                        .take(row.chapterIndex)
                        .lastOrNull { it !in removedSet && it !in droppedSet }
                        ?.let { moveByPosition[it] ?: it }
                    next ?: previous ?: (newRows.size - 1).coerceAtLeast(0)
                }
                row.chapterIndex in droppedSet -> (newRows.size - 1).coerceAtLeast(0)
                else -> moveByPosition[row.chapterIndex] ?: row.chapterIndex
            }
            val newRow = newRows.getOrNull(targetIndex)
            val oldChapter = oldRows.getOrNull(row.chapterIndex)
            val bodyChanged = oldChapter != null && newRow != null &&
                oldChapter.body.isNotBlank() && oldChapter.body != newRow.body
            val identityChanged = oldChapter?.remoteChapterId != null &&
                newRow?.remoteChapterId != null &&
                oldChapter.remoteChapterId != newRow.remoteChapterId
            val reset = row.chapterIndex in removedSet ||
                row.chapterIndex in droppedSet ||
                bodyChanged ||
                identityChanged
            row.copy(
                chapterIndex = targetIndex,
                remoteChapterId = newRow?.remoteChapterId ?: row.remoteChapterId,
                contentHash = newRow?.let { chapterBodyHash(it.body) } ?: row.contentHash,
                workVersion = newVersion,
                paragraphIndex = if (reset) 0 else row.paragraphIndex,
                scrollOffset = if (reset) 0 else row.scrollOffset,
            )
        }

        val keptRead = if (forced?.diff?.identityUncertain == true) emptyList() else retainedReads(
            work, state.contentVersion, oldRows, newRows,
            if (forceReplace) workDao.readVersionsInternal(workId) else
                recoveredReadVersions(prepared.oldChapters, oldRows, workDao.readVersionsInternal(workId)),
        )

        val updatedWork = updatedWorkBase.copy(
            cacheStatus = CacheStatus.CACHED.name,
            cacheChapters = newRows.size,
            cacheWords = target.wordCount,
            cachedAt = work.cachedAt ?: now,
        )
        val newState = state.copy(
            contentVersion = newVersion,
            detailsKey = workDetailsKey(updatedWork),
            downloadedBaselineKey = snapshotContentKey(target),
            downloadedAt = now,
            activeCacheFile = stagedFile.file.name,
            activeImageVersion = imageVersionToken,
            remoteAccessible = true,
            updatedAt = now,
        ).withReadingChanges(appliedDiff, newRows, keptRead)
        val orderMoves = plan.noteMoves
            .filter { it.from !in droppedSet }
            .map { ChapterOrderMove(it.from, it.to) }
        val droppedImagePaths = if (droppedSet.isEmpty()) {
            emptyList()
        } else {
            workDao.allImages(workId)
                .filter { it.chapterOrder in droppedSet }
                .mapNotNull { it.localPath }
        }

        try {
            library.pinBeforeUpdate(workId)
            currentCoroutineContext().ensureActive()
            withContext(kotlinx.coroutines.NonCancellable) {
                workDao.applyOutlineUpdate(
                    work = updatedWork,
                    chapters = newRows,
                    noteMoves = emptyList(),
                    imageMoves = if (forceReplace) emptyList() else orderMoves,
                    droppedChapters = plan.droppedChapters,
                    removedChapters = plan.removedChapters,
                    lostNoteIds = emptyList(),
                    progress = movedProgress,
                    progressResetParagraph = false,
                    detachedChapters = emptyList(),
                    translationMoves = if (forceReplace) emptyList() else orderMoves,
                    contentState = newState,
                    readVersions = keptRead,
                    clearPendingDiff = true,
                    anchors = emptyList(),
                    changedChapterIndexes = changedIndexes,
                    replaceImageChapters = replaceImageChapters,
                    replacementImages = stagedImages,
                    notePolicy = org.ao3reader.core.data.db.OutlineNotePolicy.RETAIN,
                    noteRelocations = noteRelocations,
                    fullReplacement = forceReplace,
                )
            }
        } catch (failure: Throwable) {
            withContext(kotlinx.coroutines.NonCancellable) {
                if (workDao.contentStateRow(workId)?.activeCacheFile == stagedFile.file.name) {
                    cacheStore.restoreCommitted(workId, stagedFile.file.name)
                } else {
                    cacheStore.discard(stagedFile)
                    library.discardStagedImageFiles(stagedImages)
                }
            }
            throw failure
        }
        cacheStore.restoreCommitted(workId, stagedFile.file.name)
        if (droppedImagePaths.isNotEmpty()) {
            library.clearChapterImageFiles(droppedImagePaths)
        }
        if (forced == null || snapshotContentKey(target) == snapshotContentKey(observedTarget)) {
            runCatching { onCommitted(workId, appliedDiff) }
        }
        library.pruneCommittedVersions(workId)
        val wasCached = update || work.cacheStatus == CacheStatus.CACHED.name
        publishDownload(
            workId,
            done = newRows.size,
            total = newRows.size,
            finished = true,
            message = if (wasCached) {
                "已更新到新版（${format.label}，${newRows.size} 章）"
            } else {
                "已下载（${format.label}，${newRows.size} 章）"
            },
        )
    }

    fun isCached(workId: Long): Boolean = cacheStore.isCached(workId)

    fun cachedFormatLabel(workId: Long): String? = cacheStore.cachedFormat(workId)?.label

    suspend fun cachedChapterStats(
        workId: Long,
        settings: TranslationSettings,
    ): CachedChapterStats? {
        if (workId <= 0L || !cacheStore.isCached(workId)) return null
        val latestTranslation = translationDao.lastTranslationCacheAt(
            workId,
            settings.provider.name,
            settings.sourceLanguage,
            settings.targetLanguage,
        )
        val cachedAt = maxOf(cacheStore.cachedAt(workId) ?: 0L, latestTranslation ?: 0L)
        val progress = runCatching {
            workDao.workProgressRows(listOf(workId), translationProfileKey(settings)).firstOrNull()
        }.getOrNull()
        return CachedChapterStats(
            bodyChapters = progress?.bodyChapters ?: 0,
            translatedChapters = progress?.translatedChapters ?: 0,
            totalChapters = progress?.publishedChapters ?: (workDao.publishedChapterCount(workId) ?: 0),
            cachedAt = cachedAt.takeIf { it > 0L },
        )
    }
}
