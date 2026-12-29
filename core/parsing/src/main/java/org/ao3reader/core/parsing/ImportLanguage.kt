package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedChapter
import org.ao3reader.core.model.WorkLanguagePolicy
import org.ao3reader.core.model.isImageParagraph

/** Resolve missing import metadata using story text only. */
internal object ImportLanguage {
    private const val SAMPLE_LIMIT = 12000

    fun resolve(metadata: String?, chapters: List<ParsedChapter>): String {
        if (WorkLanguagePolicy.layoutTag(metadata) != null) return metadata.orEmpty()
        val sample = StringBuilder()
        // Spread the sample across chapters so a long opening does not dominate.
        val step = (chapters.size / 12).coerceAtLeast(1)
        val selected = chapters.indices.step(step).take(12)
        val budget = (SAMPLE_LIMIT / selected.size.coerceAtLeast(1))
        for (index in selected) {
            var remaining = budget
            for (paragraph in chapters[index].paragraphs) {
                if (remaining <= 0) break
                if (paragraph.isImageParagraph()) continue
                val part = paragraph.take(remaining)
                sample.append(part).append(' ')
                remaining -= part.length + 1
            }
        }
        return infer(sample)
    }

    fun infer(text: CharSequence): String {
        val sample = text.take(SAMPLE_LIMIT)
        val letters = sample.count { it.isLetter() }
        if (letters < 8) return ""
        val route = WorkLanguagePolicy.bodyLayoutTag(sample) ?: return ""
        if (route == "en") {
            // Latin script alone cannot distinguish English from other languages.
            val words = Regex("[A-Za-z]+").findAll(sample).map { it.value.lowercase() }.toList()
            val hits = words.count { it in ENGLISH_WORDS }
            if (hits < 2 || hits * 12 < words.size) return ""
        }
        return route
    }

    private val ENGLISH_WORDS = setOf(
        "the", "and", "to", "of", "in", "was", "were", "he", "she", "they", "his", "her",
        "it", "that", "with", "for", "had", "as", "at", "from", "but", "is", "on", "you",
    )
}
