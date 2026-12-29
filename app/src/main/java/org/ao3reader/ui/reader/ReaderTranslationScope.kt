package org.ao3reader.ui.reader

/** Identity is independent of page numbers and of the length of inserted translations. */
data class ReaderContentSpan(
    val key: String,
    val start: Int,
    val end: Int,
    val translated: Boolean = false,
    val sourceLength: Int? = null,
)

data class ReaderContentAnchor(
    val key: String,
    val translated: Boolean,
    val offset: Int,
    val viewportOffsetPx: Int = 0,
    val sourceOffset: Int = if (translated) 0 else offset,
)

data class ReaderTranslationScope(
    val chapterIndex: Int,
    val contentRevision: Int,
    val keys: Set<String>,
    val activate: Boolean,
    val anchor: ReaderContentAnchor? = null,
    val sourcePosition: Pair<Int, Int>? = null,
    val navigationInProgress: Boolean = false,
    /** Only an actual page turn, explicit jump or settled user scroll can admit a new edition. */
    val userNavigation: Boolean = false,
    /** 同一次真实导航的开始与落定共用同一个 epoch；0 表示与导航无关的普通上报。 */
    val navigationEpoch: Long = 0L,
    /** 当前片下标、总片数与片段覆盖的原文章节段落范围（左闭右开；-1 表示未提供）。 */
    val sliceIndex: Int = 0,
    val sliceCount: Int = 1,
    val sliceParagraphStart: Int = -1,
    val sliceParagraphEnd: Int = -1,
    /** 相邻下一片的段落范围，仅用于低优先级预取。 */
    val nextSliceParagraphStart: Int = -1,
    val nextSliceParagraphEnd: Int = -1,
)

internal fun contentKeyParagraph(key: String): Int? =
    key.substringAfter(':').substringBefore('@').toIntOrNull()

/** 超长段子范围键在原文段落内的起始偏移；普通键为 0。 */
internal fun contentKeyParagraphStart(key: String): Int {
    val at = key.indexOf('@')
    if (at < 0) return 0
    val dash = key.indexOf('-', at + 1)
    if (dash <= at + 1) return 0
    return key.substring(at + 1, dash).toIntOrNull()?.coerceAtLeast(0) ?: 0
}

internal data class TranslationNavigationKey(
    val chapterIndex: Int,
    val contentRevision: Int,
    val epoch: Long,
)

internal sealed interface ScopeVerdict {
    data object Started : ScopeVerdict

    data object Stale : ScopeVerdict

    data object Landed : ScopeVerdict
}

internal class TranslationNavigationGate {
    private var pending: TranslationNavigationKey? = null

    val isBlocking: Boolean get() = pending != null

    fun onScope(scope: ReaderTranslationScope): ScopeVerdict {
        val key = TranslationNavigationKey(scope.chapterIndex, scope.contentRevision, scope.navigationEpoch)
        if (scope.navigationInProgress) {
            pending = key
            return ScopeVerdict.Started
        }
        val expected = pending ?: return ScopeVerdict.Landed
        if (key != expected) return ScopeVerdict.Stale
        pending = null
        return ScopeVerdict.Landed
    }

    fun clearPendingFor(chapterIndex: Int) {
        if (pending?.chapterIndex != chapterIndex) pending = null
    }

    fun reset() {
        pending = null
    }
}

internal fun contentAnchorAt(
    spans: List<ReaderContentSpan>,
    offset: Int,
    viewportOffsetPx: Int = 0,
): ReaderContentAnchor? {
    val span = spans.lastOrNull { offset >= it.start && offset < it.end }
        ?: spans.lastOrNull { it.start <= offset }
        ?: spans.firstOrNull()
        ?: return null
    val local = (offset - span.start).coerceIn(0, (span.end - span.start - 1).coerceAtLeast(0))
    val source = if (!span.translated) local else span.sourceLength?.let {
        scaleContentOffset(local, span.end - span.start, it)
    } ?: 0
    return ReaderContentAnchor(span.key, span.translated, local, viewportOffsetPx, source)
}

private fun scaleContentOffset(offset: Int, fromLength: Int, toLength: Int): Int =
    if (fromLength <= 1 || toLength <= 1) 0 else
        ((offset.coerceIn(0, fromLength - 1).toLong() * (toLength - 1)) / (fromLength - 1)).toInt()

