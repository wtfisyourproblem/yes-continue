package org.ao3reader.core.data.online

import kotlin.concurrent.Volatile
import io.ktor.http.Url
import io.ktor.http.encodedPath
import org.ao3reader.core.model.CommentComposer
import org.ao3reader.core.model.CommentPostResult
import org.ao3reader.core.model.CommentPostTarget
import org.ao3reader.core.model.CommentThread
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.RecallResultStatus
import org.ao3reader.core.model.SubscriptionEntry
import org.ao3reader.core.model.SubscriptionLoad
import org.ao3reader.core.model.SubscriptionPageState
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchOption
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.WorkActionResult
import com.fleeksoft.ksoup.Ksoup
import org.ao3reader.core.data.platform.KmpJsonArray as JSONArray

class Ao3HttpException(val statusCode: Int, message: String) : Exception(message)

class Ao3AuthenticationRequired(message: String) : Exception(message)

class Ao3WorkRestricted(val workUrl: String) : Exception("这篇作品需要登录 AO3 后才能查看。")

class Ao3AdultConsentRequired(val workUrl: String) : Exception("这篇作品标记为成人内容，确认后即可阅读。")

class Ao3Client(
    private val cookieProvider: () -> String? = { null },
    private val onSessionRotated: (String) -> Unit = {},
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val userAgentProvider: () -> String = { userAgent },
    private val webFetcher: ((String) -> String?)? = null,
    /** Same-origin WebView fetch for JSON endpoints; the HTML fetcher cannot return raw JSON. */
    private val webJsonFetcher: ((String) -> String?)? = null,
    private val sessionAvailable: () -> Boolean = { false },
) {
    private val transport: Ao3HttpTransport = Ao3HttpTransport(
        cookieProvider = cookieProvider,
        onSessionRotated = { token ->
            actions.clearForms()
            onSessionRotated(token)
        },
        userAgentProvider = userAgentProvider,
        webFetcher = webFetcher,
        webJsonFetcher = webJsonFetcher,
        adultContentConsent = { adultContentConsent },
    )

    private val actions: Ao3WorkActions = Ao3WorkActions(transport)

    private val comments: Ao3Comments = Ao3Comments(transport, sessionAvailable)

    @Volatile
    var adultContentConsent: Boolean = false

    val challenge: OnlineChallenge? get() = transport.challenge

    fun clearChallenge() {
        actions.clearForms()
        transport.clearChallenge()
    }

    fun invalidateCache() = transport.invalidateCache()

    fun search(query: SearchQuery, page: Int = 1): OnlineSearchPage {
        val url = buildSearchUrl(query, page)
        val response = transport.request(url, cacheTtlMs = 45_000L)
        val document = Ksoup.parse(response.body, response.url)
        val parsed = Ao3Parser.parseSearchPage(document, page)
        val redirected = response.url != url
        val pagination = parsed.pagination
        val pageStatus = when {
            !pagination.isValidSearchPage && Ao3Parser.isChallengePage(document) ->
                RecallResultStatus.CHALLENGE_REQUIRED
            !pagination.isValidSearchPage && Ao3Parser.isLoginPage(document) ->
                RecallResultStatus.AUTH_REQUIRED
            !pagination.isValidSearchPage && Ao3Parser.isAdultContentGateOnListing(document) ->
                RecallResultStatus.ADULT_CONSENT_REQUIRED
            !pagination.isValidSearchPage -> RecallResultStatus.PARSER_ERROR
            else -> RecallResultStatus.SUCCESS
        }
        if (!pagination.isValidSearchPage) {
            when (pageStatus) {
                RecallResultStatus.CHALLENGE_REQUIRED -> throw Ao3ChallengeRequiredException(
                    url,
                    "AO3 要求完成一次人工浏览器验证。验证完成前不会继续自动请求。",
                )
                RecallResultStatus.AUTH_REQUIRED ->
                    throw Ao3AuthenticationRequired("AO3 会话已失效，请重新登录。")
                RecallResultStatus.ADULT_CONSENT_REQUIRED ->
                    throw Ao3AdultConsentRequired(response.url)
                else -> throw Ao3ParserException("AO3 搜索页结构无法识别，请稍后重试。")
            }
        }
        return OnlineSearchPage(
            works = parsed.works,
            currentPage = pagination.currentPage,
            maxPage = pagination.maxPage ?: pagination.currentPage,
            hasNext = pagination.hasNext,
            maxPageKnown = pagination.maxPage != null,
            isValidSearchPage = pagination.isValidSearchPage,
            redirected = redirected,
        )
    }

    fun searchCatalog(): SearchCatalog {
        val response = transport.request("${SiteEndpoint.origin}/works/search", cacheTtlMs = 300_000L)
        val document = Ksoup.parse(response.body, response.url)
        fun options(name: String): List<SearchOption> = document
            .select("select[name=\"$name\"] option")
            .mapNotNull { option ->
                val value = option.attr("value").trim()
                val label = option.text().trim()
                if (value.isBlank() || label.isBlank()) null else SearchOption(label, value)
            }
        return SearchCatalog(
            ratings = options("work_search[rating_ids]").ifEmpty { SearchCatalog.DEFAULT_RATINGS },
            warnings = options("work_search[archive_warning_ids][]").ifEmpty { SearchCatalog.DEFAULT_WARNINGS },
            categories = options("work_search[category_ids][]").ifEmpty { SearchCatalog.DEFAULT_CATEGORIES },
            languages = options("work_search[language_id]").ifEmpty { SearchCatalog.DEFAULT_LANGUAGES },
        )
    }

    fun suggestions(type: String, term: String): List<String> {
        require(type in setOf("fandom", "relationship", "character", "freeform"))
        if (term.trim().length < 2) return emptyList()
        val url = siteUrlBuilder()
            .addPathSegments("autocomplete/$type")
            .addQueryParameter("term", term.trim())
            .build()
        val response = transport.request(
            url.toString(),
            accept = "application/json",
            cacheTtlMs = 60_000L,
            expectJson = true,
            allowRetry = false,
        )
        val body = response.body.trim()
        if (!body.startsWith("[")) {
            if (body.contains("_cf_chl_opt", ignoreCase = true)) {
                throw Ao3ChallengeRequiredException(
                    url.toString(),
                    "AO3 要求完成一次人工浏览器验证。验证完成前不会继续自动请求。",
                )
            }
            throw Ao3NetworkException("AO3 标签建议返回了无法识别的内容，请稍后重试。")
        }
        val array = try {
            JSONArray(body)
        } catch (failure: Exception) {
            throw Ao3NetworkException("AO3 标签建议返回了无法识别的内容，请稍后重试。", failure)
        }
        return (0 until array.length()).mapNotNull {
            array.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)
        }
    }

    fun verifySession(username: String): Boolean {
        if (username.isBlank()) return false
        val url = siteUrlBuilder()
            .addPathSegment("users")
            .addPathSegment(username)
            .addPathSegment("bookmarks")
            .build()
        val response = transport.request(url.toString(), cacheTtlMs = 30_000L)
        val document = Ksoup.parse(response.body, response.url)
        if (Ao3Parser.isLoginPage(document)) return false
        return document.selectFirst("a[href*=/users/logout]") != null ||
            document.select("a").any { it.text().contains("Log Out", true) }
    }

    fun loadSubscriptions(username: String): SubscriptionLoad {
        val all = linkedMapOf<String, SubscriptionEntry>()
        var page = 1
        var complete = false
        while (page <= 100) {
            val url = siteUrlBuilder()
                .addPathSegment("users")
                .addPathSegment(username)
                .addPathSegment("subscriptions")
                .addQueryParameter("type", "works")
                .addQueryParameter("page", page.toString())
                .build()
            val response = transport.request(url.toString(), cacheTtlMs = 15_000L)
            val document = Ksoup.parse(response.body, response.url)
            if (Ao3Parser.isAdultContentGateOnListing(document)) {
                throw Ao3AdultConsentRequired(response.url)
            }
            if (Ao3Parser.isLoginPage(document)) {
                throw Ao3AuthenticationRequired("AO3 会话已失效，请重新登录。")
            }
            val parsed = Ao3Parser.parseSubscriptionPage(document)
            when (parsed.state) {
                SubscriptionPageState.UNRECOGNIZED ->
                    return SubscriptionLoad(all.values.toList(), complete = false)
                SubscriptionPageState.EMPTY -> {
                    complete = true
                    break
                }
                SubscriptionPageState.ITEMS -> {
                    val before = all.size
                    parsed.entries.forEach { if (!all.containsKey(it.remoteId)) all[it.remoteId] = it }
                    if (all.size == before) {
                        complete = true
                        break
                    }
                    page++
                }
            }
        }
        return SubscriptionLoad(all.values.toList(), complete)
    }

    fun syncCollection(username: String, collection: String): List<OnlineWork> {
        require(collection == COLLECTION_LATER)
        val all = linkedMapOf<String, OnlineWork>()
        val incomplete = linkedSetOf<String>()
        var page = 1
        var maxPage = 1
        do {
            val builder = siteUrlBuilder()
            builder.addPathSegment("users").addPathSegment(username).addPathSegment("readings")
            builder.addQueryParameter("show", "to-read")
            builder.addQueryParameter("page", page.toString())
            val response = transport.request(builder.build().toString(), cacheTtlMs = 15_000L)
            val document = Ksoup.parse(response.body, response.url)
            if (Ao3Parser.isAdultContentGateOnListing(document)) {
                throw Ao3AdultConsentRequired(response.url)
            }
            if (Ao3Parser.isLoginPage(document)) {
                throw Ao3AuthenticationRequired("AO3 会话已失效，请重新登录。")
            }
            val parsed = Ao3Parser.parseSearchPage(document, page)
            if (parsed.works.isEmpty()) break
            incomplete += parsed.incompleteIds
            parsed.works.forEach { if (!all.containsKey(it.remoteId)) all[it.remoteId] = it }
            maxPage = maxOf(maxPage, parsed.maxPage)
            page++
        } while (page <= maxPage && page <= 100)
        incomplete.forEach { remoteId ->
            all[remoteId] = loadWorkSummary(remoteId)
        }
        return all.values.toList()
    }

    private fun throwLoginWall(url: String): Nothing {
        if (sessionAvailable()) {
            throw Ao3AuthenticationRequired("AO3 登录状态已失效，请重新登录。")
        }
        throw Ao3WorkRestricted(url)
    }

    fun loadWorkSummary(remoteId: String): OnlineWork {
        val url = siteUrlBuilder()
            .addPathSegment("works")
            .addPathSegment(remoteId)
            .addQueryParameter("view_adult", "true")
            .build()
        val response = transport.request(url.toString(), cacheTtlMs = 30_000L)
        val document = Ksoup.parse(response.body, response.url)
        if (Ao3Parser.isAdultContentGate(document)) {
            throw Ao3AdultConsentRequired(url.toString())
        }
        if (Ao3Parser.isLoginPage(document)) {
            throwLoginWall(url.toString())
        }
        if (document.selectFirst("dl.work.meta.group") == null) {
            throw Ao3HttpException(404, "作品不存在、已删除，或当前账号无权访问。")
        }
        return Ao3Parser.parseWorkSummary(document, remoteId)
    }

    fun loadWorkBundle(remoteId: String, bypassCache: Boolean = false): Ao3WorkBundle {
        val url = siteUrlBuilder()
            .addPathSegment("works")
            .addPathSegment(remoteId)
            .addQueryParameter("view_adult", "true")
            .build()
        val response = transport.request(url.toString(), cacheTtlMs = if (bypassCache) 0L else 30_000L)
        val document = Ksoup.parse(response.body, response.url)
        if (Ao3Parser.isAdultContentGate(document)) {
            throw Ao3AdultConsentRequired(url.toString())
        }
        if (Ao3Parser.isLoginPage(document)) {
            throwLoginWall(url.toString())
        }
        if (document.selectFirst("dl.work.meta.group") == null) {
            throw Ao3HttpException(404, "作品不存在、已删除，或当前账号无权访问。")
        }
        val summary = Ao3Parser.parseWorkSummary(document, remoteId)
        val counts = Ao3ChapterCounts.parse(summary.chapters)
        val parsed = Ao3Parser.parseChapterIndex(document, remoteId)
        val chapters = parsed.ifEmpty { singleChapterFallback(counts).orEmpty() }
        if (chapters.isEmpty()) {
            throw Ao3HttpException(0, "AO3 页面中没有找到可阅读的章节。")
        }
        return Ao3WorkBundle(
            summary = summary,
            chapters = chapters,
            publishedChapters = counts.published,
            totalChapters = counts.total,
            indexIncomplete = !isAo3ChapterIndexComplete(counts.published, chapters.size),
        )
    }

    private fun singleChapterFallback(counts: Ao3ChapterCounts): List<Ao3ChapterOutline>? =
        if (counts.published == 1 && counts.total == 1) {
            listOf(Ao3ChapterOutline(index = 0, remoteChapterId = null, title = "Chapter 1"))
        } else {
            null
        }

    fun loadWorkOutline(
        remoteId: String,
        summaryHint: OnlineWork? = null,
        bypassCache: Boolean = false,
    ): Ao3WorkOutline {
        val summary = summaryHint ?: loadWorkSummary(remoteId)
        val counts = Ao3ChapterCounts.parse(summary.chapters)
        val published = counts.published

        val navigateUrl = siteUrlBuilder()
            .addPathSegments("works/$remoteId/navigate")
            .addQueryParameter("view_adult", "true")
            .build()
        val navigateResponse = transport.request(
            navigateUrl.toString(),
            cacheTtlMs = if (bypassCache) 0L else 60_000L,
        )
        val fromNavigate = Ao3Parser.parseChapterIndex(
            Ksoup.parse(navigateResponse.body, navigateResponse.url),
            remoteId,
        )
        val navigateComplete = isAo3ChapterIndexComplete(published, fromNavigate.size)
        if (fromNavigate.size >= 2 || navigateComplete) {
            return Ao3WorkOutline(
                summary,
                fromNavigate,
                publishedChapters = published,
                totalChapters = counts.total,
            )
        }

        val url = siteUrlBuilder()
            .addPathSegment("works")
            .addPathSegment(remoteId)
            .addQueryParameter("view_adult", "true")
            .build()
        val response = transport.request(url.toString(), cacheTtlMs = if (bypassCache) 0L else 30_000L)
        val document = Ksoup.parse(response.body, response.url)
        if (Ao3Parser.isAdultContentGate(document)) {
            throw Ao3AdultConsentRequired(url.toString())
        }
        if (Ao3Parser.isLoginPage(document)) {
            throwLoginWall(url.toString())
        }
        val fromPage = Ao3Parser.parseChapterIndex(document, remoteId)
        val merged = if (fromPage.size >= fromNavigate.size) fromPage else fromNavigate
        val chapters = merged.ifEmpty { singleChapterFallback(counts).orEmpty() }
        val incomplete = !isAo3ChapterIndexComplete(published, chapters.size)

        return when {
            chapters.isEmpty() ->
                throw Ao3HttpException(0, "AO3 页面中没有找到可阅读的章节。")
            else -> Ao3WorkOutline(
                summary,
                chapters,
                publishedChapters = published,
                totalChapters = counts.total,
                indexIncomplete = incomplete,
            )
        }
    }

    fun loadChapter(
        remoteId: String,
        remoteChapterId: String?,
        index: Int,
        title: String,
    ): org.ao3reader.core.model.ParsedChapter {
        val chapterId = remoteChapterId
        val url = siteUrlBuilder()
            .apply {
                if (chapterId != null) {
                    addPathSegments("works/$remoteId/chapters/$chapterId")
                } else {
                    addPathSegment("works")
                    addPathSegment(remoteId)
                }
            }
            .addQueryParameter("view_adult", "true")
            .build()
        val response = transport.request(
            url.toString(),
            cacheTtlMs = 0L,
            allowRetry = false,
            chapterFetch = true,
            webViewFallback = false,
        )
        val document = Ksoup.parse(response.body, response.url)
        if (Ao3Parser.isAdultContentGate(document)) {
            throw Ao3AdultConsentRequired(url.toString())
        }
        if (Ao3Parser.isLoginPage(document)) {
            throwLoginWall(url.toString())
        }
        if (chapterId != null) {
            ensureLandedOnChapter(document, response.url, remoteId, chapterId, index)
        }
        return Ao3Parser.parseChapterPage(document, index, title, chapterId)
            ?: throw Ao3HttpException(0, "AO3 返回的页面里没有本章正文（章节可能已删除，或页面结构变化）。")
    }

    /** 防止「请求第 3 章却被 302 带回作品首页 / 第 1 章」时把错误正文写进第 3 章。 */
    private fun ensureLandedOnChapter(
        document: com.fleeksoft.ksoup.nodes.Document,
        finalUrl: String,
        remoteId: String,
        chapterId: String,
        index: Int,
    ) {
        val pathRegex = Regex("/works/" + Regex.escape(remoteId) + "/chapters/(\\d+)")
        val candidates = listOfNotNull(
            runCatching { Url(finalUrl).encodedPath }.getOrNull(),
            document.selectFirst("link[rel=canonical]")?.attr("href"),
        )
        val explicitIds = candidates.flatMap { p -> pathRegex.findAll(p).map { it.groupValues[1] } }.toSet()
        if (explicitIds.isNotEmpty() && chapterId !in explicitIds) {
            throw Ao3IncompleteSnapshotException(
                "章节地址跳到了其他章节（期望 $chapterId，实际 $explicitIds），已拒绝写入正文。",
            )
        }
        val finalPath = runCatching { Url(finalUrl).encodedPath }.getOrDefault("")
        if (index > 0 && explicitIds.isEmpty() && !finalPath.contains("/chapters/")) {
            throw Ao3IncompleteSnapshotException("章节地址被重定向回作品首页，已拒绝把第一章写入本章。")
        }
    }

    fun workSubscriptionState(remoteId: String): Boolean? = actions.subscriptionState(remoteId)

    internal fun workDownloadLinks(remoteId: String): WorkDownloadLinks {
        require(remoteId.matches(Regex("\\d+"))) { "AO3 作品 ID 无效。" }
        val pageUrl = "${SiteEndpoint.origin}/works/$remoteId?view_adult=true"
        val page = transport.request(pageUrl, userAction = true).body
        val document = Ksoup.parse(page, pageUrl)
        if (Ao3Parser.isAdultContentGate(document)) throw Ao3AdultConsentRequired(pageUrl)
        if (Ao3Parser.isLoginPage(document)) throwLoginWall(pageUrl)
        val links = WorkDownloadLink.parse(page, pageUrl)
        if (links.isEmpty) throw Ao3NetworkException("作者关闭了下载，这本作品无法缓存。")
        return links
    }

    fun downloadEpub(url: String, workUrl: String): ByteArray = transport.downloadEpub(url, workUrl)

    fun downloadHtml(url: String, workUrl: String): String = transport.downloadHtml(url, workUrl)

    fun performAction(remoteId: String, action: String): WorkActionResult =
        actions.performAction(remoteId, action)

    fun loadComments(
        remoteId: String,
        target: CommentPostTarget?,
        page: Int = 1,
        refresh: Boolean = false,
    ): CommentThread = comments.loadComments(remoteId, target, page, refresh)

    fun loadCommentComposer(remoteId: String, target: CommentPostTarget): CommentComposer? =
        comments.loadComposer(remoteId, target)

    fun postComment(
        remoteId: String,
        target: CommentPostTarget,
        text: String,
        pseudId: String?,
        parentId: String?,
        guestName: String? = null,
        guestEmail: String? = null,
    ): CommentPostResult = comments.post(
        remoteId = remoteId,
        target = target,
        text = text,
        pseudId = pseudId,
        parentId = parentId,
        guestName = guestName,
        guestEmail = guestEmail,
    )

    companion object {
        private val BASE: String get() = SiteEndpoint.origin

        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val COLLECTION_SUBSCRIPTIONS = "SUBSCRIPTIONS"
        const val COLLECTION_LATER = "MARKED_FOR_LATER"
    }
}

