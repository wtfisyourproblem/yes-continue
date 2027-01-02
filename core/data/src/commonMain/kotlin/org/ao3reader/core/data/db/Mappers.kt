package org.ao3reader.core.data.db

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.ao3reader.core.model.CacheStatus
import org.ao3reader.core.model.ChapterFormatCodec
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.ParsedBook
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.NoteThought
import org.ao3reader.core.model.ReaderNote
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.SummaryLinksCodec
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.parsing.TagSanitizer

private val json = Json { ignoreUnknownKeys = true }

fun List<String>.toJson(): String = json.encodeToString(ListSerializer(String.serializer()), this)

fun String?.fromJson(): List<String> = runCatching {
    json.decodeFromString(ListSerializer(String.serializer()), this.orEmpty())
}.getOrDefault(emptyList())

fun WorkEntity.toDomain(): Work = Work(
    id = id,
    remoteId = remoteId,
    sourceType = runCatching { SourceType.valueOf(sourceType) }.getOrDefault(SourceType.LOCAL),
    title = title,
    author = author,
    rating = rating,
    warnings = TagSanitizer.cleanWarnings(warningsJson.fromJson()),
    category = category,
    fandoms = fandomsJson.fromJson(),
    relationships = relationshipsJson.fromJson(),
    characters = charactersJson.fromJson(),
    additionalTags = (additionalTagsJson.fromJson() + uncategorizedTagsJson.fromJson()).distinct(),
    language = language,
    wordCount = wordCount,
    publishedChapters = publishedChapters,
    chapterCount = chapterCount,
    completion = runCatching { WorkCompletion.valueOf(completion) }.getOrDefault(WorkCompletion.UNKNOWN),
    summary = summary,
    summaryLinks = SummaryLinksCodec.decode(summaryLinksData),
    sourceName = sourceName,
    sourceUrl = sourceUrl,
    publishedAt = publishedAt,
    remoteUpdatedAt = remoteUpdatedAt,
    kudos = kudos,
    hits = hits,
    kudosGiven = kudosGiven,
    markedForLater = markedForLater,
    subscribed = subscribed,
    cachedAt = cachedAt,
    cacheStatus = runCatching { CacheStatus.valueOf(cacheStatus) }.getOrDefault(CacheStatus.NONE),
    createdAt = createdAt,
    lastReadAt = lastReadAt,
    finishedAt = finishedAt,
    finishedTotal = finishedTotal,
    finishedCompleted = finishedCompleted,
)

fun Work.toEntity(): WorkEntity = WorkEntity(
    id = id,
    remoteId = remoteId,
    sourceType = sourceType.name,
    title = title,
    author = author,
    rating = rating,
    warningsJson = warnings.toJson(),
    category = category,
    fandomsJson = fandoms.toJson(),
    relationshipsJson = relationships.toJson(),
    charactersJson = characters.toJson(),
    additionalTagsJson = additionalTags.toJson(),
    uncategorizedTagsJson = "[]",
    language = language,
    wordCount = wordCount,
    publishedChapters = publishedChapters,
    chapterCount = chapterCount,
    completion = completion.name,
    summary = summary,
    summaryLinksData = SummaryLinksCodec.encode(summaryLinks),
    sourceName = sourceName,
    sourceUrl = sourceUrl,
    publishedAt = publishedAt,
    remoteUpdatedAt = remoteUpdatedAt,
    kudos = kudos,
    hits = hits,
    kudosGiven = kudosGiven,
    markedForLater = markedForLater,
    subscribed = subscribed,
    cachedAt = cachedAt,
    cacheStatus = cacheStatus.name,
    createdAt = createdAt,
    lastReadAt = lastReadAt,
    finishedAt = finishedAt,
    finishedTotal = finishedTotal,
    finishedCompleted = finishedCompleted,
)

