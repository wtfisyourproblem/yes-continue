package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.isImageParagraph

/** 切片与两个阅读视图之间的坐标桥。 */

internal fun SliceContext.isPartialPart(localParagraph: Int, chapter: Chapter): Boolean {
    val part = part(localParagraph) ?: return false
    val text = chapter.paragraphs.getOrNull(part.paragraphIndex)?.trim().orEmpty()
    return part.start > 0 || part.end < text.length
}

internal fun SliceContext.bodyParagraphRange(): Pair<Int, Int> {
    if (!slice.hasBody) return slice.paragraphStart to slice.paragraphStart
    return slice.parts.first().paragraphIndex to (slice.parts.last().paragraphIndex + 1)
}

internal fun SliceContext.nextBodyParagraphRange(): Pair<Int, Int> {
    val next = index.slices.getOrNull(sliceIndex + 1) ?: return -1 to -1
    if (!next.hasBody) return -1 to -1
    return next.parts.first().paragraphIndex to (next.parts.last().paragraphIndex + 1)
}

internal fun SliceContext.adjacentSelectableSlice(forward: Boolean, chapter: Chapter): Int? {
    val step = if (forward) 1 else -1
    var next = sliceIndex + step
    while (next in index.slices.indices) {
        val slice = index.slices[next]
        if (slice.parts.any { part ->
                val body = chapter.paragraphs.getOrNull(part.paragraphIndex)
                part.end > part.start && !body.isNullOrBlank() && !body.isImageParagraph()
            }
        ) return next
        next += step
    }
    return null
}

/** 局部显示选区 → 原文章节原文坐标选区（`displayLength = -1`）。 */
internal fun localSelectionToGlobalOriginal(
    selection: ReaderSelection,
    context: SliceContext,
    rendered: List<String>,
    original: List<String>,
    displayIsTranslation: Boolean,
): ReaderSelection {
    val segments = ArrayList<SelectionSegment>(selection.segments.size)
    selection.segments.forEach { segment ->
        val local = segment.paragraphIndex
        val part = context.part(local) ?: return@forEach
        val origText = original.getOrNull(local).orEmpty()
        val dispText = rendered.getOrNull(local).orEmpty()
        if (origText.isEmpty() || dispText.isEmpty()) return@forEach
        var s = segment.startOffset.coerceIn(0, dispText.length)
        var e = segment.endOffset.coerceIn(s, dispText.length)
        if (e <= s) return@forEach
        val translated = displayIsTranslation && dispText != origText
        if (translated) {
            val origLen = origText.length
            val ns = (s.toLong() * origLen / dispText.length).toInt().coerceIn(0, origLen)
            val ne = (e.toLong() * origLen / dispText.length).toInt().coerceIn(ns, origLen)
            s = ns
            e = ne
            if (e <= s) return@forEach
        }
        val globalStart = part.start + s
        val globalEnd = part.start + e
        segments += SelectionSegment(
            paragraphIndex = part.paragraphIndex,
            startOffset = globalStart,
            endOffset = globalEnd,
            quote = origText.substring(s, e),
            displayLength = -1,
        )
    }
    return ReaderSelection.of(segments) ?: selection
}

/** 原文章节原文坐标选区 → 当前片段内的显示坐标选区，用于把跨片选区画到新片段上。 */
internal fun globalOriginalSelectionToLocal(
    global: ReaderSelection,
    context: SliceContext,
    rendered: List<String>,
    original: List<String>,
    displayIsTranslation: Boolean,
): ReaderSelection? {
    val segments = ArrayList<SelectionSegment>(global.segments.size)
    global.segments.forEach { segment ->
        val local = context.toLocalParagraph(segment.paragraphIndex) ?: return@forEach
        val part = context.part(local) ?: return@forEach
        val origText = original.getOrNull(local).orEmpty()
        val dispText = rendered.getOrNull(local).orEmpty()
        if (origText.isEmpty() || dispText.isEmpty()) return@forEach
        val a = maxOf(segment.startOffset, part.start)
        val b = minOf(segment.endOffset, part.end)
        if (b <= a) return@forEach
        var ls = a - part.start
        var le = b - part.start
        val translated = displayIsTranslation && dispText != origText
        if (translated) {
            val origLen = origText.length
            val dispLen = dispText.length
            val ns = (ls.toLong() * dispLen / origLen).toInt().coerceIn(0, dispLen)
            val ne = (le.toLong() * dispLen / origLen).toInt().coerceIn(ns, dispLen)
            ls = ns
            le = ne
            if (le <= ls) return@forEach
        }
        ls = ls.coerceIn(0, dispText.length)
        le = le.coerceIn(ls, dispText.length)
        if (le <= ls) return@forEach
        segments += SelectionSegment(
            paragraphIndex = local,
            startOffset = ls,
            endOffset = le,
            quote = dispText.substring(ls, le),
            displayLength = dispText.length,
        )
    }
    return ReaderSelection.of(segments)
}

