package org.ao3reader.ui.download

import org.ao3reader.core.model.UpdateApproval
import org.ao3reader.core.model.UpdateCheck
import org.ao3reader.core.model.WorkUpdateDiff

internal enum class ReviewGroup(val label: String) {
    REMOVAL("涉及删章"),
    UNAVAILABLE("无法核对，本次不下载"),
    REVISION("正文修订"),
    ADDITION("新增章节"),
    OTHER("其他更新"),
}

/** 同一作品只出现一次，混合变化优先显示删除风险，展开后展示完整差异。 */
internal data class BatchReviewEntry(
    val workId: Long,
    val title: String,
    val diff: WorkUpdateDiff? = null,
    val approval: UpdateApproval? = null,
    val noteCount: Int = 0,
    val problem: String? = null,
) {
    val group = when {
        problem != null || diff == null || approval == null -> ReviewGroup.UNAVAILABLE
        diff.removedCount > 0 -> ReviewGroup.REMOVAL
        diff.bodyRevisions.isNotEmpty() -> ReviewGroup.REVISION
        diff.addedCount > 0 -> ReviewGroup.ADDITION
        else -> ReviewGroup.OTHER
    }
}

internal suspend fun reviewEntry(
    id: Long,
    title: String,
    check: UpdateCheck,
    pendingKey: String? = null,
    countNotes: suspend (List<Int>) -> Int,
): BatchReviewEntry {
    val diff = check.diff
    val key = check.confirmKey
    if (check.workId != id || check.errorKind != null || key == null || diff == null ||
        (pendingKey != null && pendingKey != key)) {
        return BatchReviewEntry(id, title, problem = check.errorMessage ?: "更新已变化，请重新核对。")
    }
    if (diff.identityUncertain || diff.downloadTitleIssues.isNotEmpty()) {
        return BatchReviewEntry(
            id, check.target?.title?.takeIf { it.isNotBlank() } ?: title, diff, approval = null,
            problem = "章节对应关系待核对，请到作品详情查看更新后确认。",
        )
    }
    val indexes = diff.removedChapters.mapNotNull { it.oldIndex }.distinct()
    if (indexes.size != diff.removedCount || indexes.any { it < 0 } ||
        diff.removedChapters.any { it.remoteChapterId.isNullOrBlank() }) {
        return BatchReviewEntry(id, title, problem = "无法确认被删章节的位置。")
    }
    return BatchReviewEntry(
        id, check.target?.title?.takeIf { it.isNotBlank() } ?: title, diff,
        UpdateApproval(id, check.localVersion, key, check.adoptionPolicy ?: org.ao3reader.core.model.UpdateAdoptionPolicy.STANDARD),
        noteCount = if (indexes.isEmpty()) 0 else countNotes(indexes),
    )
}

internal fun List<BatchReviewEntry>.selectedForDownload(skipRemovals: Boolean) = filter {
    it.group != ReviewGroup.UNAVAILABLE && !(skipRemovals && it.group == ReviewGroup.REMOVAL)
}
