package org.ao3reader.core.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.ao3reader.core.data.db.DownloadBatchEntity
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.online.Ao3WorkBundle
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.online.TagSuggestionResult
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.CommentThread
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendationBundle
import org.ao3reader.core.model.RecommendationLists
import org.ao3reader.core.model.RecommendationMode
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.SyncStatus
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.WorkActionResult
import org.ao3reader.core.data.download.PersistedDownloadTask

/** 在线能力的兼容入口。 */
class OnlineRepository(
    private val session: OnlineSessionController,
    private val actionRepository: WorkActionRepository,
    private val commentsRepository: OnlineCommentsRepository,
    private val searchRepository: OnlineSearchRepository,
    private val recommendationRepository: RecommendationRepository,
    private val workRepository: OnlineWorkRepository,
    private val syncCoordinator: WorkSyncCoordinator,
    private val downloadCoordinator: DownloadCoordinator,
    private val accountDao: OnlineAccountDao? = null,
) {
    val challenge: StateFlow<OnlineChallenge?> = session.challenge
    val actionChallenge: StateFlow<OnlineChallenge?> = session.actionChallenge
    val sessionRevision: StateFlow<Long> = session.sessionRevision
    val signedIn: Boolean get() = session.signedIn
    val username: String? get() = session.username

    fun manualConfirmAgoMs(): Long = session.manualConfirmAgoMs()
    fun clearActionChallenge() = session.clearActionChallenge()
    fun clearChallenge() = session.clearChallenge()
    fun republishChallenge(): Boolean = session.republishChallenge()
    fun confirmChallengeManually() = session.confirmChallengeManually()
    fun invalidateMemoryCache() = session.invalidateMemoryCache()
    fun saveSession(username: String, sessionValue: String) = session.saveSession(username, sessionValue)
    suspend fun logout() {
        session.logout()
        accountDao?.clearDerivedAccountFlags()
    }
    suspend fun resetSessionForSiteSwitch() = session.resetForSiteSwitch()
    suspend fun verifySession(): Boolean = session.verifySession()

    /** 共享的动作实现；表单缓存与客户端都由同一个实例承载。 */
    suspend fun performAction(remoteId: String, action: String): WorkActionResult =
        actionRepository.performAction(remoteId, action)

    fun grantAdultConsent() = session.grantAdultConsent()
    fun rememberAdultConsent() = session.rememberAdultConsent()

    suspend fun search(query: SearchQuery, page: Int): OnlineSearchPage =
        searchRepository.search(query, page)

    suspend fun catalog(): SearchCatalog = searchRepository.catalog()

    suspend fun suggestions(type: String, term: String): TagSuggestionResult =
        searchRepository.suggestions(type, term)

    fun recommendPreferences(): Flow<RecommendPreferences> = recommendationRepository.recommendPreferences()

    suspend fun recommendPreferencesOnce(): RecommendPreferences = recommendationRepository.recommendPreferencesOnce()

    suspend fun saveRecommendPreferences(preferences: RecommendPreferences) =
        recommendationRepository.saveRecommendPreferences(preferences)

    suspend fun invalidateRecommendationCache() = recommendationRepository.invalidateRecommendationCache()

    suspend fun clearRecommendProfile() = recommendationRepository.clearRecommendProfile()

    val profileRevision: Long get() = recommendationRepository.profileRevision

    suspend fun recordSearchBehavior(query: SearchQuery, revision: Long = profileRevision) =
        recommendationRepository.recordSearchBehavior(query, revision)

    suspend fun recommendations(
        mode: RecommendationMode = RecommendationMode.NEXT,
        useProfile: Boolean = true,
        onProgress: (String) -> Unit = {},
    ): RecommendationBundle = recommendationRepository.recommendations(mode, useProfile, onProgress)

    suspend fun cachedRecommendations(): RecommendationBundle? = recommendationRepository.cachedRecommendations()

    suspend fun savedRecommendationLists(): RecommendationLists = recommendationRepository.savedRecommendationLists()

    suspend fun applySavedMembership(
        remoteId: String,
        collection: String,
        present: Boolean,
    ) = recommendationRepository.applySavedMembership(remoteId, collection, present)

    val importRunning: StateFlow<Boolean> = workRepository.importRunning

    suspend fun subscriptionState(remoteId: String): Boolean? = workRepository.subscriptionState(remoteId)

    suspend fun preview(remoteId: String, force: Boolean = false): OnlineWorkPreview =
        workRepository.preview(remoteId, force)

    suspend fun ensureShadow(remoteId: String, bundle: Ao3WorkBundle): ShadowWriteResult =
        workRepository.ensureShadow(remoteId, bundle)

    suspend fun libraryRemoteIds(): Set<String> = workRepository.libraryRemoteIds()

    fun libraryRemoteIdFlow(): Flow<Set<String>> = workRepository.libraryRemoteIdFlow()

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
    ): List<ImportOutcome> = workRepository.addManyToLibrary(works, skip, onProgress)

    suspend fun addToLibrary(
        remoteId: String,
        summaryHint: OnlineWork? = null,
        bundle: Ao3WorkBundle? = null,
        onChapterProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Long = workRepository.addToLibrary(remoteId, summaryHint, bundle, onChapterProgress)

    suspend fun syncAll(onProgress: (String) -> Unit = {}): SyncStatus =
        syncCoordinator.syncAll(onProgress)

    suspend fun syncWork(workId: Long, bypassCache: Boolean = false): OnlineSyncOutcome =
        syncCoordinator.syncWork(workId, bypassCache)

    suspend fun syncDownloadedChapters(
        workId: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ManualSyncOutcome = syncCoordinator.syncDownloadedChapters(workId, onProgress)

    suspend fun refreshOutline(workId: Long): Int = syncCoordinator.refreshOutline(workId)

    suspend fun isUpdateAvailable(workId: Long): Boolean = syncCoordinator.isUpdateAvailable(workId)

    suspend fun checkWorkUpdate(workId: Long, bypassCache: Boolean = false): org.ao3reader.core.model.UpdateCheck =
        syncCoordinator.checkWorkUpdate(workId, bypassCache)

    suspend fun latestUpdateCheck(workId: Long): org.ao3reader.core.model.UpdateCheck =
        syncCoordinator.latestUpdateCheck(workId)

    suspend fun prepareWorkUpdate(
        check: org.ao3reader.core.model.UpdateCheck,
        intent: org.ao3reader.core.model.UpdateIntent,
    ): org.ao3reader.core.data.repository.PreparedUpdate =
        syncCoordinator.prepareWorkUpdate(check, intent)

    suspend fun commitWorkUpdate(
        prepared: org.ao3reader.core.data.repository.PreparedUpdate,
        approval: org.ao3reader.core.model.UpdateApproval? = null,
    ): org.ao3reader.core.model.CommitResult =
        syncCoordinator.commitWorkUpdate(prepared, approval)

    suspend fun deferWorkUpdate(workId: Long, confirmKey: String? = null): Boolean {
        if (!syncCoordinator.deferWorkUpdate(workId, confirmKey)) return false
        if (confirmKey != null) downloadCoordinator.dismissPendingDownload(workId, confirmKey)
        return true
    }

    suspend fun markChapterRead(
        workId: Long,
        chapterIndex: Int,
        expectedRemoteChapterId: String? = null,
        expectedContentHash: Int = 0,
        expectedVersion: Long? = null,
    ): Boolean = syncCoordinator.markChapterRead(
        workId,
        chapterIndex,
        expectedRemoteChapterId,
        expectedContentHash,
        expectedVersion,
    )

    suspend fun recordReaderTail(
        workId: Long,
        chapterIndex: Int,
        expectedRemoteChapterId: String?,
        expectedContentHash: Int,
        expectedVersion: Long?,
        manualEnd: Boolean,
        allowCatchUp: Boolean,
        confirmed: List<HistoricalChapter> = emptyList(),
    ) = syncCoordinator.recordReaderTail(
        workId, chapterIndex, expectedRemoteChapterId, expectedContentHash, expectedVersion,
        manualEnd, allowCatchUp, confirmed,
    )

    suspend fun readCoverage(workId: Long) = syncCoordinator.readCoverage(workId)

    suspend fun readChapterVersions(workId: Long) = syncCoordinator.readVersions(workId)

    suspend fun ensureChapter(
        workId: Long,
        chapterIndex: Int,
        refresh: Boolean = false,
        force: Boolean = false,
    ): Chapter? = syncCoordinator.ensureChapter(workId, chapterIndex, refresh, force)

    suspend fun clearLocalSubscriptions() = syncCoordinator.clearLocalSubscriptions()

    val downloads: StateFlow<Map<Long, WorkDownload>> = downloadCoordinator.downloads
    val batchCache: StateFlow<BatchCacheState?> = downloadCoordinator.batchCache
    val downloadTasks: StateFlow<List<PersistedDownloadTask>> = downloadCoordinator.downloadTasks
    val downloadBatch: StateFlow<DownloadBatchEntity?> = downloadCoordinator.downloadBatch
    val downloadsReconciled: StateFlow<Boolean> = downloadCoordinator.downloadsReconciled

    suspend fun reconcileDownloads(): org.ao3reader.core.data.download.ReconcileResult =
        downloadCoordinator.reconcileDownloads()

    fun startDownload(workId: Long, update: Boolean = false) =
        downloadCoordinator.startDownload(workId, update)

    fun confirmDownloadUpdate(
        workId: Long,
        approval: org.ao3reader.core.model.UpdateApproval,
        update: Boolean = true,
    ) = downloadCoordinator.confirmDownloadUpdate(workId, approval, update)

    fun forceUpdateDownload(workId: Long) = downloadCoordinator.forceUpdateDownload(workId)

    fun resumeDownload(workId: Long) = downloadCoordinator.resumeDownload(workId)

    fun pauseAllDownloads() = downloadCoordinator.pauseAllDownloads()

    fun pauseDownload(workId: Long) = downloadCoordinator.pauseDownload(workId)

    suspend fun pauseDownloadAndPersist(workId: Long): Boolean =
        downloadCoordinator.pauseDownloadAndPersist(workId)

    fun cancelSync(workId: Long) = downloadCoordinator.cancelSync(workId)

    fun removeDownloads(workIds: Collection<Long>) = downloadCoordinator.removeDownloads(workIds)

    fun clearDownloadMessage(workId: Long) = downloadCoordinator.clearDownloadMessage(workId)

    fun isDownloading(workId: Long): Boolean = downloadCoordinator.isDownloading(workId)

    fun enqueueDownloads(workIds: List<Long>, withTranslation: Boolean = false) =
        downloadCoordinator.enqueueDownloads(workIds, withTranslation)

    fun resumeQueue() = downloadCoordinator.resumeQueue()

    fun cancelBatchCache() = downloadCoordinator.cancelBatchCache()

    fun clearBatchCache() = downloadCoordinator.clearBatchCache()

    fun isCached(workId: Long): Boolean = downloadCoordinator.isCached(workId)

    fun cachedFormatLabel(workId: Long): String? = downloadCoordinator.cachedFormatLabel(workId)

    suspend fun cachedChapterStats(
        workId: Long,
        settings: TranslationSettings,
    ): CachedChapterStats? = downloadCoordinator.cachedChapterStats(workId, settings)

    suspend fun resolveCommentTarget(workId: Long, chapterIndex: Int): CommentTargetResolution =
        commentsRepository.resolveCommentTarget(workId, chapterIndex)

    suspend fun loadComments(
        remoteId: String,
        target: CommentPostTarget?,
        page: Int = 1,
        refresh: Boolean = false,
    ): CommentThread = commentsRepository.loadComments(remoteId, target, page, refresh)

    suspend fun loadCommentComposer(remoteId: String, target: CommentPostTarget): CommentComposer? =
        commentsRepository.loadCommentComposer(remoteId, target)

    suspend fun postComment(
        remoteId: String,
        target: CommentPostTarget,
        text: String,
        pseudId: String?,
        parentId: String? = null,
        guestName: String? = null,
        guestEmail: String? = null,
    ): CommentPostResult = commentsRepository.postComment(
        remoteId = remoteId,
        target = target,
        text = text,
        pseudId = pseudId,
        parentId = parentId,
        guestName = guestName,
        guestEmail = guestEmail,
    )

}
