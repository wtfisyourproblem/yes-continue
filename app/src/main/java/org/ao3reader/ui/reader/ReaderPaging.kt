package org.ao3reader.ui.reader

import android.graphics.Rect
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.HighlightPiece
import org.ao3reader.core.model.PageBreaker
import org.ao3reader.core.model.ReaderNote

sealed interface ReaderDestination {
    data object ChapterStart : ReaderDestination

    data object ChapterEnd : ReaderDestination

    /** 正文里的精确位置。[leadLines] = 目标上方额外留几行。 */
    data class SourcePosition(
        val paragraph: Int,
        val offset: Int,
        val leadLines: Int = 0,
        val anchor: ReaderJumpAnchor = ReaderJumpAnchor(),
    ) : ReaderDestination
}

/** 原文坐标放在 [ReaderDestination.SourcePosition]。摘录只在进程内取用，路由只传 ID 和定位信息。 */
data class ReaderJumpAnchor(
    val layer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationOffset: Int? = null,
    val translationProfile: String = "",
    val noteId: Long? = null,
    val translatedPiece: HighlightPiece? = null,
)

/** 混合划线从原文开始时，切到仅译文也可直接定位同一块里的译文摘录。 */
internal fun ReaderNote.toJumpAnchor(): ReaderJumpAnchor {
    val firstChunk = pieces.firstOrNull()?.chunk
    val translation = pieces.firstOrNull {
        it.paragraphDelta == 0 && it.chunk == firstChunk && it.layer == HighlightAnchorLayer.TRANSLATION
    }
    if (!isTranslationAnchor && translation == null) return ReaderJumpAnchor()
    return ReaderJumpAnchor(
        layer = anchorLayer,
        translationOffset = translation?.startOffset ?: translationStartOffset,
        translationProfile = translation?.profile ?: translationProfile,
        noteId = id.takeIf { it > 0 },
        translatedPiece = translation,
    )
}

internal fun ReaderNavigationRequest.withNoteExcerpt(notes: List<ReaderNote>): ReaderNavigationRequest {
    val position = destination as? ReaderDestination.SourcePosition ?: return this
    val anchor = position.anchor
    if (anchor.noteId == null || anchor.translatedPiece != null) return this
    val note = notes.firstOrNull {
        it.id == anchor.noteId && it.chapterIndex == chapterIndex && it.paragraphIndex == position.paragraph &&
            it.startOffset == position.offset && !it.jumpDisabled
    } ?: return this
    return copy(destination = position.copy(anchor = note.toJumpAnchor()))
}

internal const val JUMP_LEAD_LINES = 2

data class ReaderNavigationRequest(
    val id: Long,
    val chapterIndex: Int,
    val destination: ReaderDestination,
    /** 仅在进度跳转的目标正文未到时保留，随导航请求一起作废。 */
    val pendingCharacter: Int? = null,
)

internal data class PageGeometry(
    val content: Rect,
    val lineTops: IntArray,
    val pageStarts: IntArray,
)

internal fun pageGeometry(layout: ReaderTextLayout, content: Rect, inkDescent: Int): PageGeometry {
    val lineCount = layout.lineCount
    if (lineCount == 0) {
        return PageGeometry(Rect(content), IntArray(0), IntArray(0))
    }
    val tops = IntArray(lineCount) { layout.getLineTop(it) }
    val bottoms = IntArray(lineCount) { line ->
        maxOf(layout.getLineBottom(line), layout.getLineBaseline(line) + inkDescent)
    }
    return PageGeometry(
        content = Rect(content),
        lineTops = tops,
        pageStarts = PageBreaker.pageStarts(tops, bottoms, content.height()),
    )
}

/** 本页包含的行号区间（闭区间）。空页返回空区间。 */
internal fun pageLines(pageStarts: IntArray, lineCount: Int, page: Int): IntRange {
    if (pageStarts.isEmpty() || page !in pageStarts.indices) return IntRange.EMPTY
    val first = pageStarts[page]
    val next = pageStarts.getOrNull(page + 1) ?: lineCount
    val last = (next - 1).coerceAtMost(lineCount - 1)
    return if (last < first) IntRange.EMPTY else first..last
}

