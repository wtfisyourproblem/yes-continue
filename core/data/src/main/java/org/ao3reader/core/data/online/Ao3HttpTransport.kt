package org.ao3reader.core.data.online

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class Ao3SiteSwitchedException(message: String = "站点已切换，请重试。") : Exception(message)

internal class Ao3HttpTransport(
    private val cookieProvider: () -> String?,
    private val onSessionRotated: (String) -> Unit,
    private val userAgent: String,
    private val webFetcher: ((String) -> String?)?,
    private val webJsonFetcher: ((String) -> String?)?,
    private val adultContentConsent: () -> Boolean,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor(SiteEndpoint.interceptor)
        .addNetworkInterceptor(SiteEndpoint.interceptor)
        .build()

    /** 保留 POST 的原始重定向响应，用 Location 判断会话状态。 */
    private val actionClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val downloadClient = client.newBuilder()
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /** 阅读器按需抓的单章正文：整通请求 18 秒硬上限。 */
    private val chapterClient = client.newBuilder()
        .callTimeout(CHAPTER_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val coordinator = Ao3RequestCoordinator(
        executor = ::execute,
        minIntervalMs = MIN_INTERVAL_MS,
        cacheSize = 8,
    )

    val challenge: OnlineChallenge? get() = coordinator.challenge

    fun clearChallenge() = coordinator.clearChallenge()

    fun invalidateCache() = coordinator.invalidateCache()

    fun request(
        url: String,
        accept: String = "text/html,application/xhtml+xml",
        cacheTtlMs: Long = 0L,
        expectJson: Boolean = false,
        allowRetry: Boolean = true,
        userAction: Boolean = false,
        userAgent: String? = null,
        headers: Map<String, String> = emptyMap(),
        /** 单章正文请求：18 秒整通硬上限（见 [chapterClient]）。 */
        chapterFetch: Boolean = false,
        webViewFallback: Boolean = true,
    ): Response {
        val response = coordinator.fetch(
            Ao3RequestSpec(
                url = SiteEndpoint.toTransport(url),
                accept = accept,
                cacheTtlMs = cacheTtlMs,
                allowRetry = allowRetry,
                expectJson = expectJson,
                userAction = userAction,
                userAgent = userAgent ?: this.userAgent,
                extraHeaders = headers,
                chapterFetch = chapterFetch,
                webViewFallback = webViewFallback,
            ),
        )
        return Response(response.body, response.finalUrl)
    }

    fun postAction(
        url: String,
        fields: Map<String, String>,
        referer: String,
        accept: String = "text/html,application/xhtml+xml",
        /** 评论表单和提交请求使用相同的桌面 UA，以获取完整的隐藏字段。 */
        userAgent: String? = null,
    ): Ao3RawResponse =
        coordinator.fetch(
            Ao3RequestSpec(
                url = SiteEndpoint.toTransport(url),
                accept = accept,
                method = "POST",
                form = fields,
                referer = referer,
                allowRetry = false,
                userAction = true,
                allowErrorStatus = true,
                userAgent = userAgent,
            ),
        )

    fun webFetch(url: String): String? =
        runCatching { webFetcher?.invoke(SiteEndpoint.toTransport(url)) }.getOrNull()

    fun downloadEpub(url: String, workUrl: String): ByteArray {
        val targetUrl = SiteEndpoint.toTransport(url)
        val targetWorkUrl = SiteEndpoint.toTransport(workUrl)
        val startGeneration = SiteEndpoint.generation
        coordinator.awaitTurn()
        val request = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/epub+zip,*/*")
            .header("Accept-Language", "en-US,en;q=0.8")
            .apply { cookieHeader()?.let { header("Cookie", it) } }
            .build()
        return downloadClient.newCall(request).execute().use { response ->
            if (response.code !in 200..299) {
                throw Ao3HttpException(
                    response.code,
                    "AO3 没有给出 EPUB（${response.code}）。",
                )
            }
            val body = response.body ?: throw Ao3NetworkException("AO3 返回的 EPUB 是空的。")
            val declared = body.contentLength()
            if (declared > MAX_EPUB_BYTES) {
                throw Ao3NetworkException("这部作品的 EPUB 体积超出上限。")
            }
            val bytes = body.bytes()
            if (bytes.isEmpty()) throw Ao3NetworkException("AO3 返回的 EPUB 是空的。")
            if (bytes.size.toLong() > MAX_EPUB_BYTES) {
                throw Ao3NetworkException("这部作品的 EPUB 体积超出上限。")
            }
            if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
            DownloadGateCheck.epubFailure(bytes, targetUrl, targetWorkUrl)?.let { throw it }
            bytes
        }
    }

    fun downloadHtml(url: String, workUrl: String): String {
        val targetUrl = SiteEndpoint.toTransport(url)
        val targetWorkUrl = SiteEndpoint.toTransport(workUrl)
        val startGeneration = SiteEndpoint.generation
        coordinator.awaitTurn()
        val request = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .header("Accept-Language", "en-US,en;q=0.8")
            .apply { cookieHeader()?.let { header("Cookie", it) } }
            .build()
        val text = downloadClient.newCall(request).execute().use { response ->
            if (response.code !in 200..299) {
                throw Ao3HttpException(
                    response.code,
                    "AO3 没有给出 HTML（${response.code}）。",
                )
            }
            val body = response.body ?: throw Ao3NetworkException("AO3 返回的 HTML 是空的。")
            body.string()
        }
        if (text.isBlank()) throw Ao3NetworkException("AO3 返回的 HTML 是空的。")
        if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
        DownloadGateCheck.htmlFailure(text, targetUrl, targetWorkUrl)?.let { throw it }
        return text
    }


    private fun cookieHeader(): String? {
        val parts = cookieProvider().orEmpty().split(';')
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("view_adult=", ignoreCase = true) }
            .toMutableList()
        if (adultContentConsent()) parts += "view_adult=true"
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    internal data class Response(val body: String, val url: String)

    private fun execute(spec: Ao3RequestSpec): Ao3RawResponse {
        val startGeneration = SiteEndpoint.generation
        val targetUrl = SiteEndpoint.toTransport(spec.url)
        val formBody = if (spec.method == "POST") {
            FormBody.Builder().apply {
                spec.form.forEach { (key, value) -> add(key, value) }
            }.build()
        } else null
        val builder = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", spec.userAgent ?: userAgent)
            .header("Accept", spec.accept)
            .header("Accept-Language", "en-US,en;q=0.8")
            .apply { spec.extraHeaders.forEach { (name, value) -> header(name, value) } }
        if (formBody != null) {
            builder.post(formBody)
            builder.header("Origin", SiteEndpoint.origin)
            spec.referer?.let { builder.header("Referer", SiteEndpoint.toTransport(it)) }
        }
        cookieHeader()?.let { builder.header("Cookie", it) }
        val callClient = when {
            spec.chapterFetch -> chapterClient
            spec.userAction && spec.method == "POST" -> actionClient
            else -> client
        }
        val direct = try {
            callClient.newCall(builder.build()).execute().use { response ->
                if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
                val body = response.body?.string().orEmpty()
                response.headers("Set-Cookie").forEach { header ->
                    Regex("_otwarchive_session=([^;]+)").find(header)?.groupValues?.get(1)
                        ?.takeIf(String::isNotBlank)?.let {
                            // 会话变了：先让上层清掉依赖旧会话的缓存，再放行新请求。
                            onSessionRotated(it)
                            invalidateCache()
                        }
                }
                Ao3RawResponse(
                    statusCode = response.code,
                    body = body,
                    finalUrl = response.request.url.toString(),
                    location = response.header("Location"),
                    // 保留这两个响应头，用于识别验证和限流。
                    mitigated = response.header("cf-mitigated"),
                    retryAfter = response.header("Retry-After"),
                )
            }
        } catch (failure: IOException) {
            if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
            if (spec.method == "GET" && !spec.userAction && spec.webViewFallback) {
                val fallback = webFallback(spec)
                if (!fallback.isNullOrBlank() && !isCloudflareErrorHtml(fallback)) {
                    return Ao3RawResponse(200, fallback, targetUrl)
                }
            }
            throw failure
        }
        if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
        if (spec.method == "GET" && !spec.userAction &&
            spec.webViewFallback && shouldTryWebView(direct, spec)
        ) {
            val fallback = webFallback(spec)
            if (!fallback.isNullOrBlank()) {
                if (isCloudflareErrorHtml(fallback)) return direct
                return Ao3RawResponse(200, fallback, targetUrl)
            }
        }
        return direct
    }

    private fun webFallback(spec: Ao3RequestSpec): String? {
        val targetUrl = SiteEndpoint.toTransport(spec.url)
        return if (spec.expectJson) {
            runCatching { webJsonFetcher?.invoke(targetUrl) }.getOrNull()
        } else {
            runCatching { webFetcher?.invoke(targetUrl) }.getOrNull()
        }
    }

    private fun isCloudflareErrorHtml(body: String): Boolean =
        body.contains(CF_ERROR_MARKER, ignoreCase = true)

    private fun shouldTryWebView(response: Ao3RawResponse, spec: Ao3RequestSpec): Boolean {
        if (!response.mitigated.isNullOrBlank()) return true
        if (isChallengeHtml(response.body)) return true
        if (spec.expectJson) return false
        return response.statusCode in WEBVIEW_FALLBACK_STATUS
    }

    private companion object {
        const val MIN_INTERVAL_MS = 800L

        const val CHAPTER_CALL_TIMEOUT_SECONDS = 18L

        /** EPUB 体积上限：正常纯文字作品 200KB~5MB。 */
        const val MAX_EPUB_BYTES = 24L * 1024 * 1024

        val WEBVIEW_FALLBACK_STATUS = setOf(403, 418, 503)

        const val CF_ERROR_MARKER = "cf-error-details"
    }
}
