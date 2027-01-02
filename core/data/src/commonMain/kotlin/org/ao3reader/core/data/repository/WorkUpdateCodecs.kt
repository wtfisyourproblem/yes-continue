package org.ao3reader.core.data.repository

import org.ao3reader.core.data.online.Ao3ChapterOutline
import org.ao3reader.core.data.online.Ao3WorkOutline
import org.ao3reader.core.model.ChapterDelta
import org.ao3reader.core.model.ChapterRename
import org.ao3reader.core.model.DownloadTitleIssue
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.RemoteChapterRef
import org.ao3reader.core.model.RemoteWorkSnapshot
import org.ao3reader.core.model.WorkCompletion
import org.ao3reader.core.model.WorkUpdateDiff
import org.ao3reader.core.data.platform.KmpJsonArray as JSONArray
import org.ao3reader.core.data.platform.KmpJsonObject as JSONObject

internal fun Ao3WorkOutline.toRemoteSnapshot(): RemoteWorkSnapshot {
    val summary = summary
    val published = publishedChapters ?: chapters.size
    return RemoteWorkSnapshot(
        remoteId = summary.remoteId,
        title = summary.title,
        author = summary.author.ifBlank { "Unknown creator" },
        rating = summary.rating,
        warnings = summary.warnings,
        category = summary.category,
        fandoms = summary.fandoms,
        relationships = summary.relationships,
        characters = summary.characters,
        additionalTags = summary.additionalTags,
        language = summary.language,
        wordCount = summary.words,
        wordsKnown = summary.wordsKnown,
        publishedChapters = published,
        totalChapters = totalChapters,
        completion = summary.completion,
        summary = summary.summary,
        summaryLinks = summary.summaryLinks,
        sourceUrl = summary.url,
        publishedAt = summary.published.ifBlank { null },
        updatedAt = summary.updated.ifBlank { null },
        updatedTrusted = summary.updatedKnown,
        kudos = summary.kudos,
        hits = summary.hits,
        chapters = chapters.map { RemoteChapterRef(it.remoteChapterId, it.title) },
    )
}

internal fun RemoteWorkSnapshot.toOutline(): Ao3WorkOutline {
    val summary = org.ao3reader.core.model.OnlineWork(
        remoteId = remoteId,
        title = title,
        author = author,
        summary = summary,
        summaryLinks = summaryLinks,
        published = publishedAt.orEmpty(),
        updated = updatedAt.orEmpty(),
        updatedKnown = updatedTrusted,
        words = wordCount,
        wordsKnown = wordsKnown,
        chapters = if (totalChapters == null && completion == WorkCompletion.IN_PROGRESS)
            "$publishedChapters/?" else "$publishedChapters/${totalChapters ?: publishedChapters}",
        language = language,
        rating = rating,
        category = category,
        warnings = warnings,
        fandoms = fandoms,
        relationships = relationships,
        characters = characters,
        additionalTags = additionalTags,
        url = org.ao3reader.core.data.online.SiteEndpoint.toTransport(sourceUrl ?: "/works/$remoteId"),
        kudos = kudos,
        hits = hits,
    )
    return Ao3WorkOutline(
        summary = summary,
        chapters = chapters.mapIndexed { index, ref ->
            Ao3ChapterOutline(index = index, remoteChapterId = ref.remoteChapterId, title = ref.title)
        },
        publishedChapters = publishedChapters,
        totalChapters = totalChapters,
        indexIncomplete = false,
    )
}

internal fun RemoteWorkSnapshot.toJson(): String = JSONObject().apply {
    put("remoteId", remoteId)
    put("title", title)
    put("author", author)
    put("rating", rating)
    put("warnings", JSONArray(warnings))
    put("category", category)
    put("fandoms", JSONArray(fandoms))
    put("relationships", JSONArray(relationships))
    put("characters", JSONArray(characters))
    put("additionalTags", JSONArray(additionalTags))
    put("language", language)
    put("wordCount", wordCount)
    put("wordsKnown", wordsKnown)
    put("publishedChapters", publishedChapters)
    totalChapters?.let { put("totalChapters", it) }
    put("completion", completion.name)
    put("summary", summary)
    put("summaryLinks", JSONArray().apply {
        summaryLinks.forEach { link ->
            put(JSONObject().apply {
                put("start", link.start)
                put("end", link.end)
                put("target", link.target)
                put("kind", link.kind.name)
            })
        }
    })
    sourceUrl?.let { put("sourceUrl", it) }
    publishedAt?.let { put("publishedAt", it) }
    updatedAt?.let { put("updatedAt", it) }
    put("updatedTrusted", updatedTrusted)
    kudos?.let { put("kudos", it) }
    hits?.let { put("hits", it) }
    put("chapters", JSONArray().apply {
        chapters.forEach { ch ->
            put(JSONObject().apply {
                ch.remoteChapterId?.let { put("id", it) }
                put("title", ch.title)
            })
        }
    })
}.toString()

