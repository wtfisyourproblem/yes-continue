package org.ao3reader.core.model

enum class UpdateIntent {
    DETAIL_CHECK,
    MANUAL_SYNC,
    FIRST_DOWNLOAD,
    REDOWNLOAD,
    BATCH_DOWNLOAD,
    ON_DEMAND_CHAPTER,
}

/** 远端目录里的一章：稳定身份由 [remoteChapterId] 给出，缺失时只能走兼容匹配。 */
data class RemoteChapterRef(
    val remoteChapterId: String?,
    val title: String,
)

data class RemoteWorkSnapshot(
    val remoteId: String,
    val title: String,
    val author: String,
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val category: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val language: String = "",
    val wordCount: Int = 0,
    val wordsKnown: Boolean = true,
    val publishedChapters: Int = 0,
    val totalChapters: Int? = null,
    val completion: WorkCompletion = WorkCompletion.UNKNOWN,
    val summary: String = "",
    val summaryLinks: List<LinkFormat> = emptyList(),
    val sourceUrl: String? = null,
    val publishedAt: String? = null,
    val updatedAt: String? = null,
    val updatedTrusted: Boolean = true,
    val kudos: Int? = null,
    val hits: Int? = null,
    val chapters: List<RemoteChapterRef> = emptyList(),
)

data class ChapterDelta(
    val remoteChapterId: String?,
    val title: String,
    val oldIndex: Int? = null,
    val newIndex: Int? = null,
)

data class ChapterRename(
    val remoteChapterId: String?,
    val oldTitle: String,
    val newTitle: String,
)

/** 文件缺少可靠的章节对应信息时，记录用户实际核对的标题和该章正文摘要值。 */
data class DownloadTitleIssue(
    val index: Int,
    val outlineTitle: String,
    val fileTitle: String,
    val duplicate: Boolean,
    val bodyDigest: String,
)

data class RecoveredChapterIdentity(val remoteChapterId: String, val bodyDigest: String)

enum class UpdateAdoptionPolicy {
    STANDARD,
    REPLACE_CONTENT_KEEP_NOTES,
    ;

    companion object {
        /** 策略含义或处理规则调整时递增，令旧策略签发的确认失效。 */
        const val KEY_VERSION = 1
    }
}

data class WorkUpdateDiff(
    val detailsChanged: Boolean = false,
    val detailsChangedFields: List<String> = emptyList(),
    val addedChapters: List<ChapterDelta> = emptyList(),
    val removedChapters: List<ChapterDelta> = emptyList(),
    val renamedChapters: List<ChapterRename> = emptyList(),
    val reordered: Boolean = false,
    val wordCountBefore: Int = 0,
    val wordCountAfter: Int = 0,
    val publishedBefore: Int? = null,
    val publishedAfter: Int? = null,
    val totalAfter: Int? = null,
    val updatedDateBefore: String? = null,
    val updatedDateAfter: String? = null,
    val updatedDateChanged: Boolean = false,
    val identityUncertain: Boolean = false,
    val identityUncertainOldIndexes: List<Int> = emptyList(),
    val recoveredIdentity: RecoveredChapterIdentity? = null,
    val identityFailure: String? = null,
    val bodyRevisions: List<String> = emptyList(),
    val revisionTitles: List<String> = emptyList(),
    val downloadTitleIssues: List<DownloadTitleIssue> = emptyList(),
) {
    val wordCountChanged: Boolean get() = wordCountBefore != wordCountAfter
    val bodySuspect: Boolean get() = wordCountChanged || identityUncertain
    val structureChanged: Boolean
        get() = addedChapters.isNotEmpty() || removedChapters.isNotEmpty() ||
            renamedChapters.isNotEmpty() || reordered

    val isSignificant: Boolean
        get() = downloadTitleIssues.isNotEmpty() || bodyRevisions.isNotEmpty() ||
            detailsChanged || structureChanged || wordCountChanged

    val isDateOnly: Boolean get() = !isSignificant && updatedDateChanged

    val requiresReview: Boolean get() = isSignificant || identityUncertain

    val removedCount: Int get() = removedChapters.size
    val addedCount: Int get() = addedChapters.size
    val changedCount: Int get() = renamedChapters.size +
        (if (reordered) 1 else 0) +
        (if (bodySuspect) 1 else 0)

    fun summaryText(): String {
        val parts = ArrayList<String>(4)
        if (downloadTitleIssues.isNotEmpty()) parts += "需核对下载标题 ${downloadTitleIssues.size} 章"
        if (addedChapters.isNotEmpty()) parts += "新增 ${addedChapters.size} 章"
        if (removedChapters.isNotEmpty()) parts += "删章 ${removedChapters.size} 章"
        if (renamedChapters.isNotEmpty()) parts += "改名 ${renamedChapters.size} 章"
        if (reordered) parts += "章节调序"
        if (bodyRevisions.isNotEmpty()) parts += "正文修订 ${bodyRevisions.size} 章"
        else if (wordCountChanged) parts += "正文可能有更新（字数 ${wordCountBefore} → ${wordCountAfter}）"
        if (detailsChanged) parts += "详情有更新"
        if (identityUncertain) parts += "存在无法确认身份的章节"
        return if (parts.isEmpty()) "" else parts.joinToString("；")
    }

    companion object {
        fun dateOnly(
            dateBefore: String?,
            dateAfter: String?,
        ): WorkUpdateDiff = WorkUpdateDiff(
            updatedDateBefore = dateBefore,
            updatedDateAfter = dateAfter,
            updatedDateChanged = dateBefore != dateAfter,
        )
    }
}

