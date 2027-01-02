package org.ao3reader.core.data.online

import org.ao3reader.core.model.Ao3Comment
import org.ao3reader.core.model.CommentChapterRef
import org.ao3reader.core.model.CommentParagraph
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostStatus
import org.ao3reader.core.model.CommentPseud
import org.ao3reader.core.model.CommentSpan
import org.ao3reader.core.model.CommentTargetType
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode

internal data class ParsedCommentForm(
    val actionUrl: String,
    val fields: LinkedHashMap<String, String>,
    val textField: String,
    val pseudField: String?,
    val pseuds: List<CommentPseud>,
    val defaultPseudId: String?,
    val guest: Boolean,
    val targetType: CommentTargetType,
    val targetId: String,
    val parentId: String?,
    val submitField: String? = null,
    val submitValue: String? = null,
)

internal data class ParsedCommentThread(
    val comments: List<Ao3Comment>,
    val page: Int,
    val totalPages: Int,
    val form: ParsedCommentForm?,
    val replyForms: Map<String, ParsedCommentForm>,
    val closed: Boolean,
    val loginWall: Boolean,
    val challenge: Boolean,
    val adultGate: Boolean,
    val hasCommentSection: Boolean,
) {
    val hasForm: Boolean get() = form != null || replyForms.isNotEmpty()
}

/** 评论页里「评论区」的位置；从它开始切片再交给 Jsoup，避免把整章正文也建成 DOM。 */
private val COMMENT_REGION = Regex(
    """id\s*=\s*["'](?:feedback|comments_placeholder)["']""",
    RegexOption.IGNORE_CASE,
)

private val COMMENT_ITEM = """li.comment[id^=comment_]"""

private val WORK_COMMENT_ACTION = Regex("""/works/(\d+)(?:/chapters/(\d+))?/comments""")
private val CHAPTER_COMMENT_ACTION = Regex("""/chapters/(\d+)/comments""")

private val REPLY_COMMENT_ACTION = Regex("""/comments/(\d+)/comments""")

private val COMMENT_PARENT_LINK = Regex("""/comments/(\d+)""")

private val CHAPTER_HREF = Regex("""/chapters/(\d+)""")

private val CHAPTER_LABEL = Regex("""(?i)\bon\s+(Chapter\s+\d+)""")

private val CHAPTER_TITLE = Regex("""^Chapter\s+\d+""", RegexOption.IGNORE_CASE)

private val CLOSED_MARKERS = listOf(
    "doesn't allow comments",
    "does not allow comments",
    "comments are disabled",
    "commenting is disabled",
    "not accepting comments",
)

internal fun parseCommentActionTarget(path: String): Pair<CommentTargetType, String?>? {
    WORK_COMMENT_ACTION.find(path)?.let { match ->
        val workId = match.groupValues[1]
        val chapterId = match.groupValues.getOrNull(2).orEmpty()
        return if (chapterId.isNotBlank()) {
            CommentTargetType.CHAPTER to chapterId
        } else {
            CommentTargetType.WORK to workId
        }
    }
    CHAPTER_COMMENT_ACTION.find(path)?.let { match ->
        return CommentTargetType.CHAPTER to match.groupValues[1]
    }
    return null
}

internal fun parseCommentThreadHtml(html: String, baseUrl: String, page: Int): ParsedCommentThread {
    val loginWall = isLoginHtml(html)
    val challenge = isChallengeHtml(html)
    val adultGate = ADULT_GATE_MARKERS.any { html.contains(it, ignoreCase = true) }
    val document = Ksoup.parseBodyFragment(commentRegion(html), baseUrl)
    return parseThread(document, page, loginWall, challenge, adultGate)
}