internal fun String.toRemoteSnapshot(): RemoteWorkSnapshot? = runCatching {
    val o = JSONObject(this)
    fun arr(key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter(String::isNotBlank)
    }
    val links = o.optJSONArray("summaryLinks")?.let { a ->
        (0 until a.length()).mapNotNull { i ->
            val l = a.optJSONObject(i) ?: return@mapNotNull null
            LinkFormat(
                start = l.optInt("start"),
                end = l.optInt("end"),
                target = l.optString("target"),
                kind = runCatching { LinkKind.valueOf(l.optString("kind")) }.getOrDefault(LinkKind.EXTERNAL),
            )
        }
    }.orEmpty()
    val chapters = o.optJSONArray("chapters")?.let { a ->
        (0 until a.length()).mapNotNull { i ->
            val c = a.optJSONObject(i) ?: return@mapNotNull null
            RemoteChapterRef(
                remoteChapterId = c.optString("id").takeIf { it.isNotBlank() && !c.isNull("id") },
                title = c.optString("title"),
            )
        }
    }.orEmpty()
    RemoteWorkSnapshot(
        remoteId = o.optString("remoteId"),
        title = o.optString("title"),
        author = o.optString("author"),
        rating = o.optString("rating"),
        warnings = arr("warnings"),
        category = o.optString("category"),
        fandoms = arr("fandoms"),
        relationships = arr("relationships"),
        characters = arr("characters"),
        additionalTags = arr("additionalTags"),
        language = o.optString("language"),
        wordCount = o.optInt("wordCount"),
        wordsKnown = o.optBoolean("wordsKnown", true),
        publishedChapters = o.optInt("publishedChapters"),
        totalChapters = if (o.has("totalChapters") && !o.isNull("totalChapters")) o.optInt("totalChapters") else null,
        completion = runCatching { WorkCompletion.valueOf(o.optString("completion")) }
            .getOrDefault(WorkCompletion.UNKNOWN),
        summary = o.optString("summary"),
        summaryLinks = links,
        sourceUrl = o.optString("sourceUrl").takeIf { it.isNotBlank() && !o.isNull("sourceUrl") },
        publishedAt = o.optString("publishedAt").takeIf { it.isNotBlank() && !o.isNull("publishedAt") },
        updatedAt = o.optString("updatedAt").takeIf { it.isNotBlank() && !o.isNull("updatedAt") },
        updatedTrusted = o.optBoolean("updatedTrusted", true),
        kudos = if (o.has("kudos") && !o.isNull("kudos")) o.optInt("kudos") else null,
        hits = if (o.has("hits") && !o.isNull("hits")) o.optInt("hits") else null,
        chapters = chapters,
    )
}.getOrNull()

internal fun String.unreadBeforeCheck(): Boolean? = runCatching {
    JSONObject(this).getBoolean("unreadBeforeCheck")
}.getOrNull()

internal fun WorkUpdateDiff.toJson(unreadBeforeCheck: Boolean? = null): String = JSONObject().apply {
    unreadBeforeCheck?.let { put("unreadBeforeCheck", it) }
    put("identityUncertain", identityUncertain)
    if (identityUncertainOldIndexes.isNotEmpty()) {
        put("identityUncertainOldIndexes", JSONArray().apply { identityUncertainOldIndexes.forEach { put(it) } })
    }
    identityFailure?.let { put("identityFailure", it) }
    recoveredIdentity?.let {
        put("recoveredIdentity", JSONObject().put("id", it.remoteChapterId).put("bodyDigest", it.bodyDigest))
    }
    put("bodyRevisions", JSONArray(bodyRevisions))
    put("revisionTitles", JSONArray(revisionTitles))
    if (downloadTitleIssues.isNotEmpty()) {
        put("downloadTitleIssues", JSONArray().apply {
            downloadTitleIssues.forEach { issue ->
                put(JSONObject().put("index", issue.index).put("outline", issue.outlineTitle)
                    .put("file", issue.fileTitle).put("duplicate", issue.duplicate).put("digest", issue.bodyDigest))
            }
        })
    }
    put("detailsChanged", detailsChanged)
    put("detailsChangedFields", JSONArray(detailsChangedFields))
    put("added", JSONArray().apply { addedChapters.forEach { put(it.toJson()) } })
    put("removed", JSONArray().apply { removedChapters.forEach { put(it.toJson()) } })
    put("renamed", JSONArray().apply { renamedChapters.forEach { put(it.toJson()) } })
    put("reordered", reordered)
    put("wordCountBefore", wordCountBefore)
    put("wordCountAfter", wordCountAfter)
    publishedBefore?.let { put("publishedBefore", it) }
    publishedAfter?.let { put("publishedAfter", it) }
    totalAfter?.let { put("totalAfter", it) }
    updatedDateBefore?.let { put("updatedDateBefore", it) }
    updatedDateAfter?.let { put("updatedDateAfter", it) }
    put("updatedDateChanged", updatedDateChanged)
}.toString()