internal fun pageForPosition(
    layout: ReaderTextLayout,
    pageStarts: IntArray,
    ranges: List<IntRange>,
    paragraphIndex: Int,
    characterOffset: Int,
): Int {
    val range = ranges.getOrNull(paragraphIndex.coerceIn(0, (ranges.size - 1).coerceAtLeast(0)))
    val target = (range?.first ?: 0) + characterOffset.coerceAtLeast(0)
    var result = 0
    pageStarts.forEachIndexed { page, line ->
        if (layout.getLineStart(line) <= target) result = page
    }
    return result.coerceIn(0, (pageStarts.size - 1).coerceAtLeast(0))
}

/** Layout-independent content identity has already been resolved to an absolute display offset. */
internal fun pageForContentOffset(layout: ReaderTextLayout, pageStarts: IntArray, offset: Int): Int {
    val target = offset.coerceIn(0, (layout.text.length - 1).coerceAtLeast(0))
    var result = 0
    pageStarts.forEachIndexed { page, line -> if (layout.getLineStart(line) <= target) result = page }
    return result.coerceIn(0, (pageStarts.size - 1).coerceAtLeast(0))
}

internal fun lastContentPage(layout: ReaderTextLayout, pageStarts: IntArray): Int {
    if (pageStarts.isEmpty()) return 0
    val text = layout.text
    for (page in pageStarts.indices.reversed()) {
        val startLine = pageStarts[page]
        val endLine = if (page + 1 < pageStarts.size) {
            pageStarts[page + 1] - 1
        } else {
            layout.lineCount - 1
        }
        if (endLine < startLine) continue
        var from = layout.getLineStart(startLine)
        val to = layout.getLineEnd(endLine)
        var hasContent = false
        while (from < to) {
            val c = text[from]
            if (!c.isWhitespace()) {
                hasContent = true
                break
            }
            from++
        }
        if (hasContent) return page
    }
    return 0
}

internal fun positionForPage(
    layout: ReaderTextLayout,
    pageStarts: IntArray,
    paragraphRanges: List<IntRange>,
    page: Int,
): Pair<Int, Int>? {
    val line = pageStarts.getOrNull(page) ?: return null
    val charOffset = layout.getLineStart(line)
    val paragraph = paragraphRanges.indexOfLast { charOffset >= it.first }.coerceAtLeast(0)
    val range = paragraphRanges.getOrNull(paragraph) ?: return 0 to 0
    return paragraph to (charOffset - range.first).coerceAtLeast(0)
}

/** 字符锚点 → 视口顶端坐标。 */
internal fun scrollYForAnchor(
    layout: ReaderTextLayout,
    ranges: List<IntRange>,
    paragraphIndex: Int,
    characterOffset: Int,
    leadLines: Int,
    maxScroll: Int,
): Int {
    val range = ranges.getOrNull(paragraphIndex.coerceIn(0, (ranges.size - 1).coerceAtLeast(0)))
    val target = (range?.first ?: 0) + characterOffset.coerceAtLeast(0)
    val line = layout.getLineForOffset(
        target.coerceIn(0, (layout.text.length - 1).coerceAtLeast(0)),
    )
    val top = layout.getLineTop(line)
    val lead = if (leadLines <= 0) {
        0
    } else {
        val lineHeight = (layout.getLineBottom(line) - top).coerceAtLeast(1)
        lineHeight * leadLines
    }
    return (top - lead).coerceIn(0, maxScroll)
}