private fun parseThread(
    document: Document,
    page: Int,
    loginWall: Boolean,
    challenge: Boolean,
    adultGate: Boolean,
): ParsedCommentThread {
    val replyForms = linkedMapOf<String, ParsedCommentForm>()
    var topForm: ParsedCommentForm? = null
    for (form in document.select("form")) {
        val parsed = parseCommentForm(form) ?: continue
        val enclosing = form.parents().firstOrNull {
            it.tagName().equals("li", ignoreCase = true) && it.hasClass("comment")
        }?.attr("id")?.let(::commentIdOf)
        val parentId = parsed.parentId ?: enclosing
        val bound = if (parentId == parsed.parentId) parsed else parsed.copy(parentId = parentId)
        if (parentId != null) {
            if (!replyForms.containsKey(parentId)) replyForms[parentId] = bound
        } else if (topForm == null) {
            topForm = parsed
        }
    }

    val items = document.select(COMMENT_ITEM)
    val comments = items.mapNotNull { item ->
        parseComment(item, replyForms.keys)
    }
    val closed = topForm == null && comments.isEmpty() &&
        CLOSED_MARKERS.any { document.text().contains(it, ignoreCase = true) }
    return ParsedCommentThread(
        comments = comments,
        page = page,
        totalPages = parseTotalPages(document, page),
        form = topForm,
        replyForms = replyForms,
        closed = closed,
        loginWall = loginWall,
        challenge = challenge,
        adultGate = adultGate,
        hasCommentSection = items.isNotEmpty() || topForm != null ||
            document.selectFirst("#comments_placeholder, #comments") != null,
    )
}

private fun commentIdOf(raw: String): String? {
    val value = raw.trim()
    if (!value.startsWith("comment_")) return null
    return value.removePrefix("comment_").takeIf { id -> id.isNotBlank() && id.none { it.isWhitespace() } }
}

private fun parseChapterRef(byline: Element?): CommentChapterRef? {
    if (byline == null) return null
    val anchor = byline.select("a").firstOrNull { candidate ->
        val href = candidate.attr("href")
        val text = candidate.text().trim()
        !href.contains("/users/") && !href.contains("/pseuds/") &&
            (CHAPTER_HREF.containsMatchIn(href) || CHAPTER_TITLE.containsMatchIn(text))
    }
    val chapterId = anchor?.attr("href")?.let { CHAPTER_HREF.find(it)?.groupValues?.get(1) }
    val anchorText = anchor?.text()?.trim()?.takeIf { it.isNotEmpty() }
    val bylineLabel = byline.text().let { text -> CHAPTER_LABEL.find(text)?.groupValues?.get(1) }
    val label = bylineLabel ?: anchorText ?: return chapterId?.let { CommentChapterRef(chapterId = it) }
    val position = when {
        bylineLabel != null -> Regex("""\d+""").find(bylineLabel)?.value?.toIntOrNull()
        CHAPTER_TITLE.containsMatchIn(label) -> Regex("""\d+""").find(label)?.value?.toIntOrNull()
        else -> null // 自定义标题：序号交给本地章节表按 chapterId 反查
    }
    return CommentChapterRef(chapterId = chapterId, label = label, position = position)
}

