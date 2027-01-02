package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings

internal class CachedReaderChapter(val chapter: Chapter) {
    val items = chapterTranslationItems(chapter)
    val texts = mutableMapOf<String, String>()
    private val checkedSections = mutableSetOf<Pair<Int, Int>>()

    fun cacheChecked(targetChars: Int, section: TranslationSection): Boolean =
        (targetChars to section.index) in checkedSections

    fun markCacheChecked(targetChars: Int, section: TranslationSection) {
        checkedSections += targetChars to section.index
    }

    val complete get() = items.all { !texts[it.key].isNullOrBlank() }

    fun completeSnapshot(): Map<String, ParagraphTranslation>? = if (complete) {
        items.associate { item -> item.key to ParagraphTranslation(text = texts.getValue(item.key)) }
    } else null

    private var sectionTarget = -1
    private var sectionCache: List<TranslationSection> = emptyList()

    /** 按 [targetChars] 切出的小节；同一目标字数只算一次。 */
    fun sections(targetChars: Int = TranslationSections.TARGET_CHARS): List<TranslationSection> {
        if (targetChars != sectionTarget) {
            val index = ChapterSliceIndexCache.indexOf(chapter)
            sectionCache = index.slices.flatMap { slice ->
                val keys = slice.relevantTranslationKeys(chapter)
                val sliceItems = items.filter { it.key in keys }
                // 先按原规则分节，再把章首内容移到正文前，避免改变末节平衡和 AI 缓存上下文。
                val (front, rest) = TranslationSections.split(sliceItems, targetChars).partition {
                    when (it.items.first().field) {
                        "chapter_title", "chapter_summary", "chapter_notes" -> true
                        else -> false
                    }
                }
                (front + rest).map { it.copy(sliceIndex = slice.index) }
            }.mapIndexed { i, section -> section.copy(index = i) }
            sectionTarget = targetChars
        }
        return sectionCache
    }

    fun isReady(section: TranslationSection): Boolean =
        section.items.all { !texts[it.key].isNullOrBlank() }

    fun readySnapshot(targetChars: Int): Map<String, ParagraphTranslation>? {
        val ready = sections(targetChars).filter { isReady(it) }.flatMap { it.items }
        if (ready.isEmpty()) return null
        return ready.associate { item -> item.key to ParagraphTranslation(text = texts.getValue(item.key)) }
    }

    /** 可见小节按阅读顺序优先，接着向后翻译，最后从章首补齐前文。 */
    fun orderedSections(
        targetChars: Int,
        visibleKeys: Set<String>,
        anchorParagraph: Int,
    ): List<TranslationSection> {
        val plan = sections(targetChars)
        val (visible, pending) = plan.partition { section -> section.items.any { it.key in visibleKeys } }
        val start = visible.firstOrNull()?.index ?: if (anchorParagraph > 0) {
            plan.firstOrNull { section ->
                section.items.any { it.field == "paragraph" && it.paragraphIndex >= anchorParagraph }
            }?.index
        } else null
        if (start == null) return plan
        val (forward, earlier) = pending.partition { it.index >= start }
        return visible + forward + earlier
    }

    fun requestsFor(
        section: TranslationSection,
        config: TranslationSettings,
    ): Sequence<List<ReaderTranslationItem>> = sequence {
        val (paragraphLimit, charLimit) = batchLimits(config)
        var batch = ArrayList<ReaderTranslationItem>()
        var chars = 0
        section.items.forEach { item ->
            if (!texts[item.key].isNullOrBlank()) return@forEach
            val cost = TranslationSections.charCount(item.text)
            if (batch.isNotEmpty() && (batch.size >= paragraphLimit || chars + cost > charLimit)) {
                yield(batch)
                batch = ArrayList()
                chars = 0
            }
            batch += item
            chars += cost
            if (batch.size >= paragraphLimit) {
                yield(batch)
                batch = ArrayList()
                chars = 0
            }
        }
        if (batch.isNotEmpty()) yield(batch)
    }

    companion object {
        /** 与仓库层保持一致的单批上限：AI 单批更大，免费源沿用原上限。 */
        fun batchLimits(config: TranslationSettings): Pair<Int, Int> {
            val ai = config.provider == TranslationProviderType.AI
            val paragraphs = when (config.provider) {
                TranslationProviderType.AI -> config.aiBatchParagraphs.coerceIn(1, 64)
                TranslationProviderType.BING, TranslationProviderType.TENCENT ->
                    config.batchParagraphs.coerceIn(1, 32)
                else -> 1
            }
            val characters = if (ai) config.aiBatchCharacters.coerceIn(200, 16000)
            else config.batchCharacters.coerceIn(200, 8000)
            return paragraphs to characters
        }
    }
}
