package org.ao3reader.ui.reader

import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

import org.ao3reader.core.model.Chapter

const val CHAPTER_SLICE_TARGET_CHARS = 60_000
const val CHAPTER_SLICE_RULE_VERSION = 3

/** 前/后附加内容占满一片预算时，正文片至少保留这么多字符，避免出现无意义的 0 字符正文片。 */
private const val CHAPTER_SLICE_MIN_BODY_CHARS = 1_000

/** 片段里的一段原文：[paragraphIndex] 是 `Chapter.paragraphs` 的全局下标，偏移相对 `trim()` 后的原文。 */
data class SliceParagraph(
    val paragraphIndex: Int,
    val start: Int,
    val end: Int,
) {
    val length: Int get() = end - start
}

/** 正文统计里的一段文本区间，[endExclusive] 为半开区间。 */
data class TextChunk(val start: Int, val endExclusive: Int) {
    val length: Int get() = endExclusive - start
}

data class ChapterSlice(
    val index: Int,
    val paragraphStart: Int,
    val paragraphEnd: Int,
    val startOffsetInParagraph: Int,
    val endOffsetInParagraph: Int,
    val includesTitle: Boolean,
    val includesSummary: Boolean,
    val includesNotes: Boolean,
    val includesEndNotes: Boolean,
    val includesAfterword: Boolean,
    val charCount: Int,
    val ruleVersion: Int,
    val contentVersion: Int,
    val parts: List<SliceParagraph>,
) {
    val paragraphCount: Int get() = parts.size
    val hasBody: Boolean get() = parts.isNotEmpty()
    /** 片段首段在原章节里的段内起点；多段片段首段总是从 0 开始。 */
    val firstPartStart: Int get() = parts.firstOrNull()?.start ?: 0
}

data class ChapterSliceIndex(
    val ruleVersion: Int,
    val contentVersion: Int,
    val slices: List<ChapterSlice>,
) {
    val isMultiSlice: Boolean get() = slices.size > 1
    val sliceCount: Int get() = slices.size

    /** 缓存身份：正文版本 + 规则版本 + 切片数；任何一项变化都意味着边界可能过期。 */
    val key: String get() = "$ruleVersion:$contentVersion:${slices.size}"

    fun sliceForParagraph(paragraph: Int): Int = sliceForPosition(paragraph, 0)

    fun sliceForPosition(paragraph: Int, offsetInParagraph: Int = 0): Int {
        if (slices.isEmpty()) return 0
        val safeParagraph = paragraph.coerceAtLeast(0)
        for ((index, slice) in slices.withIndex()) {
            if (!slice.hasBody) continue
            val parts = slice.parts
            val first = parts.first()
            val last = parts.last()
            if (safeParagraph < first.paragraphIndex || safeParagraph > last.paragraphIndex) continue
            val part = parts.firstOrNull { it.paragraphIndex == safeParagraph } ?: continue
            val clamped = offsetInParagraph.coerceAtLeast(0)
            if (clamped in part.start..part.end) {
                // 恰好在片段结尾且后面还有同一段的下一个片段：交给后一片。
                if (clamped == part.end && part.end > part.start) {
                    val nextStartsHere = slices.getOrNull(index + 1)?.parts?.firstOrNull()
                    if (nextStartsHere != null &&
                        nextStartsHere.paragraphIndex == part.paragraphIndex &&
                        nextStartsHere.start == part.end
                    ) {
                        continue
                    }
                }
                return index
            }
        }
        if (safeParagraph < (slices.firstOrNull { it.hasBody }?.paragraphStart ?: 0)) {
            return slices.indexOfFirst { it.hasBody }.coerceAtLeast(0)
        }
        return slices.indexOfLast { it.hasBody }.coerceAtLeast(0)
    }

    /** 片段入口的原文章节坐标。第一片返回段落 0 的起点（标题/前注在片内排在正文前）。 */
    fun sliceStartPosition(sliceIndex: Int): Pair<Int, Int> {
        val slice = slices.getOrNull(sliceIndex.coerceIn(0, (slices.size - 1).coerceAtLeast(0)))
            ?: return 0 to 0
        if (!slice.hasBody) {
            // 无正文片段（超长前注 / 后记）：用相邻正文片段的边界作为进度坐标。
            val next = slices.drop(slice.index + 1).firstOrNull { it.hasBody }
            if (next != null) return next.paragraphStart to next.firstPartStart
            val prev = slices.take(slice.index).lastOrNull { it.hasBody }
            if (prev != null) return prev.paragraphEnd to 0
            return 0 to 0
        }
        return slice.parts.first().paragraphIndex to slice.parts.first().start
    }

    fun toGlobalPoint(slice: ChapterSlice, localParagraph: Int, localOffset: Int): Pair<Int, Int> {
        val part = slice.parts.getOrNull(localParagraph) ?: return 0 to 0
        return part.paragraphIndex to (part.start + localOffset.coerceAtLeast(0))
    }

    fun toLocalPoint(slice: ChapterSlice, globalParagraph: Int, globalOffset: Int): Pair<Int, Int>? {
        val local = slice.parts.indexOfFirst { it.paragraphIndex == globalParagraph }
        if (local < 0) return null
        val part = slice.parts[local]
        if (globalOffset < part.start || globalOffset > part.end) return null
        return local to (globalOffset - part.start)
    }
}

