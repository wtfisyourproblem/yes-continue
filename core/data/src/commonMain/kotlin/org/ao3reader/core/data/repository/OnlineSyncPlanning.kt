package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterAnchorUpdate
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.data.db.toJson
import org.ao3reader.core.data.online.Ao3ChapterCounts
import org.ao3reader.core.data.online.Ao3WorkOutline
import org.ao3reader.core.data.online.isAo3ChapterIndexComplete
import org.ao3reader.core.data.online.withoutAo3IndexPrefix
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.SummaryLinksCodec
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.parsing.TagSanitizer

data class ChapterIndexMove(val from: Int, val to: Int)

internal data class SyncPlan(
    val work: WorkEntity? = null,
    val chapters: List<ChapterEntity>? = null,
    val noteMoves: List<ChapterIndexMove> = emptyList(),
    val droppedChapters: List<Int> = emptyList(),
    val removedChapters: List<Int> = emptyList(),
    val addedChapters: Int = 0,
    val detailsChanged: Boolean = false,
    val versionChanged: Boolean = false,
    val structureChanged: Boolean = false,
    val chapterCount: Int = 0,
)

internal fun remoteVersionKey(published: Int?, chapterCount: Int?, words: Int): String =
    "${published ?: chapterCount ?: 0}:$words"

internal fun WorkEntity.remoteVersionKey(): String =
    remoteVersionKey(publishedChapters, chapterCount, wordCount)

internal fun cacheUpdateAvailable(
    cacheChapters: Int,
    cacheWords: Int,
    publishedChapters: Int?,
    chapterCount: Int?,
    wordCount: Int,
): Boolean {
    if (cacheChapters <= 0) return false
    val remoteChapters = publishedChapters ?: chapterCount ?: 0
    return cacheChapters != remoteChapters || cacheWords != wordCount
}

internal fun remoteSnapshotError(outline: Ao3WorkOutline): String? {
    val summary = outline.summary
    if (summary.title.isBlank()) return "AO3 返回的页面缺少作品标题，可能被截断。"
    if (!summary.wordsKnown) return "AO3 返回的页面缺少字数，可能被截断，已保留本地数据。"
    val counts = Ao3ChapterCounts.parse(summary.chapters)
    if (counts.published == null) return "AO3 返回的章节信息缺失，已保留本地数据。"
    if (outline.chapters.isEmpty()) return "AO3 没有返回任何章节，已保留本地数据。"
    val published = outline.publishedChapters ?: counts.published
    if (outline.indexIncomplete || !isAo3ChapterIndexComplete(published, outline.chapters.size)) {
        return "AO3 返回的章节列表不完整（已发布 $published 章，只解析到 ${outline.chapters.size} 章），已保留本地数据。"
    }
    return null
}

internal fun storedPublishedChapters(published: Int?, parsedCount: Int): Int =
    maxOf(published ?: 0, parsedCount)

internal fun shouldKeepLocalOutline(
    shelfState: Int,
    localChapterCount: Int,
    outline: Ao3WorkOutline,
): Boolean = shelfState == 1 && localChapterCount > 0 && remoteSnapshotError(outline) != null

/** 远端标题已解析，只对本地标题尝试去除与章序一致的前缀。 */
internal fun matchesAo3ChapterTitle(stored: String, oldIndex: Int, remote: String): Boolean =
    stored.trim() == remote.trim() || stored.withoutAo3IndexPrefix(oldIndex) == remote.trim()

internal fun outlineStructureDiffers(old: List<ChapterEntity>, outline: Ao3WorkOutline): Boolean {
    if (old.size != outline.chapters.size) return true
    return outline.chapters.withIndex().any { (position, item) ->
        val previous = old[position]
        previous.remoteChapterId != item.remoteChapterId ||
            !matchesAo3ChapterTitle(previous.title, previous.orderIndex, item.title)
    }
}

