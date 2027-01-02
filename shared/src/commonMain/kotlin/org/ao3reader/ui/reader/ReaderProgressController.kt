package org.ao3reader.ui.reader

import kotlin.concurrent.Volatile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ao3reader.core.data.readingstats.ReadingSessionTracker
import org.ao3reader.core.data.readingstats.ReadingSlice
import org.ao3reader.core.data.repository.HistoricalChapter
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.ReaderCompletion
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.chapterBodyHash

internal class ReaderProgressController(
    private val workId: Long,
    private val library: LibraryRepository,
    private val online: OnlineRepository,
    private val readingStats: ReadingStatsRepository,
    private val store: ReaderUiStore,
    private val coroutineScope: CoroutineScope,
) {
    private val progressScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val readingTracker = ReadingSessionTracker()

    @Volatile
    private var readingStatsEnabled = true

    /** 最近一次上报的阅读位置；目录编号被平移时，靠它把读者放回同一句。 */
    private var lastPositionChapter = -1
    private var lastParagraph = 0
    private var lastOffset = 0

    private var finishWriting = false

    internal val lastPosition: ReaderSavedPosition
        get() = ReaderSavedPosition(lastPositionChapter, lastParagraph, lastOffset)

    // 章末可见与手动越界按到达顺序排队，避免快速切章时先核对、后写入上一章。
    private val tailWrites = Mutex()

    fun onChapterTailVisible(chapterIndex: Int, allowCatchUp: Boolean = true) {
        val state = store.current
        if (chapterIndex != state.currentChapter || state.work?.sourceType != SourceType.ONLINE) return
        recordTail(state, manualEnd = false, allowCatchUp = allowCatchUp && chapterIndex != state.chapters.lastIndex)
    }

    fun confirmHistory() {
        val state = store.current
        val notice = state.finishNotice as? FinishNotice.Missing ?: return
        if (notice.gaps.history.isEmpty()) return
        dismissFinishNotice()
        recordTail(state, manualEnd = true, confirmed = notice.gaps.history)
    }

    private fun recordTail(
        state: ReaderUiState,
        manualEnd: Boolean,
        allowCatchUp: Boolean = false,
        confirmed: List<HistoricalChapter> = emptyList(),
    ) {
        val chapter = state.chapters.getOrNull(state.currentChapter) ?: return
        if (manualEnd && state.currentChapter != state.chapters.lastIndex) return
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            tailWrites.withLock {
                if (store.current.readingVersion != state.readingVersion) return@withLock
                if (manualEnd && store.current.finishNotice != null) return@withLock
                val result = try {
                    if (chapter.body.isBlank()) {
                        if (manualEnd) showProblem("本章正文尚未加载，请加载后再试。")
                        return@withLock
                    }
                    online.recordReaderTail(
                        workId, state.currentChapter, chapter.remoteChapterId, chapterBodyHash(chapter.body),
                        state.readingVersion, manualEnd, allowCatchUp, confirmed,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (manualEnd) showProblem("未能保存或核对阅读记录，请再试一次。")
                    return@withLock
                }
                store.update { current ->
                    if (current.readingVersion != state.readingVersion) return@update current
                    when {
                        result is ReaderCompletion.Finished -> current.copy(
                            work = result.work,
                            finishNotice = if (result.work.finishedCompleted == true) {
                                FinishNotice.Finished(result.ordinal)
                            } else FinishNotice.CaughtUp,
                        )
                        !manualEnd || current.currentChapter != state.currentChapter -> current
                        result is ReaderCompletion.LocalEnd -> current.copy(
                            work = result.work,
                            finishNotice = FinishNotice.LocalEnd(result.pendingContent),
                        )
                        result is ReaderCompletion.Missing -> current.copy(finishNotice = FinishNotice.Missing(result))
                        result == ReaderCompletion.Stale -> current.copy(finishNotice = FinishNotice.Reload)
                        result == ReaderCompletion.IncompleteOutline -> current.copy(
                            finishNotice = FinishNotice.Problem("本地目录不完整，请先在作品详情中同步目录。"),
                        )
                        else -> current
                    }
                }
            }
        }
    }

    private fun showProblem(message: String) {
        store.update { it.copy(finishNotice = FinishNotice.Problem(message)) }
    }

    internal fun onStatsEnabledChanged(enabled: Boolean) {
        readingStatsEnabled = enabled
        if (!enabled) persistReading(readingTracker.setActive(false))
    }

    fun saveProgress(chapterIndex: Int, paragraphIndex: Int, offset: Int) {
        val state = store.current
        if (chapterIndex != state.currentChapter) return
        if (state.chapters.getOrNull(chapterIndex)?.body?.isBlank() == true) return
        // 记下「读到哪」：目录编号被作者插章 / 删章平移时，靠它把读者放回同一句。
        lastPositionChapter = chapterIndex
        lastParagraph = paragraphIndex
        lastOffset = offset
        val chapter = state.chapters.getOrNull(chapterIndex)
        val online = state.work?.sourceType == SourceType.ONLINE
        val remoteChapterId = chapter?.remoteChapterId
        val contentHash = chapter?.body?.takeIf { it.isNotBlank() }
            ?.let { chapterBodyHash(it) } ?: 0
        progressScope.launch {
            if (online) {
                val version = state.readingVersion ?: library.contentVersion(workId)
                library.saveProgressChecked(
                    workId = workId,
                    chapterIndex = chapterIndex,
                    paragraphIndex = paragraphIndex,
                    scrollOffset = offset,
                    remoteChapterId = remoteChapterId,
                    contentHash = contentHash,
                    workVersion = version,
                )
            } else {
                library.saveProgress(workId, chapterIndex, paragraphIndex, offset)
            }
        }
    }

    fun consumeNavigation(requestId: Long, chapterIndex: Int) {
        store.update { it.consumeNavigation(requestId, chapterIndex) }
    }

    fun onReachedBookEnd() {
        val state = store.current
        val total = state.chapters.size
        if (finishWriting || total <= 0 || state.finishNotice != null) return
        if (state.work?.sourceType == SourceType.ONLINE) {
            recordTail(state, manualEnd = true)
            return
        }
        finishWriting = true
        coroutineScope.launch {
            try {
                val work = library.work(workId) ?: state.work ?: return@launch
                val completed = work.completion != WorkCompletion.IN_PROGRESS
                store.update { it.copy(work = work) }
                if (!needsEndNotice(
                        finishedAt = work.finishedAt,
                        finishedTotal = work.finishedTotal,
                        finishedCompleted = work.finishedCompleted,
                        completed = completed,
                        total = total,
                    )
                ) {
                    return@launch
                }
                val ordinal = library.markFinished(workId, total, completed, state.readingVersion)
                if (ordinal < 0) return@launch
                store.update {
                    it.copy(
                        work = it.work?.copy(
                            finishedAt = org.ao3reader.core.model.currentTimeMillis(),
                            finishedTotal = total,
                            finishedCompleted = completed,
                        ),
                        finishNotice = if (completed) {
                            FinishNotice.Finished(ordinal)
                        } else {
                            FinishNotice.CaughtUp
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showProblem("未能保存阅读记录，请再试一次。")
            } finally {
                finishWriting = false
            }
        }
    }

    fun dismissFinishNotice() {
        store.update { it.copy(finishNotice = null) }
    }

    fun setReadingActive(active: Boolean) {
        persistReading(readingTracker.setActive(active && readingStatsEnabled))
    }

    fun noteReadingActivity() {
        persistReading(readingTracker.noteActivity())
    }

    fun checkpointReading() {
        persistReading(readingTracker.checkpoint())
    }

    private fun persistReading(slices: List<ReadingSlice>) {
        if (slices.isEmpty()) return
        readingStats.record(workId, slices)
    }
}
