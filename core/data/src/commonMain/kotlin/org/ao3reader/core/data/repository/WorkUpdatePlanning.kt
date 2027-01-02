package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.WorkEntity
import org.ao3reader.core.data.db.toJson
import org.ao3reader.core.model.ChapterDelta
import org.ao3reader.core.model.ChapterRename
import org.ao3reader.core.model.RemoteChapterRef
import org.ao3reader.core.model.RemoteWorkSnapshot
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.model.contentKey
import org.ao3reader.core.model.normalizeTrustedUpdateDay

internal fun publishedCountChanged(previous: String, current: String): Boolean {
    val before = org.ao3reader.core.data.online.Ao3ChapterCounts.parse(previous).published ?: return false
    val after = org.ao3reader.core.data.online.Ao3ChapterCounts.parse(current).published ?: return false
    return before != after
}

/** 仅当两边都只有一章且至少一边缺 ID 时，允许按位置认作同一章。 */
internal fun List<ChapterEntity>.matchesSingleWithoutId(remoteCount: Int, remoteId: String?): Boolean =
    size == 1 && remoteCount == 1 && (first().remoteChapterId.isNullOrBlank() || remoteId.isNullOrBlank())

internal fun SyncPlan.matchesRemovalScope(old: List<ChapterEntity>, diff: WorkUpdateDiff?): Boolean {
    if (diff?.identityUncertain == true) return true
    val expected = diff?.removedChapters.orEmpty()
    if (removedChapters.size != expected.size) return false
    if (removedChapters.isEmpty()) return true
    if (diff?.identityUncertain != false) return false
    val remaining = removedChapters.toMutableSet()
    return expected.all { chapter ->
        val index = chapter.oldIndex ?: return false
        val row = old.getOrNull(index) ?: return false
        remaining.remove(index) && row.orderIndex == index &&
            !row.remoteChapterId.isNullOrBlank() && row.remoteChapterId == chapter.remoteChapterId
    }
}

