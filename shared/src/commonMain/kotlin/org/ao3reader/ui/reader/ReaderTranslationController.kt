package org.ao3reader.ui.reader

import kotlin.concurrent.Volatile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.ao3reader.core.data.repository.ReaderTranslationLookup
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.effectiveReaderDisplayMode

/** 正文翻译的全部状态与流程：视口范围、分节、批次代次、预取与重试。 */
internal class ReaderTranslationController(
    private val workId: Long,
    private val translation: TranslationRepository,
    private val settings: SettingsRepository,
    private val coroutineScope: CoroutineScope,
    private val state: () -> ReaderUiState,
) {
    private val _presentation = MutableStateFlow<ReaderTranslationPresentation?>(null)
    val presentation: StateFlow<ReaderTranslationPresentation?> = _presentation

    private val _enabled = MutableStateFlow(false)
    val enabledFlow: StateFlow<Boolean> = _enabled
    val enabled: Boolean get() = _enabled.value

    private val _error = MutableStateFlow<String?>(null)
    val errorFlow: StateFlow<String?> = _error

    private val _sectionPending = MutableStateFlow(false)
    val sectionPending: StateFlow<Boolean> = _sectionPending

    private val _progress = MutableStateFlow<ReaderSectionProgress?>(null)
    val progress: StateFlow<ReaderSectionProgress?> = _progress

    private val translationWakeup = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var translationIntent = 0L
    private var translationLayoutToken = 0L
    private var translationSeekPreview = false

    private val translationNavigationGate = TranslationNavigationGate()

    private var lastVisibleTranslationScope: ReaderTranslationScope? = null

    private val chapterTranslations = mutableMapOf<Int, CachedReaderChapter>()

    private var sectionPlanChapter = -1
    private var sectionPlanRevision = Int.MIN_VALUE
    private var sectionPlanChars = -1
    private var sectionPlan: List<TranslationSection> = emptyList()

    init {
        coroutineScope.launch { consumeTranslationRequests() }
    }

    internal fun clearPresentation() {
        _presentation.value = null
        _sectionPending.value = false
        _progress.value = null
    }

    internal fun invalidateChapters() {
        chapterTranslations.clear()
    }

    fun readerContentAnchor(chapterIndex: Int, paragraph: Int, offset: Int): ReaderContentAnchor? {
        val scope = lastVisibleTranslationScope ?: return null
        if (scope.chapterIndex != chapterIndex) return null
        val anchor = scope.anchor ?: return null
        if (scope.contentRevision != state().chapters.getOrNull(state().currentChapter)?.hashCode()) return null
        // 锚点偏移是片段内偏移；超长段子范围键要把 `@start` 加回去才是原文章节坐标。
        val sourceParagraph = contentKeyParagraph(anchor.key)
        val sourceOffset = anchor.sourceOffset + contentKeyParagraphStart(anchor.key)
        if (scope.sourcePosition == (paragraph to offset)) return anchor
        return anchor.takeIf { sourceParagraph == paragraph && sourceOffset == offset }
    }

    fun continueInOriginal() {
        if (enabled) toggleTranslation() else _error.value = null
    }

    fun retryTranslation() {
        if (_error.value == null) return
        _error.value = null
        if (enabled) signalTranslation(newIntent = true) else toggleTranslation()
    }

    fun toggleTranslation(scope: ReaderTranslationScope? = null) {
        _error.value = null
        if (scope != null) onTranslationScope(scope)
        _enabled.value = !_enabled.value
        if (_enabled.value) {
            prepareCurrent()
        } else {
            // The native view restores its live semantic anchor when returning to source text.
            _presentation.value = null
            _sectionPending.value = false
            _progress.value = null
            signalTranslation(newIntent = true)
        }
    }

    internal fun prepareCurrent() {
        // Enabling (even with a full cache hit) must leave the current screen unchanged.
        beginChapter(state().currentChapter, preserveDisplayed = true)
    }

    fun setTranslationSeekPreview(active: Boolean) {
        if (translationSeekPreview == active) return
        translationSeekPreview = active
        if (!active) maybeApplyPendingTranslation()
    }

    fun onTranslationScope(scope: ReaderTranslationScope) {
        val state = state()
        val chapter = state.chapters.getOrNull(state.currentChapter) ?: return
        if (scope.chapterIndex != chapter.index || scope.contentRevision != chapter.hashCode()) return
        when (translationNavigationGate.onScope(scope)) {
            ScopeVerdict.Started -> return
            ScopeVerdict.Stale -> return
            ScopeVerdict.Landed -> {}
        }
        if (translationSeekPreview) return
        val previousScope = lastVisibleTranslationScope
        val sliceChanged = previousScope != null &&
            (previousScope.chapterIndex != scope.chapterIndex ||
                previousScope.sliceIndex != scope.sliceIndex ||
                previousScope.sliceParagraphStart != scope.sliceParagraphStart ||
                previousScope.sliceParagraphEnd != scope.sliceParagraphEnd)
        lastVisibleTranslationScope = retainVisibleScope(previousScope, scope)
        if (!_enabled.value) return
        if (scope.keys.isNotEmpty()) {
            // 片切换（或跳转落定）是新目标：立即提交当前片可见小节，并让旧片预取批次让位， 翻译线程下一拍会按新片段重新排小节顺序、优先查询当前片缓存。
            maybeApplyPendingTranslation(immediate = scope.userNavigation || sliceChanged)
            if (sliceChanged) signalTranslation(newIntent = true) else signalTranslation()
        } else {
            signalTranslation()
        }
    }

    private fun maybeApplyPendingTranslation(immediate: Boolean = false) {
        if (!_enabled.value) return
        if (translationSeekPreview || translationNavigationGate.isBlocking) return
        val state = state()
        val chapter = state.chapters.getOrNull(state.currentChapter) ?: return
        val presentation = _presentation.value ?: return
        if (presentation.chapterIndex != state.currentChapter ||
            presentation.contentRevision != chapter.hashCode() ||
            presentation.available == null) return
        // 同一时间只允许一版译文在排：正在排时新结果只能继续积累在 available， 当前排版完成后再合并提交一次（见 onTranslationLayoutFinished）。
        if (!presentation.canStartLayout) return
        val scope = lastVisibleTranslationScope ?: return
        if (scope.chapterIndex != presentation.chapterIndex ||
            scope.contentRevision != presentation.contentRevision) return
        val sections = sectionsFor(chapter)
        val front = ReaderTranslationFront.snapshot(
            presentation.available,
            sections,
            ReaderTranslationFront.sectionsForVisible(sections, scope.keys),
            retainedKeys = presentation.translations?.keys.orEmpty(),
        )
        if (front.isEmpty()) return
        commitTranslation(scope, front.keys, immediate = immediate)
    }

    /** 当前章的小节切分；同一正文版本 + 分节字数只算一次。 */
    private fun sectionsFor(chapter: Chapter): List<TranslationSection> {
        val targetChars = state().translationSettings.sectionCharacters
        val revision = chapter.hashCode()
        if (sectionPlanChapter == chapter.index && sectionPlanRevision == revision &&
            sectionPlanChars == targetChars && sectionPlan.isNotEmpty()) return sectionPlan
        val cached = chapterTranslations[chapter.index]?.takeIf { it.chapter == chapter }
        val plan = cached?.sections(targetChars) ?: CachedReaderChapter(chapter).sections(targetChars)
        sectionPlanChapter = chapter.index
        sectionPlanRevision = revision
        sectionPlanChars = targetChars
        sectionPlan = plan
        return plan
    }

    private fun commitTranslation(
        scope: ReaderTranslationScope,
        displayedKeys: Set<String>,
        immediate: Boolean = false,
    ) {
        val current = _presentation.value ?: return
        val next = current.commit(
            scope,
            state().translationSettings.effectiveReaderDisplayMode(),
            translationLayoutToken + 1,
            displayedKeys,
            immediate,
        )
        if (next !== current) {
            translationLayoutToken = next.token
            _presentation.value = next
        }
    }

    fun onTranslationLayoutFinished(token: Long, chapterIndex: Int, success: Boolean) {
        if (!success) translationNavigationGate.reset()
        val presentation = _presentation.value ?: return
        if (presentation.token != token || presentation.chapterIndex != chapterIndex ||
            chapterIndex != state().currentChapter || presentation.ready ||
            presentation.translations == null) return
        if (success) {
            _presentation.value = presentation.copy(ready = true)
            maybeApplyPendingTranslation(immediate = true)
        } else {
            failReaderTranslation("本章译文排版失败，请重试。")
        }
    }

    internal fun beginChapter(
        target: Int,
        preserveDisplayed: Boolean = false,
    ) {
        if (!_enabled.value) return
        val state = state()
        val chapter = state.chapters.getOrNull(target) ?: return
        _error.value = null
        chapterTranslations.keys.retainAll(setOf(target, target + 1))
        translationNavigationGate.clearPendingFor(target)
        _sectionPending.value = false
        _progress.value = null
        val cached = chapterTranslations[target]?.takeIf { it.chapter == chapter }
            ?.readySnapshot(state.translationSettings.sectionCharacters)
        val previous = _presentation.value?.takeIf {
            preserveDisplayed && it.chapterIndex == target && it.contentRevision == chapter.hashCode()
        }
        _presentation.value = ReaderTranslationPresentation(
            chapterIndex = target,
            contentRevision = chapter.hashCode(),
            token = ++translationLayoutToken,
            displayMode = previous?.displayMode ?: state.translationSettings.effectiveReaderDisplayMode(),
            available = cached,
            translations = previous?.translations,
            ready = previous?.translations != null,
        )
        signalTranslation(newIntent = true)
    }

    /** 唤醒翻译线程重新核对一次视口；[newIntent] 让正在跑的批次作废。 */
    internal fun signalTranslation(newIntent: Boolean = false) {
        if (newIntent) translationIntent++
        if (_enabled.value) translationWakeup.trySend(Unit)
    }

    private fun failReaderTranslation(error: String) {
        _error.value = error
        _enabled.value = false
        _presentation.value = null
        _sectionPending.value = false
        _progress.value = null
        signalTranslation(newIntent = true)
        chapterTranslations.clear()
    }

    private class ObsoleteTranslationIntent : CancellationException()

    private suspend fun consumeTranslationRequests() {
        for (ignored in translationWakeup) {
            val intent = translationIntent
            delay(TRANSLATION_SETTLE_MS)
            if (intent != translationIntent || !_enabled.value) continue
            if (translationSeekPreview || translationNavigationGate.isBlocking) {
                delay(TRANSLATION_SETTLE_MS)
                translationWakeup.trySend(Unit)
                continue
            }
            try {
                translateCurrentWindow(intent)
            } catch (_: ObsoleteTranslationIntent) {
                // The newest committed chapter supplies the next window.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (_enabled.value && intent == translationIntent) {
                    failReaderTranslation(failure.message?.takeIf { it.isNotBlank() } ?: "请稍后重试。")
                }
            }
        }
    }

    private suspend fun translateCurrentWindow(intent: Long) {
        val job = currentCoroutineContext()
        fun checkIntent() {
            job.ensureActive()
            if (intent != translationIntent) throw ObsoleteTranslationIntent()
        }
        val state = state()
        val current = state.currentChapter
        val config = state.translationSettings
        val currentChapter = state.chapters.getOrNull(current) ?: return
        val originalScope = lastVisibleTranslationScope?.takeIf {
            it.chapterIndex == current && it.contentRevision == currentChapter.hashCode()
        } ?: ReaderTranslationScope(current, currentChapter.hashCode(), emptySet(), activate = false,
            sourcePosition = if (state.destination == ReaderDestination.ChapterEnd) {
                currentChapter.paragraphs.lastIndex.coerceAtLeast(0) to 0
            } else state.startParagraph to state.startOffset)
        val aiKey = settings.aiApiKey()
        val targetChars = config.sectionCharacters
        fun prefetchBlocked(): Boolean =
            translationNavigationGate.isBlocking || translationSeekPreview
        for (index in current..current + 1) {
            checkIntent()
            if (index != current && prefetchBlocked()) break
            val latest = state()
            val chapter = latest.chapters.getOrNull(index) ?: break
            if (latest.chapterError != null && index == latest.currentChapter) break
            if (latest.work?.sourceType == SourceType.ONLINE && chapter.body.isBlank()) break
            val isCurrent = index == current
            var translating: TranslationSection? = null

            try {
                val contextFactory = ReaderTranslationContextFactory(latest.work ?: state.work, chapter)
                val entries = chapterTranslations[index]?.takeIf { it.chapter == chapter }
                    ?: CachedReaderChapter(chapter).also { chapterTranslations[index] = it }
                val scope = originalScope.takeIf { index == current && it.chapterIndex == chapter.index }
                val anchor = scope?.sourcePosition?.first ?: 0
                val allSections = entries.sections(targetChars)
                val sections = windowSections(entries, allSections, targetChars, scope, anchor)
                    .let { if (isCurrent) it else it.filter { section -> section.sliceIndex == 0 } }
                val visibleSection = if (isCurrent) sections.firstOrNull() else null
                if (isCurrent) {
                    updateSectionProgress(index, entries, allSections.filter { scope == null || it.sliceIndex == scope.sliceIndex })
                }
                for (section in sections) {
                    translating = section
                    checkIntent()
                    if (!isCurrent && prefetchBlocked()) break
                    if (!entries.cacheChecked(targetChars, section) && section.items.isNotEmpty()) {
                        val field = section.items.first().field
                        val lookup = ReaderTranslationLookup(
                            texts = section.items.associate { it.index to it.text },
                            context = contextFactory.forSection(section),
                        )
                        val cached = translation.cachedReaderTranslations(listOf(lookup), config, workId, index, field)
                        checkIntent()
                        section.items.forEach { item ->
                            cached[item.index]?.let { entries.texts[item.key] = it }
                        }
                        entries.markCacheChecked(targetChars, section)
                    }
                    if (isCurrent && section === visibleSection) {
                        _sectionPending.value = !entries.isReady(section)
                        _error.value = null
                    }
                    for (batch in entries.requestsFor(section, config)) {
                        checkIntent()
                        if (!isCurrent && prefetchBlocked()) break
                        val result = translation.chapterLock(workId, index, "chapter", config)
                            .withLock {
                                translation.translateReaderBatch(
                                    batch.associate { it.index to it.text }, config, aiKey,
                                    workId, index, batch.first().field, contextFactory.forSection(section), ::checkIntent,
                                )
                            }
                        batch.forEach { item -> result.texts[item.index]?.let { entries.texts[item.key] = it } }
                        checkIntent()
                        val failed = batch.filter { entries.texts[it.key].isNullOrBlank() }
                        failed.firstOrNull()?.let { item ->
                            throw IllegalStateException(result.errors[item.index] ?: "本节翻译未返回全部段落。")
                        }
                    }
                    if (!isCurrent && prefetchBlocked()) break
                    if (isCurrent && section === visibleSection) {
                        _sectionPending.value = !entries.isReady(section)
                    }
                    if (isCurrent) {
                        updateSectionProgress(index, entries, allSections.filter { scope == null || it.sliceIndex == scope.sliceIndex })
                        offerReadySections(chapter, index, entries, targetChars)
                    }
                }
                translating = null
                if (chapter.body.isNotBlank() && entries.complete) {
                    translation.markChapterComplete(workId, index, config)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                checkIntent()
                if (!isCurrent) {
                    break
                }
                val failedSection = translating
                if (_presentation.value?.available != null) {
                    _sectionPending.value = false
                    val visibleKeys = lastVisibleTranslationScope?.takeIf {
                        it.chapterIndex == index && it.contentRevision == chapter.hashCode()
                    }?.keys ?: originalScope.keys
                    if (failedSection != null && (visibleKeys.isEmpty() ||
                            failedSection.items.any { it.key in visibleKeys })
                    ) {
                        _error.value = failure.message ?: "本节翻译失败"
                    }
                    return
                }
                throw failure
            }
        }
        if (state().currentChapter == current) _sectionPending.value = false
    }

    private fun offerReadySections(
        chapter: Chapter,
        index: Int,
        entries: CachedReaderChapter,
        targetChars: Int,
    ) {
        if (index != state().currentChapter) return

        val presentation = _presentation.value ?: return
        if (presentation.chapterIndex != index) return
        val snapshot = entries.readySnapshot(targetChars) ?: return
        _presentation.value = presentation
            .copy(contentRevision = chapter.hashCode())
            .offer(snapshot)
        maybeApplyPendingTranslation(immediate = true)
    }

    private fun windowSections(
        entries: CachedReaderChapter,
        allSections: List<TranslationSection>,
        targetChars: Int,
        scope: ReaderTranslationScope?,
        anchor: Int,
    ): List<TranslationSection> {
        val ordered = entries.orderedSections(targetChars, scope?.keys.orEmpty(), anchor)
        if (scope == null) return ordered
        val current = ordered.filter { it.sliceIndex == scope.sliceIndex }
        val next = ordered.filter { it.sliceIndex == scope.sliceIndex + 1 }
        return current + next
    }

    private fun updateSectionProgress(
        index: Int,
        entries: CachedReaderChapter,
        sections: List<TranslationSection>,
    ) {
        _progress.value = ReaderSectionProgress(
            chapterIndex = index,
            ready = sections.count { entries.isReady(it) },
            total = sections.size,
        )
    }

    private companion object {
        const val TRANSLATION_SETTLE_MS = 400L
    }
}