internal fun planSync(
    existing: WorkEntity,
    oldChapters: List<ChapterEntity>,
    outline: Ao3WorkOutline,
    now: Long = org.ao3reader.core.model.currentTimeMillis(),
): SyncPlan {
    val summary = outline.summary
    val counts = Ao3ChapterCounts.parse(summary.chapters)
    val published = outline.publishedChapters ?: counts.published ?: outline.chapters.size
    val total = outline.totalChapters
        ?: counts.total
        ?: if (summary.chapters.contains("/?")) null else outline.chapters.size

    val updated = existing.copy(
        remoteId = summary.remoteId,
        title = summary.title,
        author = summary.author.ifBlank { "Unknown creator" },
        rating = summary.rating,
        warningsJson = TagSanitizer.cleanWarnings(summary.warnings).toJson(),
        category = summary.category,
        fandomsJson = summary.fandoms.toJson(),
        relationshipsJson = summary.relationships.toJson(),
        charactersJson = summary.characters.toJson(),
        additionalTagsJson = summary.additionalTags.toJson(),
        language = summary.language,
        wordCount = summary.words,
        publishedChapters = published,
        chapterCount = total,
        completion = summary.completion.name,
        summary = summary.summary,
        // 简介与链接必须同一次写入：只更新文字、留着旧偏移，下划线会画到新文字的错误位置上。
        summaryLinksData = SummaryLinksCodec.encode(summary.summaryLinks),
        sourceName = "AO3 ${summary.remoteId}",
        sourceUrl = summary.url,
        publishedAt = summary.published.ifBlank { null },
        remoteUpdatedAt = summary.updated,
        kudos = summary.kudos,
        hits = summary.hits,
        cachedAt = existing.cachedAt ?: now,
    )

    val detailsChanged = detailsDiffer(existing, updated)
    val statsChanged = existing.hits != updated.hits || existing.kudos != updated.kudos
    val versionChanged = existing.wordCount != updated.wordCount ||
        existing.publishedChapters != updated.publishedChapters
    val structureChanged = outlineStructureDiffers(oldChapters, outline)

    if (!detailsChanged && !versionChanged && !structureChanged) {
        return SyncPlan(
            work = if (statsChanged) updated else null,
            detailsChanged = false,
            versionChanged = false,
            structureChanged = false,
            chapterCount = oldChapters.size,
        )
    }

    if (!structureChanged) {
        return SyncPlan(
            work = updated,
            detailsChanged = detailsChanged,
            versionChanged = versionChanged,
            structureChanged = false,
            chapterCount = oldChapters.size,
        )
    }

    val remoteChapters = outline.chapters
    val matched = IntArray(remoteChapters.size) { -1 }
    val used = BooleanArray(oldChapters.size)

    if (oldChapters.matchesSingleWithoutId(remoteChapters.size, remoteChapters.singleOrNull()?.remoteChapterId)) {
        matched[0] = 0
        used[0] = true
    }

    remoteChapters.forEachIndexed { newPosition, item ->
        val id = item.remoteChapterId ?: return@forEachIndexed
        val oldPosition = oldChapters.indices.firstOrNull {
            !used[it] && oldChapters[it].remoteChapterId == id
        } ?: return@forEachIndexed
        used[oldPosition] = true
        matched[newPosition] = oldPosition
    }

    val rows = ArrayList<ChapterEntity>(remoteChapters.size)
    val moves = ArrayList<ChapterIndexMove>()

    val surplus = oldChapters.size - remoteChapters.size
    val unusedNullIds = oldChapters.indices.filter {
        !used[it] && oldChapters[it].remoteChapterId == null
    }
    val dropped = ArrayList<Int>()
    if (surplus == 1 && unusedNullIds.size == 1) {
        val orphan = unusedNullIds.single()
        val first = matched.getOrNull(0)?.takeIf { it >= 0 }
        val placeholder = first?.let { oldChapters[it] }
        if (placeholder != null && placeholder.remoteChapterId != null) {
            when {
                placeholder.body.isBlank() &&
                    placeholder.notes.isBlank() &&
                    placeholder.endNotes.isBlank() -> {
                    used[orphan] = true
                    matched[0] = orphan
                }

                !placeholder.body.isBlank() -> {
                    used[orphan] = true
                    dropped += orphan
                    moves += ChapterIndexMove(orphan, 0)
                }
            }
        }
    }

    remoteChapters.forEachIndexed { newPosition, item ->
        val oldPosition = matched[newPosition]
        if (oldPosition < 0) {
            rows += ChapterEntity(
                workId = existing.id,
                orderIndex = newPosition,
                title = item.title,
                body = "",
                remoteChapterId = item.remoteChapterId,
            )
        } else {
            val previous = oldChapters[oldPosition]
            rows += previous.copy(
                orderIndex = newPosition,
                title = item.title.ifBlank { previous.title },
                remoteChapterId = item.remoteChapterId?.takeIf { it.isNotBlank() }
                    ?: previous.remoteChapterId?.takeIf { it.isNotBlank() },
            )
            if (oldPosition != newPosition) {
                moves += ChapterIndexMove(oldPosition, newPosition)
            }
        }
    }
    val removed = oldChapters.indices.filter { !used[it] }

    return SyncPlan(
        work = updated,
        chapters = rows,
        noteMoves = moves,
        droppedChapters = dropped,
        removedChapters = removed,
        addedChapters = matched.count { it < 0 },
        detailsChanged = detailsChanged,
        versionChanged = versionChanged,
        structureChanged = true,
        chapterCount = rows.size,
    )
}

