package org.ao3reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import org.ao3reader.core.data.db.DownloadBlockReason
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.db.ReaderDatabase
import org.ao3reader.core.data.dictionary.DictionaryRepository
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.image.ImageStore
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.repository.CacheRepository
import org.ao3reader.core.data.repository.DownloadCoordinator
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.NoteCenterRepository
import org.ao3reader.core.data.repository.OnlineCommentsRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.OnlineSearchRepository
import org.ao3reader.core.data.repository.OnlineSessionController
import org.ao3reader.core.data.repository.OnlineWorkRepository
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.data.repository.RecommendationRepository
import org.ao3reader.core.data.repository.TranslationJobStore
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.repository.WorkActionRepository
import org.ao3reader.core.data.repository.WorkSyncCoordinator
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.translation.TranslationService
import org.ao3reader.platform.PlatformBackgroundManager
import org.ao3reader.platform.PlatformWebFetcher
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.ui.common.CardTranslationController
import org.ao3reader.ui.reader.ChapterSliceIndexCoordinator

class AppContainer(val platformContext: PlatformContext) {
    init {
        SiteEndpoint.attach(platformContext)
    }

    val backgroundManager = PlatformBackgroundManager(platformContext)

    private val cacheStore = CachedWorkStore(platformContext)
    private val database = ReaderDatabase.build(platformContext, cacheStore)
    val readerBookmarks = database.readerBookmarks()
    private val workDao = database.workDao()
    private val completionDao = database.readingCompletionDao()
    private val notesDao = database.notesDao()
    private val translationDao = database.translationDao()
    private val downloadDao = database.downloadDao()
    private val recommendationDao = database.recommendationDao()
    private val statsDao = database.readingStatsDao()
    private val accountDao = database.onlineAccountDao()
    private val workUpdateDao = database.workUpdateDao()
    private val groupDao = database.libraryGroupDao()
    private val ao3WebFetcher = PlatformWebFetcher(platformContext)

    private val imageStore = ImageStore(platformContext)

    val library = LibraryRepository(workDao, completionDao, notesDao, accountDao, groupDao, imageStore, cacheStore)
    val settings = SettingsRepository(platformContext)
    val translation = TranslationRepository(translationDao, TranslationService())
    private val translationJobs = TranslationJobStore(translationDao)

    private val onlineSession = OnlineSessionController(
        platformContext,
        ao3WebFetcher::fetchBlocking,
        ao3WebFetcher::fetchJsonBlocking,
    )

    private val workActions = WorkActionRepository(onlineSession)
    private val onlineSearch = OnlineSearchRepository(onlineSession)
    private val recommendations = RecommendationRepository(onlineSession, workDao, recommendationDao, accountDao)

    private val onlineSync = WorkSyncCoordinator(
        onlineSession,
        workDao,
        completionDao,
        notesDao,
        accountDao,
        library,
        cacheStore,
        workUpdateDao,
    )

    private val onlineWork = OnlineWorkRepository(onlineSession, workDao, accountDao, library, onlineSync)

    private val downloads = DownloadCoordinator(
        onlineSession,
        workDao,
        notesDao,
        translationDao,
        downloadDao,
        library,
        onlineSync,
        cacheStore,
    )

    private val onlineComments = OnlineCommentsRepository(
        onlineSession,
        workDao,
        refreshOutline = { workId -> onlineSync.refreshOutline(workId) },
    )

    val online: OnlineRepository = OnlineRepository(
        session = onlineSession,
        actionRepository = workActions,
        commentsRepository = onlineComments,
        searchRepository = onlineSearch,
        recommendationRepository = recommendations,
        workRepository = onlineWork,
        syncCoordinator = onlineSync,
        downloadCoordinator = downloads,
        accountDao = accountDao,
    )

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val dictionary by lazy {
        DictionaryRepository(platformContext).also { repository -> appScope.launch { repository.prepare() } }
    }

    val chapterSlices = ChapterSliceIndexCoordinator(workDao, database.chapterSliceDao(), appScope)

    val readingStats = ReadingStatsRepository(completionDao, statsDao, appScope)

    @Volatile
    private var appInBackground: Boolean = false