enum class PendingUpdateStatus { NONE, PENDING, DEFERRED, APPLIED, STALE }

enum class ReadCoverage { UNKNOWN, COMPLETE, INCOMPLETE }

enum class UpdateErrorKind {
    AUTHENTICATION,
    ADULT_CONSENT,
    CHALLENGE,
    RATE_LIMIT,
    NETWORK,
    INACCESSIBLE,
    INCOMPLETE_OUTLINE,
    UNKNOWN,
}

data class UpdateCheck(
    val workId: Long,
    val remoteId: String? = null,
    val localVersion: Long = 0,
    val localHasReadableCopy: Boolean = false,
    val localHasCompleteCopy: Boolean = false,
    val target: RemoteWorkSnapshot? = null,
    val diff: WorkUpdateDiff? = null,
    val pendingStatus: PendingUpdateStatus = PendingUpdateStatus.NONE,
    val errorKind: UpdateErrorKind? = null,
    val errorMessage: String? = null,
    val checkedAt: Long = 0,
    val deferredSameDiff: Boolean = false,
) {
    val hasSubstantiveUpdate: Boolean get() = diff?.requiresReview == true
    val remoteAccessible: Boolean get() = errorKind != UpdateErrorKind.INACCESSIBLE && errorKind == null

    val identityUncertain: Boolean get() = diff?.identityUncertain == true

    val adoptionPolicy: UpdateAdoptionPolicy?
        get() {
            if (errorKind != null) return null
            val changes = diff ?: return null
            return when {
                changes.identityUncertain -> UpdateAdoptionPolicy.REPLACE_CONTENT_KEEP_NOTES
                changes.isSignificant -> UpdateAdoptionPolicy.STANDARD
                else -> null
            }
        }


    val needsConfirmation: Boolean get() = adoptionPolicy != null && confirmKey != null

    val confirmKey: String?
        get() {
            val snapshot = target ?: return null
            val changes = diff ?: return null
            val policy = adoptionPolicy ?: return null
            return updateConfirmKey(workId, localVersion, snapshot, changes, policy)
        }
}

data class UpdateApproval(
    val workId: Long,
    val localVersion: Long,
    val confirmKey: String,
    val policy: UpdateAdoptionPolicy = UpdateAdoptionPolicy.STANDARD,
)

sealed interface CommitResult {
    data class Committed(
        val workId: Long,
        val newVersion: Long,
        val appliedDiffKey: String = "",
    ) : CommitResult

    data class NeedsRecheck(val message: String) : CommitResult

    data class NeedsReconfirm(val check: UpdateCheck) : CommitResult

    data class Failed(val message: String) : CommitResult
}

