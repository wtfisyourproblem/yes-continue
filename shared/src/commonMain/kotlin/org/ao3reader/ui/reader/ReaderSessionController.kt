package org.ao3reader.ui.reader

import kotlin.concurrent.Volatile
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3ChapterRemovedException
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.data.online.Ao3TimeoutException
import org.ao3reader.core.data.online.Ao3WorkRestricted
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.model.BookCharsIndex
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.model.Chapter
import org.ao3reader.ui.common.UiNotice

internal class ReaderSessionController(
    private val workId: Long,
    private val library: LibraryRepository,
    private val online: OnlineRepository,
    private val store: ReaderUiStore,
    private val coroutineScope: CoroutineScope,
    private val notice: (UiNotice) -> Unit,
    private val initialChapter: Int,
    private val initialParagraph: Int,
    private val initialOffset: Int,
    /** 为目标章建立新的译文会话；[preserveDisplayed] 表示同章沿用当前版面。 */
    private val beginTranslation: (chapter: Int, preserveDisplayed: Boolean) -> Unit,
    private val prepareTranslation: () -> Unit,
    private val isTranslationEnabled: () -> Boolean,
    /** 唤醒翻译线程；[newIntent] 让正在跑的批次作废。 */
    private val signalTranslation: (newIntent: Boolean) -> Unit,
    private val onChapterChangedForComments: (previousChapter: Int) -> Unit,
    private val onSignedInForComments: () -> Unit,
    /** 目录合并时读的位置记忆：编号平移后把读者放回同一句。 */
    private val lastPosition: () -> ReaderSavedPosition,
    private val sliceIndex: ChapterSliceIndexCoordinator? = null,
    private val initialAnchor: ReaderJumpAnchor? = null,
) {
    private var pendingAdultPersist = false

    private var chapterJob: Job? = null
    private var prefetchJob: Job? = null

    private val chapterFetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 同一章只允许有一个在飞的抓取（单飞）。见 [fetchChapter]。 */
    private val chapterFetchLock = PlatformLock()
    private val chapterFetches = HashMap<Int, Deferred<Result<Chapter?>>>()

    /** 导航请求 ID 序列。每次显式导航都必须递增，即使目标仍是同一章的章首。 */
    private var navigationSequence = 0L
    @Volatile
    private var chapterLoadSequence = 0L

    private fun navigationRequest(
        chapterIndex: Int,
        destination: ReaderDestination,
    ): ReaderNavigationRequest = ReaderNavigationRequest(
        id = ++navigationSequence,
        chapterIndex = chapterIndex,
        destination = destination,
    )

    /** 取一章正文，同一章单飞。 */
    private fun fetchChapter(index: Int): Deferred<Result<Chapter?>> = chapterFetchLock.withSync {
        val running = chapterFetches[index]
        if (running != null && running.isActive) return running
        val reader = readingVersion
        chapterFetchScope.async {
            try {
                runCatching {
                    if (reader == null) return@runCatching online.ensureChapter(workId, index, refresh = true)
                    val local = library.chapterForSession(reader, index)
                    if (local?.body?.isNotBlank() == true) return@runCatching local
                    check(library.contentVersion(workId) == reader.version) { "旧版未保存本章，请切换新版。" }
                    online.ensureChapter(workId, index, refresh = true)
                    library.chapterForSession(reader, index)?.takeIf { it.body.isNotBlank() }
                        ?: error("当前版本没有本章正文，请查看更新。")
                }
            } finally {
                chapterFetchLock.withSync { if (readingVersion === reader) chapterFetches.remove(index) }
            }
        }.also { chapterFetches[index] = it }
    }

    @Volatile
    private var opened = false

    @Volatile
    private var sessionVersion = 0L
    @Volatile
    private var readingVersion: org.ao3reader.core.data.repository.LibraryRepository.ReadingVersion? = null

    @Volatile
    private var newVersionNoticeShown = false

    internal suspend fun notesForSession(
        rows: List<org.ao3reader.core.model.ReaderNote>,
        version: Long?,
    ): List<org.ao3reader.core.model.ReaderNote> {
        val reader = readingVersion ?: return rows
        if (version != reader.version) return emptyList()
        return library.notesForSession(reader, rows)
    }

    internal suspend fun load() {
        val work = library.work(workId) ?: run {
            store.update { it.copy(loading = false, error = "作品不存在。", openRetryable = false) }
            return
        }

        newVersionNoticeShown = false
        // 在线作品按章懒加载：开书只读索引，避免把已下载的整本正文读进内存（2GB 墨水屏约束）。
        val chapters = if (work.sourceType.name == "ONLINE") {
            val reader = library.openReadingVersion(workId)
            readingVersion = reader
            sessionVersion = reader.version
            reader.chapters
        } else {
            library.chapterList(workId)
        }
        val progress = library.progress(workId)
        val updateAvailable = if (work.sourceType.name == "ONLINE") {
            runCatching { online.isUpdateAvailable(workId) }.getOrDefault(false)
        } else {
            false
        }
        val charCounts = runCatching { library.chapterCharCounts(workId) }.getOrDefault(emptyList())
        val bookChars = BookCharsIndex.of(charCounts, chapters.size)
        val detachedTitles = runCatching { library.detachedChapterTitles(workId) }
            .getOrDefault(emptyMap())
        val explicitChapter = initialChapter >= 0
        val explicitParagraph = if (explicitChapter) initialParagraph.coerceAtLeast(0) else 0
        val explicitOffset = if (explicitChapter) initialOffset.coerceAtLeast(0) else 0
        val destination = when {
            explicitChapter && initialParagraph >= 0 -> ReaderDestination.SourcePosition(
                paragraph = explicitParagraph,
                offset = explicitOffset,
                leadLines = JUMP_LEAD_LINES,
                anchor = initialAnchor ?: ReaderJumpAnchor(),
            )
            !explicitChapter && progress != null && (progress.second > 0 || progress.third > 0) ->
                ReaderDestination.SourcePosition(progress.second, progress.third)
            else -> ReaderDestination.ChapterStart
        }
        val target = when {
            explicitChapter -> initialChapter.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
            progress != null -> progress.first.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
            else -> 0
        }
        val request = navigationRequest(target, destination)
        store.update {
            it.copy(
                work = work,
                readingVersion = readingVersion?.version,
                chapters = chapters,
                bookChars = bookChars,
                detachedTitles = detachedTitles,
                currentChapter = target,
                chapterError = null,
                chapterErrorTitle = null,
                startParagraph = if (explicitChapter) explicitParagraph else progress?.second ?: 0,
                startOffset = if (explicitChapter) explicitOffset else progress?.third ?: 0,
                destination = destination,
                pendingNavigation = request,
                updateAvailable = updateAvailable,
                loading = false,
                error = null,
            )
        }
        if (updateAvailable) {
            notice(
                UiNotice(
                    text = "本文在 AO3 有更新，当前显示本地旧版。",
                    actionLabel = "重新下载",
                    needsNotificationPermission = true,
                    onAction = { redownloadUpdate() },
                ),
            )
        }
        if (work.sourceType.name == "ONLINE") {
            store.update { it.copy(chapters = retainBodies(it.chapters, setOf(target))) }
            loadChapterIfNeeded(target)
        }
        signalTranslation(false)
        opened = true
        runCatching { applyOutlineSnapshot(library.chapterListLite(workId)) }
    }

    private fun retainBodies(chapters: List<Chapter>, keep: Set<Int>): List<Chapter> =
        chapters.mapIndexed { index, chapter ->
            if (index in keep || chapter.body.isEmpty()) chapter else chapter.copy(body = "")
        }

    internal suspend fun applyOutlineSnapshot(incoming: List<Chapter>) {
        val state = store.current
        if (!opened || state.chapters.isEmpty()) return
        val latestVersion = if (readingVersion != null) {
            runCatching { library.contentVersion(workId) }.getOrDefault(sessionVersion)
        } else sessionVersion
        if (latestVersion != 0L && latestVersion != sessionVersion) {
            if (!newVersionNoticeShown) {
                newVersionNoticeShown = true
                notice(
                    UiNotice(
                        text = "新版已准备好，当前仍显示本次打开的旧版。",
                        actionLabel = "切换到新版",
                        onAction = { switchToNewVersion() },
                    ),
                )
            }
            return
        }
        val merge = mergeOutline(
            current = state.chapters,
            incoming = incoming,
            currentChapter = state.currentChapter,
        ) ?: return

        val charCounts = runCatching { library.chapterCharCounts(workId) }.getOrDefault(emptyList())
        val bookChars = BookCharsIndex.of(charCounts, merge.chapters.size)
        val detachedTitles = runCatching { library.detachedChapterTitles(workId) }
            .getOrDefault(state.detachedTitles)

        val previousIndex = state.currentChapter
        val shifted = merge.currentChapter != previousIndex
        val lastSaved = lastPosition()
        val anchorTrusted = shifted && lastSaved.chapter == previousIndex

        var readerMovedOn = false
        store.update { current ->
            if (current.currentChapter != previousIndex) {
                readerMovedOn = true
                current.copy(
                    chapters = merge.chapters,
                    bookChars = bookChars,
                    detachedTitles = detachedTitles,
                )
            } else {
                current.copy(
                    chapters = merge.chapters,
                    bookChars = bookChars,
                    detachedTitles = detachedTitles,
                    currentChapter = merge.currentChapter,
                    startParagraph = if (anchorTrusted) lastSaved.paragraph else current.startParagraph,
                    startOffset = if (anchorTrusted) lastSaved.offset else current.startOffset,
                    pendingNavigation = if (shifted) null else current.pendingNavigation,
                    destination = if (shifted) ReaderDestination.ChapterStart else current.destination,
                )
            }
        }
        if (readerMovedOn) return

        when {
            merge.currentRemoved -> {
                notice(UiNotice("这一章已被作者删除，已为你翻到相邻一章。"))
                loadChapterIfNeeded(merge.currentChapter)
            }
            shifted -> {
                // 同一章换了编号：占位页的请求仍指向旧编号，需要按新编号重新取正文。
                if (store.current.chapters[merge.currentChapter].body.isBlank()) {
                    loadChapterIfNeeded(merge.currentChapter)
                }
                loadImages(merge.currentChapter)
                if (isTranslationEnabled()) prepareTranslation()
            }
        }
    }

    fun switchToNewVersion() {
        coroutineScope.launch {
            val work = library.work(workId) ?: return@launch
            val reader = if (work.sourceType.name == "ONLINE") library.openReadingVersion(workId) else null
            val incoming = reader?.chapters ?: library.chapterList(workId)
            if (incoming.isEmpty()) return@launch
            val current = store.current
            val progress = runCatching { library.progress(workId) }.getOrNull()
            val oldChapter = current.chapters.getOrNull(current.currentChapter)
            val oldIdentity = oldChapter?.remoteChapterId
            val identityIndex = oldIdentity?.let { id ->
                incoming.indexOfFirst { it.remoteChapterId == id }.takeIf { it >= 0 }
            }
            val target = (identityIndex
                ?: progress?.first?.takeIf { it in incoming.indices }
                ?: current.currentChapter.coerceIn(0, incoming.lastIndex))
            val charCounts = runCatching { library.chapterCharCounts(workId) }.getOrDefault(emptyList())
            val detachedTitles = runCatching { library.detachedChapterTitles(workId) }
                .getOrDefault(current.detachedTitles)
            if (reader != null && reader.version != library.contentVersion(workId)) return@launch
            chapterJob?.cancel()
            prefetchJob?.cancel()
            chapterFetchLock.withSync {
                readingVersion = reader
                chapterFetches.clear()
            }
            sessionVersion = reader?.version ?: 0L
            newVersionNoticeShown = false
            val destination = if (progress != null && progress.first == target && (progress.second > 0 || progress.third > 0))
                ReaderDestination.SourcePosition(progress.second, progress.third) else ReaderDestination.ChapterStart
            store.update {
                it.copy(
                    work = work,
                    readingVersion = reader?.version,
                    finishNotice = null,
                    notes = if (reader != null) emptyList() else it.notes,
                    images = emptyMap(),
                    chapters = if (reader != null) retainBodies(incoming, setOf(target)) else incoming,
                    chapterLoading = incoming[target].body.isBlank(),
                    bookChars = BookCharsIndex.of(charCounts, incoming.size),
                    detachedTitles = detachedTitles,
                    currentChapter = target,
                    destination = destination,
                    pendingNavigation = navigationRequest(target, destination),
                    updateAvailable = false,
                    chapterError = null,
                    chapterErrorTitle = null,
                )
            }
            loadChapterIfNeeded(target)
            signalTranslation(true)
        }
    }

    fun confirmChapterChallenge() {
        online.confirmChallengeManually()
        store.update { it.copy(challengeRequired = false) }
        retryChapter()
    }

    fun dismissChapterChallenge() {
        online.clearChallenge()
        store.update { it.copy(challengeRequired = false) }
    }

    /** 读当前章的图片，并把「第 n 个占位段落 → 第 n 张图」的映射塞进 state。 */
    fun loadImages(chapterIndex: Int) {
        coroutineScope.launch {
            applyImages(chapterIndex)
            if (readingVersion != null && library.contentVersion(workId) != sessionVersion) return@launch
            val work = store.current.work
            val changed = runCatching {
                library.downloadChapterImages(workId, chapterIndex, work?.sourceUrl)
            }.getOrDefault(false)
            if (changed) applyImages(chapterIndex)
        }
    }

    /** 读一次图片表，按视觉流顺序（摘要 → 注释 → 正文 → 章末注 → 后记）把「第 n 个占位段 → 第 n 张图」写进 state。 */
    private suspend fun applyImages(chapterIndex: Int) {
        val chapter = store.current.chapters.getOrNull(chapterIndex) ?: return
        val reader = readingVersion
        val rows = runCatching {
            if (reader == null) library.chapterImages(workId, chapterIndex)
            else library.imagesForSession(reader, chapterIndex)
        }.getOrDefault(emptyList())
        if (reader !== readingVersion) return
        val byOrd = rows.sortedBy { it.ord }
        val map = LinkedHashMap<Int, ChapterImage>()
        var ord = 0
        fun scanSection(paragraphs: List<String>, key: (Int) -> Int) {
            paragraphs.forEachIndexed { index, paragraph ->
                if (!paragraph.isImageParagraph()) return@forEachIndexed
                byOrd.getOrNull(ord)?.let { row ->
                    map[key(index)] = ChapterImage(row.localPath, row.width, row.height)
                }
                ord++
            }
        }
        scanSection(chapter.summaryParagraphs) { sectionImageKey("summary", it) }
        scanSection(chapter.notesParagraphs) { sectionImageKey("note", it) }
        chapter.paragraphs.forEachIndexed { index, paragraph ->
            if (paragraph.isImageParagraph()) {
                byOrd.getOrNull(ord)?.let { row ->
                    map[index] = ChapterImage(row.localPath, row.width, row.height)
                }
                ord++
            }
        }
        scanSection(chapter.endNotesParagraphs) { sectionImageKey("endnote", it) }
        scanSection(chapter.afterwordParagraphs) { sectionImageKey("afterword", it) }
        store.update { current ->
            if (current.currentChapter == chapterIndex && current.images != map) {
                current.copy(images = map, imageVersion = current.imageVersion + 1)
            } else {
                current
            }
        }
    }

    internal fun applyChapter(index: Int, chapter: Chapter, loadSequence: Long? = null) {
        if (loadSequence != null && loadSequence != chapterLoadSequence) return
        var applied = false
        store.update { current ->
            if (index !in current.chapters.indices) return@update current
            if (current.currentChapter != index ||
                (loadSequence != null && loadSequence != chapterLoadSequence)
            ) return@update current
            val chapters = current.chapters.toMutableList()
            if (current.chapters[index].remoteChapterId != chapter.remoteChapterId) return@update current
            // 缓存章与网络章内容一致时保留原 Chapter/List 引用，避免触发整章冷启动重排。
            val contentUnchanged = current.chapters[index] == chapter
            if (!contentUnchanged) {
                chapters[index] = chapter
            }
            applied = true
            // 正文和落点同一次发布，避免中间帧先把章首写入进度。
            val request = current.pendingNavigation?.takeIf { it.chapterIndex == index }
            val seek = request?.pendingCharacter?.takeIf { chapter.body.isNotBlank() }?.let {
                resolveChapterCharacter(chapter.paragraphs, it)
            }
            current.copy(
                startParagraph = seek?.paragraph ?: current.startParagraph,
                startOffset = seek?.offset ?: current.startOffset,
                destination = seek ?: current.destination,
                pendingNavigation = if (seek != null) request.copy(destination = seek, pendingCharacter = null)
                    else current.pendingNavigation,
                chapters = if (contentUnchanged) current.chapters else retainBodies(chapters, setOf(index, index + 1)),
                chapterLoading = false,
                chapterError = null,
                chapterErrorTitle = null,
                chapterErrorRetryable = true,
                loginRequired = false,
                challengeRequired = false,
            )
        }
        if (!applied) return
        if (pendingAdultPersist) {
            pendingAdultPersist = false
            online.rememberAdultConsent()
        }
        prefetchNext(index)
        signalTranslation(true)
    }

    private fun loadChapterIfNeeded(index: Int) {
        val state = store.current
        val work = state.work ?: return
        if (work.sourceType.name != "ONLINE") return
        if (index !in state.chapters.indices) return
        if (index != state.currentChapter) return
        val loadSequence = ++chapterLoadSequence
        chapterJob?.cancel()
        val hasBody = state.chapters[index].body.isNotBlank()
        store.update {
            it.copy(
                chapterLoading = !hasBody,
                chapterError = null,
                chapterErrorTitle = null,
                chapterErrorRetryable = true,
                loginRequired = false,
                challengeRequired = false,
            )
        }
        chapterJob = coroutineScope.launch {
            val reader = readingVersion
            val cached = runCatching {
                if (reader == null) library.chapterAt(workId, index) else library.chapterForSession(reader, index)
            }.getOrNull()
            if (reader !== readingVersion || loadSequence != chapterLoadSequence) return@launch
            val hasFallback = hasBody || (cached != null && cached.body.isNotBlank())
            if (cached != null && cached.body.isNotBlank()) applyChapter(index, cached, loadSequence)
            if (!isChapterTarget(index, loadSequence)) return@launch

            val attempt = fetchChapter(index)
            val result = withTimeoutOrNull(CHAPTER_WAIT_BUDGET_MS) { attempt.await() }
            if (result == null) {
                onChapterWaitTimeout(index, loadSequence)
                return@launch
            }
            val failure = result.exceptionOrNull()
            if (failure is CancellationException) return@launch
            val loaded = result.getOrNull()
            if (loaded == null || failure != null) {
                onChapterFailure(index, loadSequence, hasFallback, failure)
                return@launch
            }
            applyChapter(index, loaded, loadSequence)
        }
    }

    private fun isChapterTarget(index: Int, loadSequence: Long): Boolean =
        loadSequence == chapterLoadSequence && store.current.currentChapter == index

    private fun onChapterWaitTimeout(index: Int, loadSequence: Long) {
        if (!isChapterTarget(index, loadSequence)) return
        val state = store.current
        val readable = state.chapters.getOrNull(index)?.body?.isNotBlank() == true
        store.update { it.copy(chapterLoading = false) }
        if (readable) return
        store.update {
            it.copy(
                chapterErrorTitle = "第 ${index + 1} 章载入超时",
                chapterError = "等了 20 秒仍没有收到正文，网络似乎不稳定。",
                chapterErrorRetryable = true,
            )
        }
    }

    private fun onChapterFailure(index: Int, loadSequence: Long, hasFallback: Boolean, failure: Throwable?) {
        if (!isChapterTarget(index, loadSequence)) return
        if (failure is Ao3ChapterRemovedException) {
            store.update {
                it.copy(
                    chapterLoading = false,
                    chapterError = if (hasFallback) null else "目录里已经没有这一章。",
                    chapterErrorTitle = if (hasFallback) null else "这一章已被作者删除",
                    chapterErrorRetryable = false,
                    loginRequired = false,
                    challengeRequired = false,
                )
            }
            if (hasFallback) {
                notice(UiNotice(text = "该章已被作者删除，返回目录可选择其他章节。"))
            }
            return
        }
        if (hasFallback) {
            store.update { it.copy(chapterLoading = false) }
            notice(
                UiNotice(
                    text = "无法连接 AO3 服务器，已显示上次在线缓存的正文。",
                    actionLabel = "重试",
                    onAction = { retryChapter() },
                ),
            )
            return
        }
        val gate = failure as? Ao3AdultConsentRequired
        val wall = failure is Ao3WorkRestricted || failure is Ao3AuthenticationRequired
        store.update {
            it.copy(
                chapterLoading = false,
                adultConsentUrl = gate?.workUrl,
                loginRequired = wall,
                challengeRequired = failure is Ao3ChallengeRequiredException,
                chapterErrorTitle = chapterFailureTitle(index, failure),
                chapterError = when {
                    gate != null -> gate.message
                    failure is Ao3WorkRestricted ->
                        "这篇作品需要登录 AO3 后才能查看。登录后会自动重新加载本章。"
                    failure is Ao3AuthenticationRequired -> failure.message
                    else -> failure?.message ?: "本章尚未下载，请联网后重试。"
                },
            )
        }
    }

    private fun chapterFailureTitle(index: Int, failure: Throwable?): String = when {
        failure is Ao3ChapterRemovedException -> "这一章已被作者删除"
        failure is Ao3WorkRestricted || failure is Ao3AuthenticationRequired -> "这篇作品需要登录"
        failure is Ao3ChallengeRequiredException -> "需要完成一次验证"
        failure is Ao3AdultConsentRequired -> "这篇作品需要确认成人内容"
        failure is Ao3RateLimitedException -> "AO3 正在限流"
        failure is Ao3TimeoutException -> "第 ${index + 1} 章载入超时"
        failure == null -> "第 ${index + 1} 章未下载"
        else -> "第 ${index + 1} 章没能载入"
    }

    private fun prefetchNext(index: Int) {
        val state = store.current
        if (state.work?.sourceType?.name != "ONLINE") return
        val next = index + 1
        val nextChapter = state.chapters.getOrNull(next) ?: return
        if (nextChapter.body.isNotBlank()) return
        prefetchJob?.cancel()
        prefetchJob = coroutineScope.launch {
            val reader = readingVersion
            val loaded = fetchChapter(next).await().getOrNull() ?: return@launch
            if (reader !== readingVersion || loaded.remoteChapterId != nextChapter.remoteChapterId || store.current.currentChapter != index) return@launch
            store.update { current ->
                val chapters = current.chapters.toMutableList()
                if (next in chapters.indices && chapters[next].body.isBlank()) {
                    chapters[next] = loaded
                    current.copy(
                        chapters = retainBodies(chapters, setOf(current.currentChapter, next)),
                    )
                } else {
                    current
                }
            }
            signalTranslation(false)
        }
    }

    fun confirmAdultConsent() {
        pendingAdultPersist = true
        online.grantAdultConsent()
        store.update { it.copy(adultConsentUrl = null) }
        retryChapter()
    }

    fun dismissAdultConsent() {
        store.update { it.copy(adultConsentUrl = null) }
    }

    fun retryChapter() {
        loadChapterIfNeeded(store.current.currentChapter)
    }

    fun redownloadUpdate() {
        val state = store.current
        if (state.updateBusy) return
        if (state.work?.sourceType?.name != "ONLINE") return
        store.update { it.copy(updateBusy = true) }
        online.startDownload(workId, update = true)
    }

    fun onLoggedIn(username: String, session: String) {
        online.saveSession(username, session)
        store.update { it.copy(loginRequired = false) }
        retryChapter()
        onSignedInForComments()
    }

    fun setChapter(
        index: Int,
        destination: ReaderDestination = ReaderDestination.ChapterStart,
        pendingCharacter: Int? = null,
    ) {
        val chapters = store.current.chapters
        if (chapters.isEmpty()) return
        val safe = index.coerceIn(0, chapters.lastIndex)
        val previousChapter = store.current.currentChapter
        val sameChapter = safe == previousChapter
        val hasBody = chapters[safe].body.isNotBlank()
        val source = destination as? ReaderDestination.SourcePosition
        val landingParagraph = source?.paragraph ?: 0
        val landingOffset = source?.offset ?: 0
        // 每次显式导航都生成新请求：即使目标仍是同一章的章首，ID 也必须变。
        val request = navigationRequest(safe, destination).copy(pendingCharacter = pendingCharacter)
        beginTranslation(safe, sameChapter)
        prefetchJob?.cancel()
        store.update {
            it.copy(
                currentChapter = safe,
                startParagraph = landingParagraph,
                startOffset = landingOffset,
                destination = destination,
                pendingNavigation = request,
                chapterLoading = !hasBody,
                chapterError = null,
                chapterErrorTitle = null,
                chapterErrorRetryable = true,
                loginRequired = false,
                challengeRequired = false,
                jumpToken = if (sameChapter &&
                    destination != ReaderDestination.ChapterEnd
                ) {
                    it.jumpToken + 1
                } else {
                    it.jumpToken
                },
            )
        }
        if (safe != previousChapter) onChapterChangedForComments(previousChapter)
        loadChapterIfNeeded(safe)
        sliceIndex?.let { index -> coroutineScope.launch { index.ensureChapter(workId, safe) } }
        signalTranslation(false)
    }

    private var prefixChapter = -1
    private var prefixFingerprint = -1
    private var prefix = IntArray(0)

    suspend fun searchCachedText(query: String): ReaderMatches {
        val snapshot = store.current.chapters
        val reader = readingVersion
        val cached = reader?.let { library.cachedTextLoader(it) }
        return searchReaderText(query, snapshot.size) { index ->
            val chapter = snapshot[index]
            when {
                chapter.body.isNotBlank() -> chapter
                cached != null -> cached(index)?.let { chapter.copy(body = it) }
                else -> null
            }
        }
    }

    fun openAt(
        chapterIndex: Int,
        paragraphIndex: Int?,
        startOffset: Int?,
        commit: Boolean = true,
        anchor: ReaderJumpAnchor? = null,
    ) {
        val chapters = store.current.chapters
        if (chapters.isEmpty()) return
        val safe = chapterIndex.coerceIn(0, chapters.lastIndex)
        if (paragraphIndex == null) {
            if (commit) setChapter(safe)
            return
        }
        val paragraph = paragraphIndex.coerceAtLeast(0)
        val offset = (startOffset ?: 0).coerceAtLeast(0)
        val jump = ReaderDestination.SourcePosition(
            paragraph,
            offset,
            leadLines = JUMP_LEAD_LINES,
            anchor = anchor ?: ReaderJumpAnchor(),
        )
        val request = if (commit) navigationRequest(safe, jump) else null
        if (safe == store.current.currentChapter) {
            store.update {
                it.copy(
                    startParagraph = paragraph,
                    startOffset = offset,
                    destination = jump,
                    pendingNavigation = request ?: it.pendingNavigation,
                    jumpToken = it.jumpToken + 1,
                )
            }
            if (commit) loadChapterIfNeeded(safe)
            return
        }
        if (commit) {
            beginTranslation(safe, false)
            prefetchJob?.cancel()
        }
        store.update {
            it.copy(
                currentChapter = safe,
                startParagraph = paragraph,
                startOffset = offset,
                destination = jump,
                pendingNavigation = request ?: it.pendingNavigation,
                chapterLoading = it.chapters[safe].body.isBlank(),
                chapterError = null,
                chapterErrorTitle = null,
                chapterErrorRetryable = true,
                loginRequired = false,
                challengeRequired = false,
                jumpToken = it.jumpToken + 1,
            )
        }
        if (commit) {
            loadChapterIfNeeded(safe)
        }
    }

    private companion object {
        const val CHAPTER_WAIT_BUDGET_MS = 20_000L
    }
}
