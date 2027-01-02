package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.ChapterAnchorUpdate
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.ChapterOrderMove
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.data.db.NoteChapterMove
import org.ao3reader.core.data.db.SavedWorkEntity
import org.ao3reader.core.data.db.dao.NotesDao
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.db.dao.ReadingCompletionDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.dao.WorkUpdateDao
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.data.db.DetachedChapterEntity
import org.ao3reader.core.data.db.WorkContentStateEntity
import org.ao3reader.core.data.db.WorkObservationEntity
import org.ao3reader.core.data.db.WorkUpdateDiffEntity
import org.ao3reader.core.data.online.Ao3ChapterOutline
import org.ao3reader.core.data.online.Ao3HttpException
import org.ao3reader.core.data.online.Ao3NetworkException
import org.ao3reader.core.data.online.Ao3TimeoutException
import org.ao3reader.core.data.online.Ao3TransportIoException
import org.ao3reader.core.data.online.Ao3WorkRestricted
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.model.CommitResult
import org.ao3reader.core.model.DownloadTitleIssue
import org.ao3reader.core.model.PendingUpdateStatus
import org.ao3reader.core.model.RemoteWorkSnapshot
import org.ao3reader.core.model.UpdateApproval
import org.ao3reader.core.model.UpdateCheck
import org.ao3reader.core.model.UpdateErrorKind
import org.ao3reader.core.model.UpdateIntent
import org.ao3reader.core.model.RecoveredChapterIdentity
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.model.chapterBodyHash
import org.ao3reader.core.model.contentKey
import org.ao3reader.core.model.normalizeTrustedUpdateDay
import org.ao3reader.core.model.snapshotContentKey
import org.ao3reader.core.model.updateConfirmKey
import org.ao3reader.core.data.db.toJson
import org.ao3reader.core.data.db.toDomain
import org.ao3reader.core.data.db.toSavedEntity
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3ChapterRemovedException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.Ao3IncompleteSnapshotException
import org.ao3reader.core.data.online.Ao3SiteSwitchedException
import org.ao3reader.core.data.online.Ao3WorkOutline
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.SubscriptionEntry
import org.ao3reader.core.model.SyncStatus

private const val SUBSCRIPTION_RECHECK_FLOOR_MS = 60L * 1000

/** 单次同步最多补全多少部作品的详情，避免一次同步变成几十个请求。 */
private const val SUBSCRIPTION_DETAIL_LIMIT = 60

data class OnlineSyncOutcome(
    val changed: Boolean = false,
    val detailsChanged: Boolean = false,
    val versionChanged: Boolean = false,
    val structureChanged: Boolean = false,
    val chapterCount: Int = 0,
    val addedChapters: Int = 0,
    val removedChapters: Int = 0,
    val updateAvailable: Boolean = false,
)

data class ManualSyncOutcome(
    val sync: OnlineSyncOutcome,
    val total: Int = 0,
    val updated: Int = 0,
    val failed: Int = 0,
    val failureMessage: String? = null,
)

internal sealed interface BodyVerification {
    data class Verified(val appliedDiff: WorkUpdateDiff?) : BodyVerification
    data class NeedsReview(val check: UpdateCheck) : BodyVerification
}

class PreparedUpdate internal constructor(
    val workId: Long,
    val localVersion: Long,
    val intent: UpdateIntent,
    val requiresConfirmation: Boolean,
    val stale: Boolean,
    val blockedReason: String?,
    val confirmKey: String?,
    val diff: WorkUpdateDiff?,
    val target: RemoteWorkSnapshot?,
    internal val outline: Ao3WorkOutline?,
    internal val plan: SyncPlan?,
    internal val oldChapters: List<ChapterEntity>,
    internal val shelfState: Int = 1,
    internal val identifiedOldChapters: List<ChapterEntity> = oldChapters,
    val policy: org.ao3reader.core.model.UpdateAdoptionPolicy =
        if (diff?.identityUncertain == true) {
            org.ao3reader.core.model.UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
        } else {
            org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD
        },
) {
    val approval: UpdateApproval?
        get() = if (!stale && requiresConfirmation && confirmKey != null) {
            UpdateApproval(workId, localVersion, confirmKey, policy)
        } else {
            null
        }

    companion object {
        internal fun stale(workId: Long, intent: UpdateIntent, reason: String): PreparedUpdate =
            PreparedUpdate(
                workId = workId,
                localVersion = 0,
                intent = intent,
                requiresConfirmation = false,
                stale = true,
                blockedReason = reason,
                confirmKey = null,
                diff = null,
                target = null,
                outline = null,
                plan = null,
                oldChapters = emptyList(),
            )
    }
}

internal fun downloadedChapterIndexes(
    chapters: List<ChapterEntity>,
    summary: String,
    remoteCount: Int,
): List<Int> {
    val ordered = chapters.sortedBy { it.orderIndex }
    val limit = if (remoteCount > 0) remoteCount else ordered.size
    return ordered.mapIndexedNotNull { position, chapter ->
        position.takeIf {
            it < limit &&
                chapter.body.isNotBlank() &&
                chapter.body.trim() != summary.trim()
        }
    }
}

