package org.ao3reader.core.data.online

import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.WorkActionResult

internal class Ao3WorkActions(private val transport: Ao3HttpTransport) {
    private val formsLock = PlatformLock()
    private val cachedActionForms = HashMap<String, WorkActionPage>()

    /** 会话轮换后旧 token 全部作废，必须整体清空。 */
    fun clearForms() = formsLock.withSync { cachedActionForms.clear() }

    fun performAction(remoteId: String, action: String): WorkActionResult {
        require(remoteId.matches(Regex("\\d+"))) { "AO3 作品 ID 无效。" }
        require(action in setOf("kudos", "later_on", "later_off", "subscribe", "unsubscribe")) { "不支持的 AO3 操作：$action" }

        val cachedPage = formsLock.withSync { cachedActionForms[remoteId] }
        val page = cachedPage?.takeIf { it.forms.containsKey(action) }
            ?: fetchWorkActionPage(remoteId)?.also { formsLock.withSync { cachedActionForms[remoteId] = it } }
        if (page == null) {
            return WorkActionResult(false, unavailableMessage(actionLabel(action)))
        }

        if (action == "kudos" && !page.loggedIn) {
            return WorkActionResult(
                false,
                "请先登录 AO3 再送 Kudos；游客点赞不会记到账号。",
                requiresLogin = true,
            )
        }

        val forms = page.forms
        val form = forms[action]
        if (form == null) {
            val alreadySatisfied = when (action) {
                "later_on" -> forms.containsKey("later_off")
                "later_off" -> forms.containsKey("later_on")
                "subscribe" -> forms.containsKey("unsubscribe")
                "unsubscribe" -> forms.containsKey("subscribe")
                else -> false
            }
            if (alreadySatisfied) {
                return WorkActionResult(true, actionSuccessMessage(action))
            }
            if (action == "kudos") {
                return WorkActionResult(
                    false,
                    "这部作品没有 Kudos 按钮：可能是你自己的作品，或作者限制了你。",
                )
            }
            return WorkActionResult(false, unavailableMessage(actionLabel(action)))
        }

        val response = transport.postAction(
            url = form.url,
            fields = LinkedHashMap(form.fields),
            referer = "${SiteEndpoint.origin}/works/$remoteId?view_adult=true",
            accept = if (action == "kudos") KUDOS_ACCEPT else "text/html,application/xhtml+xml",
        )

        if (action == "kudos") {
            return handleKudosResponse(remoteId, response)
        }

        if (response.statusCode !in 200..399) {
            cachedActionForms.clear()
            return WorkActionResult(
                false,
                "AO3 没有接受这次操作（HTTP ${response.statusCode}），请稍后重试。",
            )
        }
        if (response.location?.contains("/users/login") == true) {
            cachedActionForms.clear()
            return WorkActionResult(false, "AO3 会话已失效，请重新登录。", requiresLogin = true)
        }
        if (response.location?.contains("/auth_error") == true) {
            cachedActionForms.clear()
            return WorkActionResult(
                false,
                "AO3 拒绝了这次操作（认证或 CSRF 校验未通过），请重新登录后再试。",
            )
        }
        cachedActionForms.remove(remoteId)
        return WorkActionResult(true, actionSuccessMessage(action))
    }

    fun subscriptionState(remoteId: String): Boolean? {
        if (!remoteId.matches(Regex("\\d+"))) return null
        return runCatching {
            val page = transport.request(
                "${SiteEndpoint.origin}/works/$remoteId?view_adult=true",
                allowRetry = false,
                userAction = true,
                userAgent = Ao3Client.DESKTOP_USER_AGENT,
            )
            if (page.url.contains("/users/login") || page.url.contains("/auth_error")) {
                return@runCatching null
            }
            val forms = parseWorkActionFormsHtml(page.body, remoteId)
            when {
                forms.containsKey("unsubscribe") -> true
                forms.containsKey("subscribe") -> false
                else -> null
            }
        }.getOrNull()
    }