internal fun contentOffsetOf(spans: List<ReaderContentSpan>, anchor: ReaderContentAnchor): Int? {
    val exact = spans.firstOrNull { it.key == anchor.key && it.translated == anchor.translated }
    val span = exact ?: spans.firstOrNull { it.key == anchor.key && !it.translated }
        ?: spans.firstOrNull { it.key == anchor.key } ?: return null
    // 译文与原文按段落对应。
    val offset = when {
        exact != null -> anchor.offset
        !span.translated -> anchor.sourceOffset
        span.sourceLength != null -> scaleContentOffset(anchor.sourceOffset, span.sourceLength, span.end - span.start)
        else -> 0
    }
    return span.start + offset.coerceIn(0, (span.end - span.start - 1).coerceAtLeast(0))
}

internal fun visibleContentKeys(spans: List<ReaderContentSpan>, start: Int, end: Int): Set<String> =
    spans.asSequence().filter { it.start < end && it.end > start }.map { it.key }.toSet()

internal fun retainVisibleScope(
    previous: ReaderTranslationScope?,
    scope: ReaderTranslationScope,
): ReaderTranslationScope {
    if (scope.keys.isNotEmpty() || previous == null) return scope
    if (previous.chapterIndex != scope.chapterIndex ||
        previous.contentRevision != scope.contentRevision
    ) {
        return scope
    }
    return previous.copy(
        anchor = scope.anchor ?: previous.anchor,
        sourcePosition = scope.sourcePosition ?: previous.sourcePosition,
        sliceIndex = scope.sliceIndex,
        sliceCount = scope.sliceCount,
        sliceParagraphStart = scope.sliceParagraphStart,
        sliceParagraphEnd = scope.sliceParagraphEnd,
        nextSliceParagraphStart = scope.nextSliceParagraphStart,
        nextSliceParagraphEnd = scope.nextSliceParagraphEnd,
    )
}

/** 持久化进度时只保存原文段落坐标。 */
internal fun sourceProgressAt(spans: List<ReaderContentSpan>, offset: Int): Pair<Int, Int>? {
    val anchor = contentAnchorAt(spans, offset) ?: return null
    val paragraph = contentKeyParagraph(anchor.key)
    // 子范围片段（超长段跨片）的 key 带 `@start-end`：段内偏移要加上片段在原文段内的起点。
    if (paragraph != null) return paragraph to (anchor.sourceOffset + contentKeyParagraphStart(anchor.key))
    val preceding = spans.lastOrNull {
        !it.translated && it.start <= offset && contentKeyParagraph(it.key) != null
    } ?: return 0 to 0
    val para = contentKeyParagraph(preceding.key) ?: return 0 to 0
    val end = (preceding.end - preceding.start - 1).coerceAtLeast(0)
    return para to (contentKeyParagraphStart(preceding.key) + end)
}

/** All methods are called on Main. Repository owns durable caching; this owns UI admission only. */
internal class TranslationViewportSession {
    var generation: Int = -1
        private set
    var chapterIndex: Int = -1
        private set
    var contentRevision: Int = 0
        private set
    var visible: Set<String> = emptySet()
        private set
    private val admitted = mutableSetOf<String>()
    private val available = mutableMapOf<String, ParagraphTranslation>()
    private val displayed = mutableMapOf<String, ParagraphTranslation>()

    fun reset(generation: Int, chapterIndex: Int, revision: Int) {
        this.generation = generation
        this.chapterIndex = chapterIndex
        this.contentRevision = revision
        visible = emptySet()
        admitted.clear()
        available.clear()
        displayed.clear()
    }

    fun update(scope: ReaderTranslationScope): Map<String, ParagraphTranslation> {
        visible = scope.keys
        if (scope.activate) admitted += visible
        displayed.keys.toList().filter { it !in visible && displayed[it]?.text == null }.forEach { displayed.remove(it) }
        // Previously unseen content is activated only by navigation or explicitly enabling translation.
        visible.filter { it in admitted }.forEach { key -> available[key]?.let { displayed[key] = it } }
        return displayed.toMap()
    }

    fun needed(): Set<String> = visible.filterTo(linkedSetOf()) {
        it in admitted && available[it] == null
    }

    fun wants(key: String): Boolean = key in visible && key in admitted
    fun cached(key: String): Boolean = available[key] != null

    fun accept(key: String, value: ParagraphTranslation, prefetch: Boolean): Map<String, ParagraphTranslation> {
        if (!value.loading) available[key] = value
        // Prefetch may have become a visible request while waiting for its permit.
        if (wants(key) || (!prefetch && displayed[key]?.text != null)) displayed[key] = value
        return displayed.toMap()
    }

    fun retryVisible() {
        visible.forEach { key ->
            if (available[key]?.error != null) { available.remove(key); displayed.remove(key) }
        }
    }
}
