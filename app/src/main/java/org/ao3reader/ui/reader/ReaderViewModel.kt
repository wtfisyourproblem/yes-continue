package org.ao3reader.ui.reader

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.repository.DownloadFailureAction
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.NoteCenterRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.model.Ao3Comment
import org.ao3reader.ui.common.UiNotice
import org.ao3reader.core.model.NoteExport
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.data.dictionary.DictionaryRepository
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.model.effectiveReaderDisplayMode

class ReaderViewModel(
    private val workId: Long,
    private val library: LibraryRepository,
    private val online: OnlineRepository,
    private val settings: SettingsRepository,
    private val translation: TranslationRepository,
    private val initialChapter: Int,
    private val initialParagraph: Int = -1,
    private val initialOffset: Int = -1,
    private val notes: NoteCenterRepository,
    private val notice: (UiNotice) -> Unit,
    private val readingStats: ReadingStatsRepository,
    private val sliceIndex: ChapterSliceIndexCoordinator? = null,
    private val initialAnchor: ReaderJumpAnchor? = null,
    dictionary: DictionaryRepository? = null,
) : ViewModel() {
    private val store = ReaderUiStore(ReaderUiState(currentChapter = initialChapter.coerceAtLeast(0)))

    private val dictionaryController = dictionary?.let { ReaderDictionaryController(it, viewModelScope) }
    val dictionaryState: StateFlow<DictionaryState> =
        dictionaryController?.state ?: MutableStateFlow(DictionaryState.Idle)

    private val selectionTranslationController = ReaderSelectionTranslationController(
        repository = translation,
        scope = viewModelScope,
        config = {
            SelectionTranslationConfig(
                settings = settings.translationSettings.first(),
                aiApiKey = settings.aiApiKey(),
            )
        },
        workId = workId,
        chapterIndex = { _state.currentChapter },
    )
    val selectionTranslationState: StateFlow<SelectionTranslationState> =
        selectionTranslationController.state

    fun lookupSelection(lookup: SelectionLookup) =
        routeSelectionLookup(lookup, dictionaryController, selectionTranslationController)

    fun retryDictionary() = dictionaryController?.retry()

    fun dismissDictionary() = dictionaryController?.dismiss()

    fun retrySelectionTranslation() = selectionTranslationController.retry()

    fun dismissSelectionTranslation() = selectionTranslationController.dismiss()

    private var retainedRequestId = 0L

    val state: StateFlow<ReaderUiState> = store.state

    private val progressController = ReaderProgressController(
        workId = workId,
        library = library,
        online = online,
        readingStats = readingStats,
        store = store,
        coroutineScope = viewModelScope,
    )

    fun saveProgress(chapterIndex: Int, paragraphIndex: Int, offset: Int) =
        progressController.saveProgress(chapterIndex, paragraphIndex, offset)

    fun consumeNavigation(requestId: Long, chapterIndex: Int) =
        progressController.consumeNavigation(requestId, chapterIndex)

    fun onChapterTailVisible(chapterIndex: Int, allowCatchUp: Boolean = true) =
        progressController.onChapterTailVisible(chapterIndex, allowCatchUp)

    fun confirmHistory() = progressController.confirmHistory()

    fun chapterChanges(version: Long) = library.observeChapterChanges(workId, version)

    fun reloadLatestVersion() {
        dismissFinishNotice()
        sessionController.switchToNewVersion()
    }

    fun onReachedBookEnd() = progressController.onReachedBookEnd()

    fun dismissFinishNotice() = progressController.dismissFinishNotice()

    fun setReadingActive(active: Boolean) = progressController.setReadingActive(active)

    fun noteReadingActivity() = progressController.noteReadingActivity()

    fun checkpointReading() = progressController.checkpointReading()

    private val _state: ReaderUiState get() = store.current

    private val commentsController = ReaderCommentsController(
        workId = workId,
        online = online,
        translation = translation,
        settings = settings,
        scope = viewModelScope,
        chapterContext = {
            val current = _state
            ReaderChapterContext(
                index = current.currentChapter,
                chapters = current.chapters,
                work = current.work,
                translationSettings = current.translationSettings,
            )
        },
    )

    val comments: StateFlow<ReaderCommentsState> = commentsController.state

    fun commentsAvailable(): Boolean = commentsController.isAvailable()

    fun openComments() = commentsController.openComments()

    fun closeComments() = commentsController.closeComments()

    fun selectCommentView(view: CommentView) = commentsController.selectCommentView(view)

    fun refreshComments() = commentsController.refreshComments()

    fun loadMoreComments() = commentsController.loadMoreComments()

    fun onCommentDraftChange(text: String) = commentsController.onCommentDraftChange(text)

    fun selectCommentPseud(id: String) = commentsController.selectCommentPseud(id)

    fun replyToComment(comment: Ao3Comment?) = commentsController.replyToComment(comment)

    fun toggleCommentTranslation(id: String) = commentsController.toggleCommentTranslation(id)

    fun dismissCommentMessage() = commentsController.dismissCommentMessage()

    fun dismissCommentNotice() = commentsController.dismissCommentNotice()

    fun confirmCommentsChallenge() = commentsController.confirmCommentsChallenge()

    fun confirmCommentAdultConsent() = commentsController.confirmCommentAdultConsent()

    fun retryCommentPost() = commentsController.retryCommentPost()

    fun submitComment() = commentsController.submitComment()

    private val translationController = ReaderTranslationController(
        workId = workId,
        translation = translation,
        settings = settings,
        coroutineScope = viewModelScope,
        state = { _state },
    )

    val translationPresentation: StateFlow<ReaderTranslationPresentation?> = translationController.presentation
    val translationEnabled: StateFlow<Boolean> = translationController.enabledFlow
    val translationError: StateFlow<String?> = translationController.errorFlow

    val sectionTranslationPending: StateFlow<Boolean> = translationController.sectionPending

    val sectionProgress: StateFlow<ReaderSectionProgress?> = translationController.progress

    fun continueInOriginal() = translationController.continueInOriginal()
    fun retryTranslation() = translationController.retryTranslation()

    fun toggleTranslation(scope: ReaderTranslationScope? = null) = translationController.toggleTranslation(scope)

    fun setTranslationSeekPreview(active: Boolean) = translationController.setTranslationSeekPreview(active)

    fun onTranslationScope(scope: ReaderTranslationScope) = translationController.onTranslationScope(scope)

    fun onTranslationLayoutFinished(token: Long, chapterIndex: Int, success: Boolean) =
        translationController.onTranslationLayoutFinished(token, chapterIndex, success)

    fun readerContentAnchor(chapterIndex: Int, paragraph: Int, offset: Int): ReaderContentAnchor? =
        translationController.readerContentAnchor(chapterIndex, paragraph, offset)

    private val notesController = ReaderNotesController(
        workId = workId,
        library = library,
        notes = notes,
        coroutineScope = viewModelScope,
        state = { _state },
    )

    fun addNote(text: String) = notesController.addNote(text)

    fun saveHighlight(selection: ReaderSelection, note: String? = null) =
        notesController.saveHighlight(selection, note)

    fun saveHighlight(
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        quote: String,
        note: String? = null,
        endParagraphIndex: Int? = null,
    ) = notesController.saveHighlight(
        paragraphIndex, startOffset, endOffset, quote, note, endParagraphIndex,
    )

    fun ensureHighlight(selection: ReaderSelection, onReady: (Long) -> Unit) =
        notesController.ensureHighlight(selection, onReady)

    fun addThought(noteId: Long, text: String) = notesController.addThought(noteId, text)

    fun updateThought(thoughtId: Long, text: String) = notesController.updateThought(thoughtId, text)

    fun deleteThought(thoughtId: Long) = notesController.deleteThought(thoughtId)

    fun updateNoteText(noteId: Long, text: String) = notesController.updateNoteText(noteId, text)

    fun exportSelected(ids: Set<Long>, onReady: (NoteExport?) -> Unit) =
        notesController.exportSelected(ids, onReady)

    fun writeExport(context: Context, uri: Uri, export: NoteExport, onDone: (Boolean) -> Unit) =
        notesController.writeExport(context, uri, export, onDone)

    fun existingHighlightFor(selection: ReaderSelection): Long? =
        notesController.existingHighlightFor(selection)

    fun saveSelection(selection: ReaderSelection, note: String? = null, complete: (Result<Unit>) -> Unit) =
        notesController.saveSelection(selection, note, complete)

    fun deleteSelectionHighlight(id: Long, complete: (Result<Unit>) -> Unit) =
        notesController.deleteSelectionHighlight(id, complete)

    fun deleteNote(noteId: Long) = notesController.deleteNote(noteId)

    fun deleteSelected(lineIds: Set<Long>) = notesController.deleteSelected(lineIds)

    private val _chromeVisible = MutableStateFlow(true)
    val chromeVisible: StateFlow<Boolean> = _chromeVisible

    private val sessionController = ReaderSessionController(
        workId = workId,
        library = library,
        online = online,
        store = store,
        coroutineScope = viewModelScope,
        notice = notice,
        initialChapter = initialChapter,
        initialParagraph = initialParagraph,
        initialOffset = initialOffset,
        beginTranslation = { chapter, preserveDisplayed ->
            translationController.beginChapter(chapter, preserveDisplayed)
        },
        prepareTranslation = { translationController.prepareCurrent() },
        isTranslationEnabled = { translationController.enabled },
        signalTranslation = { newIntent -> translationController.signalTranslation(newIntent) },
        onChapterChangedForComments = { previous -> commentsController.onChapterChanged(previous) },
        onSignedInForComments = { commentsController.onSignedIn() },
        lastPosition = { progressController.lastPosition },
        sliceIndex = sliceIndex,
        initialAnchor = initialAnchor,
    )

    fun confirmChapterChallenge() = sessionController.confirmChapterChallenge()

    fun dismissChapterChallenge() = sessionController.dismissChapterChallenge()

    fun loadImages(chapterIndex: Int) = sessionController.loadImages(chapterIndex)

    private val bookPositionController = ReaderBookPositionController(
        store = store,
        session = sessionController,
    )

    fun confirmAdultConsent() = sessionController.confirmAdultConsent()

    fun dismissAdultConsent() = sessionController.dismissAdultConsent()

    fun retryChapter() = sessionController.retryChapter()

    fun redownloadUpdate() = sessionController.redownloadUpdate()

    fun openRetainedFromToc(detachedIndex: Int) =
        openRetained(detachedIndex, RetainedReaderUiState.Origin.TOC, -1, -1)

    /** 从阅读器笔记跳到对应保留章的可信锚点；坐标失效时仍打开正文并保留摘录。 */
    fun openRetainedFromNotes(detachedIndex: Int, paragraphIndex: Int, startOffset: Int) =
        openRetained(detachedIndex, RetainedReaderUiState.Origin.NOTES, paragraphIndex, startOffset)

    private fun openRetained(
        detachedIndex: Int,
        origin: RetainedReaderUiState.Origin,
        paragraphIndex: Int,
        startOffset: Int,
    ) {
        if (detachedIndex < org.ao3reader.core.model.DETACHED_CHAPTER_BASE) return
        val requestId = ++retainedRequestId
        store.update {
            it.copy(
                retainedReader = RetainedReaderUiState(
                    workId = workId,
                    detachedIndex = detachedIndex,
                    requestId = requestId,
                    origin = origin,
                    paragraphIndex = paragraphIndex,
                    startOffset = startOffset,
                ),
            )
        }
        viewModelScope.launch {
            val chapter = runCatching { notes.retainedChapter(workId, detachedIndex) }.getOrNull()
            store.update { current ->
                val pending = current.retainedReader
                if (pending == null || !pending.accepts(requestId, detachedIndex)) {
                    current
                } else {
                    current.copy(
                        retainedReader = pending.copy(
                            loading = false,
                            chapter = chapter,
                            error = if (chapter == null) "本地保留章正文未保留或已清理，无法打开。" else null,
                        ),
                    )
                }
            }
        }
    }

    fun closeRetainedReader() {
        retainedRequestId++
        store.update { it.copy(retainedReader = null) }
    }

    /** 仅关闭更新核对弹窗，不执行暂缓或移除任务。 */
    fun closeUpdateReview() {
        store.update { it.copy(updateReview = null) }
    }

    fun reviewDownload(confirm: Boolean) {
        val check = _state.updateReview ?: return
        store.update { it.copy(updateReview = null) }
        viewModelScope.launch {
            if (!confirm) {
                online.deferWorkUpdate(workId, check.confirmKey)
                return@launch
            }
            val approval = runCatching {
                online.prepareWorkUpdate(check, org.ao3reader.core.model.UpdateIntent.REDOWNLOAD).approval
            }.getOrNull()
            if (approval == null) {
                notice(UiNotice("更新信息已变化，请重新核对。"))
                return@launch
            }
            store.update { it.copy(updateBusy = true) }
            online.confirmDownloadUpdate(workId, approval)
        }
    }

    fun onLoggedIn(username: String, session: String) = sessionController.onLoggedIn(username, session)

    fun setChapter(index: Int, destination: ReaderDestination = ReaderDestination.ChapterStart) =
        sessionController.setChapter(index, destination)

    fun fractionAt(chapterIndex: Int, paragraphIndex: Int, offset: Int): Float =
        bookPositionController.fractionAt(chapterIndex, paragraphIndex, offset)

    fun chapterAtFraction(fraction: Float): Int = bookPositionController.chapterAtFraction(fraction)

    fun seekTo(fraction: Float, commit: Boolean = true) = bookPositionController.seekTo(fraction, commit)

    internal suspend fun searchCachedText(query: String) = sessionController.searchCachedText(query)

    fun openAt(
        chapterIndex: Int,
        paragraphIndex: Int?,
        startOffset: Int?,
        commit: Boolean = true,
        anchor: ReaderJumpAnchor? = null,
    ) = sessionController.openAt(chapterIndex, paragraphIndex, startOffset, commit, anchor)

    val challenge: StateFlow<OnlineChallenge?> = online.challenge

    fun manualConfirmAgoMs(): Long = online.manualConfirmAgoMs()

    fun currentChapterRemoteId(): String? = _state
        .chapters.getOrNull(_state.currentChapter)
        ?.remoteChapterId
        ?.takeIf { it.matches(Regex("\\d+")) }

    private var lastTranslationSettings: TranslationSettings? = null

    fun retryOpen() {
        if (!state.value.openRetryable || state.value.loading) return
        store.update { it.copy(loading = true, error = null, openRetryable = false) }
        openWork()
    }

    private fun openWork() {
        viewModelScope.launch {
            try {
                sessionController.load()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = failure.message?.takeIf { it.isNotBlank() } ?: "无法打开作品"
                store.update { it.copy(loading = false, error = message, openRetryable = true) }
            }
        }
    }

    init {
        openWork()
        viewModelScope.launch {
            library.observeChapterListLite(workId).collect { incoming ->
                runCatching { sessionController.applyOutlineSnapshot(incoming) }
            }
        }
        viewModelScope.launch {
            online.downloads.collect { downloads ->
                val entry = downloads[workId] ?: return@collect
                if (entry.removed) {
                    store.update { it.copy(updateBusy = false, updateReview = null) }
                    return@collect
                }
                if (!_state.updateBusy) return@collect
                if (entry.finished) {
                    val updateAvailable = runCatching { online.isUpdateAvailable(workId) }
                        .getOrDefault(false)
                    store.update { it.copy(updateAvailable = updateAvailable, updateBusy = false) }
                    sessionController.applyOutlineSnapshot(library.chapterListLite(workId))
                } else if (entry.awaitingUpdate) {
                    val latest = runCatching { online.latestUpdateCheck(workId) }.getOrNull()
                        ?.takeIf { it.confirmKey != null && it.errorKind == null }
                    store.update {
                        it.copy(
                            updateBusy = false,
                            updateReview = latest?.takeIf { check -> check.diff?.downloadTitleIssues.isNullOrEmpty() },
                        )
                    }
                    if (latest == null) notice(UiNotice("更新信息已变化，请到作品详情重新核对。"))
                } else if (entry.failed) {
                    store.update { it.copy(updateBusy = false) }
                    val canRetry = entry.failureAction == DownloadFailureAction.RETRY
                    notice(
                        UiNotice(
                            text = if (entry.update) {
                                "更新失败：" + (entry.message ?: "请稍后重试。")
                            } else {
                                "下载失败：" + (entry.message ?: "请稍后重试。")
                            },
                            actionLabel = if (canRetry) "重试" else null,
                            long = !canRetry,
                            needsNotificationPermission = canRetry,
                            onAction = if (canRetry) ({ redownloadUpdate() }) else null,
                        ),
                    )
                } else if (entry.paused) {
                    store.update { it.copy(updateBusy = false) }
                }
            }
        }
        viewModelScope.launch {
            settings.readerSettings.collect { value -> store.update { it.copy(settings = value) } }
        }
        viewModelScope.launch {
            settings.readingStatsEnabled.collect { enabled ->
                progressController.onStatsEnabledChanged(enabled)
            }
        }
        viewModelScope.launch {
            settings.translationSettings.collect { value ->
                val previous = lastTranslationSettings
                lastTranslationSettings = value
                store.update { it.copy(translationSettings = value) }
                commentsController.applyTranslationAppearance(value.displayMode, value.textColor)
                if (previous != null) {
                    val profileChanged = !translation.hasSameTranslationProfile(previous, value)
                    val languageChanged = previous.sourceLanguage != value.sourceLanguage ||
                        previous.targetLanguage != value.targetLanguage
                    if (profileChanged) {
                        translationController.invalidateChapters()
                        commentsController.clearTranslations()
                        if (languageChanged) {
                            translationController.clearPresentation()
                        }
                    }
                    if (translationController.enabled && (profileChanged ||
                            previous.effectiveReaderDisplayMode() != value.effectiveReaderDisplayMode())) {
                        translationController.prepareCurrent()
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(library.notes(workId), state.map { it.readingVersion }.distinctUntilChanged()) { rows, version ->
                version to sessionController.notesForSession(rows, version)
            }.collect { (version, value) ->
                store.update { if (it.readingVersion == version) it.copy(notes = value) else it }
            }
        }
    }

    fun toggleChrome() {
        _chromeVisible.value = !_chromeVisible.value
    }

    fun setChromeVisible(visible: Boolean) {
        _chromeVisible.value = visible
    }

    fun updateReaderSettings(value: ReaderSettings) {
        if (value.autoPageEnabled && !state.value.settings.autoPageEnabled) {
            // 退出设置时直接显示完整正文，避免工具栏的暂停条件一直成立。
            setChromeVisible(false)
            if (!translationController.enabled) translationController.continueInOriginal()
        }
        viewModelScope.launch { settings.updateReader(value) }
    }

    fun updateTranslationSettings(value: TranslationSettings) {
        viewModelScope.launch { settings.updateTranslation(value) }
    }
}
