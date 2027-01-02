package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostStatus
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.CommentThread

class OnlineCommentsRepository(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val refreshOutline: suspend (workId: Long) -> Int,
) {
    private val client: Ao3Client get() = session.client
    suspend fun resolveCommentTarget(
        workId: Long,
        chapterIndex: Int,
    ): CommentTargetResolution = withContext(Dispatchers.IO) {
        val chapters = workDao.chapterListLite(workId)
        if (chapters.size <= 1) return@withContext CommentTargetResolution.Resolved(CommentPostTarget.Work)
        val row = chapters.getOrNull(chapterIndex)
            ?: return@withContext CommentTargetResolution.Missing("本地没有第 ${chapterIndex + 1} 章。")
        var chapterId = row.remoteChapterId?.takeIf { it.matches(Regex("\\d+")) }
        if (chapterId == null) {
            runCatching { refreshOutline(workId) }
            chapterId = workDao.chapterListLite(workId).getOrNull(chapterIndex)
                ?.remoteChapterId?.takeIf { it.matches(Regex("\\d+")) }
        }
        chapterId?.let { CommentTargetResolution.Resolved(CommentPostTarget.Chapter(it, chapterIndex)) }
            ?: CommentTargetResolution.Missing("无法确认第 ${chapterIndex + 1} 章的 AO3 章节 ID。")
    }

    suspend fun loadComments(
        remoteId: String,
        target: CommentPostTarget?,
        page: Int = 1,
        refresh: Boolean = false,
    ): CommentThread = withContext(Dispatchers.IO) {
        client.loadComments(remoteId, target, page, refresh)
    }

    suspend fun loadCommentComposer(
        remoteId: String,
        target: CommentPostTarget,
    ): CommentComposer? = withContext(Dispatchers.IO) {
        runCatching { client.loadCommentComposer(remoteId, target) }
            .getOrNull()
    }

    /** 提交结果未知时提示用户刷新核对，协程取消继续向上传播。 */
    suspend fun postComment(
        remoteId: String,
        target: CommentPostTarget,
        text: String,
        pseudId: String?,
        parentId: String? = null,
        guestName: String? = null,
        guestEmail: String? = null,
    ): CommentPostResult = withContext(Dispatchers.IO) {
        runCatching {
            client.postComment(
                remoteId = remoteId,
                target = target,
                text = text,
                pseudId = pseudId,
                parentId = parentId,
                guestName = guestName,
                guestEmail = guestEmail,
            )
        }.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            CommentPostResult(
                status = CommentPostStatus.UNCONFIRMED,
                message = failure.toUserMessage(),
            )
        }
    }
}

sealed interface CommentTargetResolution {
    data class Resolved(val target: CommentPostTarget) : CommentTargetResolution
    data class Missing(val reason: String) : CommentTargetResolution
}