/** 局部显示选区 → 全局显示坐标（段落号换成原章号、偏移保持屏幕口径）。 */
internal fun localSelectionToGlobalDisplay(
    selection: ReaderSelection,
    context: SliceContext,
): ReaderSelection {
    val segments = selection.segments.map { seg ->
        seg.copy(paragraphIndex = context.toGlobalParagraph(seg.paragraphIndex))
    }
    return ReaderSelection.of(segments) ?: selection
}

internal fun localizeHighlightSpan(
    span: HighlightSpan,
    context: SliceContext,
    chapter: Chapter,
): HighlightSpan? {
    val local = context.toLocalParagraph(span.paragraphIndex) ?: return null
    val part = context.part(local) ?: return null
    val full = chapter.paragraphs.getOrNull(span.paragraphIndex)?.trim().orEmpty()
    val a = maxOf(span.startOffset, part.start)
    val b = minOf(span.endOffset, part.end)
    if (b <= a) return null
    val localQuote = if (a >= 0 && b <= full.length) full.substring(a, b) else span.quote
    return span.copy(
        paragraphIndex = local,
        startOffset = a - part.start,
        endOffset = b - part.start,
        quote = localQuote,
    )
}

/** 由原文章节坐标两端构造一条已归一化的原文坐标选区（`displayLength = -1`）。 */
internal fun globalOriginalSelectionBetween(
    chapter: Chapter,
    startParagraph: Int,
    startOffset: Int,
    endParagraph: Int,
    endOffset: Int,
): ReaderSelection? {
    val paragraphs = chapter.paragraphs
    if (paragraphs.isEmpty()) return null
    val first = startParagraph.coerceIn(0, paragraphs.lastIndex)
    val last = endParagraph.coerceIn(first, paragraphs.lastIndex)
    val segments = ArrayList<SelectionSegment>(last - first + 1)
    for (p in first..last) {
        val text = paragraphs.getOrNull(p)?.trim().orEmpty()
        if (text.isEmpty()) continue
        val from = if (p == first) startOffset.coerceIn(0, text.length) else 0
        val to = if (p == last) endOffset.coerceIn(from, text.length) else text.length
        if (to <= from) continue
        segments += SelectionSegment(p, from, to, text.substring(from, to), -1)
    }
    return ReaderSelection.of(segments)
}

/** 局部显示坐标的锚点偏移（段内显示偏移）→ 原文章节原文偏移，用于进度/来源位置上报。 */
internal fun localOffsetToGlobalSource(
    context: SliceContext,
    localParagraph: Int,
    localOffset: Int,
    displayIsTranslation: Boolean,
    renderedLength: Int,
    originalLength: Int,
): Int {
    val base = context.part(localParagraph)?.start ?: 0
    val scaled = if (displayIsTranslation && renderedLength > 0 && originalLength > 0 && renderedLength != originalLength) {
        (localOffset.toLong() * originalLength / renderedLength).toInt()
    } else {
        localOffset
    }
    return base + scaled.coerceAtLeast(0)
}

/** 库里的原文行内偏移 → 当前片段内的局部偏移（可能落在片段外，由调用方夹取/跳过）。 */
internal fun SliceContext.globalOffsetToLocal(globalParagraph: Int, globalOffset: Int): Pair<Int, Int>? =
    toLocalPoint(globalParagraph, globalOffset)
