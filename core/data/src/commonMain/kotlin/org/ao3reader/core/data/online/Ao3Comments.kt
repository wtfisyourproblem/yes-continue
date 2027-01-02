package org.ao3reader.core.data.online

import com.fleeksoft.ksoup.Ksoup
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPageStatus
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostStatus
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.CommentTargetType
import org.ao3reader.core.model.CommentThread

internal class Ao3Comments(
    private val transport: Ao3HttpTransport,
    private val sessionAvailable: () -> Boolean,
) {
    fun loadComments(
        remoteId: String,
        target: CommentPostTarget?,
        page: Int,
        refresh: Boolean,
    ): CommentThread {
        require(remoteId.matches(Regex("\\d+"))) { "AO3 作品 ID 无效。" }
        if (target != null) validateTargetId(target)
        require(page >= 1) { "评论页码无效。" }
        val url = commentPageUrl(remoteId, target, page)
        val response = transport.request(
            url,
            cacheTtlMs = if (refresh) 0L else COMMENTS_CACHE_MS,
            userAction = true,
            userAgent = Ao3Client.DESKTOP_USER_AGENT,
        )
        val parsed = parseCommentThreadHtml(response.body, response.url, page)
        val status = pageStatus(parsed)
        val composer = if (target != null) parsed.form?.let { form ->
            CommentComposer(
                target = target,
                pseuds = form.pseuds,
                defaultPseudId = form.defaultPseudId,
                guestForm = form.guest,
            )
        } else {
            null
        }
        return CommentThread(
            comments = parsed.comments,
            page = page,
            totalPages = parsed.totalPages,
            status = status,
            composer = composer,
            message = statusMessage(status, parsed.hasForm),
        )
    }

    fun loadComposer(remoteId: String, target: CommentPostTarget): CommentComposer? {
        require(remoteId.matches(Regex("\\d+"))) { "AO3 作品 ID 无效。" }
        validateTargetId(target)
        val url = commentPageUrl(remoteId, target, 1)
        val response = transport.request(
            url,
            cacheTtlMs = 0L,
            allowRetry = false,
            userAction = true,
            userAgent = Ao3Client.DESKTOP_USER_AGENT,
        )
        val parsed = parseCommentThreadHtml(response.body, response.url, 1)
        when {
            parsed.challenge -> throw Ao3ChallengeRequiredException(
                url,
                "AO3 要求完成一次人工浏览器验证后才能评论。",
            )
            parsed.loginWall -> throw Ao3AuthenticationRequired("AO3 登录状态已失效，请重新登录后再评论。")
            parsed.adultGate -> throw Ao3AdultConsentRequired(url)
        }
        val form = parsed.form
        if (form == null) return null
        return CommentComposer(
            target = target,
            pseuds = form.pseuds,
            defaultPseudId = form.defaultPseudId,
            guestForm = form.guest,
        )
    }

    /** 回复时使用父评论对应的表单，父评论可能属于其他章节。 */
    fun post(
        remoteId: String,
        target: CommentPostTarget,
        text: String,
        pseudId: String?,
        parentId: String?,
        guestName: String? = null,
        guestEmail: String? = null,
    ): CommentPostResult {
        require(remoteId.matches(Regex("\\d+"))) { "AO3 作品 ID 无效。" }
        validateTargetId(target)
        val body = text.trim()
        if (body.isEmpty()) {
            return CommentPostResult(CommentPostStatus.REJECTED, "评论内容不能为空。")
        }

        val pageUrl = commentPageUrl(remoteId, target, 1)
        val page = runCatching {
            transport.request(
                pageUrl,
                cacheTtlMs = 0L,
                allowRetry = false,
                userAction = true,
                userAgent = Ao3Client.DESKTOP_USER_AGENT,
            )
        }.getOrElse { failure ->
            return CommentPostResult(
                CommentPostStatus.UNAVAILABLE,
                failure.commentFailureMessage("无法从 AO3 取得评论表单。"),
            )
        }
        val parsed = parseCommentThreadHtml(page.body, page.url, 1)
        when {
            parsed.challenge -> return CommentPostResult(
                CommentPostStatus.VERIFICATION_REQUIRED,
                "AO3 要求先完成一次人工浏览器验证，评论没有发出。",
            )
            parsed.loginWall -> return CommentPostResult(
                CommentPostStatus.NEEDS_LOGIN,
                "AO3 登录状态已失效，请重新登录后再评论。",
            )
            parsed.adultGate -> return CommentPostResult(
                CommentPostStatus.NEEDS_ADULT_CONFIRM,
                "需要在 AO3 确认成人内容后才能评论。",
            )
        }

        val form = if (parentId != null) {
            parsed.replyForms[parentId] ?: run {
                val fetched = runCatching { fetchReplyForm(parentId, pageUrl) }
                val replyForm = fetched.getOrNull()
                if (replyForm == null) {
                    return CommentPostResult(
                        CommentPostStatus.UNAVAILABLE,
                        fetched.exceptionOrNull()?.commentFailureMessage(
                            "无法取得这条评论的回复表单，评论没有发出。",
                        ) ?: "AO3 没有提供这条评论的回复表单（可能已关闭回复或需要登录）。",
                    )
                }
                replyForm
            }
        } else {
            parsed.form ?: return CommentPostResult(
                if (parsed.closed) CommentPostStatus.UNAVAILABLE else CommentPostStatus.NEEDS_LOGIN,
                if (parsed.closed) {
                    "作者关闭了这部作品的评论。"
                } else {
                    "AO3 没有给出评论表单：可能需要登录，或这部作品不接受评论。"
                },
            )
        }

        // 目标校验只对顶层评论做：章节评论必须落在本章对象上； 单章作品允许页面被 302 到章节页（表单变成章节表单），但必须仍属于本作品。
        if (parentId == null) {
            validateTopLevelForm(remoteId, target, form)?.let { message ->
                return CommentPostResult(CommentPostStatus.UNAVAILABLE, message)
            }
        }

        val fields = LinkedHashMap(form.fields)
        fields[form.textField] = body
        if (form.pseudField != null && !pseudId.isNullOrBlank()) {
            fields[form.pseudField] = pseudId
        }
        if (form.guest) {
            val nameField = fields.keys.firstOrNull { it.endsWith("[name]") }
            val emailField = fields.keys.firstOrNull { it.endsWith("[email]") }
            if (nameField != null) {
                if (guestName.isNullOrBlank()) {
                    return CommentPostResult(
                        CommentPostStatus.REJECTED,
                        "当前是 AO3 游客身份，需要填写昵称和邮箱才能评论。",
                    )
                }
                fields[nameField] = guestName.trim()
            }
            if (emailField != null) {
                if (guestEmail.isNullOrBlank() || !guestEmail.contains('@')) {
                    return CommentPostResult(
                        CommentPostStatus.REJECTED,
                        "当前是 AO3 游客身份，需要填写有效邮箱才能评论。",
                    )
                }
                fields[emailField] = guestEmail.trim()
            }
        }
        form.submitField?.let { fields[it] = form.submitValue.orEmpty() }

        val response = runCatching {
            transport.postAction(
                url = form.actionUrl,
                fields = fields,
                referer = pageUrl,
                userAgent = Ao3Client.DESKTOP_USER_AGENT,
            )
        }.getOrElse { failure ->
            // 响应丢失时评论可能已发布，交由用户刷新核对。
            return CommentPostResult(
                if (failure is Ao3RateLimitedException) {
                    CommentPostStatus.REJECTED
                } else {
                    CommentPostStatus.UNCONFIRMED
                },
                failure.commentFailureMessage("提交结果暂时无法确认，请刷新评论后核对。"),
            )
        }

        commentOutcomeFromPage(response.body, response.finalUrl)?.let { return it }

        val location = response.location?.let { absoluteCommentUrl(it) }
            ?: return CommentPostResult(
                CommentPostStatus.REJECTED,
                "AO3 没有接受这条评论（HTTP ${response.statusCode}），请稍后重试。",
            )

        val redirectPath = pathOf(location)
        if (redirectPath.startsWith("/users/login") || redirectPath.startsWith("/auth_error")) {
            return CommentPostResult(
                CommentPostStatus.NEEDS_LOGIN,
                "AO3 会话已失效，评论没有发出；请重新登录后再试。",
            )
        }

        if (sameCommentPath(location, form.actionUrl)) {
            return CommentPostResult(
                CommentPostStatus.REJECTED,
                "AO3 没有保存这条评论（表单令牌可能已失效）。请刷新评论后重试。",
            )
        }

        val followed = runCatching {
            transport.request(location, allowRetry = false, userAction = true)
        }.getOrNull()
        if (followed == null) {
            return CommentPostResult(
                CommentPostStatus.UNCONFIRMED,
                "已提交，但暂时无法向 AO3 核实结果；请刷新评论确认后再决定是否重发。",
            )
        }
        return commentOutcomeFromPage(followed.body, followed.url, expectedPage = form.actionUrl)
            ?: CommentPostResult(
                CommentPostStatus.UNCONFIRMED,
                "AO3 没有明确确认这条评论是否发出，请刷新评论核对。",
            )
    }

    private fun pageStatus(parsed: ParsedCommentThread): CommentPageStatus = when {
        parsed.challenge -> CommentPageStatus.VERIFICATION_REQUIRED
        parsed.adultGate -> CommentPageStatus.RESTRICTED
        parsed.loginWall -> CommentPageStatus.LOGIN_REQUIRED
        parsed.closed -> CommentPageStatus.COMMENTS_CLOSED
        !parsed.hasCommentSection && parsed.comments.isEmpty() -> CommentPageStatus.UNAVAILABLE
        else -> CommentPageStatus.OPEN
    }

    private fun validateTargetId(target: CommentPostTarget) {
        if (target is CommentPostTarget.Chapter) {
            require(target.chapterId.matches(Regex("\\d+"))) { "AO3 章节 ID 无效。" }
        }
    }

    private fun validateTopLevelForm(
        remoteId: String,
        target: CommentPostTarget,
        form: ParsedCommentForm,
    ): String? = when (target) {
        is CommentPostTarget.Chapter -> {
            val wrongType = form.targetType != CommentTargetType.CHAPTER
            val wrongId = form.targetId.isNotBlank() && form.targetId != target.chapterId
            if (wrongType || wrongId) {
                "AO3 这一页没有提供本章的评论表单，已避免误发成作品评论。请到 AO3 网页评论。"
            } else {
                null
            }
        }
        CommentPostTarget.Work -> {
            val otherWork = form.targetType == CommentTargetType.WORK &&
                form.targetId.isNotBlank() && form.targetId != remoteId
            if (otherWork) "AO3 返回的评论表单属于另一部作品，已取消提交。" else null
        }
    }

    private fun fetchReplyForm(parentId: String, referer: String): ParsedCommentForm? {
        val url = "${SiteEndpoint.origin}/comments/add_comment_reply?id=$parentId&view_full_work=true"
        val response = transport.request(
            url,
            accept = "text/javascript, application/javascript, */*",
            cacheTtlMs = 0L,
            allowRetry = false,
            userAction = true,
            userAgent = Ao3Client.DESKTOP_USER_AGENT,
            headers = mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to referer,
            ),
        )
        val fragment = extractReplyFormHtml(response.body) ?: return null
        val document = Ksoup.parseBodyFragment(fragment, url)
        val parsed = document.selectFirst("form")?.let(::parseCommentForm) ?: return null
        return if (parsed.parentId == null) parsed.copy(parentId = parentId) else parsed
    }

    private fun commentPageUrl(remoteId: String, target: CommentPostTarget?, page: Int): String = buildString {
        append(SiteEndpoint.origin)
        when (target) {
            is CommentPostTarget.Chapter -> append("/chapters/").append(target.chapterId).append("/comments")
            CommentPostTarget.Work, null -> append("/works/").append(remoteId).append("/comments")
        }
        append("?view_adult=true&show_comments=true")
        if (page > 1) append("&page=").append(page)
    }

    private fun absoluteCommentUrl(raw: String): String = SiteEndpoint.toTransport(raw)

    private fun sameCommentPath(a: String, b: String): Boolean {
        val left = pathOf(a).trimEnd('/')
        val right = pathOf(b).trimEnd('/')
        return left.isNotEmpty() && left == right
    }

    private fun statusMessage(status: CommentPageStatus, hasForm: Boolean): String? = when (status) {
        CommentPageStatus.COMMENTS_CLOSED -> "作者关闭了这部作品的评论。"
        CommentPageStatus.LOGIN_REQUIRED ->
            if (sessionAvailable()) {
                "AO3 登录状态已失效，请重新登录后查看评论。"
            } else {
                "这部作品的评论需要登录 AO3 后才能查看。"
            }
        CommentPageStatus.RESTRICTED -> "需要在 AO3 确认成人内容后才能查看评论。"
        CommentPageStatus.VERIFICATION_REQUIRED -> "AO3 要求完成一次人工浏览器验证后才能读取评论。"
        CommentPageStatus.UNAVAILABLE -> "AO3 返回的页面无法识别评论区（可能改版或需要登录）。"
        CommentPageStatus.OPEN ->
            if (hasForm) null else "当前无法在应用内发表评论，可以到 AO3 网页评论。"
    }

    private fun Throwable.commentFailureMessage(fallback: String): String = when (this) {
        is Ao3ChallengeRequiredException -> "AO3 要求先完成一次人工浏览器验证。"
        is Ao3RateLimitedException -> message ?: "AO3 正在限流，请稍后重试。"
        is Ao3NetworkException -> message ?: fallback
        is Ao3AuthenticationRequired -> message ?: "需要先登录 AO3。"
        is Ao3WorkRestricted -> message ?: "这篇作品需要登录 AO3 后才能查看。"
        is Ao3HttpException -> message ?: fallback
        else -> message ?: fallback
    }

    private companion object {
        const val COMMENTS_CACHE_MS = 20_000L
    }
}

internal fun extractReplyFormHtml(raw: String): String? {
    if (raw.isBlank()) return null
    val decoded = raw.replace("\\/", "/")
        .replace("\\n", "\n")
        .replace("\\r", "")
        .replace("\\\"", "\"")
        .replace("\\'", "'")
    val start = decoded.indexOf("<form", ignoreCase = true)
    if (start < 0) return null
    val end = decoded.indexOf("</form>", start, ignoreCase = true)
    if (end < 0) return null
    return decoded.substring(start, end + "</form>".length)
}