/** 切片索引缓存：同一章对象版本（hashCode）只算一次，跨 View / 跨模式共享，容量固定。 */
internal object ChapterSliceIndexCache {
    private const val MAX_ENTRIES = 6
    private val lock = PlatformLock()
    private val entries = LinkedHashMap<Int, ChapterSliceIndex>()

    fun indexOf(chapter: Chapter): ChapterSliceIndex = lock.withSync {
        val version = chapter.hashCode()
        val hit = entries[version]
        if (hit != null && hit.contentVersion == version) return hit
        val built = ChapterSlicer.index(chapter)
        while (entries.size >= MAX_ENTRIES && entries.isNotEmpty()) {
            entries.remove(entries.keys.first())
        }
        entries[version] = built
        built
    }

    fun clear() = lock.withSync { entries.clear() }
}

internal fun chunkCacheIndex(paragraphIndex: Int, chunkIndex: Int): Int =
    -(((paragraphIndex.toLong() * 512L) + chunkIndex + 1L)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .coerceAtLeast(1L)).toInt()

fun ChapterSlice.relevantTranslationKeys(chapter: Chapter): Set<String> {
    val out = LinkedHashSet<String>()
    val prefix = "${chapter.index}:"
    if (includesTitle) out += "${prefix}title"
    if (includesSummary) chapter.summaryParagraphs.indices.forEach { out += "${prefix}summary:$it" }
    if (includesNotes) chapter.notesParagraphs.indices.forEach { out += "${prefix}note:$it" }
    parts.forEach { part ->
        val text = chapter.paragraphs.getOrNull(part.paragraphIndex).orEmpty()
        val partial = part.start > 0 || part.end < text.length
        out += if (partial) "${prefix}${part.paragraphIndex}@${part.start}-${part.end}" else "${prefix}${part.paragraphIndex}"
    }
    if (includesEndNotes) chapter.endNotesParagraphs.indices.forEach { out += "${prefix}endnote:$it" }
    if (includesAfterword) chapter.afterwordParagraphs.indices.forEach { out += "${prefix}afterword:$it" }
    return out
}

class SliceContext(val index: ChapterSliceIndex, val slice: ChapterSlice) {
    val sliceIndex: Int get() = slice.index
    val sliceCount: Int get() = index.sliceCount
    val paragraphCount: Int get() = slice.parts.size
    val baseParagraph: Int get() = slice.parts.firstOrNull()?.paragraphIndex ?: slice.paragraphStart

    fun part(localParagraph: Int): SliceParagraph? = slice.parts.getOrNull(localParagraph)

    fun toGlobalParagraph(localParagraph: Int): Int =
        slice.parts.getOrNull(localParagraph)?.paragraphIndex ?: (baseParagraph + localParagraph)

    fun toGlobalOffset(localParagraph: Int, localOffset: Int): Int =
        (slice.parts.getOrNull(localParagraph)?.start ?: 0) + localOffset.coerceAtLeast(0)

    fun toLocalParagraph(globalParagraph: Int): Int? =
        slice.parts.indexOfFirst { it.paragraphIndex == globalParagraph }.takeIf { it >= 0 }

    fun toLocalPoint(globalParagraph: Int, globalOffset: Int): Pair<Int, Int>? =
        index.toLocalPoint(slice, globalParagraph, globalOffset)

    fun toGlobal(localParagraph: Int, localOffset: Int): Pair<Int, Int> =
        index.toGlobalPoint(slice, localParagraph, localOffset)
}

internal object ChapterSlicer {

    fun index(chapter: Chapter): ChapterSliceIndex {
        val paragraphs = chapter.paragraphs
        val front = buildString {
            if (chapter.title.isNotBlank()) append(chapter.title.trim())
            chapter.summaryParagraphs.forEach { append(it) }
            chapter.notesParagraphs.forEach { append(it) }
        }.length
        val tail = buildString {
            chapter.endNotesParagraphs.forEach { append(it) }
            chapter.afterwordParagraphs.forEach { append(it) }
        }.length
        return slice(paragraphs, front, tail, chapter.hashCode())
    }