fun WorkWithProgress.toDomain(): Work = work.toDomain().copy(
    finishedAt = work.finishedAt.takeUnless {
        progressChapter == null && work.completion == "IN_PROGRESS" && currentVersionRead == false
    },
    progress = progressChapter?.let { ReadProgress(it, progressTotal ?: 0, currentVersionRead) },
)

fun ChapterEntity.toDomain(): Chapter {
    val decoded = ChapterFormatCodec.decodePresentation(formattingData)
    return Chapter(
    workId = workId,
    index = orderIndex,
    title = title,
    body = body,
    audios = org.ao3reader.core.model.AudioCodec.decode(audioData),
    notes = notes,
    endNotes = endNotes,
    remoteChapterId = remoteChapterId,
    formatting = decoded.paragraphs,
    titleAlignment = decoded.titleAlignment,
    titleLanguageTag = decoded.titleLanguageTag,
    noteLinks = decoded.noteLinks,
    endNoteLinks = decoded.endNoteLinks,
    chapterSummary = chapterSummary.orEmpty(),
    summaryLinks = decoded.summaryLinks,
    afterword = afterword,
    afterwordLinks = decoded.afterwordLinks,
    noteFormatting = decoded.noteFormatting,
    endNoteFormatting = decoded.endNoteFormatting,
    summaryFormatting = decoded.summaryFormatting,
    afterwordFormatting = decoded.afterwordFormatting,
)
}

fun Chapter.toEntity(): ChapterEntity = ChapterEntity(
    workId = workId,
    orderIndex = index,
    title = title,
    body = body,
    audioData = org.ao3reader.core.model.AudioCodec.encode(audios),
    notes = notes,
    endNotes = endNotes,
    afterword = afterword,
    remoteChapterId = remoteChapterId,
    formattingData = ChapterFormatCodec.encode(
        formatting,
        titleAlignment,
        noteLinks,
        endNoteLinks,
        summaryLinks,
        afterwordLinks,
        titleLanguageTag,
        noteFormatting,
        endNoteFormatting,
        summaryFormatting,
        afterwordFormatting,
    ),
    chapterSummary = chapterSummary,
)

fun ParsedBook.toWorkEntity(
    sourceType: SourceType = SourceType.LOCAL,
    remoteId: String? = null,
    cachedAt: Long? = null,
): WorkEntity = Work(
    remoteId = remoteId,
    sourceType = sourceType,
    title = title,
    author = author,
    rating = rating,
    warnings = warnings,
    category = category,
    fandoms = fandoms,
    relationships = relationships,
    characters = characters,
    additionalTags = additionalTags,
    language = language,
    wordCount = wordCount,
    publishedChapters = publishedChapters,
    chapterCount = chapterCount,
    completion = completion,
    summary = summary,
    summaryLinks = summaryLinks,
    sourceName = sourceName,
    sourceUrl = sourceUrl,
    publishedAt = publishedAt,
    remoteUpdatedAt = updatedAt,
    cachedAt = cachedAt,
    cacheStatus = if (sourceType == SourceType.ONLINE) CacheStatus.CACHED else CacheStatus.NONE,
).toEntity()

fun ParsedBook.toChapterEntities(workId: Long = 0): List<ChapterEntity> = chapters.map { parsed ->
    ChapterEntity(
        workId = workId,
        orderIndex = parsed.index,
        title = parsed.title,
        body = parsed.body,
        audioData = org.ao3reader.core.model.AudioCodec.encode(parsed.audios),
        notes = parsed.notes,
        endNotes = parsed.endNotes,
        afterword = parsed.afterword,
        remoteChapterId = parsed.remoteChapterId,
        formattingData = ChapterFormatCodec.encode(
            parsed.formatting,
            parsed.titleAlignment,
            parsed.noteLinks,
            parsed.endNoteLinks,
            parsed.summaryLinks,
            parsed.afterwordLinks,
            parsed.titleLanguageTag,
            parsed.noteFormatting,
            parsed.endNoteFormatting,
            parsed.summaryFormatting,
            parsed.afterwordFormatting,
        ),
        chapterSummary = parsed.chapterSummary,
    )
}

