package org.ao3reader.core.data.online

import io.ktor.http.Url
import io.ktor.http.encodedPath
import org.ao3reader.core.model.WorkActionResult

internal data class ActionFormSpec(
    val url: String,
    val fields: LinkedHashMap<String, String>,
)

internal data class WorkActionPage(
    val forms: Map<String, ActionFormSpec>,
    val loggedIn: Boolean,
)

internal sealed interface KudosFlash {
    data class Notice(val message: String) : KudosFlash

    /** 同一账号已经点过 Kudos。 */
    data class Already(val message: String) : KudosFlash

    data class Error(val message: String) : KudosFlash
}

internal fun classifyKudosErrorBody(body: String): WorkActionResult {
    val serverMessage = ERROR_MESSAGE_PATTERN.find(body)?.groupValues?.get(1)
        ?.replace("\\\"", "\"")
        ?.replace("\\n", " ")
        ?.replace("\\/", "/")
        ?.replace("\\\\", "\\")
        ?.trim()
        ?.takeIf(String::isNotBlank)
    val message = serverMessage ?: return WorkActionResult(false, tokenRejectionMessage(body))
    val lower = message.lowercase()
    return when {
        lower.contains("already") || lower.contains("taken") ->
            WorkActionResult(true, "你已经给这部作品点过 Kudos 了。", alreadyDone = true)
        lower.contains("logged in") || lower.contains("guest") ->
            WorkActionResult(false, "请先登录 AO3 再送 Kudos。", requiresLogin = true)
        lower.contains("own work") || lower.contains("your own") ->
            WorkActionResult(false, "这是你自己的作品，不能点 Kudos。")
        else -> WorkActionResult(false, "AO3：$message")
    }
}

private fun tokenRejectionMessage(body: String): String =
    if (CSRF_REJECTION_MARKERS.any { body.contains(it, ignoreCase = true) }) {
        "AO3 拒绝了这次提交（表单令牌已失效）。请返回作品页重新进入后再点一次。"
    } else {
        "AO3 没有接受这次 Kudos，也没有给出原因；请打开作品页确认状态。"
    }

internal fun parseKudosFlashHtml(html: String): KudosFlash? {
    for (match in FLASH_PATTERN.findAll(html)) {
        val classes = attrValue(match.groupValues[1], "class").orEmpty()
        if (classes.split(' ', '\t', '\n').none { it.equals("flash", ignoreCase = true) }) continue
        val text = stripTags(match.groupValues[2]).trim()
        if (text.isEmpty() || !text.contains("kudos", ignoreCase = true)) continue
        val isError = classes.contains("error", ignoreCase = true)
        val isNotice = classes.contains("notice", ignoreCase = true)
        if (!isError && !isNotice) continue
        return when {
            isError && (text.contains("already", ignoreCase = true) ||
                text.contains("taken", ignoreCase = true)) -> KudosFlash.Already(text)
            isError -> KudosFlash.Error(text)
            else -> KudosFlash.Notice(text)
        }
    }
    return null
}