    init {
        appScope.launch {
            runCatching { online.reconcileDownloads() }
        }
        appScope.launch {
            runCatching { library.pruneOrphanChapterImages() }
        }
        appScope.launch {
            val notifiedDownloadSeq = mutableMapOf<Long, Long>()
            online.downloads.collect { map ->
                map.values.forEach { item ->
                    val prev = notifiedDownloadSeq[item.workId] ?: 0L
                    if (item.messageSeq <= prev) return@forEach
                    notifiedDownloadSeq[item.workId] = item.messageSeq
                    if (!appInBackground || item.removed || item.paused || !item.finished) return@forEach
                    val msg = item.message?.takeIf { it.isNotBlank() }
                    if (item.failed) {
                        backgroundManager.notifyFailed("作品下载失败", msg ?: "部分章节下载失败，返回应用可重试。")
                    } else {
                        backgroundManager.notifyCompleted("作品下载完成", msg ?: "已保存到本地书库，可随时离线阅读。")
                    }
                }
            }
        }
        appScope.launch {
            val notifiedBlockedIds = mutableSetOf<Long>()
            online.downloadTasks.collect { tasks ->
                val blocked = tasks.filter { it.state == DownloadTaskState.BLOCKED }
                val activeBlockedIds = blocked.map { it.workId }.toSet()
                notifiedBlockedIds.retainAll(activeBlockedIds)
                blocked.forEach { task ->
                    if (!notifiedBlockedIds.add(task.workId)) return@forEach
                    if (!appInBackground) return@forEach
                    val detail = when (task.blockReason) {
                        DownloadBlockReason.LOGIN -> "《${task.title}》需要登录 AO3 后继续下载。"
                        DownloadBlockReason.ADULT -> "《${task.title}》需要确认成人内容后继续下载。"
                        else -> "《${task.title}》需要完成访问验证后继续下载。"
                    }
                    backgroundManager.notifyVerificationRequired("下载需要验证", detail)
                }
            }
        }
        appScope.launch {
            var lastChallengeSeq = -1L
            online.challenge.collect { ch ->
                if (ch != null && ch.seq != lastChallengeSeq) {
                    lastChallengeSeq = ch.seq
                    if (appInBackground) {
                        backgroundManager.notifyVerificationRequired(
                            title = "AO3 需要安全验证",
                            body = "请返回应用完成浏览器验证以继续下载。",
                        )
                    }
                }
            }
        }
    }

    val translationCache = TranslationCacheManager(
        context = platformContext,
        library = library,
        settings = settings,
        translation = translation,
        online = online,
        jobStore = translationJobs,
        backgroundManager = backgroundManager,
    )

    val notes = NoteCenterRepository(workDao, notesDao, library)
    val cache = CacheRepository(workDao, translationDao, downloadDao, cacheStore, imageStore, settings)

    private val cardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val cardTranslations = CardTranslationController(translation, settings, cardScope)

    val syncRevision = MutableStateFlow(0)
    val recommendRevision = MutableStateFlow(0)
    val verification = VerificationCoordinator()

    private val siteSwitchMutex = Mutex()

    /** Standard iOS background grace: ~30s window, then cleanly checkpoint/pause active tasks & notify. */
    fun onEnterBackground() {
        appInBackground = true
        val hasDownloads = online.downloads.value.values.any { !it.finished && !it.paused && !it.removed }
        val hasTranslations = translationCache.tasks.value.values.any { it.status.isActive }
        if (!hasDownloads && !hasTranslations) return
        backgroundManager.scheduleBackgroundSyncIfNeeded()
        backgroundManager.beginBackgroundGrace {
            online.pauseAllDownloads()
            appScope.launch {
                runCatching { translationCache.pauseAll("应用进入后台，已保存进度并暂停") }
            }
            backgroundManager.notifyPaused(
                title = "下载 / 翻译已暂停",
                body = "已保存当前进度，返回应用可一键继续。",
            )
        }
    }

    fun onEnterForeground() {
        appInBackground = false
        backgroundManager.endBackgroundGrace()
    }

    suspend fun switchSite(targetOrigin: String) {
        val normalized = SiteEndpoint.normalizeOrigin(targetOrigin)
            ?: throw IllegalArgumentException("无效的站点地址：$targetOrigin")
        siteSwitchMutex.withLock {
            if (SiteEndpoint.origin == normalized) return
            online.pauseAllDownloads()
            online.cancelBatchCache()
            runCatching { translationCache.pauseAll("已切换站点，任务已暂停") }
            SiteEndpoint.commitOrigin(normalized, platformContext)
            online.resetSessionForSiteSwitch()
            accountDao.clearAllAccountSnapshotsAcrossAccounts()
            online.invalidateRecommendationCache()
            syncRevision.value += 1
            recommendRevision.value += 1
        }
    }
}
