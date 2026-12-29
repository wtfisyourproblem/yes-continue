package org.ao3reader

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ao3reader.core.data.db.ReaderDatabase
import org.ao3reader.core.data.dictionary.DictionaryRepository
import org.ao3reader.core.data.epub.CachedWorkStore
import org.ao3reader.core.data.image.ImageStore
import org.ao3reader.core.data.repository.CacheRepository
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.NoteCenterRepository
import org.ao3reader.core.data.repository.OnlineCommentsRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.OnlineSearchRepository
import org.ao3reader.core.data.repository.DownloadCoordinator
import org.ao3reader.core.data.repository.OnlineWorkRepository
import org.ao3reader.core.data.repository.RecommendationRepository
import org.ao3reader.core.data.repository.WorkSyncCoordinator
import org.ao3reader.core.data.repository.OnlineSessionController
import org.ao3reader.core.data.repository.WorkActionRepository
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.data.repository.TranslationJobStore
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.translation.TranslationService
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.ui.common.CardTranslationController
import org.ao3reader.ui.reader.ChapterSliceIndexCoordinator

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    init {
        // 创建会话和仓库前先恢复站点，确保首次请求使用已保存的地址。
        SiteEndpoint.attach(appContext)
    }

    private val cacheStore = CachedWorkStore(appContext)
    private val database = ReaderDatabase.build(appContext, cacheStore)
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
    private val ao3WebFetcher = Ao3WebFetcher(appContext)

    private val imageStore = ImageStore(appContext)

    val library = LibraryRepository(workDao, completionDao, notesDao, accountDao, groupDao, imageStore, cacheStore)
    val settings = SettingsRepository(appContext)
    val translation = TranslationRepository(translationDao, TranslationService())
    private val translationJobs = TranslationJobStore(translationDao)

    private val onlineSession = OnlineSessionController(
        appContext,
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

    /** 应用级作用域：下载删除、启动对账等必须在页面之外完成。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val dictionary by lazy {
        DictionaryRepository(appContext).also { repository -> appScope.launch { repository.prepare() } }
    }

    val chapterSlices = ChapterSliceIndexCoordinator(workDao, database.chapterSliceDao(), appScope)

    val readingStats = ReadingStatsRepository(completionDao, statsDao, appScope)

    init {
        appScope.launch {
            runCatching { online.reconcileDownloads() }
        }
        appScope.launch {
            runCatching { library.pruneOrphanChapterImages() }
        }
    }

    val translationCache = TranslationCacheManager(
        context = appContext,
        library = library,
        settings = settings,
        translation = translation,
        online = online,
        jobStore = translationJobs,
    )

    val notes = NoteCenterRepository(workDao, notesDao, library)

    val cache = CacheRepository(workDao, translationDao, downloadDao, cacheStore, imageStore, settings)

    private val cardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val cardTranslations = CardTranslationController(translation, settings, cardScope)

    val syncRevision = MutableStateFlow(0)

    val recommendRevision = MutableStateFlow(0)

    val verification = VerificationCoordinator()

    private val siteSwitchMutex = Mutex()

    suspend fun switchSite(targetOrigin: String) {
        val normalized = SiteEndpoint.normalizeOrigin(targetOrigin)
            ?: throw IllegalArgumentException("无效的站点地址：$targetOrigin")
        siteSwitchMutex.withLock {
            if (SiteEndpoint.origin == normalized) return
            online.pauseAllDownloads()
            online.cancelBatchCache()
            runCatching { translationCache.pauseAll("已切换站点，任务已暂停") }
            SiteEndpoint.commitOrigin(normalized, appContext)
            online.resetSessionForSiteSwitch()
            accountDao.clearAllAccountSnapshotsAcrossAccounts()
            online.invalidateRecommendationCache()
            syncRevision.value += 1
            recommendRevision.value += 1
        }
    }
}