private fun ChapterDelta.toJson(): JSONObject = JSONObject().apply {
    remoteChapterId?.let { put("id", it) }
    put("title", title)
    oldIndex?.let { put("oldIndex", it) }
    newIndex?.let { put("newIndex", it) }
}

private fun ChapterRename.toJson(): JSONObject = JSONObject().apply {
    remoteChapterId?.let { put("id", it) }
    put("oldTitle", oldTitle)
    put("newTitle", newTitle)
}

internal fun String.toWorkUpdateDiff(): WorkUpdateDiff? = runCatching {
    val o = JSONObject(this)
    fun strings(key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }
    }
    fun deltas(key: String): List<ChapterDelta> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val d = a.optJSONObject(i) ?: return@mapNotNull null
            ChapterDelta(
                remoteChapterId = d.optString("id").takeIf { it.isNotBlank() && !d.isNull("id") },
                title = d.optString("title"),
                oldIndex = if (d.has("oldIndex")) d.optInt("oldIndex") else null,
                newIndex = if (d.has("newIndex")) d.optInt("newIndex") else null,
            )
        }
    }
    val renames = o.optJSONArray("renamed")?.let { a ->
        (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONObject(i) ?: return@mapNotNull null
            ChapterRename(
                remoteChapterId = r.optString("id").takeIf { it.isNotBlank() && !r.isNull("id") },
                oldTitle = r.optString("oldTitle"),
                newTitle = r.optString("newTitle"),
            )
        }
    }.orEmpty()
    WorkUpdateDiff(
        identityUncertain = o.optBoolean("identityUncertain"),
        identityUncertainOldIndexes = o.optJSONArray("identityUncertainOldIndexes")?.let { a ->
            (0 until a.length()).map { a.optInt(it) }
        }.orEmpty(),
        identityFailure = o.optString("identityFailure").takeIf { it.isNotBlank() && !o.isNull("identityFailure") },
        recoveredIdentity = o.optJSONObject("recoveredIdentity")?.let {
            val id = it.optString("id")
            val digest = it.optString("bodyDigest")
            if (id.isBlank() || digest.isBlank()) null
            else org.ao3reader.core.model.RecoveredChapterIdentity(id, digest)
        },
        bodyRevisions = strings("bodyRevisions"),
        revisionTitles = strings("revisionTitles"),
        downloadTitleIssues = o.optJSONArray("downloadTitleIssues")?.let { issues ->
            List(issues.length()) { index ->
                val issue = issues.getJSONObject(index)
                DownloadTitleIssue(
                    issue.getInt("index"), issue.getString("outline"), issue.getString("file"),
                    issue.getBoolean("duplicate"), issue.getString("digest"),
                )
            }
        }.orEmpty(),
        detailsChanged = o.optBoolean("detailsChanged"),
        detailsChangedFields = strings("detailsChangedFields"),
        addedChapters = deltas("added"),
        removedChapters = deltas("removed"),
        renamedChapters = renames,
        reordered = o.optBoolean("reordered"),
        wordCountBefore = o.optInt("wordCountBefore"),
        wordCountAfter = o.optInt("wordCountAfter"),
        publishedBefore = if (o.has("publishedBefore") && !o.isNull("publishedBefore")) o.optInt("publishedBefore") else null,
        publishedAfter = if (o.has("publishedAfter") && !o.isNull("publishedAfter")) o.optInt("publishedAfter") else null,
        totalAfter = if (o.has("totalAfter") && !o.isNull("totalAfter")) o.optInt("totalAfter") else null,
        updatedDateBefore = o.optString("updatedDateBefore").takeIf { it.isNotBlank() && !o.isNull("updatedDateBefore") },
        updatedDateAfter = o.optString("updatedDateAfter").takeIf { it.isNotBlank() && !o.isNull("updatedDateAfter") },
        updatedDateChanged = o.optBoolean("updatedDateChanged"),
    )
}.getOrNull()