fun OnlineWork.toSavedEntity(
    collection: String,
    newChapters: Boolean = false,
    lastSeenWords: Int = 0,
    pendingCheck: Boolean = false,
    verifiedUpdated: String = "",
    accountKey: String = "",
): SavedWorkEntity = SavedWorkEntity(
    remoteId = remoteId,
    collection = collection,
    title = title,
    author = author,
    summary = summary,
    updated = updated,
    wordCount = words,
    kudos = kudos,
    hits = hits,
    chapters = chapters,
    language = language,
    rating = rating,
    category = category,
    warningsJson = warnings.toJson(),
    fandomsJson = fandoms.toJson(),
    relationshipsJson = relationships.toJson(),
    charactersJson = characters.toJson(),
    additionalTagsJson = additionalTags.toJson(),
    url = url,
    newChapters = newChapters,
    lastSeenWords = lastSeenWords,
    verifiedUpdated = verifiedUpdated,
    pendingCheck = pendingCheck,
    accountKey = accountKey,
)

fun SavedWorkEntity.toOnlineWork(): OnlineWork = OnlineWork(
    remoteId = remoteId,
    title = title,
    author = author,
    summary = summary,
    updated = updated,
    words = wordCount,
    wordsKnown = true,
    kudos = kudos,
    hits = hits,
    chapters = chapters,
    language = language,
    rating = rating,
    category = category,
    warnings = TagSanitizer.cleanWarnings(warningsJson.fromJson()),
    fandoms = fandomsJson.fromJson(),
    relationships = relationshipsJson.fromJson(),
    characters = charactersJson.fromJson(),
    additionalTags = additionalTagsJson.fromJson(),
    url = url,
    pendingCheck = pendingCheck,
)

fun NoteWithThoughts.toDomain(): ReaderNote = note.toDomain(thoughts).copy(
    pieces = segments.sortedBy { it.sequence }.map { it.piece },
)

fun NoteEntity.toDomain(thoughts: List<ThoughtEntity> = emptyList()): ReaderNote = ReaderNote(
    id = id,
    workId = workId,
    chapterIndex = chapterIndex,
    text = text,
    kind = kind,
    paragraphIndex = paragraphIndex,
    startOffset = startOffset,
    endParagraphIndex = endParagraphIndex,
    endOffset = endOffset,
    quote = quote,
    createdAt = createdAt,
    updatedAt = updatedAt,
    thoughts = thoughts.map(ThoughtEntity::toDomain),
    anchorState = anchorState,
    anchorLayer = org.ao3reader.core.model.HighlightAnchorLayer.fromStored(anchorLayer),
    translationProfile = translationProfile,
    translationQuote = translationQuote,
    translationStartOffset = translationStartOffset,
    translationEndOffset = translationEndOffset,
    translationKey = translationKey,
    originChapterIndex = originChapterIndex,
    originChapterTitle = originChapterTitle,
    originChapterId = originChapterId,
    originVersion = originVersion,
)

fun ThoughtEntity.toDomain(): NoteThought = NoteThought(
    id = id,
    noteId = noteId,
    text = text,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun org.ao3reader.core.data.db.DetachedChapterEntity.toRetainedDomain(): org.ao3reader.core.model.RetainedChapter =
    org.ao3reader.core.model.RetainedChapter(
        workId = workId,
        detachedIndex = detachedIndex,
        title = title,
        originalOrder = originalOrder,
        body = body,
        notes = notes,
        endNotes = endNotes,
        afterword = afterword,
        formattingData = formattingData,
        audioData = audioData,
        chapterSummary = chapterSummary,
        jumpDisabled = jumpDisabled,
        retainedAt = retainedAt,
        contentHash = contentHash,
        sourceCacheFile = sourceCacheFile,
    )