internal fun computeWorkUpdateDiff(
    work: WorkEntity,
    localChapters: List<ChapterEntity>,
    snapshot: RemoteWorkSnapshot,
): WorkUpdateDiff {
    val fields = ArrayList<String>(8)

    fun check(name: String, changed: Boolean) {
        if (changed) fields += name
    }
    check("title", work.title.trim() != snapshot.title.trim())
    check("author", work.author.trim() != snapshot.author.trim())
    check("rating", work.rating != snapshot.rating)
    check("warnings", work.warningsJson != snapshot.warnings.toJson())
    check("category", work.category != snapshot.category)
    check("fandoms", work.fandomsJson != snapshot.fandoms.toJson())
    check("relationships", work.relationshipsJson != snapshot.relationships.toJson())
    check("characters", work.charactersJson != snapshot.characters.toJson())
    check("additionalTags", work.additionalTagsJson != snapshot.additionalTags.toJson())
    check("language", work.language != snapshot.language)
    check("completion", work.completion != snapshot.completion.name)
    check("summary", work.summary != snapshot.summary)
    val newLinks = org.ao3reader.core.model.SummaryLinksCodec.encode(snapshot.summaryLinks)
    check("summaryLinks", summaryLinksDiffer(work.summaryLinksData, snapshot.summaryLinks))
    check("sourceUrl", org.ao3reader.core.model.Ao3Hosts.comparableUrl(work.sourceUrl) !=
        org.ao3reader.core.model.Ao3Hosts.comparableUrl(snapshot.sourceUrl))

    val oldRefs = localChapters.sortedBy { it.orderIndex }.map {
        RemoteChapterRef(it.remoteChapterId, it.title)
    }
    val newRefs = snapshot.chapters
    val oldIds = oldRefs.map { it.remoteChapterId }
    val newIds = newRefs.map { it.remoteChapterId }

    val oldHasMissingIds = oldRefs.any { it.remoteChapterId.isNullOrBlank() }
    val newHasMissingIds = newRefs.any { it.remoteChapterId.isNullOrBlank() }
    val singleNoIdCompat = localChapters.matchesSingleWithoutId(newRefs.size, newRefs.singleOrNull()?.remoteChapterId)
    val duplicateIds = listOf(oldIds, newIds).any { ids ->
        val known = ids.filterNotNull()
        known.size != known.distinct().size
    }
    val identityUncertain = duplicateIds || !singleNoIdCompat && oldRefs.isNotEmpty() && (newHasMissingIds || oldHasMissingIds) &&
        (newRefs.size != oldRefs.size || newHasMissingIds || oldRefs.size > 1)

    val added = ArrayList<ChapterDelta>()
    val removed = ArrayList<ChapterDelta>()
    val renamed = ArrayList<ChapterRename>()
    var reordered = false

    if (singleNoIdCompat) {
        val old = oldRefs.first()
        val new = newRefs.first()
        if (old.title.isNotBlank() && new.title.isNotBlank() && !matchesAo3ChapterTitle(old.title, 0, new.title)) {
            renamed += ChapterRename(new.remoteChapterId, old.title, new.title)
        }
    } else if (!identityUncertain) {
        val oldById = oldRefs.mapIndexedNotNull { idx, ref ->
            ref.remoteChapterId?.takeIf { it.isNotBlank() }?.let { it to (idx to ref) }
        }.toMap()
        val newById = newRefs.mapIndexedNotNull { idx, ref ->
            ref.remoteChapterId?.takeIf { it.isNotBlank() }?.let { it to (idx to ref) }
        }.toMap()
        val oldIdOnly = oldRefs.filter { it.remoteChapterId.isNullOrBlank() }
        val newIdOnly = newRefs.filter { it.remoteChapterId.isNullOrBlank() }

        if (oldById.isEmpty() && newById.isEmpty()) {
            if (oldRefs.size != newRefs.size || oldRefs.zip(newRefs).any { it.first.title.trim() != it.second.title.trim() }) {
            }
        } else {
            newRefs.forEachIndexed { newIndex, ref ->
                val id = ref.remoteChapterId
                if (id.isNullOrBlank()) return@forEachIndexed
                val oldMatch = oldById[id]
                if (oldMatch == null) {
                    added += ChapterDelta(id, ref.title, oldIndex = null, newIndex = newIndex)
                } else {
                    val (oldIndex, oldRef) = oldMatch
                    if (!matchesAo3ChapterTitle(oldRef.title, oldIndex, ref.title)) {
                        renamed += ChapterRename(id, oldRef.title, ref.title)
                    }
                }
            }
            oldRefs.forEachIndexed { oldIndex, ref ->
                val id = ref.remoteChapterId
                if (id.isNullOrBlank()) return@forEachIndexed
                if (id !in newById) {
                    removed += ChapterDelta(id, ref.title, oldIndex = oldIndex, newIndex = null)
                }
            }
            // 调序：忽略新增 / 删除后，仅看两边都存在的章节的相对顺序。
            val oldCommon = oldRefs.mapNotNull { it.remoteChapterId }.filter { it in newById }
            val newCommon = newRefs.mapNotNull { it.remoteChapterId }.filter { it in oldById }
            reordered = oldCommon != newCommon
            if ((oldIdOnly.isNotEmpty() || newIdOnly.isNotEmpty()) &&
                oldRefs.size - oldIdOnly.size != newRefs.size - newIdOnly.size
            ) {
            }
        }
    }

    val dateBefore = normalizeTrustedUpdateDay(work.remoteUpdatedAt, trusted = true)
    val dateAfter = snapshot.updatedAt?.let { normalizeTrustedUpdateDay(it, snapshot.updatedTrusted) }
    val dateChanged = dateBefore != null && dateAfter != null && dateBefore != dateAfter

    val publishedBefore = work.publishedChapters ?: localChapters.size
    return WorkUpdateDiff(
        detailsChanged = fields.isNotEmpty(),
        detailsChangedFields = fields,
        addedChapters = added.sortedBy { it.newIndex ?: 0 },
        removedChapters = removed.sortedBy { it.oldIndex ?: 0 },
        renamedChapters = renamed,
        reordered = reordered,
        wordCountBefore = work.wordCount,
        wordCountAfter = snapshot.wordCount,
        publishedBefore = publishedBefore,
        publishedAfter = snapshot.publishedChapters,
        totalAfter = snapshot.totalChapters,
        updatedDateBefore = dateBefore,
        updatedDateAfter = dateAfter,
        updatedDateChanged = dateChanged,
        identityUncertain = identityUncertain,
        identityUncertainOldIndexes = if (identityUncertain) {
            val duplicateOld = oldIds.filterNotNull().groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            val uncertain = oldRefs.mapIndexedNotNull { idx, ref ->
                val id = ref.remoteChapterId
                idx.takeIf { id.isNullOrBlank() || id in duplicateOld }
            }
            uncertain.ifEmpty { oldRefs.indices.toList() }
        } else {
            emptyList()
        },
    )
}

internal fun ChapterEntity.identityKey(): String =
    remoteChapterId?.takeIf { it.isNotBlank() } ?: "#$orderIndex"

internal fun WorkUpdateDiff.hasAnySubstantiveChange(): Boolean = isSignificant