    private fun handleKudosResponse(remoteId: String, response: Ao3RawResponse): WorkActionResult {
        if (response.location?.contains("/users/login") == true) {
            cachedActionForms.remove(remoteId)
            return WorkActionResult(false, "AO3 会话已失效，请重新登录。", requiresLogin = true)
        }
        if (response.location?.contains("/auth_error") == true) {
            cachedActionForms.clear()
            return WorkActionResult(
                false,
                "AO3 拒绝了这次操作（认证或 CSRF 校验未通过），请重新登录后再试。",
            )
        }
        return when (response.statusCode) {
            200, 201 -> {
                if (isChallengeHtml(response.body)) {
                    cachedActionForms.clear()
                    return WorkActionResult(false, "AO3 要求完成一次人工浏览器验证，请稍后重试。")
                }
                cachedActionForms.remove(remoteId)
                WorkActionResult(true, "已送出 Kudos。")
            }
            422 -> {
                cachedActionForms.remove(remoteId)
                classifyKudosErrorBody(response.body)
            }
            302, 303 -> {
                cachedActionForms.remove(remoteId)
                verifyKudosFlash(response.location)
            }
            else -> {
                cachedActionForms.clear()
                WorkActionResult(false, "AO3 没有接受这次操作（HTTP ${response.statusCode}），请稍后重试。")
            }
        }
    }

    private fun verifyKudosFlash(location: String?): WorkActionResult {
        if (location.isNullOrBlank()) {
            return WorkActionResult(false, "AO3 没有返回可判定的结果，请打开作品页确认。")
        }
        val page = runCatching {
            transport.request(location, allowRetry = false, userAction = true)
        }.getOrNull()
        if (page == null) {
            return WorkActionResult(false, "已提交，但无法确认 AO3 是否记录；请打开作品页核对后再试。")
        }
        return when (val flash = parseKudosFlashHtml(page.body)) {
            is KudosFlash.Notice -> WorkActionResult(true, "已送出 Kudos。")
            is KudosFlash.Already -> WorkActionResult(true, flash.message, alreadyDone = true)
            is KudosFlash.Error -> WorkActionResult(
                false,
                flash.message,
                requiresLogin = flash.message.contains("logged in", ignoreCase = true) ||
                    flash.message.contains("guest", ignoreCase = true),
            )
            null -> WorkActionResult(false, "已提交，但 AO3 没有返回可判定的结果；请打开作品页核对后再试。")
        }
    }

    private fun fetchWorkActionPage(remoteId: String): WorkActionPage? {
        val url = "${SiteEndpoint.origin}/works/$remoteId?view_adult=true"
        var challenged = false
        val page = runCatching {
            transport.request(
                url,
                allowRetry = false,
                userAction = true,
                userAgent = Ao3Client.DESKTOP_USER_AGENT,
            )
        }.getOrNull()

        if (page != null) {
            when {
                page.url.contains("/users/login") || isLoginHtml(page.body) -> {
                    return null
                }
                page.url.contains("/auth_error") -> {
                    return null
                }
                isChallengeHtml(page.body) -> {
                    challenged = true
                }
                else -> {
                    val parsed = parseWorkActionPageHtml(page.body, remoteId)
                    if (parsed.forms.isNotEmpty()) {
                        return parsed
                    }
                }
            }
        }

        val fallback = transport.webFetch(url)
        if (fallback.isNullOrBlank()) {
            if (challenged) {
                cachedActionForms.clear()
                throw Ao3ChallengeRequiredException(url, "AO3 要求完成一次人工浏览器验证。")
            }
            return null
        }
        if (isChallengeHtml(fallback)) {
            cachedActionForms.clear()
            throw Ao3ChallengeRequiredException(url, "AO3 要求完成一次人工浏览器验证。")
        }
        if (isLoginHtml(fallback)) {
            return null
        }
        if (isChallengeHtml(fallback)) {
            return null
        }
        val parsed = parseWorkActionPageHtml(fallback, remoteId)
        if (parsed.forms.isNotEmpty()) {
            return parsed
        }
        return null
    }

    private companion object {
        const val KUDOS_ACCEPT = "text/javascript, application/javascript"
    }
}