    fun slice(
        paragraphs: List<String>,
        frontMatterChars: Int,
        tailMatterChars: Int,
        contentVersion: Int,
        targetChars: Int = CHAPTER_SLICE_TARGET_CHARS,
    ): ChapterSliceIndex {
        val target = targetChars.coerceAtLeast(64)
        if (paragraphs.isEmpty()) {
            return ChapterSliceIndex(
                CHAPTER_SLICE_RULE_VERSION,
                contentVersion,
                listOf(
                    ChapterSlice(
                        index = 0,
                        paragraphStart = 0,
                        paragraphEnd = 0,
                        startOffsetInParagraph = 0,
                        endOffsetInParagraph = 0,
                        includesTitle = true,
                        includesSummary = true,
                        includesNotes = true,
                        includesEndNotes = true,
                        includesAfterword = true,
                        charCount = 0,
                        ruleVersion = CHAPTER_SLICE_RULE_VERSION,
                        contentVersion = contentVersion,
                        parts = emptyList(),
                    ),
                ),
            )
        }

        // 把正文展开成「切片单元」：普通段落整段一个单元；超长段按句子边界拆成多个独立单元。
        val units = ArrayList<Unit>(paragraphs.size)
        paragraphs.forEachIndexed { index, text ->
            if (text.length > target) {
                paragraphChunks(text, target).forEach { chunk ->
                    units += Unit(
                        SliceParagraph(index, chunk.start, chunk.endExclusive),
                        standalone = true,
                    )
                }
            } else {
                units += Unit(SliceParagraph(index, 0, text.length), standalone = false)
            }
        }

        val headerOnly = frontMatterChars >= target
        val tailOnly = tailMatterChars >= target
        val firstBudget = (target - frontMatterChars).let {
            if (headerOnly) target else it.coerceAtLeast(minOf(CHAPTER_SLICE_MIN_BODY_CHARS, target))
        }
        val lastBudget = (target - tailMatterChars).let {
            if (tailOnly) target else it.coerceAtLeast(minOf(CHAPTER_SLICE_MIN_BODY_CHARS, target))
        }

        val drafts = ArrayList<Draft>()
        if (headerOnly) drafts += Draft(ArrayList(), 0)
        var current = ArrayList<SliceParagraph>()
        var currentChars = 0

        fun flush() {
            if (current.isEmpty()) return
            drafts += Draft(ArrayList(current), currentChars)
            current = ArrayList()
            currentChars = 0
        }

        units.forEach { unit ->
            if (unit.standalone) {
                flush()
                drafts += Draft(arrayListOf(unit.part), unit.part.length)
                return@forEach
            }
            val budget = if (drafts.isEmpty() || (drafts.size == 1 && drafts[0].parts.isEmpty())) firstBudget else target
            if (current.isNotEmpty() && currentChars >= budget) flush()
            current += unit.part
            currentChars += unit.part.length
        }
        flush()

        if (tailOnly) drafts += Draft(ArrayList(), 0)

        // 尾注/后记特别长时，把最后一片的尾部段落拆到新的尾片，避免尾片被附加内容撑得过大。
        if (!tailOnly && drafts.isNotEmpty()) {
            while (true) {
                val last = drafts.last()
                if (last.parts.size <= 1 || last.chars <= lastBudget) break
                val moved = last.parts.removeAt(last.parts.size - 1)
                val movedChars = moved.length
                last.chars -= movedChars
                val previous = drafts.getOrNull(drafts.size - 2)
                if (previous != null && previous.parts.isNotEmpty() && previous.chars + movedChars <= target) {
                    previous.parts += moved
                    previous.chars += movedChars
                } else {
                    drafts += Draft(arrayListOf(moved), movedChars)
                }
            }
        }

        val slices = ArrayList<ChapterSlice>(drafts.size)
        drafts.forEachIndexed { sliceIndex, draft ->
            val parts = draft.parts
            val first = parts.firstOrNull()
            val last = parts.lastOrNull()
            val isFirst = sliceIndex == 0
            val isLast = sliceIndex == drafts.lastIndex
            slices += ChapterSlice(
                index = sliceIndex,
                paragraphStart = first?.paragraphIndex ?: run {
                    // 无正文片段：前注片从 0 开始，尾注片从正文末尾开始。
                    if (isFirst) 0 else paragraphs.size
                },
                paragraphEnd = last?.paragraphIndex?.plus(1) ?: run {
                    if (isFirst) 0 else paragraphs.size
                },
                startOffsetInParagraph = first?.start ?: 0,
                endOffsetInParagraph = last?.end ?: 0,
                includesTitle = isFirst,
                includesSummary = isFirst,
                includesNotes = isFirst,
                includesEndNotes = isLast,
                includesAfterword = isLast,
                charCount = draft.chars,
                ruleVersion = CHAPTER_SLICE_RULE_VERSION,
                contentVersion = contentVersion,
                parts = parts,
            )
        }
        return ChapterSliceIndex(CHAPTER_SLICE_RULE_VERSION, contentVersion, slices)
    }

