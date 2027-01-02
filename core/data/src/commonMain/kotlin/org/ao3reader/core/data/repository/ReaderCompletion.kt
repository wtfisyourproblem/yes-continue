package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.data.db.WorkContentStateEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.data.platform.KmpJsonObject as JSONObject
import org.ao3reader.core.model.Work
import org.ao3reader.core.model.chapterBodyHash

data class HistoricalChapter(val index: Int, val identity: String, val hash: Int)

sealed interface ReaderCompletion {
    data object Recorded : ReaderCompletion
    data object Stale : ReaderCompletion
    data class LocalEnd(val work: Work, val pendingContent: Boolean) : ReaderCompletion
    data object IncompleteOutline : ReaderCompletion
    data class Missing(val count: Int, val first: Int, val history: List<HistoricalChapter>) : ReaderCompletion
    data class Finished(val work: Work, val ordinal: Int) : ReaderCompletion
}

internal fun retainedReads(
    work: WorkEntity,
    version: Long,
    oldRows: List<ChapterEntity>,
    newRows: List<ChapterEntity>,
    reads: List<ChapterReadVersionEntity>,
): List<ChapterReadVersionEntity> {
    val byId = reads.associateByTo(mutableMapOf()) { it.chapterIdentity }
    if (version == 1L && work.finishedAt != null && work.finishedTotal == oldRows.size) {
        for (row in oldRows) {
            if (row.body.isBlank() || row.identityKey() in byId) continue
            byId[row.identityKey()] = ChapterReadVersionEntity(
                work.id, row.identityKey(), chapterBodyHash(row.body), row.orderIndex,
                completed = false, readAt = work.finishedAt,
            )
        }
    }
    return newRows.mapNotNull { row ->
        val previous = byId[row.identityKey()] ?: return@mapNotNull null
        if (row.body.isBlank() || previous.contentHash != chapterBodyHash(row.body)) return@mapNotNull null
        previous.copy(chapterOrder = row.orderIndex)
    }
}

internal fun missingChapters(
    rows: List<ChapterEntity>,
    reads: List<ChapterReadVersionEntity>,
): ReaderCompletion.Missing? {
    val byId = reads.associateBy { it.chapterIdentity }
    val missing = rows.filter { row ->
        val read = byId[row.identityKey()]
        row.body.isBlank() || read?.completed != true || read.contentHash != chapterBodyHash(row.body)
    }
    if (missing.isEmpty()) return null
    val history = missing.mapNotNull { row ->
        val read = byId[row.identityKey()] ?: return@mapNotNull null
        if (read.completed || row.body.isBlank() || read.contentHash != chapterBodyHash(row.body)) return@mapNotNull null
        HistoricalChapter(row.orderIndex, row.identityKey(), read.contentHash)
    }
    return ReaderCompletion.Missing(missing.size, missing.first().orderIndex, history)
}

enum class ChapterChange { ADDED, REVISED }

internal val WorkUpdateDiff.hasNewContent: Boolean
    get() = addedChapters.isNotEmpty() || bodyRevisions.isNotEmpty()

internal fun WorkEntity.initialAcknowledgement(count: Int, unread: Boolean): Long =
    if (completion == "IN_PROGRESS" && !unread && finishedAt != null && finishedTotal == count &&
        count > 0 && count >= (publishedChapters ?: 0)
    ) 0L else -1L

internal data class VersionedChange(val kind: ChapterChange, val revision: Long)

internal fun WorkContentStateEntity.changesByIdentity(): Map<String, VersionedChange> {
    if (chapterChanges == "{}") return emptyMap()
    val json = JSONObject(chapterChanges)
    return json.keys().asSequence().associateWith { key ->
        val item = json.getJSONObject(key)
        VersionedChange(ChapterChange.valueOf(item.getString("kind")), item.getLong("revision"))
    }
}

internal fun WorkContentStateEntity.withReadingChanges(
    diff: WorkUpdateDiff?,
    rows: List<ChapterEntity>,
    retained: List<ChapterReadVersionEntity>,
): WorkContentStateEntity {
    if (diff == null) return this
    val previous = changesByIdentity()
    val read = retained.filter { it.completed }.mapTo(hashSetOf()) { it.chapterIdentity }
    val added = diff.addedChapters.mapNotNullTo(hashSetOf()) { it.newIndex }
    val revised = diff.bodyRevisions.mapTo(hashSetOf()) { it.substringBeforeLast(':') }
    val changes = JSONObject()
    var latest = acknowledgedRevision.coerceAtLeast(0L)
    for (row in rows) {
        val id = row.identityKey()
        val change = when {
            row.orderIndex in added -> VersionedChange(ChapterChange.ADDED, contentVersion)
            id in revised || (rows.size == 1 && revised.isNotEmpty()) ->
                VersionedChange(ChapterChange.REVISED, contentVersion)
            else -> previous[id]?.takeUnless { it.revision <= acknowledgedRevision && id in read } ?: continue
        }
        latest = maxOf(latest, change.revision)
        changes.put(id, JSONObject().put("kind", change.kind.name).put("revision", change.revision))
    }
    return copy(readingRevision = latest, chapterChanges = changes.toString())
}