private fun parseComment(item: Element, replyTargets: Set<String>): Ao3Comment? {
    val id = commentIdOf(item.attr("id")) ?: return null
    val parentId = item.select("ul.actions a, p.actions a")
        .firstOrNull { it.text().trim().equals("Parent", ignoreCase = true) }
        ?.attr("href")?.let { COMMENT_PARENT_LINK.find(it)?.groupValues?.get(1) }
        ?: item.parents().firstOrNull {
            it.tagName().equals("li", ignoreCase = true) && it.hasClass("comment")
        }?.attr("id")?.let(::commentIdOf)

    val byline = item.selectFirst("h4.byline") ?: item.selectFirst("h4.heading.byline")
    // 署名链接必须指向用户/笔名：署名行里还有一个指向章节的 `#comment_` 锚点， 取「第一个 <a>」会在访客评论上把章节名当成作者。
    val bylineAnchor = byline?.select("a")?.firstOrNull { anchor ->
        val href = anchor.attr("href")
        href.contains("/users/") || href.contains("/pseuds/")
    }
    val author = sequenceOf(
        bylineAnchor?.text()?.trim(),
        byline?.text()?.trim()?.substringBeforeLast(" on ")?.trim()
            ?.removeSuffix("(Guest)")?.trim(),
    ).mapNotNull { it?.takeIf(String::isNotEmpty) }.firstOrNull() ?: "Anonymous"

    val date = item.selectFirst("span.posted.datetime")?.text()?.trim()
        ?: item.selectFirst("p.datetime")?.text()?.trim()
        ?: ""

    val body = item.selectFirst("blockquote.userstuff")?.let { parseCommentBody(it) }.orEmpty()

    return Ao3Comment(
        id = id,
        author = author,
        date = date,
        paragraphs = body,
        depth = threadDepth(item),
        parentId = parentId,
        canReply = id in replyTargets || item.selectFirst("a[href*=add_comment_reply]") != null,
        authorUrl = bylineAnchor?.attr("href")?.takeIf { it.isNotBlank() },
        guest = bylineAnchor == null,
        edited = item.selectFirst("p.edited.datetime")?.text()?.trim()
            ?.replace(Regex("""(?i)^Last\s+Edited\s*"""), "")
            ?.takeIf { it.isNotEmpty() },
        chapter = parseChapterRef(byline),
    )
}

private fun threadDepth(item: Element): Int {
    var count = 0
    var ancestor: Node? = item.parent()
    while (ancestor != null) {
        if (ancestor is Element &&
            ancestor.tagName().equals("ol", ignoreCase = true) &&
            ancestor.hasClass("thread")
        ) {
            count++
        }
        ancestor = ancestor.parent()
    }
    return (count - 1).coerceAtLeast(0)
}

private fun parseCommentBody(root: Element): List<CommentParagraph> {
    val out = ArrayList<CommentParagraph>(4)
    val builder = CommentBodyBuilder()
    fun walk(node: Node, bold: Boolean, italic: Boolean, href: String?, quote: Boolean) {
        when (node) {
            is TextNode -> builder.append(node.getWholeText(), bold, italic, href)
            is Element -> when (node.tagName().lowercase()) {
                "br" -> builder.lineBreak()
                "script", "style", "iframe", "object", "embed", "form", "input", "button", "select", "textarea" -> Unit
                "p", "div", "li", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    builder.flush(quote, out)
                    node.childNodes().forEach { walk(it, bold, italic, href, quote) }
                    builder.flush(quote, out)
                }
                "blockquote" -> {
                    builder.flush(quote, out)
                    node.childNodes().forEach { walk(it, bold, italic, href, true) }
                    builder.flush(true, out)
                }
                "b", "strong" -> node.childNodes().forEach { walk(it, true, italic, href, quote) }
                "i", "em", "cite" -> node.childNodes().forEach { walk(it, bold, true, href, quote) }
                "a" -> {
                    val target = node.absUrl("href").ifBlank { node.attr("href") }
                    val safe = target.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    node.childNodes().forEach { walk(it, bold, italic, safe ?: href, quote) }
                }
                else -> node.childNodes().forEach { walk(it, bold, italic, href, quote) }
            }
        }
    }
    root.childNodes().forEach { walk(it, bold = false, italic = false, href = null, quote = false) }
    builder.flush(quote = false, out = out)
    return out
}

private class CommentBodyBuilder {
    private val text = StringBuilder()
    private val spans = ArrayList<CommentSpan>(4)
    private var lastWasSpace = false

    fun append(raw: String, bold: Boolean, italic: Boolean, href: String?) {
        if (raw.isEmpty()) return
        var chunk = raw.replace(WHITESPACE, " ")
        if (text.isEmpty() || lastWasSpace) chunk = chunk.trimStart(' ')
        if (chunk.isEmpty()) return
        val start = text.length
        text.append(chunk)
        lastWasSpace = chunk.endsWith(' ')
        if (bold || italic || href != null) {
            spans += CommentSpan(start, text.length, bold, italic, href)
        }
    }

    fun lineBreak() {
        if (text.isEmpty()) return
        text.append('\n')
        lastWasSpace = true
    }