/** 显式导航目标 → 视口顶端坐标（滚动模式）。 */
internal fun scrollYForDestination(
    layout: ReaderTextLayout,
    ranges: List<IntRange>,
    paragraphs: List<String>,
    destination: ReaderDestination,
    maxScroll: Int,
    contentSpans: List<ReaderContentSpan> = emptyList(),
    /** 当前翻译配置指纹；与划线保存时一致才信任译文偏移。 */
    currentProfile: String = "",
): Int = when (destination) {
    ReaderDestination.ChapterStart -> 0
    ReaderDestination.ChapterEnd -> maxScroll
    is ReaderDestination.SourcePosition -> {
        val translated = ReaderTextComposer.jumpDisplayOffset(
            ranges, paragraphs, contentSpans, layout.text, destination, currentProfile,
        )
        if (translated != null) {
            scrollYForContentOffset(layout, translated, destination.leadLines, maxScroll)
        } else {
            scrollYForAnchor(
                layout = layout,
                ranges = ranges,
                paragraphIndex = destination.paragraph,
                // 库里是原文偏移；「仅译文」下区间里放的是译文，先换算成屏幕坐标。
                characterOffset = ReaderTextComposer.displayOffset(
                    ranges,
                    paragraphs,
                    destination.paragraph,
                    destination.offset,
                ),
                leadLines = destination.leadLines,
                maxScroll = maxScroll,
            )
        }
    }
}

private fun scrollYForContentOffset(
    layout: ReaderTextLayout,
    offset: Int,
    leadLines: Int,
    maxScroll: Int,
): Int {
    val line = layout.getLineForOffset(
        offset.coerceIn(0, (layout.text.length - 1).coerceAtLeast(0)),
    )
    val top = layout.getLineTop(line)
    val lead = if (leadLines <= 0) {
        0
    } else {
        val lineHeight = (layout.getLineBottom(line) - top).coerceAtLeast(1)
        lineHeight * leadLines
    }
    return (top - lead).coerceIn(0, maxScroll)
}

internal fun pageForDestination(
    layout: ReaderTextLayout,
    pageStarts: IntArray,
    ranges: List<IntRange>,
    paragraphs: List<String>,
    destination: ReaderDestination,
    contentSpans: List<ReaderContentSpan> = emptyList(),
    /** 当前翻译配置指纹；与划线保存时一致才信任译文偏移。 */
    currentProfile: String = "",
): Int = when (destination) {
    ReaderDestination.ChapterStart -> 0
    ReaderDestination.ChapterEnd -> lastContentPage(layout, pageStarts)
    is ReaderDestination.SourcePosition -> {
        val translated = ReaderTextComposer.jumpDisplayOffset(
            ranges, paragraphs, contentSpans, layout.text, destination, currentProfile,
        )
        if (translated != null) {
            pageForContentOffset(layout, pageStarts, translated)
        } else {
            pageForPosition(
                layout = layout,
                pageStarts = pageStarts,
                ranges = ranges,
                paragraphIndex = destination.paragraph,
                characterOffset = ReaderTextComposer.displayOffset(
                    ranges,
                    paragraphs,
                    destination.paragraph,
                    destination.offset,
                ),
            )
        }
    }
}

internal fun anchorAtY(
    layout: ReaderTextLayout,
    ranges: List<IntRange>,
    y: Float,
): Pair<Int, Int>? {
    if (layout.lineCount == 0) return 0 to 0
    val line = layout.getLineForVertical(y.toInt().coerceAtLeast(0))
    val charOffset = layout.getLineStart(line)
    val paragraph = ranges.indexOfLast { charOffset >= it.first }.coerceAtLeast(0)
    val range = ranges.getOrNull(paragraph) ?: return 0 to 0
    return paragraph to (charOffset - range.first).coerceAtLeast(0)
}

internal fun visibleLineRange(
    layout: ReaderTextLayout,
    scrollY: Float,
    viewportHeight: Int,
): IntRange {
    if (layout.lineCount == 0) return IntRange.EMPTY
    val top = scrollY.toInt()
    val bottom = (scrollY + viewportHeight).toInt()
    val first = (layout.getLineForVertical(top.coerceAtLeast(0)) - 1).coerceAtLeast(0)
    val last = (layout.getLineForVertical(bottom.coerceAtLeast(0)) + 1)
        .coerceAtMost(layout.lineCount - 1)
    return if (last < first) IntRange.EMPTY else first..last
}
