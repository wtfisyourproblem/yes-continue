package org.ao3reader.core.data.online

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.math.min
import kotlin.random.Random

/** A pause state shown when AO3 / Cloudflare asks for a manual browser check. */
data class OnlineChallenge(
    val url: String,
    val message: String,
    val detectedAt: Long = System.currentTimeMillis(),
    val userAgent: String = "",
    /** 每次抛出挑战都递增：UI 用它判断“又遇到一次”，避免相同值被 StateFlow 去重。 */
    val seq: Long = 0L,
)

data class Ao3RequestSpec(
    val url: String,
    val accept: String = "text/html,application/xhtml+xml",
    val method: String = "GET",
    val form: Map<String, String> = emptyMap(),
    val referer: String? = null,
    val cacheTtlMs: Long = 0L,
    val allowRetry: Boolean = true,
    /** JSON 请求使用专用响应处理流程。 */
    val expectJson: Boolean = false,
    val userAction: Boolean = false,
    val userAgent: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    /** 动作请求保留 4xx 响应体，供调用方解析 Kudos 等操作的错误详情。 */
    val allowErrorStatus: Boolean = false,
    /** 每个逻辑请求最多使用一次 WebView 回退。 */
    val webViewFallback: Boolean = true,
    /** 单章正文请求使用 callTimeout 限制总等待时间，仅尝试一次。 */
    val chapterFetch: Boolean = false,
)

data class Ao3RawResponse(
    val statusCode: Int,
    val body: String,
    val finalUrl: String,
    val location: String? = null,
    val mitigated: String? = null,
    val retryAfter: String? = null,
)

open class Ao3ChallengeRequiredException(val url: String, message: String) : Exception(message)

class Ao3RateLimitedException(val retryAfterMs: Long, message: String) : Exception(message)

class Ao3NetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

class Ao3TimeoutException(message: String, cause: Throwable? = null) : Exception(message, cause)

