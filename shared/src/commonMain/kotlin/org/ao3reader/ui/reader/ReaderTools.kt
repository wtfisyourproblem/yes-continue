package org.ao3reader.ui.reader

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.ao3reader.core.data.db.ReaderBookmark
import org.ao3reader.core.data.db.ReaderBookmarkDao
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.ui.common.UiNotice

internal val Chapter.bookmarkKey: String
    get() = remoteChapterId?.takeIf(String::isNotBlank)?.let { "ao3:$it" } ?: "index:$index"

internal fun Chapter.bookmarkAt(point: ReaderSavedPosition): ReaderBookmark? {
    if (point.chapter != index) return null
    val text = paragraphs.getOrNull(point.paragraph) ?: return null
    if (point.offset !in 0..text.length) return null
    val start = point.offset
    val limit = minOf(start + 100, text.length)
    val end = if (limit < text.length && text[limit].isLowSurrogate()) limit - 1 else limit
    return ReaderBookmark(
        workId, bookmarkKey, title.ifBlank { "第 ${index + 1} 章" }, point.paragraph, start,
        text.substring(start, end), org.ao3reader.core.model.currentTimeMillis(),
    )
}

internal data class ReaderMatch(val point: ReaderSavedPosition, val text: String, val length: Int) {
    val excerpt: String get() = text.substring(
        (point.offset - 24).coerceAtLeast(0), minOf(text.length, point.offset + length + 48),
    )
    fun span() = HighlightSpan(
        id = Long.MIN_VALUE, paragraphIndex = point.paragraph, startOffset = point.offset,
        endOffset = point.offset + length, searchResult = true,
    )
}

internal data class ReaderMatches(val hits: List<ReaderMatch>, val scanned: Int, val total: Int)

internal suspend fun searchReaderText(
    query: String,
    count: Int,
    load: suspend (Int) -> Chapter?,
): ReaderMatches = withContext(Dispatchers.Default) {
    val hits = mutableListOf<ReaderMatch>()
    var scanned = 0
    if (query.isNotBlank()) for (index in 0 until count) {
        ensureActive()
        val chapter = load(index)?.takeIf { it.body.isNotBlank() } ?: continue
        scanned++
        // Chapter.paragraphs 是非线程安全的 lazy，后台检索只读独立快照。
        chapter.copy().paragraphs.forEachIndexed { paragraph, text ->
            if (text.isImageParagraph()) return@forEachIndexed
            var start = 0
            while (start < text.length) {
                ensureActive()
                val offset = text.indexOf(query, start, ignoreCase = true)
                if (offset < 0) break
                hits += ReaderMatch(ReaderSavedPosition(index, paragraph, offset), text, query.length)
                start = offset + query.length
            }
        }
    }
    ReaderMatches(hits, scanned, count)
}

internal class ReaderFindState {
    var origin by mutableStateOf<ReaderSavedPosition?>(null)
    var query by mutableStateOf("")
    var matches by mutableStateOf<ReaderMatches?>(null)
    var selected by mutableIntStateOf(-1)
    var showList by mutableStateOf(false)
    var failed by mutableStateOf(false)
    val active get() = origin != null
    val hit get() = matches?.hits?.getOrNull(selected)

    fun resetResults() {
        selected = -1
        matches = null
        failed = false
        showList = false
    }
}

internal class BookmarkActions(
    private val dao: ReaderBookmarkDao,
    private val scope: CoroutineScope,
    private val notice: (UiNotice) -> Unit,
) {
    var undoRemoval by mutableStateOf<ReaderBookmark?>(null)

    fun change(mark: ReaderBookmark, add: Boolean, inDialog: Boolean = false, undo: Boolean = false) {
        scope.launch {
            try {
                val changed = if (add) dao.add(mark) != -1L else dao.remove(mark) > 0
                if (!changed) return@launch
                if (inDialog) {
                    undoRemoval = if (add) null else mark
                } else if (!undo) {
                    notice(UiNotice(if (add) "已添加书签" else "已移除书签", "撤销") {
                        change(mark, !add, undo = true)
                    })
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice(UiNotice("书签保存失败，请重试。"))
            }
        }
    }
}
