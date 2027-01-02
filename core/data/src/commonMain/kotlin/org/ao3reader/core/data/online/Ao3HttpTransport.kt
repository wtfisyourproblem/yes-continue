package org.ao3reader.core.data.online

import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.contentLength
import kotlinx.coroutines.runBlocking
import org.ao3reader.core.data.platform.createDataHttpClient
import org.ao3reader.core.data.platform.isPlatformTransportIoFailure
import org.ao3reader.core.model.Ao3Hosts

class Ao3SiteSwitchedException(message: String = "站点已切换，请重试。") : Exception(message)

internal class Ao3HttpTransport(
    private val cookieProvider: () -> String?,
    private val onSessionRotated: (String) -> Unit,
    private val userAgentProvider: () -> String,
    private val webFetcher: ((String) -> String?)?,
    private val webJsonFetcher: ((String) -> String?)?,
    private val adultContentConsent: () -> Boolean,
) {
    private val userAgent: String get() = userAgentProvider()
    private val client = createDataHttpClient(
        connectTimeoutMs = 15_000L,
        readTimeoutMs = 35_000L,
        followRedirects = true,
    )

    /** 保留 POST 的原始重定向响应，用 Location 判断会话状态。 */
    private val actionClient = createDataHttpClient(
        connectTimeoutMs = 15_000L,
        readTimeoutMs = 35_000L,
        followRedirects = false,
    )

    private val downloadClient = createDataHttpClient(
        connectTimeoutMs = 15_000L,
        readTimeoutMs = 120_000L,
        followRedirects = true,
    )

    /** 阅读器按需抓的单章正文：整通请求 18 秒硬上限。 */
    private val chapterClient = createDataHttpClient(
        connectTimeoutMs = 15_000L,
        readTimeoutMs = 18_000L,
        callTimeoutMs = CHAPTER_CALL_TIMEOUT_SECONDS * 1000L,
        followRedirects = true,
    )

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
        val bytes = runBlocking {
            val response = downloadClient.get(targetUrl) {
                header("User-Agent", userAgent)
                header("Accept", "application/epub+zip,*/*")
                header("Accept-Language", "en-US,en;q=0.8")
                cookieHeader()?.let { header("Cookie", it) }
            }
            val code = response.status.value
            if (code !in 200..299) {
                throw Ao3HttpException(code, "AO3 没有给出 EPUB（$code）。")
            }
            val declared = response.contentLength() ?: -1L
            if (declared > MAX_EPUB_BYTES) {
                throw Ao3NetworkException("这部作品的 EPUB 体积超出上限。")
            }
            response.bodyAsBytes()
        }
        if (bytes.isEmpty()) throw Ao3NetworkException("AO3 返回的 EPUB 是空的。")
        if (bytes.size.toLong() > MAX_EPUB_BYTES) {
            throw Ao3NetworkException("这部作品的 EPUB 体积超出上限。")
        }
        if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
        DownloadGateCheck.epubFailure(bytes, targetUrl, targetWorkUrl)?.let { throw it }
        return bytes
    }

    fun downloadHtml(url: String, workUrl: String): String {
        val targetUrl = SiteEndpoint.toTransport(url)
        val targetWorkUrl = SiteEndpoint.toTransport(workUrl)
        val startGeneration = SiteEndpoint.generation
        coordinator.awaitTurn()
        val text = runBlocking {
            val response = downloadClient.get(targetUrl) {
                header("User-Agent", userAgent)
                header("Accept", "text/html,application/xhtml+xml,*/*")
                header("Accept-Language", "en-US,en;q=0.8")
                cookieHeader()?.let { header("Cookie", it) }
            }
            val code = response.status.value
            if (code !in 200..299) {
                throw Ao3HttpException(code, "AO3 没有给出 HTML（$code）。")
            }
            response.bodyAsText()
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
        val callClient = when {
            spec.chapterFetch -> chapterClient
            spec.userAction && spec.method == "POST" -> actionClient
            else -> client
        }
        val direct = try {
            runBlocking {
                val response = if (spec.method == "POST") {
                    callClient.submitForm(
                        url = targetUrl,
                        formParameters = Parameters.build {
                            spec.form.forEach { (key, value) -> append(key, value) }
                        },
                    ) {
                        header("User-Agent", spec.userAgent ?: userAgent)
                        header("Accept", spec.accept)
                        header("Accept-Language", "en-US,en;q=0.8")
                        header("Origin", SiteEndpoint.origin)
                        spec.referer?.let { header("Referer", SiteEndpoint.toTransport(it)) }
                        spec.extraHeaders.forEach { (name, value) ->
                            val rewritten = when {
                                name.equals("Origin", true) && Ao3Hosts.isKnownAo3Url(value) -> SiteEndpoint.origin
                                name.equals("Referer", true) && Ao3Hosts.isKnownAo3Url(value) -> SiteEndpoint.toTransport(value)
                                else -> value
                            }
                            header(name, rewritten)
                        }
                        cookieHeader()?.let { header("Cookie", it) }
                    }
                } else {
                    callClient.get(targetUrl) {
                        header("User-Agent", spec.userAgent ?: userAgent)
                        header("Accept", spec.accept)
                        header("Accept-Language", "en-US,en;q=0.8")
                        spec.extraHeaders.forEach { (name, value) ->
                            val rewritten = when {
                                name.equals("Origin", true) && Ao3Hosts.isKnownAo3Url(value) -> SiteEndpoint.origin
                                name.equals("Referer", true) && Ao3Hosts.isKnownAo3Url(value) -> SiteEndpoint.toTransport(value)
                                else -> value
                            }
                            header(name, rewritten)
                        }
                        cookieHeader()?.let { header("Cookie", it) }
                    }
                }
                if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
                val body = response.bodyAsText()
                response.headers.getAll("Set-Cookie").orEmpty().forEach { hdr ->
                    Regex("_otwarchive_session=([^;]+)").find(hdr)?.groupValues?.get(1)
                        ?.takeIf(String::isNotBlank)?.let {
                            onSessionRotated(it)
                            invalidateCache()
                        }
                }
                Ao3RawResponse(
                    statusCode = response.status.value,
                    body = body,
                    finalUrl = response.call.request.url.toString(),
                    location = response.headers["Location"],
                    mitigated = response.headers["cf-mitigated"],
                    retryAfter = response.headers["Retry-After"],
                )
            }
        } catch (failure: Ao3SiteSwitchedException) {
            throw failure
        } catch (failure: Exception) {
            if (SiteEndpoint.generation != startGeneration) throw Ao3SiteSwitchedException()
            if (spec.method == "GET" && !spec.userAction && spec.webViewFallback) {
                val fallback = webFallback(spec)
                if (!fallback.isNullOrBlank() && !isCloudflareErrorHtml(fallback)) {
                    return Ao3RawResponse(200, fallback, targetUrl)
                }
            }
            throw Ao3TransportIoException(failure.message ?: "Network error", failure)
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
        const val MAX_EPUB_BYTES = 24L * 1024 * 1024
        val WEBVIEW_FALLBACK_STATUS = setOf(403, 418, 503)
        const val CF_ERROR_MARKER = "cf-error-details"
    }
}

class Ao3TransportIoException(message: String, cause: Throwable? = null) : Exception(message, cause)

fun Throwable.isTransportFailure(): Boolean {
    fun isDirectTransport(t: Throwable): Boolean =
        t is Ao3TimeoutException ||
            t is Ao3TransportIoException ||
            isPlatformTransportIoFailure(t)

    if (isDirectTransport(this)) return true
    if (this !is Ao3NetworkException) return false
    val visited = mutableSetOf<Throwable>(this)
    var current = cause
    while (current != null && visited.add(current)) {
        if (isDirectTransport(current)) return true
        current = current.cause
    }
    return false
}