fun snapshotContentKey(snapshot: RemoteWorkSnapshot): String = buildString {
    append(snapshot.remoteId).append('|')
    append(snapshot.title.trim()).append('|')
    append(snapshot.author.trim()).append('|')
    append(snapshot.rating).append('|')
    append(snapshot.warnings.joinToString(",")).append('|')
    append(snapshot.category).append('|')
    append(snapshot.fandoms.joinToString(",")).append('|')
    append(snapshot.relationships.joinToString(",")).append('|')
    append(snapshot.characters.joinToString(",")).append('|')
    append(snapshot.additionalTags.joinToString(",")).append('|')
    append(snapshot.language).append('|')
    append(snapshot.wordCount).append('|')
    append(snapshot.completion.name).append('|')
    append(snapshot.summary.hashCode()).append('|')
    append(snapshot.summaryLinks.joinToString(";") { "${it.start},${it.end},${it.target}" }).append('|')
    append(snapshot.sourceUrl.orEmpty()).append('|')
    append(snapshot.totalChapters ?: -1).append('|')
    snapshot.chapters.forEach { chapter ->
        append(chapter.remoteChapterId.orEmpty()).append(':').append(chapter.title.trim()).append(',')
    }
}

fun updateConfirmKey(
    workId: Long,
    localVersion: Long,
    snapshot: RemoteWorkSnapshot,
    diff: WorkUpdateDiff,
    policy: UpdateAdoptionPolicy = UpdateAdoptionPolicy.STANDARD,
): String = "$workId:$localVersion:${snapshotContentKey(snapshot)}:${diff.contentKey()}" +
    ":${policy.name}:v${UpdateAdoptionPolicy.KEY_VERSION}"

fun WorkUpdateDiff.contentKey(): String = buildString {
    append(if (detailsChanged) "d[${detailsChangedFields.joinToString(",")}]" else "").append('|')
    addedChapters.forEach { append("+${it.remoteChapterId.orEmpty()}:${it.title.trim()}:${it.newIndex};") }
    append('|')
    removedChapters.forEach { append("-${it.remoteChapterId.orEmpty()}:${it.title.trim()}:${it.oldIndex};") }
    append('|')
    renamedChapters.forEach { append("~${it.remoteChapterId.orEmpty()}:${it.oldTitle}->${it.newTitle};") }
    append('|').append(if (reordered) "reordered" else "").append('|')
    append("$wordCountBefore>$wordCountAfter|")
    append("${publishedBefore ?: ""}>${publishedAfter ?: ""}|")
    append(totalAfter ?: "").append('|')
    bodyRevisions.forEach { append("body:").append(it).append("|") }
    downloadTitleIssues.forEach {
        append("title:").append(it.index).append(':').append(it.duplicate).append(':')
        append(it.outlineTitle.length).append(':').append(it.outlineTitle)
        append(it.fileTitle.length).append(':').append(it.fileTitle).append(':').append(it.bodyDigest).append('|')
    }
    recoveredIdentity?.let { append("identity:${it.remoteChapterId}:${it.bodyDigest}|") }
    append(if (identityUncertain) "uncertain" else "")
    if (identityUncertain && identityUncertainOldIndexes.isNotEmpty()) {
        append(':').append(identityUncertainOldIndexes.joinToString(","))
    }
}

fun chapterBodyHash(body: String): Int = body.trim().hashCode()

fun normalizeTrustedUpdateDay(raw: String?, trusted: Boolean): String? {
    if (!trusted) return null
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val match = Regex("^(\\d{4}-\\d{2}-\\d{2})").find(text) ?: return null
    return match.groupValues[1]
}

/** 笔记跳转的失效原因；空串表示仍可跳转。 */
const val NOTE_JUMP_STATE_INACCESSIBLE = "WORK_INACCESSIBLE"
const val NOTE_JUMP_STATE_CHANGED = "QUOTE_CHANGED"
const val NOTE_JUMP_STATE_CHAPTER_REMOVED = "CHAPTER_REMOVED"
const val NOTE_JUMP_STATE_LOCAL_RETAINED = "LOCAL_RETAINED"

const val NOTE_JUMP_STATE_IDENTITY_UNCERTAIN = "IDENTITY_UNCERTAIN"

/** 本地保留章的索引基数与历史「已删除章」共用同一段空间。 */
@Suppress("unused")
private fun retainedMarker(): Int = DETACHED_CHAPTER_BASE