private fun stripTags(html: String): String =
    html.replace(TAG_PATTERN, " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace(WHITESPACE_PATTERN, " ")

internal fun parseWorkActionPageHtml(html: String, remoteId: String): WorkActionPage = WorkActionPage(
    forms = parseWorkActionFormsHtml(html, remoteId),
    loggedIn = isLoggedInHtml(html),
)

internal fun parseWorkActionFormsHtml(html: String, remoteId: String): Map<String, ActionFormSpec> {
    val forms = linkedMapOf<String, ActionFormSpec>()
    for (match in FORM_PATTERN.findAll(html)) {
        val attributes = match.groupValues[1]
        val body = match.groupValues[2]
        val rawAction = attrValue(attributes, "action")?.trim().orEmpty()
        if (rawAction.isEmpty()) continue
        if (attrValue(attributes, "method")?.equals("post", ignoreCase = true) != true) continue
        val url = resolveActionUrl(rawAction)
        val path = actionPath(url).removeSuffix("/")
        val action = when {
            path == "/works/$remoteId/mark_for_later" -> "later_on"
            path == "/works/$remoteId/mark_as_read" -> "later_off"
            path == "/kudos" || path == "/works/$remoteId/kudos" -> "kudos"
            SUBSCRIBE_PATH.matches(path) -> "subscribe"
            UNSUBSCRIBE_PATH.matches(path) -> "unsubscribe"
            else -> continue
        }
        if (forms.containsKey(action)) continue
        val fields = parseFormFields(body)
        if (fields["authenticity_token"].isNullOrBlank()) {
            extractActionToken(body)?.let { fields["authenticity_token"] = it }
        }
        if (fields["authenticity_token"].isNullOrBlank()) continue
        forms[action] = ActionFormSpec(url, fields)
    }
    return forms
}

private fun parseFormFields(formHtml: String): LinkedHashMap<String, String> {
    val fields = linkedMapOf<String, String>()
    for (match in INPUT_PATTERN.findAll(formHtml)) {
        val tag = match.groupValues[1]
        val name = attrValue(tag, "name")?.trim().orEmpty()
        if (name.isEmpty() || DISABLED_ATTR.containsMatchIn(tag)) continue
        val type = attrValue(tag, "type")?.lowercase() ?: "text"
        if (type in IGNORED_INPUT_TYPES) continue
        if (type in CHECKABLE_INPUT_TYPES && !CHECKED_ATTR.containsMatchIn(tag)) continue
        fields[name] = attrValue(tag, "value").orEmpty()
    }
    return fields
}

private fun attrValue(tag: String, name: String): String? =
    ATTR_PATTERN.findAll(tag).firstOrNull {
        it.groupValues[1].equals(name, ignoreCase = true)
    }?.let { match ->
        match.groupValues[2].ifEmpty {
            match.groupValues[3].ifEmpty { match.groupValues[4] }
        }
    }

private fun resolveActionUrl(raw: String): String {
    val action = raw.replace("&amp;", "&").trim()
    return SiteEndpoint.toTransport(action)
}

private fun actionPath(url: String): String {
    return runCatching { Url(url).encodedPath }.getOrNull() ?: url.substringBefore('#').substringBefore('?')
}

internal fun isLoginHtml(body: String): Boolean =
    LOGIN_FORM_ACTION.containsMatchIn(body)

private fun isLoggedInHtml(body: String): Boolean =
    LOGOUT_LINK_PATTERN.containsMatchIn(body)

internal fun isChallengeHtml(body: String): Boolean =
    body.contains("_cf_chl_opt", ignoreCase = true)

private fun extractActionToken(html: String): String? =
    TOKEN_PATTERN.find(html)?.groupValues?.get(1)
        ?: TOKEN_PATTERN_REVERSED.find(html)?.groupValues?.get(1)

internal fun actionLabel(action: String): String = when (action) {
    "kudos" -> "Kudos"
    "subscribe", "unsubscribe" -> "订阅"
    else -> "Marked for Later"
}

internal fun actionSuccessMessage(action: String): String = when (action) {
    "kudos" -> "已送出 Kudos。"
    "later_on" -> "已加入 Marked for Later。"
    "subscribe" -> "已订阅，同步后会出现在追更。"
    "unsubscribe" -> "已取消订阅。"
    else -> "已从 Marked for Later 移除。"
}

internal fun unavailableMessage(action: String): String =
    "需要登录 AO3 才能使用 $action（或这是你自己的作品）。"

private val TOKEN_PATTERN = Regex(
    """name=["']authenticity_token["'][^>]*?value=["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)
private val TOKEN_PATTERN_REVERSED = Regex(
    """value=["']([^"']+)["'][^>]*?name=["']authenticity_token["']""",
    RegexOption.IGNORE_CASE,
)

/** 整段表单：group1 = <form> 属性，group2 = 表单内部 HTML。 */
private val FORM_PATTERN = Regex(
    """<form\b([^>]*)>(.*?)</form>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** 表单内的 <input> 标签，group1 = 属性串。 */
private val INPUT_PATTERN = Regex(
    """<input\b([^>]*)>""",
    RegexOption.IGNORE_CASE,
)

/** 属性解析：group1 = 名字，group2/3/4 = 双引号/单引号/无引号的值。 */
private val ATTR_PATTERN = Regex(
    """([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""",
)
private val DISABLED_ATTR = Regex("""\bdisabled\b""", RegexOption.IGNORE_CASE)
private val CHECKED_ATTR = Regex("""\bchecked\b""", RegexOption.IGNORE_CASE)

private val IGNORED_INPUT_TYPES = setOf("button", "file", "reset")

private val CHECKABLE_INPUT_TYPES = setOf("checkbox", "radio")

/** 登录页表单 action，用于区分"会话失效"与普通页面。 */
private val LOGIN_FORM_ACTION = Regex(
    """action=["'][^"']*/users/login["']""",
    RegexOption.IGNORE_CASE,
)

private val LOGOUT_LINK_PATTERN = Regex(
    """href\s*=\s*["'][^"']*/users/logout[^"']*["']""",
    RegexOption.IGNORE_CASE,
)

/** flash 区块：group1 = <div> 属性，group2 = 内部 HTML。 */
private val FLASH_PATTERN = Regex(
    """<div\b([^>]*)>(.*?)</div>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val TAG_PATTERN = Regex("<[^>]+>")
private val WHITESPACE_PATTERN = Regex("\\s+")

/** 422 JSON：`{"error_message":"..."}` */
private val ERROR_MESSAGE_PATTERN = Regex(
    """"error_message"\s*:\s*"((?:[^"\\]|\\.)*)"""",
)

private val CSRF_REJECTION_MARKERS = listOf(
    "InvalidAuthenticityToken",
    "Can't verify CSRF token",
    "The change you wanted was rejected",
)

private val SUBSCRIBE_PATH = Regex("/users/[^/]+/subscriptions")
private val UNSUBSCRIBE_PATH = Regex("/users/[^/]+/subscriptions/\\d+")
