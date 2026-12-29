package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.ChapterReadVersionEntity
import org.ao3reader.core.model.RecoveredChapterIdentity
import org.ao3reader.core.model.RemoteWorkSnapshot

internal fun identityBodyDigest(body: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(body.replace("\r\n", "\n").replace('\r', '\n').trim().toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

internal fun needsSingleChapterRecovery(rows: List<ChapterEntity>, target: RemoteWorkSnapshot): Boolean =
    rows.size == 1 && rows.single().remoteChapterId.isNullOrBlank() &&
        target.chapters.size > 1 && target.publishedChapters == target.chapters.size &&
        target.chapters.all { !it.remoteChapterId.isNullOrBlank() } &&
        target.chapters.map { it.remoteChapterId }.distinct().size == target.chapters.size

internal fun recoveredChapterRows(
    rows: List<ChapterEntity>, target: RemoteWorkSnapshot, evidence: RecoveredChapterIdentity?,
): List<ChapterEntity> {
    if (evidence == null || !needsSingleChapterRecovery(rows, target)) return rows
    val old = rows.single()
    if (old.body.isBlank() || identityBodyDigest(old.body) != evidence.bodyDigest ||
        target.chapters.count { it.remoteChapterId == evidence.remoteChapterId } != 1
    ) return rows
    return listOf(old.copy(remoteChapterId = evidence.remoteChapterId))
}

internal fun recoveredReadVersions(
    original: List<ChapterEntity>, recovered: List<ChapterEntity>, reads: List<ChapterReadVersionEntity>,
): List<ChapterReadVersionEntity> {
    val old = original.singleOrNull() ?: return reads
    val new = recovered.singleOrNull() ?: return reads
    if (!old.remoteChapterId.isNullOrBlank() || new.remoteChapterId.isNullOrBlank()) return reads
    return reads.map { if (it.chapterIdentity == old.identityKey()) it.copy(chapterIdentity = new.identityKey()) else it }
}
