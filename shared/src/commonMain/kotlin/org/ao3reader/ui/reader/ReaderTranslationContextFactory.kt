package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.translation.ReaderTranslationContext

internal class ReaderTranslationContextFactory(
    private val work: Work?,
    private val chapter: Chapter,
) {
    private val built = HashMap<Int, ReaderTranslationContext>()

    fun forSection(section: TranslationSection): ReaderTranslationContext =
        built.getOrPut(section.index) { build(section) }

    private fun build(section: TranslationSection): ReaderTranslationContext {
        val workTitle = work?.title.orEmpty().trim()
        val chapterTitle = chapter.title.trim()
        val fandoms = work?.fandoms.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_FANDOMS)
        val body = section.items.filter { it.field == "paragraph" }.joinToString("\n") { it.text }
        val haystack = body.ifBlank { section.items.joinToString("\n") { it.text } }.lowercase()
        val characters = matchTags(work?.characters, haystack, MAX_CHARACTERS)
        val relationships = matchTags(work?.relationships, haystack, MAX_RELATIONSHIPS)
        val terms = matchTags(work?.additionalTags, haystack, MAX_TERMS)
        val (previous, next) = neighbors(section)
        return ReaderTranslationContext(
            workTitle = workTitle,
            chapterTitle = chapterTitle,
            fandoms = fandoms,
            characters = characters,
            relationships = relationships,
            terms = terms,
            previousParagraph = previous,
            nextParagraph = next,
        )
    }

    private fun neighbors(section: TranslationSection): Pair<String?, String?> {
        val indices = section.items.filter { it.field == "paragraph" }.map { it.paragraphIndex }
        if (indices.isEmpty()) return null to null
        val paragraphs = chapter.paragraphs
        val previous = indices.minOrNull()?.minus(1)?.let { paragraphs.getOrNull(it) }
            ?.takeUnless { it.isImageParagraph() || chapter.audios.any { audio -> audio.paragraphIndex == indices.minOrNull()?.minus(1) } }
            ?.let { clip(it, MAX_NEIGHBOR_CHARS, keepTail = true) }
        val next = indices.maxOrNull()?.plus(1)?.let { paragraphs.getOrNull(it) }
            ?.takeUnless { it.isImageParagraph() || chapter.audios.any { audio -> audio.paragraphIndex == indices.maxOrNull()?.plus(1) } }
            ?.let { clip(it, MAX_NEIGHBOR_CHARS, keepTail = false) }
        return previous to next
    }

    private fun matchTags(tags: List<String>?, haystack: String, limit: Int): List<String> {
        if (tags.isNullOrEmpty() || haystack.isBlank()) return emptyList()
        return tags.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { appears(it, haystack) }
            .distinct()
            .take(limit)
            .toList()
    }

    private fun appears(tag: String, haystack: String): Boolean {
        val lower = tag.lowercase()
        if (haystack.contains(lower)) return true
        return tag.split('/', '&', ',')
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.length >= MIN_PARTIAL_TAG_CHARS }
            .any { haystack.contains(it) }
    }

    companion object {
        const val MAX_FANDOMS = 6
        const val MAX_CHARACTERS = 12
        const val MAX_RELATIONSHIPS = 12
        const val MAX_TERMS = 8

        /** 邻段最多给多少字（Unicode 码点）。超出的部分按句子边界截掉。 */
        const val MAX_NEIGHBOR_CHARS = 360

        private const val MIN_PARTIAL_TAG_CHARS = 3

        private val SENTENCE_ENDS = charArrayOf('。', '！', '？', '；', '…', '.', '!', '?', ';', '\n')

        internal fun clip(text: String, limit: Int, keepTail: Boolean): String? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val total = countCodePoints(trimmed)
            if (total <= limit) return trimmed
            if (keepTail) {
                val start = charIndexAtCodePoint(trimmed, total - limit)
                val firstEnd = (start until trimmed.length)
                    .firstOrNull { trimmed[it] in SENTENCE_ENDS }
                    ?.plus(1)
                return trimmed.substring((firstEnd ?: start).coerceAtMost(trimmed.length)).trim()
                    .ifBlank { null }
            }
            val end = charIndexAtCodePoint(trimmed, limit)
            val lastEnd = (end - 1 downTo 1)
                .firstOrNull { trimmed[it - 1] in SENTENCE_ENDS }
            return trimmed.substring(0, lastEnd ?: end).trim().ifBlank { null }
        }

        private fun countCodePoints(text: String): Int {
            var count = 0
            var i = 0
            while (i < text.length) {
                i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
                count++
            }
            return count
        }

        private fun charIndexAtCodePoint(text: String, codePointOffset: Int): Int {
            var index = 0
            var count = 0
            while (index < text.length && count < codePointOffset) {
                index += if (text[index].isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) 2 else 1
                count++
            }
            return index
        }
    }
}