internal fun summaryLinksDiffer(
    oldEncoded: String,
    newLinks: List<org.ao3reader.core.model.LinkFormat>,
): Boolean {
    if (oldEncoded == org.ao3reader.core.model.SummaryLinksCodec.encode(newLinks)) return false
    fun comparable(links: List<org.ao3reader.core.model.LinkFormat>) =
        links.map { it.copy(target = org.ao3reader.core.model.Ao3Hosts.comparableUrl(it.target)) }
    return comparable(org.ao3reader.core.model.SummaryLinksCodec.decode(oldEncoded)) != comparable(newLinks)
}

internal fun workDetailsKey(work: WorkEntity): String = listOf(
    work.title.trim(),
    work.author.trim(),
    work.rating,
    work.warningsJson,
    work.category,
    work.fandomsJson,
    work.relationshipsJson,
    work.charactersJson,
    work.additionalTagsJson,
    work.language,
    work.completion,
    work.summary,
    work.summaryLinksData,
    org.ao3reader.core.model.Ao3Hosts.comparableUrl(work.sourceUrl),
).joinToString("|")

internal fun WorkUpdateDiff.coversUpdate(actual: WorkUpdateDiff): Boolean {
    // 下载标题待核对时，只接受用户看过的对应关系与正文修订。
    if (downloadTitleIssues.isNotEmpty() || actual.downloadTitleIssues.isNotEmpty()) {
        return contentKey() == actual.contentKey()
    }
    if (identityUncertain || actual.identityUncertain) {
        if (identityUncertain != actual.identityUncertain) return false
        return contentKey() == actual.copy(bodyRevisions = emptyList(), revisionTitles = emptyList()).contentKey()
    }
    if (bodyRevisions == actual.bodyRevisions) return contentKey() == actual.contentKey()
    return isSignificant && bodyRevisions.isEmpty() &&
        contentKey() == actual.copy(bodyRevisions = emptyList(), revisionTitles = emptyList()).contentKey()
}

/** 判断实际解析出的整本文件是否超出用户已确认的差异范围。 返回非空表示需要重新进入待确认（旧版保持可读）。 */
internal fun exceedsApprovedScope(
    existing: List<ChapterEntity>,
    parsedChapters: List<org.ao3reader.core.model.ParsedChapter>,
    approved: WorkUpdateDiff,
): String? {
    val oldById = existing.mapNotNull { row ->
        row.remoteChapterId?.let { it to row }
    }.toMap()

    val parsedById = parsedChapters.mapNotNull { ch ->
        ch.remoteChapterId?.let { it to ch }
    }.toMap()


    if (parsedById.isNotEmpty() && !approved.identityUncertain) {
        val approvedRemoved = approved.removedChapters.mapNotNull { it.remoteChapterId }.toSet()
        val actualRemoved = oldById.keys.filter { it !in parsedById }
        val unexpected = actualRemoved.filter { it !in approvedRemoved }
        if (unexpected.isNotEmpty()) {
            return "实际下载内容缺少 ${unexpected.size} 章（超出已确认范围），请重新确认。"
        }
    }

    val actual = approved.withBodyEvidence(existing, parsedChapters)
    if (!approved.coversUpdate(actual)) return "正文变化与确认范围不一致，请重新核对。"
    return null
}

internal fun subscriptionDateChanged(
    previousVerified: String?,
    observedUpdated: String?,
    observedTrusted: Boolean,
): Boolean {
    val before = normalizeTrustedUpdateDay(previousVerified, trusted = true) ?: return false
    val after = normalizeTrustedUpdateDay(observedUpdated, observedTrusted) ?: return false
    return before != after
}

internal fun trustedSubscriptionDay(raw: String?, trusted: Boolean): String? =
    normalizeTrustedUpdateDay(raw, trusted)

internal fun WorkUpdateDiff.withBodyEvidence(
    old: List<ChapterEntity>,
    parsed: List<org.ao3reader.core.model.ParsedChapter>,
): WorkUpdateDiff {
    val byId = old.associateBy { it.identityKey() }
    val revisions = mutableListOf<String>()
    val titles = mutableListOf<String>()
    for (chapter in parsed) {
        val before = byId[chapter.remoteChapterId ?: "#${chapter.index}"]
            ?: old.singleOrNull()?.takeIf { parsed.size == 1 && it.remoteChapterId == null }
            ?: continue
        if (before.body.isBlank() || before.body == chapter.body) continue
        val digest = org.ao3reader.core.data.platform.sha256Hex(chapter.body.encodeToByteArray())
        revisions += before.identityKey() + ":" + digest
        titles += "第 ${chapter.index + 1} 章 " + chapter.title
    }
    return copy(bodyRevisions = revisions, revisionTitles = titles)
}