    fun paragraphChunks(text: String, target: Int = CHAPTER_SLICE_TARGET_CHARS): List<TextChunk> {
        val length = text.length
        if (length <= target) return listOf(TextChunk(0, length))
        val out = ArrayList<TextChunk>((length + target - 1) / target + 1)
        var pos = 0
        while (pos < length) {
            if (length - pos <= target) {
                out += TextChunk(pos, length)
                break
            }
            val limit = pos + target
            val lower = pos + target / 2
            val cut = findSentenceCut(text, lower, limit)
                ?: findSafeCut(text, pos, limit)
                ?: nextSafeBoundary(text, limit, length)
            if (cut <= pos) {
                out += TextChunk(pos, nextSafeBoundary(text, pos + 1, length))
                pos = out.last().endExclusive
            } else {
                out += TextChunk(pos, cut)
                pos = cut
            }
        }
        return out
    }

    /** 在 `[lower, limit]` 内找离 limit 最近的句子边界（返回边界后的下标）。 */
    private fun findSentenceCut(text: String, lower: Int, limit: Int): Int? {
        var i = limit.coerceAtMost(text.length - 1)
        while (i >= lower) {
            val end = sentenceBoundaryEndingAt(text, i)
            if (end != null && end in (lower + 1)..limit) return end
            i--
        }
        return null
    }

    private fun sentenceBoundaryEndingAt(text: String, index: Int): Int? {
        var i = index
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return null
        while (i >= 0 && text[i] in SENTENCE_CLOSERS) i--
        if (i < 0) return null
        if (text[i] !in SENTENCE_ENDINGS) return null
        if (text[i] == '.') {
            val prev = if (i > 0) text[i - 1] else ' '
            if (prev == '.' || prev.isDigit()) return null
        }
        return index + 1
    }

    /** 在 `(pos, limit]` 内向前找最近的合法字符簇边界。 */
    private fun findSafeCut(text: String, pos: Int, limit: Int): Int? {
        var i = limit.coerceAtMost(text.length)
        while (i > pos) {
            if (isSafeBoundary(text, i)) return i
            i--
        }
        if (isSafeBoundary(text, pos + 1)) return pos + 1
        return null
    }

    private fun nextSafeBoundary(text: String, from: Int, length: Int): Int {
        var i = from.coerceAtLeast(1).coerceAtMost(length)
        while (i < length && !isSafeBoundary(text, i)) i++
        return i.coerceAtLeast(1).coerceAtMost(length)
    }

    internal fun isSafeBoundary(text: String, index: Int): Boolean {
        if (index <= 0 || index >= text.length) return true
        val before = text[index - 1]
        val after = text[index]
        if (before.isHighSurrogate() && after.isLowSurrogate()) return false
        if (before == '\r' && after == '\n') return false
        if (before == ZWJ || after == ZWJ) return false
        if (after == ZWJ || after == VARIATION_SELECTOR_16) return false
        if (after in EMOJI_MODIFIERS) return false
        when (after.category) {
            CharCategory.NON_SPACING_MARK,
            CharCategory.COMBINING_SPACING_MARK,
            CharCategory.ENCLOSING_MARK,
            -> return false
            else -> Unit
        }
        return true
    }

    private class Unit(val part: SliceParagraph, val standalone: Boolean)

    private class Draft(val parts: ArrayList<SliceParagraph>, var chars: Int)

    private const val ZWJ = '\u200D'
    private const val VARIATION_SELECTOR_16 = '\uFE0F'
    private val EMOJI_MODIFIERS = '\uFE0E'..'\uFE0F'
    private val SENTENCE_ENDINGS = setOf('。', '！', '？', '!', '?', '…', '；', ';', '.', '．')
    private val SENTENCE_CLOSERS = setOf('”', '’', '」', '』', '）', ')', '】', '》', '"', '\'', ']', '—')
}