class WorkSyncCoordinator(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val completionDao: ReadingCompletionDao,
    private val notesDao: NotesDao,
    private val accountDao: OnlineAccountDao,
    private val library: LibraryRepository,
    private val cacheStore: CachedWorkStore,
    private val workUpdateDao: WorkUpdateDao,
    private val outlineSource: ((String, Boolean) -> Ao3WorkOutline)? = null,
    private val chapterSource: (String, String?, Int, String) -> ParsedChapter = session.client::loadChapter,
) {
    private val client: Ao3Client get() = session.client

    private val chapterLocksLock = PlatformLock()
    private val chapterLocks = mutableMapOf<String, Mutex>()

    private fun chapterLock(workId: Long, index: Int): Mutex =
        chapterLocksLock.withSync {
            chapterLocks.getOrPut(workId.toString() + ":" + index) { Mutex() }
        }

    /** 按 chapterLock → workWriteLock 的顺序加锁，网络请求在作品写锁外执行。 */
    internal fun workWriteLock(workId: Long): Mutex = WorkLocks.forWork(workId)

    suspend fun refreshOutline(workId: Long): Int {
        runCatching { checkWorkUpdate(workId, bypassCache = false) }
        return workDao.chapterListLite(workId).size
    }

    suspend fun checkWorkUpdate(
        workId: Long,
        bypassCache: Boolean = false,
    ): UpdateCheck = checkOutline(workId, bypassCache, null)

    internal suspend fun checkOutline(
        workId: Long,
        bypassCache: Boolean,
        supplied: Ao3WorkOutline?,
    ): UpdateCheck = withContext(Dispatchers.IO) {
        val initial = workDao.work(workId)
            ?: return@withContext UpdateCheck(
                workId = workId,
                errorKind = UpdateErrorKind.UNKNOWN,
                errorMessage = "作品不存在。",
            )
        if (initial.sourceType != SourceType.ONLINE.name) {
            return@withContext UpdateCheck(
                workId = workId,
                errorKind = UpdateErrorKind.UNKNOWN,
                errorMessage = "本地书籍不参与在线更新。",
            )
        }
        val remoteId = initial.remoteId ?: return@withContext UpdateCheck(
            workId = workId,
            errorKind = UpdateErrorKind.UNKNOWN,
            errorMessage = "作品缺少远端 ID。",
        )
        WorkLocks.forSync(workId).withLock {
            try {
                val startGeneration = SiteEndpoint.generation
                if (bypassCache) session.invalidateMemoryCache()
                val outline = supplied ?: loadValidatedOutline(remoteId, bypassCache)
                if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
                require(outline.summary.remoteId == remoteId) { "远端作品身份不符。" }
                if (supplied != null) remoteSnapshotError(outline)?.let { throw Ao3IncompleteSnapshotException(it) }
                val recoveryTarget = outline.toRemoteSnapshot()
                val recoveryOriginal = if (needsSingleChapterRecovery(workDao.chapterListLite(workId), recoveryTarget)) {
                    workDao.chapters(workId).takeIf { needsSingleChapterRecovery(it, recoveryTarget) }
                } else null
                val recoveryRows = recoveryOriginal?.let { identityRowsFromCache(workId, it) }
                var recoveryFailure: String? = null
                val recovery = if (recoveryRows != null) {
                    try {
                        recoverSingleChapterIdentity(recoveryRows, recoveryTarget)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (failure is Ao3AuthenticationRequired || failure is Ao3WorkRestricted ||
                            failure is Ao3AdultConsentRequired || failure is Ao3ChallengeRequiredException ||
                            failure is Ao3RateLimitedException
                        ) throw failure
                        session.noteFailure(failure)
                        recoveryFailure = "原单章身份核对未完成：${failure.toUserMessage()} 已保留旧版。"
                        null
                    }
                } else null
                workWriteLock(workId).withLock {
                    val fresh = workDao.work(workId)
                        ?: return@withLock UpdateCheck(
                            workId = workId,
                            errorKind = UpdateErrorKind.UNKNOWN,
                            errorMessage = "作品已不在书库。",
                        )
                    val state = ensureContentState(fresh)
                    val lite = workDao.chapterListLite(workId)
                    val snapshot = outline.toRemoteSnapshot()
                    val snapshotKey = snapshotContentKey(snapshot)
                    val now = org.ao3reader.core.model.currentTimeMillis()
                    workUpdateDao.upsertObservation(
                        WorkObservationEntity(
                            workId = workId,
                            remoteId = snapshot.remoteId,
                            observedAt = now,
                            remoteUpdatedDate = snapshot.updatedAt,
                            updatedDateTrusted = snapshot.updatedTrusted,
                            publishedChapters = snapshot.publishedChapters,
                            totalChapters = snapshot.totalChapters,
                            wordCount = snapshot.wordCount,
                            snapshotKey = snapshotKey,
                            snapshotJson = snapshot.toJson(),
                        ),
                    )
                    if (!state.remoteAccessible) {
                        workUpdateDao.upsertContentState(state.copy(remoteAccessible = true, updatedAt = now))
                    }
                    val existing = workUpdateDao.diff(workId)
                    val priorUnread = existing?.diffJson?.unreadBeforeCheck()
                        ?: accountDao.savedWork(remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty())?.newChapters
                    val prior = existing?.takeIf { it.targetKey == snapshotKey && it.localVersion == state.contentVersion }
                        ?.diffJson?.toWorkUpdateDiff()
                    val recoveredRows = if (recovery != null && workDao.chapters(workId) == recoveryOriginal) {
                        recoveredChapterRows(identityRowsFromCache(workId, recoveryOriginal), snapshot, recovery)
                    } else lite
                    val acceptedRecovery = recovery?.takeIf { recoveredRows.singleOrNull()?.remoteChapterId == it.remoteChapterId }
                    val rawDiff = computeWorkUpdateDiff(fresh, recoveredRows, snapshot).copy(
                        recoveredIdentity = acceptedRecovery,
                        identityFailure = recoveryFailure,
                        bodyRevisions = prior?.bodyRevisions.orEmpty(), revisionTitles = prior?.revisionTitles.orEmpty(),
                        downloadTitleIssues = prior?.downloadTitleIssues.orEmpty(),
                    )
                    val hasLocalSnapshot = lite.isNotEmpty() ||
                        fresh.cacheChapters > 0 ||
                        fresh.cacheStatus == "CACHED"
                    val meaningful = rawDiff.takeIf {
                        (hasLocalSnapshot || it.downloadTitleIssues.isNotEmpty()) && it.requiresReview
                    }
                    val status: PendingUpdateStatus
                    if (meaningful != null) {
                        val diffKey = meaningful.contentKey()
                        val policy = if (meaningful.identityUncertain) {
                            org.ao3reader.core.model.UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
                        } else {
                            org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD
                        }
                        val confirmKey = updateConfirmKey(workId, state.contentVersion, snapshot, meaningful, policy)
                        val same = existing != null &&
                            existing.diffKey == diffKey &&
                            existing.targetKey == snapshotKey &&
                            existing.localVersion == state.contentVersion
                        val storedStatus = if (same) {
                            runCatching { PendingUpdateStatus.valueOf(existing!!.status) }
                                .getOrDefault(PendingUpdateStatus.PENDING)
                        } else {
                            PendingUpdateStatus.PENDING
                        }
                        workUpdateDao.upsertDiff(
                            WorkUpdateDiffEntity(
                                workId = workId,
                                localVersion = state.contentVersion,
                                targetKey = snapshotKey,
                                confirmKey = confirmKey,
                                diffKey = diffKey,
                                diffJson = meaningful.toJson(priorUnread),
                                blocksCatchUp = meaningful.hasNewContent || meaningful.identityUncertain,
                                status = storedStatus.name,
                                createdAt = if (same) existing!!.createdAt else now,
                                updatedAt = now,
                            ),
                        )
                        status = storedStatus
                    } else {
                        workUpdateDao.deleteDiff(workId)
                        status = PendingUpdateStatus.NONE
                    }
                    updateSubscriptionAfterCheck(snapshot, meaningful, priorUnread)
                    val published = fresh.publishedChapters ?: lite.size
                    val readable = workDao.shadowHasBody(workId) || cacheStore.isCached(workId)
                    val complete = published > 0 &&
                        workDao.cachedBodyChapterCountBefore(workId, published) >= published
                    UpdateCheck(
                        workId = workId,
                        remoteId = remoteId,
                        localVersion = state.contentVersion,
                        localHasReadableCopy = readable,
                        localHasCompleteCopy = complete,
                        target = snapshot,
                        diff = meaningful ?: rawDiff.takeIf { it.isDateOnly },
                        pendingStatus = status,
                        errorKind = null,
                        errorMessage = null,
                        checkedAt = now,
                        deferredSameDiff = status == PendingUpdateStatus.DEFERRED,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (switched: Ao3SiteSwitchedException) {
                throw switched
            } catch (failure: Exception) {
                session.noteFailure(failure)
                val kind = classifyUpdateError(failure)
                val now = org.ao3reader.core.model.currentTimeMillis()
                val work = runCatching { workDao.work(workId) }.getOrNull()
                val state = work?.let { runCatching { ensureContentState(it) }.getOrNull() }
                if (kind == UpdateErrorKind.INACCESSIBLE && state != null) {
                    workUpdateDao.markInaccessible(workId, now)
                }
                val stored = readStoredCheckLocked(workId)
                stored.copy(
                    errorKind = kind,
                    errorMessage = failure.toUserMessage(),
                    checkedAt = now,
                )
            }
        }
    }

    suspend fun latestUpdateCheck(workId: Long): UpdateCheck = withContext(Dispatchers.IO) {
        readStoredCheckLocked(workId)
    }

    private suspend fun readStoredCheckLocked(workId: Long): UpdateCheck {
        val work = workDao.work(workId)
            ?: return UpdateCheck(
                workId = workId,
                errorKind = UpdateErrorKind.UNKNOWN,
                errorMessage = "作品不存在。",
            )
        val state = ensureContentState(work)
        val observation = workUpdateDao.observation(workId)
        val snapshot = observation?.snapshotJson?.toRemoteSnapshot()
        val diffEntity = workUpdateDao.diff(workId)
        val status = diffEntity?.let {
            runCatching { PendingUpdateStatus.valueOf(it.status) }.getOrDefault(PendingUpdateStatus.NONE)
        } ?: PendingUpdateStatus.NONE
        val diff = diffEntity?.diffJson?.toWorkUpdateDiff()
        val readable = workDao.shadowHasBody(workId) || cacheStore.isCached(workId)
        val published = work.publishedChapters ?: workDao.chapterListLite(workId).size
        val complete = published > 0 &&
            workDao.cachedBodyChapterCountBefore(workId, published) >= published
        return UpdateCheck(
            workId = workId,
            remoteId = work.remoteId,
            localVersion = state.contentVersion,
            localHasReadableCopy = readable,
            localHasCompleteCopy = complete,
            target = snapshot,
            diff = diff,
            errorKind = null,
            errorMessage = null,
            pendingStatus = status,
            checkedAt = observation?.observedAt ?: 0,
            deferredSameDiff = status == PendingUpdateStatus.DEFERRED,
        )
    }

    private fun identityRowsFromCache(workId: Long, rows: List<ChapterEntity>): List<ChapterEntity> {
        val old = rows.singleOrNull() ?: return rows
        if (old.body.isNotBlank()) return rows
        val file = cacheStore.activeFile(workId) ?: return rows
        val parsed = runCatching {
            val bytes = file.readBytes()
            val book = if (file.extension.equals("html", ignoreCase = true)) {
                org.ao3reader.core.parsing.Ao3HtmlWorkParser.parse(bytes.decodeToString(), file.name)
            } else org.ao3reader.core.parsing.BookParserRegistry.parse(file.name, bytes)
            book.chapters.singleOrNull()
        }.getOrNull() ?: return rows
        return listOf(old.copy(body = parsed.body))
    }

    private suspend fun recoverSingleChapterIdentity(
        rows: List<ChapterEntity>, target: RemoteWorkSnapshot,
    ): RecoveredChapterIdentity {
        val old = rows.single()
        if (old.body.isBlank() || old.body.trim() == target.summary.trim()) {
            throw Ao3IncompleteSnapshotException("缺少可用于核对的旧正文。")
        }
        val digest = identityBodyDigest(old.body)
        val matches = mutableListOf<String>()
        target.chapters.forEachIndexed { index, chapter ->
            currentCoroutineContext().ensureActive()
            val id = requireNotNull(chapter.remoteChapterId)
            val parsed = chapterSource(target.remoteId, id, index, chapter.title)
            if (parsed.remoteChapterId != id || parsed.body.isBlank() || parsed.body.trim() == target.summary.trim()) {
                throw Ao3IncompleteSnapshotException("远端章节正文不完整或身份不符。")
            }
            if (identityBodyDigest(parsed.body) == digest) {
                if (parsed.images.isNotEmpty() || parsed.audios.isNotEmpty()) {
                    throw Ao3IncompleteSnapshotException("旧章包含媒体内容，不能仅凭文字确认身份。")
                }
                matches += id
            }
        }
        if (matches.isEmpty()) throw Ao3IncompleteSnapshotException("旧正文与新版章节不一致，可能已被修改或移除。")
        if (matches.size != 1) throw Ao3IncompleteSnapshotException("多个新版章节正文相同，无法唯一对应。")
        val latest = loadValidatedOutline(target.remoteId, bypassCache = true).toRemoteSnapshot()
        if (snapshotContentKey(latest) != snapshotContentKey(target)) {
            throw Ao3IncompleteSnapshotException("核对期间远端目录发生变化，请重试。")
        }
        return RecoveredChapterIdentity(matches.single(), digest)
    }

    private suspend fun loadValidatedOutline(remoteId: String, bypassCache: Boolean): Ao3WorkOutline {
        outlineSource?.let { source ->
            val outline = source(remoteId, bypassCache)
            remoteSnapshotError(outline)?.let { throw Ao3IncompleteSnapshotException(it) }
            return outline
        }
        val bundle = client.loadWorkBundle(remoteId, bypassCache)
        var outline = bundle.toOutline()
        if (outline.indexIncomplete) {
            val full = client.loadWorkOutline(remoteId, bundle.summary, bypassCache)
            if (!full.indexIncomplete) outline = full
        }
        remoteSnapshotError(outline)?.let { throw Ao3IncompleteSnapshotException(it) }
        return outline
    }

    private fun classifyUpdateError(failure: Exception): UpdateErrorKind = when (failure) {
        is Ao3AuthenticationRequired, is Ao3WorkRestricted -> UpdateErrorKind.AUTHENTICATION
        is Ao3AdultConsentRequired -> UpdateErrorKind.ADULT_CONSENT
        is Ao3ChallengeRequiredException -> UpdateErrorKind.CHALLENGE
        is Ao3RateLimitedException -> UpdateErrorKind.RATE_LIMIT
        is Ao3IncompleteSnapshotException -> UpdateErrorKind.INCOMPLETE_OUTLINE
        is Ao3HttpException -> when (failure.statusCode) {
            401, 403 -> UpdateErrorKind.AUTHENTICATION
            404, 410 -> UpdateErrorKind.INACCESSIBLE
            429 -> UpdateErrorKind.RATE_LIMIT
            else -> UpdateErrorKind.UNKNOWN
        }
        is Ao3TimeoutException,
        is Ao3TransportIoException,
        is Ao3NetworkException,
        -> UpdateErrorKind.NETWORK
        else -> UpdateErrorKind.UNKNOWN
    }

    private suspend fun ensureContentState(work: WorkEntity): WorkContentStateEntity {
        workUpdateDao.contentState(work.id)?.let { return it }
        val lite = workDao.chapterListLite(work.id)
        val hasContent = lite.isNotEmpty() || work.cacheChapters > 0 || work.cacheStatus != "NONE"
        val state = WorkContentStateEntity(
            workId = work.id,
            contentVersion = if (hasContent) 1L else 0L,
            acknowledgedRevision = work.initialAcknowledgement(lite.size, work.finishedAt != null &&
                work.remoteId?.let { accountDao.savedWork(it, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty())?.newChapters } == true),
            detailsKey = workDetailsKey(work),
            downloadedBaselineKey = null,
            downloadedAt = work.cachedAt,
            activeCacheFile = null,
            activeImageVersion = null,
            remoteAccessible = true,
            updatedAt = org.ao3reader.core.model.currentTimeMillis(),
        )
        workUpdateDao.initializeContentState(state)
        return workUpdateDao.contentState(work.id) ?: state
    }

    private suspend fun updateSubscriptionAfterCheck(
        snapshot: RemoteWorkSnapshot,
        meaningful: WorkUpdateDiff?,
        priorUnread: Boolean?,
    ) {
        val saved = accountDao.savedWork(snapshot.remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty()) ?: return
        val observedDay = normalizeTrustedUpdateDay(snapshot.updatedAt, snapshot.updatedTrusted)
        val baseline = saved.verifiedUpdated.ifBlank {
            normalizeTrustedUpdateDay(saved.updated, trusted = true).orEmpty()
        }
        val dayChanged = observedDay != null && baseline.isNotBlank() && observedDay != baseline
        val unread = priorUnread ?: saved.newChapters
        if (meaningful != null) {
            val added = meaningful.hasNewContent
            val pending = when {
                added -> false
                else -> meaningful.wordCountChanged ||
                    meaningful.removedChapters.isNotEmpty() ||
                    meaningful.renamedChapters.isNotEmpty() ||
                    meaningful.reordered ||
                    dayChanged
            }
            accountDao.updateSubscriptionEvidence(
                remoteId = snapshot.remoteId,
                newChapters = unread || added,
                pendingCheck = if (added) false else saved.pendingCheck || pending,
                verifiedUpdated = baseline,
                accountKey = session.accountKey.orEmpty(),
            )
        } else {
            accountDao.updateSubscriptionEvidence(
                remoteId = snapshot.remoteId,
                newChapters = unread,
                pendingCheck = saved.pendingCheck || dayChanged,
                verifiedUpdated = baseline,
                accountKey = session.accountKey.orEmpty(),
            )
        }
    }

    suspend fun prepareWorkUpdate(
        check: UpdateCheck,
        intent: UpdateIntent,
        forceReplace: Boolean = false,
    ): PreparedUpdate = withContext(Dispatchers.IO) {
        val work = workDao.work(check.workId)
            ?: return@withContext PreparedUpdate.stale(check.workId, intent, "作品不存在。")
        val state = ensureContentState(work)
        val target = check.target
        if (check.errorKind != null || target == null) {
            return@withContext PreparedUpdate.stale(check.workId, intent, check.errorMessage ?: "远端状态不可用。")
        }
        if (state.contentVersion != check.localVersion) {
            return@withContext PreparedUpdate.stale(check.workId, intent, "本地内容版本已变化，请重新核对。")
        }
        val oldRows = workDao.chapters(check.workId)
        if (forceReplace) {
            // The downloaded file determines the final plan under the write lock after parsing.
            return@withContext PreparedUpdate(
                workId = work.id, localVersion = state.contentVersion, intent = intent,
                requiresConfirmation = false, stale = false, blockedReason = null,
                confirmKey = null, diff = null, target = target, outline = target.toOutline(),
                plan = null, oldChapters = oldRows, shelfState = work.shelfState,
            )
        }
        val identifiedRows = if (check.diff?.recoveredIdentity != null) {
            recoveredChapterRows(identityRowsFromCache(work.id, oldRows), target, check.diff?.recoveredIdentity)
        } else oldRows
        val liveDiff = computeWorkUpdateDiff(work, identifiedRows, target)
        // 以库内最新旧章重新计算的差异为准：确认过的差异必须仍是同一风险范围。
        val identityUncertain = check.diff?.identityUncertain == true || liveDiff.identityUncertain
        if (identityUncertain && check.diff == null) {
            return@withContext PreparedUpdate.stale(check.workId, intent, "更新内容已变化，请重新核对。")
        }
        val scopeDiff = if (identityUncertain) {
            val base = check.diff!!
            base.copy(
                identityUncertain = true,
                identityUncertainOldIndexes = if (base.identityUncertain) base.identityUncertainOldIndexes
                else liveDiff.identityUncertainOldIndexes,
            )
        } else check.diff
        val outline = target.toOutline()
        val basePlan = planSync(work, identifiedRows.ifEmpty { workDao.chapterListLite(check.workId) }, outline)
        val plan = if (identityUncertain && basePlan.chapters == null) {
            basePlan.copy(
                work = basePlan.work ?: work,
                chapters = outline.chapters.mapIndexed { index, chapter ->
                    ChapterEntity(
                        workId = work.id,
                        orderIndex = index,
                        title = chapter.title,
                        body = "",
                        remoteChapterId = chapter.remoteChapterId,
                    )
                },
                removedChapters = oldRows.indices.toList(),
                structureChanged = true,
            )
        } else basePlan
        if (!plan.matchesRemovalScope(oldRows, scopeDiff)) {
            return@withContext PreparedUpdate.stale(work.id, intent, "删章范围与更新提示不一致，已保留旧版，请重新检查。")
        }
        val requires = scopeDiff?.requiresReview == true
        val policy = if (identityUncertain) {
            org.ao3reader.core.model.UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
        } else {
            org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD
        }
        val confirmKey = if (scopeDiff != null && requires) {
            updateConfirmKey(check.workId, check.localVersion, target, scopeDiff, policy)
        } else check.confirmKey
        PreparedUpdate(
            workId = check.workId,
            localVersion = check.localVersion,
            intent = intent,
            requiresConfirmation = requires,
            stale = false,
            blockedReason = null,
            confirmKey = confirmKey,
            diff = scopeDiff,
            target = target,
            outline = outline,
            plan = plan,
            oldChapters = oldRows,
            identifiedOldChapters = identifiedRows,
            shelfState = work.shelfState,
            policy = policy,
        )
    }

    internal suspend fun recheckTarget(prepared: PreparedUpdate): UpdateCheck? {
        val latest = checkWorkUpdate(prepared.workId, bypassCache = true)
        val target = requireNotNull(prepared.target)
        return latest.takeIf {
            it.errorKind != null || it.localVersion != prepared.localVersion ||
                it.target?.let(::snapshotContentKey) != snapshotContentKey(target) ||
                it.confirmKey != prepared.confirmKey
        }
    }

    private suspend fun fetchExistingBodies(
        prepared: PreparedUpdate,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): List<ParsedChapter> {
        val target = requireNotNull(prepared.target)
        val rows = prepared.plan?.chapters ?: prepared.oldChapters
        val existing = rows.filter { it.body.isNotBlank() }
        progress(0, existing.size)
        return existing.mapIndexed { i, row ->
            currentCoroutineContext().ensureActive()
            val id = row.remoteChapterId
            check(id != null || rows.size == 1) { "无法确认章节身份。" }
            val parsed = chapterSource(target.remoteId, id, row.orderIndex, row.title)
            if (parsed.body.isBlank() || parsed.body.trim() == target.summary.trim() ||
                (parsed.remoteChapterId != null && id != null && parsed.remoteChapterId != id)
            ) throw Ao3IncompleteSnapshotException("正文不完整或章节身份不符，已保留旧版。")
            progress(i + 1, existing.size)
            parsed.copy(index = row.orderIndex, remoteChapterId = id)
        }
    }

    internal suspend fun verifyBodiesLocked(
        prepared: PreparedUpdate,
        parsed: List<ParsedChapter>,
        downloadTitleIssues: List<DownloadTitleIssue> = emptyList(),
    ): BodyVerification {
        val id = prepared.workId
        val target = requireNotNull(prepared.target)
        val current = readStoredCheckLocked(id)
        val work = requireNotNull(workDao.work(id))
        val rows = workDao.chapters(id)
        if (current.localVersion != prepared.localVersion || current.confirmKey != prepared.confirmKey ||
            current.target?.let(::snapshotContentKey) != snapshotContentKey(target) ||
            work.shelfState != prepared.shelfState || current.errorKind != null || rows != prepared.oldChapters
        ) throw CachedWorkService.CommitRejectedException("本地或远端版本已变化，请重新核对。")
        if (prepared.plan?.matchesRemovalScope(rows, current.diff) != true) {
            throw CachedWorkService.CommitRejectedException("删章范围与确认内容不一致，已保留旧版，请重新检查。")
        }
        val identifiedRows = if (prepared.diff?.recoveredIdentity != null) {
            val evidence = requireNotNull(prepared.diff.recoveredIdentity)
            val recovered = recoveredChapterRows(identityRowsFromCache(id, rows), target, evidence)
            val matching = parsed.filter { identityBodyDigest(it.body) == evidence.bodyDigest }
            if (recovered != prepared.identifiedOldChapters || matching.size != 1 ||
                matching.single().remoteChapterId != evidence.remoteChapterId ||
                matching.single().images.isNotEmpty() || matching.single().audios.isNotEmpty()
            ) throw CachedWorkService.CommitRejectedException("原单章正文或对应关系已变化，请重新核对。")
            recovered
        } else rows
        val actual = computeWorkUpdateDiff(work, identifiedRows, target)
            .copy(recoveredIdentity = prepared.diff?.recoveredIdentity, downloadTitleIssues = downloadTitleIssues)
            .withBodyEvidence(identifiedRows, parsed)
        if (actual.identityUncertain &&
            prepared.policy != org.ao3reader.core.model.UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
        ) throw CachedWorkService.CommitRejectedException("无法确认章节身份。")
        if (prepared.diff == null && (!actual.requiresReview || (rows.isEmpty() && downloadTitleIssues.isEmpty()))) {
            return BodyVerification.Verified(null)
        }
        if (prepared.diff?.coversUpdate(actual) == true) {
            return BodyVerification.Verified(actual)
        }
        val now = org.ao3reader.core.model.currentTimeMillis()
        val priorUnread = workUpdateDao.diff(id)?.diffJson?.unreadBeforeCheck()
            ?: accountDao.savedWork(target.remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty())?.newChapters
        if (actual.requiresReview) {
            workUpdateDao.upsertDiff(WorkUpdateDiffEntity(
                id, current.localVersion, snapshotContentKey(target),
                updateConfirmKey(id, current.localVersion, target, actual, prepared.policy), actual.contentKey(), actual.toJson(priorUnread),
                createdAt = now, updatedAt = now,
                blocksCatchUp = actual.hasNewContent || actual.identityUncertain,
            ))
        } else workUpdateDao.deleteDiff(id)
        updateSubscriptionAfterCheck(target, actual.takeIf { it.requiresReview }, priorUnread)
        return BodyVerification.NeedsReview(readStoredCheckLocked(id))
    }

    suspend fun commitWorkUpdate(
        prepared: PreparedUpdate,
        approval: UpdateApproval? = null,
    ): CommitResult = withContext(Dispatchers.IO) {
        if (prepared.stale || prepared.plan == null || prepared.outline == null) {
            return@withContext CommitResult.NeedsRecheck(prepared.blockedReason ?: "准备结果已失效。")
        }
        if (prepared.intent != UpdateIntent.MANUAL_SYNC || cacheStore.isCached(prepared.workId)) {
            return@withContext CommitResult.NeedsRecheck("只读核对不写库。")
        }
        if (prepared.requiresConfirmation) {
            val expectedPolicy = if (prepared.diff?.identityUncertain == true) {
                org.ao3reader.core.model.UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
            } else {
                org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD
            }
            if (approval == null ||
                approval.workId != prepared.workId ||
                approval.localVersion != prepared.localVersion ||
                approval.confirmKey != prepared.confirmKey ||
                approval.policy != expectedPolicy || prepared.policy != expectedPolicy
            ) {
                return@withContext CommitResult.NeedsReconfirm(readStoredCheckLocked(prepared.workId))
            }
        }
        val bodies = fetchExistingBodies(prepared)
        recheckTarget(prepared)?.let { latest ->
            if (latest.errorKind != null) {
                return@withContext CommitResult.Failed(latest.errorMessage ?: "无法核实远端版本，已保留原内容。")
            }
            return@withContext CommitResult.NeedsReconfirm(latest)
        }
        currentCoroutineContext().ensureActive()
        WorkLocks.forSync(prepared.workId).withLock {
            workWriteLock(prepared.workId).withLock {
                val fresh = workDao.work(prepared.workId)
                    ?: return@withLock CommitResult.Failed("作品不存在。")
                if (fresh.sourceType != SourceType.ONLINE.name || fresh.shelfState != prepared.shelfState ||
                    (fresh.shelfState != 1 && !workDao.hasUserContent(fresh))) {
                    return@withLock CommitResult.NeedsRecheck("作品已不在书库，无法提交更新。")
                }
                val state = ensureContentState(fresh)
                if (state.contentVersion != prepared.localVersion) {
                    return@withLock CommitResult.NeedsRecheck("本地内容版本已变化，请重新核对。")
                }
                val storedDiff = workUpdateDao.diff(prepared.workId)
                if (prepared.requiresConfirmation) {
                    if (storedDiff == null || storedDiff.confirmKey != prepared.confirmKey) {
                        return@withLock CommitResult.NeedsReconfirm(readStoredCheckLocked(prepared.workId))
                    }
                } else if (storedDiff != null) {
                    val parsed = storedDiff.diffJson.toWorkUpdateDiff()
                    if (parsed?.requiresReview == true) {
                        return@withLock CommitResult.NeedsReconfirm(readStoredCheckLocked(prepared.workId))
                    }
                }
                val appliedDiff = when (val result = verifyBodiesLocked(prepared, bodies)) {
                    is BodyVerification.Verified -> result.appliedDiff
                    is BodyVerification.NeedsReview -> return@withLock CommitResult.NeedsReconfirm(result.check)
                }
                val original = prepared.plan
                val parsedByIndex = bodies.associateBy { it.index }
                val changed = mutableListOf<Int>()
                val refreshed = (original.chapters ?: prepared.oldChapters).map { row ->
                    val parsed = parsedByIndex[row.orderIndex] ?: return@map row
                    if (row.body == parsed.body) return@map row
                    changed += row.orderIndex
                    val previous = org.ao3reader.core.model.ChapterFormatCodec.decodePresentation(row.formattingData)
                    row.copy(
                        body = parsed.body, notes = parsed.notes, endNotes = parsed.endNotes,
                        chapterSummary = parsed.chapterSummary,
                        audioData = org.ao3reader.core.model.AudioCodec.encode(parsed.audios),
                        formattingData = org.ao3reader.core.model.ChapterFormatCodec.encode(
                            parsed.formatting, parsed.titleAlignment, parsed.noteLinks, parsed.endNoteLinks,
                            parsed.summaryLinks, previous.afterwordLinks, parsed.titleLanguageTag,
                            parsed.noteFormatting, parsed.endNoteFormatting, parsed.summaryFormatting,
                            previous.afterwordFormatting,
                        ),
                    )
                }
                val plan = if (changed.isEmpty()) original else original.copy(structureChanged = true, chapters = refreshed)
                val target = prepared.target!!
                val updatedWork = plan.work ?: fresh
                val newVersion = state.contentVersion + 1
                val now = org.ao3reader.core.model.currentTimeMillis()
                val newRows = if (plan.structureChanged && plan.chapters != null) plan.chapters else prepared.oldChapters
                val keptRead = retainedReads(
                    fresh, state.contentVersion, prepared.identifiedOldChapters, newRows,
                    recoveredReadVersions(prepared.oldChapters, prepared.identifiedOldChapters,
                        workDao.readVersionsInternal(prepared.workId)),
                )
                val newState = state.copy(
                    contentVersion = newVersion,
                    detailsKey = workDetailsKey(updatedWork),
                    updatedAt = now,
                    remoteAccessible = true,
                ).withReadingChanges(appliedDiff, newRows, keptRead)
                applySyncPlan(
                    workId = prepared.workId,
                    updated = updatedWork,
                    revisions = bodies.filter { it.index in changed },
                    plan = plan,
                    contentState = newState,
                    readVersions = keptRead,
                    clearPendingDiff = true,
                    appliedDiff = appliedDiff,
                    policy = prepared.policy,
                )
                runCatching { updateSubscriptionAfterCommit(fresh, target, appliedDiff) }
                CommitResult.Committed(
                    workId = prepared.workId,
                    newVersion = newVersion,
                    appliedDiffKey = appliedDiff?.contentKey().orEmpty(),
                )
            }
        }
    }

    suspend fun markDownloadedUpdateApplied(
        workId: Long,
        appliedDiff: WorkUpdateDiff?,
    ) = withContext(Dispatchers.IO) {
        val work = workDao.work(workId) ?: return@withContext
        val snapshot = workUpdateDao.observation(workId)?.snapshotJson?.toRemoteSnapshot()
            ?: return@withContext
        updateSubscriptionAfterCommit(work, snapshot, appliedDiff)
    }

    suspend fun deferWorkUpdate(workId: Long, confirmKey: String? = null): Boolean =
        withContext(Dispatchers.IO) {
            workWriteLock(workId).withLock {
                val diff = workUpdateDao.diff(workId) ?: return@withLock false
                if (confirmKey != null && diff.confirmKey != confirmKey) return@withLock false
                workUpdateDao.setDiffStatus(workId, PendingUpdateStatus.DEFERRED.name)
                true
            }
        }

    private suspend fun updateSubscriptionAfterCommit(
        work: WorkEntity,
        target: RemoteWorkSnapshot,
        appliedDiff: WorkUpdateDiff?,
    ) {
        val saved = accountDao.savedWork(target.remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty()) ?: return
        val observedDay = normalizeTrustedUpdateDay(target.updatedAt, target.updatedTrusted)
        val baseline = saved.verifiedUpdated.ifBlank {
            normalizeTrustedUpdateDay(saved.updated, trusted = true).orEmpty()
        }
        val contentChanged = appliedDiff?.let { diff ->
            diff.addedChapters.isNotEmpty() || diff.bodyRevisions.isNotEmpty()
        } == true
        val verified = contentChanged || workDao.chapters(work.id).let { rows ->
            rows.size == target.publishedChapters && rows.all { it.body.isNotBlank() }
        }
        accountDao.updateSubscriptionEvidence(
            remoteId = target.remoteId,
            newChapters = saved.newChapters || contentChanged,
            pendingCheck = !verified && saved.pendingCheck,
            // 只有日期变化且用户完成深层核对/提交后，才把基线推进到已核实的日期。
            verifiedUpdated = if (verified && observedDay != null) observedDay else baseline,
            accountKey = session.accountKey.orEmpty(),
        )
    }

    private suspend fun clearSubscriptionPendingAfterVerify(target: RemoteWorkSnapshot) {
        val saved = accountDao.savedWork(target.remoteId, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty()) ?: return
        val observedDay = normalizeTrustedUpdateDay(target.updatedAt, target.updatedTrusted) ?: saved.verifiedUpdated
        accountDao.updateSubscriptionEvidence(
            remoteId = target.remoteId,
            newChapters = saved.newChapters,
            pendingCheck = false,
            verifiedUpdated = observedDay,
            accountKey = session.accountKey.orEmpty(),
        )
    }

    suspend fun markChapterRead(
        workId: Long,
        chapterIndex: Int,
        expectedRemoteChapterId: String? = null,
        expectedContentHash: Int = 0,
        expectedVersion: Long? = null,
    ): Boolean = recordReaderTail(
        workId, chapterIndex, expectedRemoteChapterId, expectedContentHash, expectedVersion,
    ) != ReaderCompletion.Stale

    private suspend fun acknowledgeSerialEnd(
        work: WorkEntity, state: WorkContentStateEntity, chapterIndex: Int, now: Long,
    ): ReaderCompletion {
        val total = workDao.chapterCount(work.id)
        if (chapterIndex != total - 1) return ReaderCompletion.Stale
        if (total < (work.publishedChapters ?: 0)) return ReaderCompletion.IncompleteOutline
        val acknowledged = work.finishedAt != null && state.acknowledgedRevision == state.readingRevision
        val stamp = if (acknowledged) work.finishedAt else now
        val diff = workUpdateDao.diff(work.id)?.diffJson
        val resetPrior = diff?.takeIf { it.unreadBeforeCheck() == true }
            ?.toWorkUpdateDiff()?.toJson(unreadBeforeCheck = false)
        val pending = completionDao.acknowledgeSerial(
            work.id, state.contentVersion, work.remoteId, work.wordCount, total, stamp, resetPrior,
        )
        if (pending < 0) return ReaderCompletion.Stale
        val updated = work.copy(finishedAt = stamp, finishedTotal = total, finishedCompleted = false).toDomain()
        return when {
            pending != 0 -> ReaderCompletion.LocalEnd(updated, pendingContent = pending == 2)
            acknowledged -> ReaderCompletion.Recorded
            else -> ReaderCompletion.Finished(updated, ordinal = 0)
        }
    }

    /** 作品锁内先校验会话、记录单章，再分别处理连载和完结作品。 */
    suspend fun recordReaderTail(
        workId: Long,
        chapterIndex: Int,
        expectedRemoteChapterId: String?,
        expectedContentHash: Int,
        expectedVersion: Long?,
        manualEnd: Boolean = false,
        allowCatchUp: Boolean = false,
        confirmed: List<HistoricalChapter> = emptyList(),
    ): ReaderCompletion = withContext(Dispatchers.IO) {
        workWriteLock(workId).withLock {
            val work = workDao.work(workId) ?: return@withLock ReaderCompletion.Stale
            val state = ensureContentState(work)
            val version = state.contentVersion
            if (expectedVersion != null && version != expectedVersion) return@withLock ReaderCompletion.Stale
            val chapter = workDao.chapter(workId, chapterIndex) ?: return@withLock ReaderCompletion.Stale
            val hash = chapterBodyHash(chapter.body)
            if (chapter.body.isBlank() || (expectedContentHash != 0 && expectedContentHash != hash) ||
                (expectedRemoteChapterId != null && expectedRemoteChapterId != chapter.remoteChapterId)
            ) return@withLock ReaderCompletion.Stale

            val previous = workUpdateDao.readVersion(workId, chapter.identityKey())
            val newlyRead = previous?.completed != true || previous.contentHash != hash
            val now = maxOf(org.ao3reader.core.model.currentTimeMillis(), (work.finishedAt ?: 0L) + 1)
            if (newlyRead || previous.chapterOrder != chapterIndex) {
                workUpdateDao.upsertReadVersion(
                    ChapterReadVersionEntity(
                        workId, chapter.identityKey(), hash, chapterIndex, completed = true,
                        readAt = if (newlyRead) now else previous.readAt,
                    ),
                )
            }
            if (work.sourceType == "ONLINE" && work.completion == "IN_PROGRESS") {
                return@withLock if (manualEnd) acknowledgeSerialEnd(work, state, chapterIndex, now)
                else ReaderCompletion.Recorded
            }
            val catchUp = allowCatchUp && newlyRead
            val subscription = work.remoteId?.takeIf {
                accountDao.savedWork(it, Ao3Client.COLLECTION_SUBSCRIPTIONS, session.accountKey.orEmpty())?.newChapters == true &&
                    workUpdateDao.diff(workId) == null
            }
            if (!manualEnd) {
                if (!catchUp && subscription == null) return@withLock ReaderCompletion.Recorded
                val count = workUpdateDao.completedCount(workId)
                if (count < (work.publishedChapters ?: 0) || count < workDao.chapterCount(workId)) {
                    return@withLock ReaderCompletion.Recorded
                }
            }
            val rows = workDao.chapters(workId)
            if (manualEnd && chapterIndex != rows.lastIndex) return@withLock ReaderCompletion.Stale
            if (rows.size < (work.publishedChapters ?: 0)) return@withLock ReaderCompletion.IncompleteOutline
            val reads = workUpdateDao.readVersions(workId)
            val candidates = if (manualEnd && version == 1L && work.finishedAt != null) {
                retainedReads(work, version, rows, rows, reads)
            } else reads
            val missing = missingChapters(rows, candidates)
            if (missing != null) {
                if (!manualEnd || confirmed.isEmpty() || missing.history != confirmed) return@withLock missing
                workDao.insertReadVersionsInternal(confirmed.map {
                    ChapterReadVersionEntity(workId, it.identity, it.hash, it.index, completed = true, readAt = now)
                })
                missingChapters(rows, workUpdateDao.readVersions(workId))?.let { return@withLock it }
            }
            if (subscription != null) completionDao.markCoveredSubscription(workId, subscription, work.wordCount)
            if (!manualEnd && (!catchUp || chapterIndex == rows.lastIndex)) return@withLock ReaderCompletion.Recorded

            val completed = work.completion != "IN_PROGRESS"
            val latestRead = if (missing != null) now else reads.maxOfOrNull { it.readAt } ?: now
            val alreadyNotified = when {
                work.finishedAt == null -> false
                completed -> work.finishedCompleted == true
                else -> latestRead <= work.finishedAt
            }
            if (alreadyNotified) return@withLock ReaderCompletion.Recorded
            val stamp = maxOf(latestRead, now)
            completionDao.markWorkFinished(workId, stamp, rows.size, completed)
            val updated = work.copy(finishedAt = stamp, finishedTotal = rows.size, finishedCompleted = completed)
            ReaderCompletion.Finished(updated.toDomain(), completionDao.countFinished())
        }
    }

    suspend fun readCoverage(workId: Long): org.ao3reader.core.model.ReadCoverage =
        withContext(Dispatchers.IO) {
            val work = workDao.work(workId) ?: return@withContext org.ao3reader.core.model.ReadCoverage.UNKNOWN
            val rows = workDao.chapters(workId)
            if (rows.isEmpty()) return@withContext org.ao3reader.core.model.ReadCoverage.UNKNOWN
            val allRead = rows.size >= (work.publishedChapters ?: 0) &&
                missingChapters(rows, workUpdateDao.readVersions(workId)) == null
            if (allRead) org.ao3reader.core.model.ReadCoverage.COMPLETE
            else org.ao3reader.core.model.ReadCoverage.INCOMPLETE
        }

    suspend fun readVersions(workId: Long): List<ChapterReadVersionEntity> =
        withContext(Dispatchers.IO) { workUpdateDao.readVersions(workId) }

    suspend fun syncAll(onProgress: (String) -> Unit = {}): SyncStatus = withContext(Dispatchers.IO) {
        val startGeneration = SiteEndpoint.generation
        val name = session.username ?: return@withContext SyncStatus(false, error = "请先登录 AO3。")
        val accountKey = session.accountKey ?: return@withContext SyncStatus(false, error = "请先登录 AO3。")
        val startSessionRevision = session.sessionRevision.value
        return@withContext try {
            val previous = accountDao.savedWorks(Ao3Client.COLLECTION_SUBSCRIPTIONS, accountKey).associateBy { it.remoteId }
            val subscriptionLoad = client.loadSubscriptions(name)
            val entries = subscriptionLoad.entries
            val subscriptionWarning = if (subscriptionLoad.complete) {
                null
            } else if (previous.isEmpty()) {
                "订阅页未能完整识别，本次未更新追更列表。"
            } else {
                "订阅页未能完整识别，已保留本地 ${previous.size} 部追更。"
            }
            val later = client.syncCollection(name, Ao3Client.COLLECTION_LATER)

            val now = org.ao3reader.core.model.currentTimeMillis()
            fun needsDetailFor(row: SavedWorkEntity?): Boolean =
                row == null ||
                    row.kudos == null ||
                    row.hits == null ||
                    now - row.syncedAt > SUBSCRIPTION_RECHECK_FLOOR_MS
            val stale = entries.filter { entry -> needsDetailFor(previous[entry.remoteId]) }
            val budget = minOf(stale.size, SUBSCRIPTION_DETAIL_LIMIT)
            val toFetch = stale
                .sortedBy { entry -> previous[entry.remoteId]?.syncedAt ?: 0L }
                .take(budget)
                .mapTo(mutableSetOf()) { entry -> entry.remoteId }
            val rows = if (!subscriptionLoad.complete) {
                previous.values.toList()
            } else {
                var hydrated = 0
                entries.map { entry ->
                    val before = previous[entry.remoteId]
                    when {
                        !needsDetailFor(before) -> before!!
                        entry.remoteId !in toFetch -> before ?: entry.toMinimalSavedEntity()
                        else -> {
                            hydrated++
                            onProgress("同步中 $hydrated/$budget")
                            // 仅普通网络错误可回退到简略数据，验证和登录异常交给界面处理。
                            val work = try {
                                client.loadWorkSummary(entry.remoteId)
                            } catch (failure: Ao3AdultConsentRequired) {
                                throw failure
                            } catch (failure: Ao3ChallengeRequiredException) {
                                throw failure
                            } catch (failure: Ao3AuthenticationRequired) {
                                throw failure
                            } catch (failure: Exception) {
                                null
                            }
                            if (work == null) {
                                before ?: entry.toMinimalSavedEntity()
                            } else {
                                val base = before
                                val observedDay = normalizeTrustedUpdateDay(work.updated, work.updatedKnown)
                                val previousVerified = base?.verifiedUpdated?.takeIf(String::isNotBlank)
                                    ?: base?.let {
                                        normalizeTrustedUpdateDay(it.updated, trusted = true).orEmpty()
                                    }.orEmpty()
                                val dateChanged = previousVerified.isNotBlank() &&
                                    observedDay != null &&
                                    observedDay != previousVerified
                                var seenWords = base?.lastSeenWords ?: 0
                                var pending = base?.pendingCheck ?: false
                                if (base != null) {
                                    val zeroWords = base.wordCount <= 0 && work.words <= 0
                                    val baselineReady = base.lastSeenWords > 0 || zeroWords
                                    val wordsClue = if (zeroWords) {
                                        dateChanged
                                    } else {
                                        (baselineReady && work.words != base.lastSeenWords) ||
                                            (base.wordCount > 0 && base.wordCount != work.words)
                                    }
                                    val countChanged = publishedCountChanged(base.chapters, work.chapters)
                                    if (!base.newChapters && (dateChanged || wordsClue || countChanged)) {
                                        pending = true
                                    }
                                }
                                val verifiedForRow = if (base == null) {
                                    observedDay.orEmpty()
                                } else if (base.verifiedUpdated.isBlank()) {
                                    previousVerified
                                } else {
                                    base.verifiedUpdated
                                }
                                val pendingForRow = if (base == null) false
                                else if (base.newChapters) false else pending
                                work.toSavedEntity(
                                    Ao3Client.COLLECTION_SUBSCRIPTIONS,
                                    newChapters = base?.newChapters ?: false,
                                    lastSeenWords = seenWords,
                                    pendingCheck = pendingForRow,
                                    verifiedUpdated = verifiedForRow,
                                    accountKey = accountKey,
                                )
                            }
                        }
                    }
                }
            }
            if (SiteEndpoint.generation != startGeneration || session.sessionRevision.value != startSessionRevision) {
                return@withContext SyncStatus(running = false, message = "站点已切换，本次同步结果已丢弃")
            }
            if (subscriptionLoad.complete) {
                accountDao.replaceSubscriptions(previous, rows, accountKey)
            }
            accountDao.replaceSavedWorks(
                Ao3Client.COLLECTION_LATER,
                later.map { it.toSavedEntity(Ao3Client.COLLECTION_LATER, accountKey = accountKey) },
                accountKey,
            )
            accountDao.reconcileMarkedForLater(accountKey)
            // 订阅同理：详情页的「已入库」分支零请求，只能读 works.subscribed。
            accountDao.reconcileSubscribed(accountKey)
            val candidates = rows
                .filter { it.pendingCheck && !it.newChapters }
                .mapNotNull { row ->
                    workDao.workByRemoteId(row.remoteId)
                        ?.takeIf { it.shelfState == 1 && it.sourceType == SourceType.ONLINE.name }
                        ?.id
                }
                .take(5)
            if (SiteEndpoint.generation == startGeneration && session.sessionRevision.value == startSessionRevision) {
                candidates.forEach { workId ->
                    if (SiteEndpoint.generation != startGeneration) return@forEach
                    runCatching { checkWorkUpdate(workId, bypassCache = false) }
                }
            }
            SyncStatus(
                running = false,
                message = if (subscriptionWarning == null) "同步完成" else "同步完成（订阅未确认）",
                lastSuccessAt = org.ao3reader.core.model.currentTimeMillis(),
                warning = subscriptionWarning,
                subscriptionsCount = rows.size,
                markedForLaterCount = later.size,
            )
        } catch (failure: Exception) {
            session.noteFailure(failure)
            SyncStatus(
                false,
                message = "同步暂停",
                error = when (failure) {
                    is Ao3AdultConsentRequired -> null
                    else -> failure.toUserMessage()
                },
                needsVerification = failure is Ao3ChallengeRequiredException,
                needsAdultConsent = failure is Ao3AdultConsentRequired,
                adultConsentUrl = (failure as? Ao3AdultConsentRequired)?.workUrl,
            )
        }
    }

    private fun SubscriptionEntry.toMinimalSavedEntity(): SavedWorkEntity = SavedWorkEntity(
        remoteId = remoteId,
        collection = Ao3Client.COLLECTION_SUBSCRIPTIONS,
        title = title,
        author = author,
        syncedAt = 0L,
        accountKey = session.accountKey.orEmpty(),
    )

    private suspend fun projectStatsIntoWork(work: OnlineWork) {
        if (work.title.isBlank() || !work.wordsKnown) return
        workDao.projectWorkStats(
            remoteId = work.remoteId,
            title = work.title,
            author = work.author,
            wordCount = work.words,
            summary = work.summary,
            remoteUpdatedAt = work.updated.takeIf(String::isNotBlank),
            kudos = work.kudos,
            hits = work.hits,
        )
    }

    private suspend fun projectDetailsIntoWork(work: OnlineWork) {
        if (work.title.isBlank() || !work.wordsKnown) return
        workDao.projectWorkDetails(
            remoteId = work.remoteId,
            title = work.title,
            author = work.author,
            rating = work.rating,
            warningsJson = work.warnings.toJson(),
            category = work.category,
            fandomsJson = work.fandoms.toJson(),
            relationshipsJson = work.relationships.toJson(),
            charactersJson = work.characters.toJson(),
            additionalTagsJson = work.additionalTags.toJson(),
            language = work.language,
            wordCount = work.words,
            summary = work.summary,
            remoteUpdatedAt = work.updated.takeIf(String::isNotBlank),
            kudos = work.kudos,
            hits = work.hits,
        )
    }

    suspend fun clearLocalSubscriptions() = withContext(Dispatchers.IO) {
        accountDao.clearSubscriptionsAndReconcile()
    }

    suspend fun syncWork(workId: Long, bypassCache: Boolean = false): OnlineSyncOutcome =
        withContext(Dispatchers.IO) {
            val work = workDao.work(workId) ?: return@withContext OnlineSyncOutcome()
            if (work.sourceType != SourceType.ONLINE.name) return@withContext OnlineSyncOutcome()
            // 有历史内容的未上架作品也必须通过只读检查和显式确认。
            if (work.shelfState != 1 && !workDao.hasUserContent(work)) return@withContext OnlineSyncOutcome()
            val check = checkWorkUpdate(workId, bypassCache)
            check.throwIfError(work)
            check.toSyncOutcome(workId)
        }

    private fun UpdateCheck.throwIfError(work: WorkEntity) {
        val kind = errorKind ?: return
        throw when (kind) {
            UpdateErrorKind.AUTHENTICATION -> Ao3AuthenticationRequired(errorMessage ?: "请先登录 AO3。")
            UpdateErrorKind.ADULT_CONSENT -> Ao3AdultConsentRequired(work.sourceUrl.orEmpty())
            UpdateErrorKind.CHALLENGE -> Ao3ChallengeRequiredException(work.sourceUrl.orEmpty(), errorMessage ?: "需要完成验证。")
            UpdateErrorKind.RATE_LIMIT -> Ao3RateLimitedException(0L, errorMessage ?: "请求过于频繁。")
            UpdateErrorKind.INCOMPLETE_OUTLINE -> Ao3IncompleteSnapshotException(errorMessage ?: "目录不完整。")
            UpdateErrorKind.INACCESSIBLE -> IllegalStateException(errorMessage ?: "作品已不可访问。")
            UpdateErrorKind.NETWORK -> Ao3NetworkException(
                errorMessage ?: "无法连接 AO3，请检查网络后重试。",
                Ao3TransportIoException(errorMessage ?: "Network error"),
            )
            UpdateErrorKind.UNKNOWN -> IllegalStateException(errorMessage ?: "检查更新失败。")
        }
    }

    private suspend fun UpdateCheck.toSyncOutcome(workId: Long): OnlineSyncOutcome {
        val changes = diff
        return OnlineSyncOutcome(
            changed = changes?.isSignificant == true,
            detailsChanged = changes?.detailsChanged == true,
            versionChanged = changes != null &&
                (changes.wordCountChanged || changes.addedChapters.isNotEmpty() || changes.removedChapters.isNotEmpty()),
            structureChanged = changes?.structureChanged == true,
            chapterCount = workDao.chapterListLite(workId).size,
            addedChapters = changes?.addedChapters?.size ?: 0,
            removedChapters = changes?.removedChapters?.size ?: 0,
            updateAvailable = hasSubstantiveUpdate || hasCacheUpdateLocked(workId),
        )
    }

    suspend fun syncDownloadedChapters(
        workId: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ManualSyncOutcome = withContext(Dispatchers.IO) {
        val initialWork = workDao.work(workId) ?: return@withContext ManualSyncOutcome(OnlineSyncOutcome())
        if (initialWork.sourceType != SourceType.ONLINE.name ||
            (initialWork.shelfState != 1 && !workDao.hasUserContent(initialWork))) {
            return@withContext ManualSyncOutcome(OnlineSyncOutcome())
        }
        val check = checkWorkUpdate(workId, bypassCache = true)
        check.throwIfError(initialWork)
        val outcome = check.toSyncOutcome(workId)
        if (check.hasSubstantiveUpdate) {
            return@withContext ManualSyncOutcome(sync = outcome)
        }
        if (cacheStore.isCached(workId)) return@withContext ManualSyncOutcome(sync = outcome)
        val prepared = prepareWorkUpdate(check, UpdateIntent.MANUAL_SYNC)
        check(!prepared.stale) { prepared.blockedReason.orEmpty() }
        val bodies = fetchExistingBodies(prepared, onProgress)
        workWriteLock(workId).withLock {
            val diff = (verifyBodiesLocked(prepared, bodies) as? BodyVerification.NeedsReview)?.check
            if (diff == null && bodies.isNotEmpty() && bodies.size == check.target?.publishedChapters) {
                clearSubscriptionPendingAfterVerify(check.target!!)
            }
            ManualSyncOutcome(sync = diff?.toSyncOutcome(workId) ?: outcome, total = bodies.size)
        }
    }

    suspend fun isUpdateAvailable(workId: Long): Boolean = withContext(Dispatchers.IO) {
        hasCacheUpdateLocked(workId)
    }

    private suspend fun hasCacheUpdateLocked(workId: Long): Boolean {
        workUpdateDao.diff(workId)?.diffJson?.toWorkUpdateDiff()?.let { diff ->
            if (diff.isSignificant) return true
        }
        val state = workUpdateDao.contentState(workId)
        val obs = workUpdateDao.observation(workId)
        if (state?.downloadedBaselineKey != null && obs != null) {
            return state.downloadedBaselineKey != obs.snapshotKey
        }
        if (!cacheStore.isCached(workId)) return false
        val work = workDao.work(workId) ?: return false
        val snapshot = obs?.snapshotJson?.toRemoteSnapshot()
        if (snapshot != null) {
            return cacheUpdateAvailable(
                cacheChapters = work.cacheChapters,
                cacheWords = work.cacheWords,
                publishedChapters = snapshot.publishedChapters,
                chapterCount = snapshot.totalChapters,
                wordCount = snapshot.wordCount,
            )
        }
        return cacheUpdateAvailable(
            cacheChapters = work.cacheChapters,
            cacheWords = work.cacheWords,
            publishedChapters = work.publishedChapters,
            chapterCount = work.chapterCount,
            wordCount = work.wordCount,
        )
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun ensureChapter(
        workId: Long,
        chapterIndex: Int,
        refresh: Boolean = false,
        force: Boolean = false,
    ): Chapter? = withContext(Dispatchers.IO) {
        val startGeneration = SiteEndpoint.generation
        val work = workDao.work(workId) ?: return@withContext null
        if (work.sourceType != SourceType.ONLINE.name) return@withContext null
        if (work.shelfState != 1) return@withContext null
        val remoteId = work.remoteId ?: return@withContext null

        var lite = workDao.chapterListLite(workId)
        var row = lite.getOrNull(chapterIndex)
        if (row == null || (row.remoteChapterId == null && lite.size > 1)) {
            runCatching { refreshOutline(workId) }
            lite = workDao.chapterListLite(workId)
            row = lite.getOrNull(chapterIndex)
        }
        val target = row ?: return@withContext null
        val chapterId = target.remoteChapterId
        val pendingUpdateDiff = workUpdateDao.diff(workId)
            ?.diffJson?.toWorkUpdateDiff()?.takeIf { it.isSignificant || it.identityUncertain }

        fun usable(entity: ChapterEntity?): Boolean =
            entity != null && entity.body.isNotBlank() && entity.body.trim() != work.summary.trim()

        // 快速路径也要核对身份：目录同步后，同一个位置可能已经换成另一章。
        workDao.chapter(workId, target.orderIndex)
            ?.takeIf { chapterId == null || it.remoteChapterId == chapterId }
            ?.takeIf { usable(it) }
            ?.let { return@withContext it.toDomain() }

        if (pendingUpdateDiff != null) {
            if (chapterId == null || pendingUpdateDiff.identityUncertain) {
                throw Ao3IncompleteSnapshotException("该作品目录身份无法确认，请先重新核对更新。")
            }
            if (pendingUpdateDiff.removedChapters.any { it.remoteChapterId == chapterId }) {
                throw Ao3ChapterRemovedException("该章在新版中已被删除，请先查看更新确认。")
            }
        }

        chapterLock(workId, chapterIndex).withLock {
            val active = workDao.work(workId) ?: return@withLock null
            if (active.shelfState != 1) return@withLock null
            val lockedLite = workDao.chapterListLite(workId)
            val currentTarget = if (chapterId != null) {
                lockedLite.firstOrNull { it.remoteChapterId == chapterId }
                    ?: throw Ao3ChapterRemovedException("该章已被作者删除。")
            } else {
                lockedLite.getOrNull(target.orderIndex)?.takeIf { lockedLite.size == lite.size }
            } ?: return@withLock null
            val existing = workDao.chapter(workId, currentTarget.orderIndex)
            val lockedPending = workUpdateDao.diff(workId)
                ?.diffJson?.toWorkUpdateDiff()?.takeIf { it.isSignificant || it.identityUncertain }
            if (lockedPending != null && existing != null && usable(existing)) {
                return@withLock existing.toDomain()
            }
            if (lockedPending != null) {
                val lockedId = currentTarget.remoteChapterId
                if (lockedId == null || lockedPending.identityUncertain) {
                    throw Ao3IncompleteSnapshotException("该作品目录身份无法确认，请先重新核对更新。")
                }
                if (lockedPending.removedChapters.any { it.remoteChapterId == lockedId }) {
                    throw Ao3ChapterRemovedException("该章在新版中已被删除，请先查看更新确认。")
                }
            }
            if (usable(existing)) return@withLock existing!!.toDomain()
            val openedVersion = workWriteLock(workId).withLock {
                val version = ensureContentState(active).contentVersion
                val current = workDao.chapter(workId, currentTarget.orderIndex)
                if (current == null || current.remoteChapterId != currentTarget.remoteChapterId ||
                    (current.remoteChapterId == null && lockedLite.size != 1)
                ) throw Ao3IncompleteSnapshotException("章节身份已变化，请重新核对。")
                version
            }
            try {
                val parsed = client.loadChapter(
                    remoteId = remoteId,
                    remoteChapterId = currentTarget.remoteChapterId ?: chapterId,
                    index = currentTarget.orderIndex,
                    title = currentTarget.title,
                )
                if (parsed.body.isBlank() || parsed.body.trim() == work.summary.trim()) {
                    throw Ao3IncompleteSnapshotException("AO3 返回的第 ${chapterIndex + 1} 章正文为空，已保留旧正文。")
                }
                workWriteLock(workId).withLock {
                    if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
                    val freshWork = workDao.work(workId) ?: return@withLock null
                    if (freshWork.shelfState != 1) return@withLock null
                    val freshState = ensureContentState(freshWork)
                    if (freshState.contentVersion != openedVersion) {
                        val currentRow = currentTarget.remoteChapterId?.let {
                            workDao.chapterByRemoteId(workId, it)
                        }
                        if (currentRow != null && usable(currentRow)) return@withLock currentRow.toDomain()
                        throw Ao3IncompleteSnapshotException("作品版本已更新，请重新打开该章。")
                    }
                    val freshLite = workDao.chapterListLite(workId)
                    val resolved = if (currentTarget.remoteChapterId != null) {
                        freshLite.firstOrNull { it.remoteChapterId == currentTarget.remoteChapterId }
                            ?: throw Ao3ChapterRemovedException("该章已被作者删除。")
                    } else {
                        freshLite.getOrNull(currentTarget.orderIndex)
                            ?.takeIf { freshLite.size == lockedLite.size }
                    } ?: return@withLock null
                    val writeIndex = resolved.orderIndex
                    val current = workDao.chapter(workId, writeIndex)
                    if (usable(current)) return@withLock current!!.toDomain()
                    val pending = workUpdateDao.diff(workId)?.diffJson?.toWorkUpdateDiff()
                    if (pending?.identityUncertain == true || pending?.removedChapters?.any {
                            it.remoteChapterId == resolved.remoteChapterId
                        } == true || (parsed.remoteChapterId != null && parsed.remoteChapterId != resolved.remoteChapterId)
                    ) throw Ao3IncompleteSnapshotException("章节身份已变化，请重新核对。")
                    val base = current ?: resolved
                    val basePresentation =
                        org.ao3reader.core.model.ChapterFormatCodec.decodePresentation(base.formattingData)
                    val baseAfterwordLinks = basePresentation.afterwordLinks
                    val baseAfterwordFormatting = basePresentation.afterwordFormatting
                    val baseTitleLanguageTag = basePresentation.titleLanguageTag
                    val titleUnchanged = base.title.trim() == parsed.title.trim()
                    val updated = base.copy(
                        body = parsed.body,
                        audioData = org.ao3reader.core.model.AudioCodec.encode(parsed.audios),
                        formattingData = org.ao3reader.core.model.ChapterFormatCodec.encode(
                            parsed.formatting,
                            if (titleUnchanged) {
                                parsed.titleAlignment
                            } else {
                                org.ao3reader.core.model.ReaderBlockAlign.DEFAULT
                            },
                            parsed.noteLinks,
                            parsed.endNoteLinks,
                            parsed.summaryLinks,
                            baseAfterwordLinks,
                            if (titleUnchanged) parsed.titleLanguageTag ?: baseTitleLanguageTag else null,
                            parsed.noteFormatting,
                            parsed.endNoteFormatting,
                            parsed.summaryFormatting,
                            baseAfterwordFormatting,
                        ),
                        notes = parsed.notes,
                        endNotes = parsed.endNotes,
                        afterword = base.afterword,
                        chapterSummary = parsed.chapterSummary,
                        remoteChapterId = currentTarget.remoteChapterId ?: base.remoteChapterId,
                        // 版本戳用锁内最新的章数 / 字数，否则下次打开会白抓一次。
                        remoteVersion = freshWork.remoteVersionKey(),
                    )
                    val bodyChanged = current == null || current.body != updated.body
                    val notes = if (bodyChanged) notesDao.notesForChapter(workId, writeIndex) else emptyList()
                    val anchors = ArrayList<ChapterAnchorUpdate>()
                    val lost = ArrayList<Long>()
                    if (bodyChanged) {
                        val paragraphs = paragraphsOf(updated.body)
                        notes.forEach { note ->
                            if (note.paragraphIndex == null) return@forEach
                            if ((note.startOffset ?: 0) < 0) return@forEach
                            val anchor = relocateHighlight(note, paragraphs)
                            if (anchor != null) anchors += anchor else lost += note.id
                        }
                    }
                    // 正文变了，进度的段内坐标可能指到别的字上：回退到本章章首。
                    val progress = workDao.progress(workId)
                        ?.takeIf { bodyChanged && it.chapterIndex == writeIndex }
                    workDao.applyChapterRefresh(
                        chapter = updated,
                        anchors = anchors,
                        lostNoteIds = lost,
                        progress = progress,
                        progressResetParagraph = progress != null,
                    )
                    if (parsed.images.isNotEmpty()) {
                        library.saveChapterImages(workId, writeIndex, parsed.images)
                    }
                    updated.toDomain()
                }
            } catch (removed: Ao3ChapterRemovedException) {
                throw removed
            } catch (failure: Exception) {
                session.noteFailure(failure)
                throw failure
            }
        }
    }

    internal suspend fun applySyncPlan(
        workId: Long,
        updated: WorkEntity,
        plan: SyncPlan,
        revisions: List<ParsedChapter> = emptyList(),
        contentState: WorkContentStateEntity? = null,
        readVersions: List<ChapterReadVersionEntity>? = null,
        clearPendingDiff: Boolean = false,
        appliedDiff: WorkUpdateDiff? = null,
        policy: org.ao3reader.core.model.UpdateAdoptionPolicy =
            org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD,
    ) {
        if (plan.structureChanged && plan.chapters != null) {
            val moveByPosition = plan.noteMoves.associate { it.from to it.to }
            val dropped = plan.droppedChapters.toSet()
            // 事务内读取最新旧章与最新笔记：准备期间用户新建 / 编辑的笔记必须按最新内容处理。
            val oldFull = workDao.chapters(workId)
            val latestNotes = notesDao.notesForWork(workId)
            val effectiveDiff = appliedDiff
                ?: runCatching { workUpdateDao.diff(workId)?.diffJson?.toWorkUpdateDiff() }.getOrNull()
            val oldVersion = workDao.contentStateRow(workId)?.contentVersion
                ?: contentState?.contentVersion?.let { (it - 1).coerceAtLeast(0) }
                ?: 0L
            val noteRelocations = planNoteRelocations(
                oldRows = oldFull,
                newRows = plan.chapters,
                notes = latestNotes,
                diff = effectiveDiff,
                moveByPosition = moveByPosition,
                oldVersion = oldVersion,
            )
            val removed = plan.removedChapters.toSet()
            val droppedImagePaths = if (dropped.isEmpty()) {
                emptyList()
            } else {
                workDao.allImages(workId)
                    .filter { it.chapterOrder in dropped }
                    .mapNotNull { it.localPath }
            }
            val progressRow = workDao.progress(workId)
            val newVersion = contentState?.contentVersion ?: 0L
            val movedProgress = progressRow?.let { row ->
                if (effectiveDiff?.identityUncertain == true) {
                    val firstRow = plan.chapters.firstOrNull()
                    row.copy(
                        chapterIndex = 0,
                        remoteChapterId = firstRow?.remoteChapterId,
                        contentHash = firstRow?.let { chapterBodyHash(it.body) } ?: 0,
                        workVersion = if (newVersion != 0L) newVersion else row.workVersion,
                        paragraphIndex = 0,
                        scrollOffset = 0,
                    )
                } else {
                    val targetIndex = when {
                        row.chapterIndex in removed -> {
                            val next = oldFull.indices
                                .drop(row.chapterIndex + 1)
                                .firstOrNull { it !in removed && it !in dropped }
                                ?.let { moveByPosition[it] ?: it }
                            val previous = oldFull.indices
                                .take(row.chapterIndex)
                                .lastOrNull { it !in removed && it !in dropped }
                                ?.let { moveByPosition[it] ?: it }
                            next ?: previous ?: (plan.chapters.size - 1).coerceAtLeast(0)
                        }
                        row.chapterIndex in dropped -> (plan.chapters.size - 1).coerceAtLeast(0)
                        else -> moveByPosition[row.chapterIndex] ?: row.chapterIndex
                    }
                    val newRow = plan.chapters.getOrNull(targetIndex)
                    val reset = row.chapterIndex in removed || row.chapterIndex in dropped ||
                        revisions.any { it.index == targetIndex }
                    row.copy(
                        chapterIndex = targetIndex,
                        remoteChapterId = newRow?.remoteChapterId ?: row.remoteChapterId,
                        contentHash = newRow?.let { chapterBodyHash(it.body) } ?: row.contentHash,
                        workVersion = if (newVersion != 0L) newVersion else row.workVersion,
                        paragraphIndex = if (reset) 0 else row.paragraphIndex,
                        scrollOffset = if (reset) 0 else row.scrollOffset,
                    )
                }
            }
            val orderMoves = plan.noteMoves
                .filter { it.from !in dropped }
                .map { ChapterOrderMove(it.from, it.to) }
            val images = mutableListOf<org.ao3reader.core.data.db.ChapterImageEntity>()
            val imageToken = "manual-${org.ao3reader.core.data.platform.elapsedRealtimeMs()}"
            for (revision in revisions) {
                images += library.stageChapterImages(workId, revision.index, revision.images, imageToken)
            }
            currentCoroutineContext().ensureActive()
            library.pinBeforeUpdate(workId)
            workDao.applyOutlineUpdate(
                anchors = emptyList(),
                changedChapterIndexes = revisions.map { it.index },
                replaceImageChapters = revisions.map { it.index },
                replacementImages = images,
                work = updated,
                chapters = plan.chapters,
                noteMoves = emptyList(),
                imageMoves = orderMoves,
                droppedChapters = plan.droppedChapters,
                removedChapters = plan.removedChapters,
                lostNoteIds = emptyList(),
                progress = movedProgress,
                progressResetParagraph = false,
                detachedChapters = emptyList(),
                // 译文与「整章完成」标记同样按章号存，必须跟正文一起搬家。
                translationMoves = orderMoves,
                contentState = contentState,
                readVersions = readVersions,
                clearPendingDiff = clearPendingDiff,
                notePolicy = org.ao3reader.core.data.db.OutlineNotePolicy.RETAIN,
                noteRelocations = noteRelocations,
            )
            if (revisions.isNotEmpty()) library.pruneCommittedVersions(workId)
            if (droppedImagePaths.isNotEmpty()) {
                library.clearChapterImageFiles(droppedImagePaths)
            }
        } else {
            if (contentState != null) library.pinBeforeUpdate(workId)
            workDao.applyDetailsUpdateWithState(updated, contentState, clearPendingDiff)
        }
    }
}
