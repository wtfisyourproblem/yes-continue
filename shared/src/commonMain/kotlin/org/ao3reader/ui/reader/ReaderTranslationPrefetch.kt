package org.ao3reader.ui.reader

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.ao3reader.core.data.repository.TranslationLane
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.Work

internal class ReaderTranslationPrefetch(
    private val translation: TranslationRepository,
) {

    suspend fun prefetch(
        work: Work,
        chapter: Chapter,
        settings: TranslationSettings,
        aiApiKey: String,
        workId: Long,
        shouldPersist: suspend () -> Boolean = { true },
    ) {
        val entries = CachedReaderChapter(chapter)
        if (entries.items.isEmpty()) return
        val targetChars = settings.sectionCharacters
        val (_, charLimit) = CachedReaderChapter.batchLimits(settings)
        val contextFactory = ReaderTranslationContextFactory(work, chapter)
        for (section in entries.sections(targetChars)) {
            currentCoroutineContext().ensureActive()
            for (batch in entries.requestsFor(section, settings)) {
                currentCoroutineContext().ensureActive()
                val result = translation.translateReaderBatch(
                    texts = batch.associate { it.index to it.text },
                    settings = settings,
                    aiApiKey = aiApiKey,
                    workId = workId,
                    chapterIndex = chapter.index,
                    fieldType = batch.first().field,
                    context = contextFactory.forSection(section),
                    beforeRequest = {},
                    lane = TranslationLane.BULK,
                    shouldPersist = shouldPersist,
                )
                batch.forEach { item -> result.texts[item.index]?.let { entries.texts[item.key] = it } }
                currentCoroutineContext().ensureActive()
                val failed = batch.filter { entries.texts[it.key].isNullOrBlank() }
                val hard = failed.filterNot { TranslationSections.charCount(it.text) > charLimit }
                if (hard.isNotEmpty()) {
                    throw IllegalStateException(
                        result.errors[hard.first().index] ?: "翻译未返回全部段落。",
                    )
                }
            }
        }
    }
}