private fun detailsDiffer(old: WorkEntity, new: WorkEntity): Boolean =
    old.title != new.title ||
        old.author != new.author ||
        old.rating != new.rating ||
        old.warningsJson != new.warningsJson ||
        old.category != new.category ||
        old.fandomsJson != new.fandomsJson ||
        old.relationshipsJson != new.relationshipsJson ||
        old.charactersJson != new.charactersJson ||
        old.additionalTagsJson != new.additionalTagsJson ||
        old.language != new.language ||
        old.wordCount != new.wordCount ||
        old.publishedChapters != new.publishedChapters ||
        old.chapterCount != new.chapterCount ||
        old.completion != new.completion ||
        old.summary != new.summary ||
        summaryLinksDiffer(old.summaryLinksData, SummaryLinksCodec.decode(new.summaryLinksData)) ||
        org.ao3reader.core.model.Ao3Hosts.comparableUrl(old.sourceUrl) !=
        org.ao3reader.core.model.Ao3Hosts.comparableUrl(new.sourceUrl)

internal fun paragraphsOf(body: String): List<String> =
    Chapter(workId = 0, index = 0, title = "", body = body).paragraphs

internal fun relocateHighlight(note: NoteEntity, paragraphs: List<String>): ChapterAnchorUpdate? {
    if (note.paragraphIndex == null) return null
    val quote = note.quote?.takeIf { it.isNotBlank() } ?: return null
    val texts = paragraphs.map { it.trim() }
    if (texts.isEmpty()) return null
    val segments = when {
        "\n\n" in quote -> quote.split("\n\n")
        '\n' in quote && note.endParagraphIndex == null && texts.any { quote in it } -> listOf(quote)
        else -> quote.split('\n')
    }
    val last = note.endParagraphIndex
    if (last != null && last - note.paragraphIndex + 1 != segments.size) return null

    val matches = ArrayList<ChapterAnchorUpdate>()
    if (segments.size == 1) {
        val needle = segments[0]
        if (needle.isBlank()) return null
        texts.forEachIndexed { index, text ->
            if (text.isImageParagraph()) return@forEachIndexed
            val at = text.indexOf(needle)
            if (at < 0) return@forEachIndexed
            if (text.indexOf(needle, at + 1) >= 0 || matches.isNotEmpty()) return null
            matches += ChapterAnchorUpdate(
                noteId = note.id,
                paragraphIndex = index,
                startOffset = at,
                endParagraphIndex = null,
                endOffset = at + needle.length,
            )
        }
    } else {
        val lastStart = texts.size - segments.size
        for (start in 0..lastStart) {
            val offsets = IntArray(segments.size)
            var matched = true
            var ambiguous = false
            for (index in segments.indices) {
                val text = texts[start + index]
                val needle = segments[index]
                if (index > 0 && index < segments.lastIndex && needle.isImageParagraph() && text.isImageParagraph()) continue
                if (needle.isBlank() || text.isImageParagraph() || needle.isImageParagraph()) {
                    matched = false
                    break
                }
                val at = text.indexOf(needle)
                if (at < 0) {
                    matched = false
                    break
                }
                if (text.indexOf(needle, at + 1) >= 0) ambiguous = true
                offsets[index] = at
            }
            if (!matched) continue
            if (ambiguous || matches.isNotEmpty()) return null
            matches += ChapterAnchorUpdate(
                noteId = note.id,
                paragraphIndex = start,
                startOffset = offsets.first(),
                endParagraphIndex = start + segments.size - 1,
                endOffset = offsets.last() + segments.last().length,
            )
        }
    }
    return matches.singleOrNull()
}
