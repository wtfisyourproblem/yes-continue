package org.ao3reader.ui.reader

internal class ReaderBookPositionController(
    private val store: ReaderUiStore,
    private val session: ReaderSessionController,
) {
    private var prefixChapter = -1
    private var prefixFingerprint = -1
    private var prefix = IntArray(0)

    private var lastSeekAt = 0L

    private fun paragraphPrefixes(chapterIndex: Int): IntArray {
        val chapter = store.current.chapters.getOrNull(chapterIndex) ?: return IntArray(0)
        val paragraphs = chapter.paragraphs
        if (prefixChapter == chapterIndex &&
            prefixFingerprint == chapter.body.length &&
            prefix.size == paragraphs.size + 1
        ) {
            return prefix
        }
        val built = IntArray(paragraphs.size + 1)
        for (i in paragraphs.indices) built[i + 1] = built[i] + paragraphs[i].length
        prefixChapter = chapterIndex
        prefixFingerprint = chapter.body.length
        prefix = built
        return built
    }

    private fun chapterOffsetOf(chapterIndex: Int, paragraphIndex: Int, offset: Int): Int {
        val prefixes = paragraphPrefixes(chapterIndex)
        if (prefixes.size <= 1) return 0
        val safe = paragraphIndex.coerceIn(0, prefixes.size - 2)
        val span = prefixes[safe + 1] - prefixes[safe]
        return prefixes[safe] + offset.coerceIn(0, span)
    }

    fun fractionAt(chapterIndex: Int, paragraphIndex: Int, offset: Int): Float {
        val index = store.current.bookChars
        if (index.isEmpty) return 0f
        return index.fractionAt(chapterIndex, chapterOffsetOf(chapterIndex, paragraphIndex, offset))
    }

    fun chapterAtFraction(fraction: Float): Int {
        val index = store.current.bookChars
        if (index.isEmpty) return store.current.currentChapter
        return index.chapterAt((index.total * fraction.coerceIn(0f, 1f)).toInt())
    }

    fun seekTo(fraction: Float, commit: Boolean = true) {
        val state = store.current
        val index = state.bookChars
        if (index.isEmpty || state.chapters.isEmpty()) return
        val f = fraction.coerceIn(0f, 1f)
        if (f >= 0.999f) {
            val last = state.chapters.lastIndex
            if (commit && (last != state.currentChapter || state.chapters[last].body.isBlank())) {
                session.setChapter(last, ReaderDestination.ChapterEnd)
                return
            }
            // 拖动预览只在同章内允许；已在末章时同章跳到最后一段末尾，由阅读页取到末页。
            if (!commit && !canPreviewSeek(last)) return
            val paragraphs = state.chapters[last].paragraphs
            val tail = paragraphs.lastIndex.coerceAtLeast(0)
            session.openAt(last, tail, paragraphs.getOrNull(tail)?.length ?: 0, commit)
            return
        }
        val charPos = (index.total * f).toInt().coerceIn(0, index.total - 1)
        val chapter = index.chapterAt(charPos)
        val within = (charPos - index.startOf(chapter)).coerceAtLeast(0)
        val prefixes = paragraphPrefixes(chapter)
        if (prefixes.size <= 1) {
            if (commit) session.setChapter(chapter, pendingCharacter = within)
            return
        }
        var low = 0
        var high = prefixes.size - 2
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (prefixes[mid] <= within) low = mid else high = mid - 1
        }
        if (!commit && !canPreviewSeek(chapter)) return
        val offset = within.coerceAtMost(prefixes[low + 1]) - prefixes[low]
        session.openAt(chapter, low, offset, commit)
    }

    /** 拖动时仅预览当前章，跨章重建 View 会中断手势。 */
    private fun canPreviewSeek(chapter: Int): Boolean {
        val state = store.current
        if (chapter != state.currentChapter) return false
        val now = org.ao3reader.core.model.currentTimeMillis()
        if (now - lastSeekAt < SEEK_SAME_CHAPTER_MS) return false
        lastSeekAt = now
        return true
    }

    private companion object {
        const val SEEK_SAME_CHAPTER_MS = 120L
    }
}

/** 与热缓存的段长前缀和相同，边界字符属于下一段。 */
internal fun resolveChapterCharacter(paragraphs: List<String>, within: Int): ReaderDestination.SourcePosition {
    var remaining = within.coerceAtLeast(0)
    for ((index, text) in paragraphs.withIndex()) {
        if (remaining < text.length || index == paragraphs.lastIndex) {
            return ReaderDestination.SourcePosition(index, remaining.coerceAtMost(text.length), leadLines = JUMP_LEAD_LINES)
        }
        remaining -= text.length
    }
    return ReaderDestination.SourcePosition(0, 0)
}