    fun flush(quote: Boolean, out: MutableList<CommentParagraph>) {
        val raw = text.toString()
        val leading = raw.indexOfFirst { !it.isWhitespace() }
        if (leading < 0) {
            reset()
            return
        }
        val trailing = raw.indexOfLast { !it.isWhitespace() }
        val value = raw.substring(leading, trailing + 1)
        val mapped = spans.mapNotNull { span ->
            val start = (span.start - leading).coerceIn(0, value.length)
            val end = (span.end - leading).coerceIn(start, value.length)
            if (end <= start) null else span.copy(start = start, end = end)
        }
        out += CommentParagraph(value, quote, mapped)
        reset()
    }

    private fun reset() {
        text.setLength(0)
        spans.clear()
        lastWasSpace = false
    }
}

internal fun parseCommentForm(form: Element): ParsedCommentForm? {
    val action = form.attr("action").trim()
    if (action.isEmpty()) return null
    val method = form.attr("method").trim()
    if (method.isNotEmpty() && !method.equals("post", ignoreCase = true)) return null
    val actionUrl = resolveCommentUrl(action)
    if (!actionUrl.contains("/comments")) return null

    val textarea = form.select("textarea").firstOrNull {
        it.attr("name").contains("comment_content")
    } ?: return null

    val fields = linkedMapOf<String, String>()
    form.select("input[type=hidden]").forEach { input ->
        val name = input.attr("name").trim()
        if (name.isNotEmpty()) fields[name] = input.attr("value")
    }
    val actionTarget = parseCommentActionTarget(pathOf(actionUrl))
    val hiddenType = fields["comment[commentable_type]"]?.trim()?.lowercase()
    val hiddenId = fields["comment[commentable_id]"]?.trim()?.takeIf { it.isNotEmpty() }
    val targetType = when {
        hiddenType == "chapter" -> CommentTargetType.CHAPTER
        actionTarget?.first == CommentTargetType.CHAPTER -> CommentTargetType.CHAPTER
        else -> CommentTargetType.WORK
    }
    val targetId = hiddenId ?: actionTarget?.second.orEmpty()
    val parentId = fields["comment[parent_id]"]?.trim()?.takeIf { it.isNotEmpty() }
        ?: REPLY_COMMENT_ACTION.find(pathOf(actionUrl))?.groupValues?.get(1)

    val pseudField = fields.keys.firstOrNull { it == "comment[pseud_id]" }
        ?: form.select("select").firstOrNull { it.attr("name").contains("pseud_id") }?.attr("name")
    val select = form.select("select").firstOrNull { it.attr("name") == pseudField }
    val pseuds = select?.select("option")?.mapNotNull { option ->
        val id = option.attr("value").trim()
        if (id.isEmpty()) return@mapNotNull null
        CommentPseud(id, option.text().trim().ifEmpty { id })
    }.orEmpty()
    val defaultPseud = select?.selectFirst("option[selected]")?.attr("value")?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: pseuds.firstOrNull()?.id
        ?: pseudField?.let { fields[it] }?.trim()?.takeIf { it.isNotEmpty() }

    val guest = form.selectFirst("input[name='comment[name]']") != null ||
        form.selectFirst("input[name='comment[email]']") != null

    val submit = form.selectFirst("input[type=submit]") ?: form.selectFirst("button[type=submit]")
    val submitName = submit?.attr("name")?.trim()?.takeIf { it.isNotEmpty() }

    return ParsedCommentForm(
        actionUrl = actionUrl,
        fields = fields,
        textField = textarea.attr("name").trim(),
        pseudField = pseudField,
        pseuds = pseuds,
        defaultPseudId = defaultPseud,
        guest = guest,
        targetType = targetType,
        targetId = targetId,
        parentId = parentId,
        submitField = submitName,
        submitValue = submitName?.let { submit.attr("value") }?.takeIf { it.isNotEmpty() },
    )
}

private fun resolveCommentUrl(raw: String): String {
    val action = raw.replace("&amp;", "&").trim()
    return SiteEndpoint.toTransport(action)
}