class Ao3RequestCoordinator(
    private val executor: (Ao3RequestSpec) -> Ao3RawResponse,
    private val minIntervalMs: Long = 0L,
    private val maxAttempts: Int = 3,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val jitter: () -> Long = { Random.nextLong(120L, 480L) },
    private val now: () -> Long = System::currentTimeMillis,
    cacheSize: Int = 24,
) {
    private data class CacheEntry(val response: Ao3RawResponse, val expiresAt: Long)

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(cacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > cacheSize
    }
    private val inFlight = HashMap<String, CompletableFuture<Ao3RawResponse>>()
    private var nextSlotAt = 0L
    private var challengeSeq = 0L

    private fun nextSeq(): Long = ++challengeSeq

    @Volatile
    private var challengeState: OnlineChallenge? = null

    val challenge: OnlineChallenge? get() = challengeState

    private fun activeChallenge(): OnlineChallenge? {
        val state = challengeState ?: return null
        if (now() - state.detectedAt > CHALLENGE_TTL_MS) {
            challengeState = null
            return null
        }
        return state
    }

    fun awaitTurn() = awaitSlot()

    fun fetch(spec: Ao3RequestSpec): Ao3RawResponse {
        if (!spec.userAction) {
            activeChallenge()?.let { state ->
                // 递增序号，让 StateFlow 能再次发出相同的验证请求。
                val bumped = state.copy(seq = nextSeq())
                challengeState = bumped
                throw challengeException(bumped)
            }
        }
        if (spec.method != "GET") return executeWithRetry(spec)

        val key = "${spec.method}|${spec.url}|${spec.accept}"
        if (spec.cacheTtlMs > 0L) {
            synchronized(lock) {
                val hit = cache[key]
                if (hit != null && hit.expiresAt > now()) return hit.response
                if (hit != null) cache.remove(key)
            }
        }

        val future: CompletableFuture<Ao3RawResponse>
        val leader: Boolean
        synchronized(lock) {
            val existing = inFlight[key]
            if (existing == null) {
                future = CompletableFuture()
                inFlight[key] = future
                leader = true
            } else {
                future = existing
                leader = false
            }
        }

        if (leader) {
            try {
                val response = executeWithRetry(spec)
                if (spec.cacheTtlMs > 0L && response.body.length <= MAX_CACHE_CHARS) {
                    synchronized(lock) { cache[key] = CacheEntry(response, now() + spec.cacheTtlMs) }
                }
                future.complete(response)
            } catch (failure: Throwable) {
                future.completeExceptionally(failure)
            } finally {
                synchronized(lock) { inFlight.remove(key, future) }
            }
        }

        return try {
            future.get()
        } catch (failure: ExecutionException) {
            when (val cause = failure.cause) {
                is Exception -> throw cause
                null -> throw Ao3NetworkException("AO3 请求失败。", failure)
                else -> throw Ao3NetworkException("AO3 请求失败。", cause)
            }
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Ao3NetworkException("AO3 请求已取消。", failure)
        }
    }

    fun invalidateCache() {
        synchronized(lock) { cache.clear() }
    }

    fun clearChallenge() {
        challengeState = null
        invalidateCache()
    }

    private fun executeWithRetry(spec: Ao3RequestSpec): Ao3RawResponse {
        var attempt = 0
        var current = spec
        while (true) {
            if (!spec.userAction) {
            activeChallenge()?.let { state ->
                // 递增序号，让 StateFlow 能再次发出相同的验证请求。
                val bumped = state.copy(seq = nextSeq())
                challengeState = bumped
                throw challengeException(bumped)
            }
        }
            awaitSlot()
            val response = try {
                executor(current)
            } catch (failure: IOException) {
                if (spec.allowRetry && attempt < maxAttempts - 1) {
                    attempt++
                    current = current.copy(webViewFallback = false)
                    sleeper(backoff(attempt))
                    continue
                }
                val timedOut = failure is InterruptedIOException || failure is SocketTimeoutException
                if (spec.chapterFetch && timedOut) {
                    throw Ao3TimeoutException("网络太慢，没能在限定时间内拿到这一章的正文。", failure)
                }
                if (timedOut) {
                    throw Ao3TimeoutException("等待 AO3 响应超时，请稍后重试。", failure)
                }
                throw Ao3NetworkException("无法连接 AO3，请检查网络后重试。", failure)
            }

            // 503 也可能来自源站，先检查验证响应头和页面脚本。
            if (!spec.userAction && isChallenge(response)) {
                val challenge = OnlineChallenge(
                    userAgent = spec.userAgent.orEmpty(),
                    seq = nextSeq(),
                    url = spec.url,
                    message = "AO3 要求完成一次人工浏览器验证。验证完成前不会继续自动请求。",
                    // 记录时间与判断 TTL 使用同一时钟。
                    detectedAt = now(),
                )
                challengeState = challenge
                throw challengeException(challenge)
            }

            if (response.statusCode == 429 ||
                (response.statusCode == 403 && !response.retryAfter.isNullOrBlank())
            ) {
                val wait = parseRetryAfter(response.retryAfter) ?: backoff(attempt)
                val canRetry = spec.allowRetry &&
                    attempt < maxAttempts - 1 &&
                    wait <= QUICK_RETRY_LIMIT_MS
                if (canRetry) {
                    attempt++
                    current = current.copy(webViewFallback = false)
                    sleeper(wait)
                    continue
                }
                throw Ao3RateLimitedException(wait, rateLimitMessage(wait))
            }

            if (response.statusCode in RETRYABLE_STATUS && spec.allowRetry && attempt < maxAttempts - 1) {
                attempt++
                current = current.copy(webViewFallback = false)
                sleeper(backoff(attempt))
                continue
            }

            if (response.statusCode !in 200..399 && !spec.allowErrorStatus) {
                throw Ao3HttpException(response.statusCode, httpMessage(response.statusCode))
            }
            return response
        }
    }

    private fun isChallenge(response: Ao3RawResponse): Boolean {
        if (!response.mitigated.isNullOrBlank()) return true
        return response.body.contains(CHALLENGE_PAGE_MARKER, ignoreCase = true)
    }

    private fun awaitSlot() {
        if (minIntervalMs <= 0L) return
        val waitMs = synchronized(lock) {
            val current = now()
            if (current >= nextSlotAt) {
                nextSlotAt = current + minIntervalMs
                0L
            } else {
                val wait = nextSlotAt - current
                nextSlotAt += minIntervalMs
                wait
            }
        }
        if (waitMs > 0L) sleeper(waitMs)
    }

    private fun backoff(attempt: Int): Long {
        val base = min(8_000L, 600L * (1L shl attempt.coerceIn(0, 4)))
        return base + jitter().coerceAtLeast(0L)
    }

    private fun parseRetryAfter(value: String?): Long? {
        val raw = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        raw.toLongOrNull()?.let { seconds ->
            return (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS)
        }
        val at = runCatching { HTTP_DATE_FORMAT.get()?.parse(raw)?.time }.getOrNull() ?: return null
        return (at - now()).coerceIn(0L, MAX_RETRY_AFTER_MS)
    }

    private fun rateLimitMessage(waitMs: Long): String {
        val seconds = (waitMs + 999L) / 1000L
        return if (seconds >= 1L) {
            "AO3 正在限流，请等待约 $seconds 秒后重试。"
        } else {
            "AO3 正在限流，请稍后重试。"
        }
    }

    private fun challengeException(challenge: OnlineChallenge): Ao3ChallengeRequiredException =
        Ao3ChallengeRequiredException(challenge.url, challenge.message)

    private fun httpMessage(status: Int): String = when (status) {
        401 -> "AO3 要求先登录（401）。"
        403 -> "AO3 拒绝了这次请求（403），但没有要求验证。通常稍后重试就能通过。"
        404 -> "AO3 页面不存在（404）。"
        429 -> "AO3 正在限流（429）。请等待一段时间后重试。"
        in 500..599 -> "AO3 服务暂时不可用（$status）。请稍后重试。"
        else -> "AO3 返回 HTTP $status。"
    }

    companion object {
        private const val MAX_CACHE_CHARS = 256_000
        private val RETRYABLE_STATUS = setOf(408, 500, 502, 503, 504, 520, 522, 525)

        private const val CHALLENGE_PAGE_MARKER = "_cf_chl_opt"

        private const val CHALLENGE_TTL_MS = 5L * 60 * 1000

        private const val QUICK_RETRY_LIMIT_MS = 30L * 1000

        /** Retry-After 上限，避免服务端返回小时级数字时界面长时间无响应。 */
        private const val MAX_RETRY_AFTER_MS = 300L * 1000

        private val HTTP_DATE_FORMAT = ThreadLocal.withInitial {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
        }
    }
}
