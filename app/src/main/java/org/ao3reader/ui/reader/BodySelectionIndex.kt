package org.ao3reader.ui.reader

import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.parsing.SentenceSplitter
import java.text.BreakIterator

internal class BodySelectionIndex(
    text: CharSequence,
    spans: List<ReaderContentSpan>,
    private val profile: String,
    private val styles: List<StyleRun> = emptyList(),
) {
    private data class Id(val paragraph: Int, val chunk: Int, val layer: HighlightAnchorLayer)

    private inner class Block(val span: ReaderContentSpan, paragraph: Int) {
        val id = Id(paragraph, contentKeyParagraphStart(span.key),
            if (span.translated) HighlightAnchorLayer.TRANSLATION else HighlightAnchorLayer.ORIGINAL)
        val locale by lazy(LazyThreadSafetyMode.NONE) {
            ReaderTextComposer.styleAt(styles, span.start)?.textLocale ?: java.util.Locale.getDefault()
        }
        val base = if (span.translated) 0 else id.chunk
        val body by lazy(LazyThreadSafetyMode.NONE) { source.subSequence(span.start, span.end).toString() }
        private val boundaries by lazy(LazyThreadSafetyMode.NONE) {
            BreakIterator.getCharacterInstance(locale).apply { setText(body) }
        }
        val whole by lazy(LazyThreadSafetyMode.NONE) { segment(0, body.length) }

        fun segment(from: Int, to: Int): SelectionSegment {
            val a = if (from == 0 || boundaries.isBoundary(from)) from else boundaries.preceding(from)
            val b = if (to == body.length || boundaries.isBoundary(to)) to else boundaries.following(to)
            val left = (a - 18).coerceAtLeast(0)
            val right = (b + 18).coerceAtMost(body.length)
            val contextStart = if (left > 0 && body[left].isLowSurrogate()) left - 1 else left
            val contextEnd = if (right < body.length && body[right].isLowSurrogate()) right + 1 else right
            return SelectionSegment(
                paragraphIndex = id.paragraph, startOffset = base + a, endOffset = base + b,
                quote = body.substring(a, b), displayLength = body.length, layer = id.layer,
                translationKey = span.key, translationProfile = if (span.translated) profile else "",
                beforeText = body.substring(contextStart, a),
                afterText = body.substring(b, contextEnd),
            )
        }
    }

    private val source = text
    private val blocks = spans.mapNotNull { span ->
        val p = contentKeyParagraph(span.key) ?: return@mapNotNull null
        if (span.start < 0 || span.end <= span.start || span.end > text.length ||
            (span.end == span.start + 1 && text[span.start] == IMAGE_PLACEHOLDER)
        ) return@mapNotNull null
        Block(span, p)
    }
    private val byId = blocks.associateBy { it.id }

    // 原段可能被译文、长段切片拆成多个排版块。仅在搜索目标变化时换算。
    private var cachedHit: HighlightSpan? = null
    private var hitRanges = emptyList<SpanRange>()

    fun searchRanges(hit: HighlightSpan): List<SpanRange> {
        if (cachedHit != hit) {
            cachedHit = hit
            hitRanges = blocks.mapNotNull { block ->
                if (block.span.translated || block.id.paragraph != hit.paragraphIndex) return@mapNotNull null
                val start = maxOf(0, hit.startOffset - block.base)
                val end = minOf(block.span.end - block.span.start, hit.endOffset - block.base)
                if (start < end) SpanRange(block.span.start + start, block.span.start + end) else null
            }
        }
        return hitRanges
    }

    private fun SelectionSegment.id() = Id(paragraphIndex, contentKeyParagraphStart(translationKey), layer)

    private fun firstAfter(offset: Int): Int {
        var lo = 0
        var hi = blocks.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (blocks[mid].span.end <= offset) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun blockAt(offset: Int): Block? {
        val index = firstAfter(offset)
        return blocks.getOrNull(index)?.takeIf { it.span.start <= offset }
            ?: blocks.getOrNull(index - 1)?.takeIf { it.span.end == offset }
    }

    fun sentence(offset: Int): ReaderSelection? {
        val block = blockAt(offset) ?: return null
        val sentence = SentenceSplitter.sentenceRangeAt(block.body, offset - block.span.start)
        if (sentence.length <= 0) return null
        val piece = block.segment(sentence.start, sentence.endExclusive)
        return if (piece.quote.isBlank()) null else ReaderSelection.of(listOf(piece))
    }

    fun word(offset: Int): ReaderSelection? {
        val block = blockAt(offset) ?: return null
        val local = offset - block.span.start
        if (local !in block.body.indices) return null
        val span = WordBoundaryResolver.wordAt(block.body, local, block.locale) ?: return null
        val piece = block.segment(span.from, span.to)
        return if (piece.quote.isBlank()) null else ReaderSelection.of(listOf(piece))
    }

    fun wordsIn(
        selection: ReaderSelection,
        layer: HighlightAnchorLayer,
        limit: Int = MAX_CANDIDATES,
    ): List<String> {
        val out = LinkedHashSet<String>()
        for (segment in selection.segments) {
            if (segment.layer != layer) continue
            val block = byId[segment.id()] ?: continue
            val start = (segment.startOffset - block.base).coerceIn(0, block.body.length)
            val end = (segment.endOffset - block.base).coerceIn(start, block.body.length)
            if (start >= end) continue
            WordBoundaryResolver.wordsIn(block.body, start, end, limit - out.size, block.locale).forEach { out += it }
            if (out.size >= limit) break
        }
        return out.take(limit)
    }

    companion object {
        const val MAX_CANDIDATES = 20
    }

    /** 只遍历当前页/视口覆盖的段落，避免在每帧逐段反查整章的行号。 */
    fun visibleIndices(selection: ReaderSelection, from: Int, to: Int): IntRange {
        if (from >= to) return IntRange.EMPTY
        val begin = firstAfter(from)
        val first = blocks.getOrNull(begin) ?: return IntRange.EMPTY
        if (first.span.start >= to) return IntRange.EMPTY
        val end = firstAfter(to - 1)
        val last = blocks[if (end == blocks.size || blocks[end].span.start >= to) end - 1 else end]
        fun lowerBound(paragraph: Int): Int {
            var lo = 0
            var hi = selection.segments.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (selection.segments[mid].paragraphIndex < paragraph) lo = mid + 1 else hi = mid
            }
            return lo
        }
        return lowerBound(first.id.paragraph) until lowerBound(last.id.paragraph + 1)
    }

    fun firstOffset(selection: ReaderSelection): Int? =
        selection.segments.firstNotNullOfOrNull { range(it)?.from }

    fun range(segment: SelectionSegment): SpanRange? {
        val id = segment.id()
        // 只有旧的临时显示坐标可能未标层，且仅译文排版中必须逐字相同才接受。
        val block = byId[id] ?: if (segment.translationKey.isEmpty() && segment.displayLength > 0) {
            byId[id.copy(layer = HighlightAnchorLayer.TRANSLATION)]?.takeIf {
                it.body.length == segment.displayLength && it.body.startsWith(segment.quote, segment.startOffset)
            } ?: return null
        } else return null
        val start = segment.startOffset - block.base
        val end = segment.endOffset - block.base
        if (start < 0 || end <= start || end > block.span.end - block.span.start) return null
        if (segment.translationKey.isNotEmpty() && segment.translationKey != block.span.key) return null
        if (end - start != segment.quote.length || !block.body.startsWith(segment.quote, start)) return null
        return SpanRange(block.span.start + start, block.span.start + end)
    }

    fun savedRange(mark: HighlightSpan): SpanRange? {
        val id = Id(mark.paragraphIndex, contentKeyParagraphStart(mark.translationKey), mark.layer)
        val block = byId[id] ?: return null
        val translated = mark.layer == HighlightAnchorLayer.TRANSLATION
        if (translated && mark.translationKey.isNotEmpty() &&
            mark.translationKey.substringAfter(':') != block.span.key.substringAfter(':')
        ) return null
        val quote = (if (translated) mark.translationQuote else mark.quote) ?: return null
        val offset = if (translated) mark.translationStartOffset ?: return null else mark.startOffset - block.base
        val expected = if (translated && mark.translationProfile != profile) -1 else offset
        val at = locateExcerpt(block.body, quote, expected, mark.beforeText, mark.afterText) ?: return null
        return SpanRange(block.span.start + at, block.span.start + at + quote.length)
    }

    fun edge(forward: Boolean): Int = if (forward) source.length else 0

    fun entry(forward: Boolean): Int? = if (forward) blocks.firstOrNull()?.span?.start?.plus(1)
        else blocks.lastOrNull()?.span?.end?.minus(1)

    fun drag(active: ReaderSelection, role: DragRole, offset: Int, allowCollapse: Boolean = true): DragOutcome {
        if (role == DragRole.None || blocks.isEmpty() || active.segments.isEmpty()) return DragOutcome.Unchanged
        val fixed = if (role == DragRole.End) active.segments.first() else active.segments.last()
        val fixedRange = range(fixed)
        val first = blocks.first().id
        val last = blocks.last().id
        fun SelectionSegment.before(id: Id) = paragraphIndex < id.paragraph ||
            (paragraphIndex == id.paragraph && contentKeyParagraphStart(translationKey) < id.chunk)
        fun SelectionSegment.after(id: Id) = paragraphIndex > id.paragraph ||
            (paragraphIndex == id.paragraph && contentKeyParagraphStart(translationKey) > id.chunk)
        val anchor = when {
            fixedRange != null -> if (role == DragRole.End) fixedRange.from else fixedRange.to
            fixed.before(first) -> -1
            fixed.after(last) -> source.length + 1
            else -> return DragOutcome.Unchanged
        }
        val from = minOf(anchor, offset)
        val to = maxOf(anchor, offset)
        val pieces = ArrayList<SelectionSegment>()
        if (anchor < 0) pieces.addAll(active.segments.takeWhile { it.before(first) })
        for (i in firstAfter(from) until blocks.size) {
            val block = blocks[i]
            if (block.span.start >= to) break
            val a = maxOf(block.span.start, from)
            val b = minOf(block.span.end, to)
            if (a >= b) continue
            pieces += if (a == block.span.start && b == block.span.end) block.whole
                else block.segment(a - block.span.start, b - block.span.start)
        }
        if (anchor > source.length) pieces.addAll(active.segments.takeLastWhile { it.after(last) })
        val next = ReaderSelection.of(pieces)?.takeUnless { pieces.all { it.quote.isBlank() } }
            ?: return if (allowCollapse) DragOutcome.Collapsed else DragOutcome.Unchanged
        val newRole = if (offset < anchor) DragRole.Start else DragRole.End
        return if (next == active && role == newRole) DragOutcome.Unchanged else DragOutcome.Move(next, newRole)
    }
}

/** 引文唯一时可随重排移动；重复引文必须由上下文消歧。 */
internal fun locateExcerpt(body: String, quote: String, offset: Int, before: String = "", after: String = ""): Int? {
    if (quote.isEmpty() || quote.length > body.length) return null
    fun contextMatches(at: Int): Boolean =
        body.regionMatches(at - before.length, before, 0, before.length) &&
            body.regionMatches(at + quote.length, after, 0, after.length)
    if (offset in 0..body.length - quote.length && body.startsWith(quote, offset) && contextMatches(offset)) return offset
    val first = body.indexOf(quote)
    if (first < 0) return null
    if (body.indexOf(quote, first + 1) < 0) return first
    var candidate: Int? = null
    var at = first
    while (at >= 0) {
        if (contextMatches(at)) {
            if (candidate != null) return null
            candidate = at
        }
        at = body.indexOf(quote, at + 1)
    }
    return candidate
}