private fun parseTotalPages(document: Document, page: Int): Int {
    val items = document.select("#comments_placeholder ol.pagination li")
        .ifEmpty { document.select("ol.pagination li") }
    var total = page
    items.forEach { item ->
        item.text().trim().toIntOrNull()?.let { total = maxOf(total, it) }
    }
    return maxOf(total, 1)
}

internal fun commentOutcomeFromPage(
    html: String,
    url: String,
    expectedPage: String? = null,
): CommentPostResult? {
    if (isChallengeHtml(html)) {
        return CommentPostResult(
            CommentPostStatus.VERIFICATION_REQUIRED,
            "AO3 要求先完成一次人工浏览器验证，评论没有确认发出。",
        )
    }
    val targetPath = pathOf(url)
    if (targetPath.startsWith("/users/login") || targetPath.startsWith("/auth_error")) {
        return CommentPostResult(CommentPostStatus.NEEDS_LOGIN, "AO3 会话已失效，请重新登录后再评论。")
    }
    val document = Ksoup.parse(html, url)
    if (isLoginHtml(html) || Ao3Parser.isLoginPage(document)) {
        return CommentPostResult(CommentPostStatus.NEEDS_LOGIN, "AO3 会话已失效，请重新登录后再评论。")
    }
    val notice = document.selectFirst("div.flash.comment_notice")
    if (notice != null) {
        val text = notice.text().trim()
        val moderated = text.contains("review", ignoreCase = true) ||
            text.contains("moderat", ignoreCase = true) ||
            text.contains("approved", ignoreCase = true)
        return if (moderated) {
            CommentPostResult(
                CommentPostStatus.PENDING_REVIEW,
                text.ifEmpty { "评论已提交，可能正在等待作者审核。" },
            )
        } else {
            CommentPostResult(CommentPostStatus.POSTED, text.ifEmpty { "评论已发表。" })
        }
    }
    val error = document.select("div.flash.error, div.flash.comment_error, div#error li")
        .mapNotNull { it.text().trim().takeIf(String::isNotEmpty) }
        .distinct()
        .joinToString(" ")
    if (error.isNotEmpty()) {
        val needsLogin = error.contains("logged in", ignoreCase = true) ||
            error.contains("log in", ignoreCase = true) ||
            error.contains("guest", ignoreCase = true)
        return CommentPostResult(
            if (needsLogin) CommentPostStatus.NEEDS_LOGIN else CommentPostStatus.REJECTED,
            error,
        )
    }
    if (expectedPage != null && samePage(url, expectedPage)) {
        return CommentPostResult(
            CommentPostStatus.REJECTED,
            "AO3 没有保存这条评论（表单令牌可能已失效）。请刷新评论后重试。",
        )
    }
    if (COMMENT_PERMALINK.containsMatchIn(pathOf(url))) {
        return CommentPostResult(CommentPostStatus.POSTED, "评论已发表。")
    }
    return null
}

private fun samePage(a: String, b: String): Boolean {
    val left = pathOf(a).trimEnd('/')
    val right = pathOf(b).trimEnd('/')
    return left.isNotEmpty() && left == right
}

internal fun pathOf(url: String): String {
    val withoutScheme = url.substringAfter("://", url)
    val path = withoutScheme.substringAfter('/', "")
    return "/" + path.substringBefore('#').substringBefore('?')
}

private fun commentRegion(html: String): String {
    val feedback = Regex("""id\s*=\s*["']feedback["']""", RegexOption.IGNORE_CASE).find(html)
    val marker = feedback ?: COMMENT_REGION.find(html) ?: return html
    val divStart = html.lastIndexOf("<div", marker.range.first)
    return if (divStart >= 0) html.substring(divStart) else html.substring(marker.range.first)
}

private val ADULT_GATE_MARKERS = listOf("Adult Content Warning", "This work could have adult content")
private val COMMENT_PERMALINK = Regex("""^/comments/\d+""")
private val WHITESPACE = Regex("""\s+""")
