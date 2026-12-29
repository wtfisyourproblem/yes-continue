package org.ao3reader.core.data.repository

import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebSettings
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.Locale
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.ConsentStore
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.online.SessionStore
import org.ao3reader.core.data.online.SiteEndpoint

class OnlineSessionController(
    private val context: Context,
    webFetcher: ((String) -> String?)? = null,
    webJsonFetcher: ((String) -> String?)? = null,
) {

    internal val client: Ao3Client = Ao3Client(
        cookieProvider = { cookieHeader() },
        onSessionRotated = { rotated ->
            val username = SessionStore.username(context)
            if (!username.isNullOrBlank()) SessionStore.save(context, username, rotated)
        },
        userAgent = runCatching { WebSettings.getDefaultUserAgent(context) }
            .getOrDefault(Ao3Client.DEFAULT_USER_AGENT),
        webFetcher = webFetcher,
        webJsonFetcher = webJsonFetcher,
        sessionAvailable = { SessionStore.isSignedIn(context) },
    )

    init {
        client.adultContentConsent = ConsentStore.hasAdultConsent(context)
    }

    /** 用户上一次手动点「我已完成验证」的时刻（取值基准 [SystemClock.elapsedRealtime]）。 */
    @Volatile
    private var lastManualConfirmAt: Long = 0L

    fun manualConfirmAgoMs(): Long {
        val at = lastManualConfirmAt
        return if (at == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - at
    }

    private fun cookieHeader(): String? {
        val merged = linkedMapOf<String, String>()
        // WebView 的 cookie 先入，作为补充；加密存储的会话随后覆盖同名项， 避免 WebView 里残留的过期 _otwarchive_session 顶掉有效会话。
        runCatching { CookieManager.getInstance().getCookie(SiteEndpoint.origin) }
            .getOrNull()
            .orEmpty()
            .split(';')
            .forEach { part ->
                val name = part.substringBefore('=', "").trim()
                val value = part.substringAfter('=', "").trim()
                if (name.isNotBlank() && value.isNotBlank()) merged[name] = value
            }

        val sessionCookie = SessionStore.cookieHeader(context)

        if (sessionCookie == null) {
            merged.remove("_otwarchive_session")
            merged.remove("user_credentials")
        } else {
            sessionCookie.split(';').forEach { part ->
                val name = part.substringBefore('=', "").trim()
                val value = part.substringAfter('=', "").trim()
                if (name.isNotBlank() && value.isNotBlank()) merged[name] = value
            }
        }

        if (merged.isEmpty()) return null
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    @Volatile
    internal var confirmedChallengeSeq: Long? = null
        private set

    @Volatile
    internal var adultConsentRevision: Long = 0
        private set

    private val _challenge = MutableStateFlow<OnlineChallenge?>(null)

    val challenge: StateFlow<OnlineChallenge?> = _challenge.asStateFlow()

    private val _actionChallenge = MutableStateFlow<OnlineChallenge?>(null)

    val actionChallenge: StateFlow<OnlineChallenge?> = _actionChallenge.asStateFlow()

    private val _sessionRevision = MutableStateFlow(0L)
    /** 每次登录、退出或站点切换递增，用于丢弃在途旧账号请求的结果。 */
    val sessionRevision: StateFlow<Long> = _sessionRevision.asStateFlow()

    fun clearActionChallenge() {
        _actionChallenge.value = null
    }

    internal fun publishActionChallenge(challenge: OnlineChallenge) {
        _actionChallenge.value = challenge
    }

    fun clearChallenge() {
        client.clearChallenge()
        _challenge.value = null
    }

    fun republishChallenge(): Boolean {
        val current = client.challenge ?: return false
        if (_challenge.value == null) {
            _challenge.value = current.copy(seq = System.nanoTime())
        }
        return true
    }

    fun confirmChallengeManually() {
        _challenge.value?.let { confirmedChallengeSeq = it.seq }
        client.clearChallenge()
        _challenge.value = null
        _actionChallenge.value = null
        lastManualConfirmAt = SystemClock.elapsedRealtime()
    }

    fun invalidateMemoryCache() = client.invalidateCache()

    @Synchronized
    internal fun noteFailure(failure: Throwable): Long? {
        if (failure !is Ao3ChallengeRequiredException) return null
        _challenge.value?.let { return it.seq }
        val current = client.challenge ?: OnlineChallenge(
            url = SiteEndpoint.toTransport(failure.url),
            message = failure.message ?: "AO3 需要人工验证。",
        )
        val published = current.copy(seq = System.nanoTime())
        _challenge.value = published
        return published.seq
    }

    val signedIn: Boolean get() = SessionStore.isSignedIn(context)

    val username: String? get() = SessionStore.username(context)

    /** 当前账号的持久化分区键；未登录时为空，不能回退读取旧账号数据。 */
    val accountKey: String?
        get() = username?.trim()?.takeIf { it.isNotEmpty() && signedIn }?.let {
            "${SiteEndpoint.origin}|${it.lowercase(Locale.ROOT)}"
        }

    fun saveSession(username: String, sessionValue: String) {
        SessionStore.save(context, username, sessionValue)
        _sessionRevision.value++
        clearChallenge()
    }

    fun logout() {
        SessionStore.clear(context)
        _sessionRevision.value++
        clearChallenge()
        // 成人确认按设备保存，退出账号时从持久化值恢复内存状态。
        client.adultContentConsent = ConsentStore.hasAdultConsent(context)
        runCatching {
            val cookies = CookieManager.getInstance()
            // removeAllCookies 会清除 view_adult，在完成回调中恢复该标记。
            cookies.removeAllCookies {
                if (ConsentStore.hasAdultConsent(context)) {
                    cookies.setCookie(SiteEndpoint.origin, "view_adult=true; path=/; secure")
                }
                cookies.flush()
            }
        }
    }

    suspend fun verifySession(): Boolean = withContext(Dispatchers.IO) {
        val name = username ?: return@withContext false
        try {
            client.verifySession(name)
        } catch (failure: Exception) {
            noteFailure(failure)
            throw failure
        }
    }

    fun grantAdultConsent() {
        client.adultContentConsent = true
        runCatching {
            CookieManager.getInstance().setCookie(
                SiteEndpoint.origin,
                "view_adult=true; path=/; secure",
            )
            CookieManager.getInstance().flush()
        }
        client.invalidateCache()
        adultConsentRevision++
    }

    suspend fun resetForSiteSwitch() {
        SessionStore.clear(context)
        _sessionRevision.value++
        ConsentStore.clear(context)
        client.adultContentConsent = false
        adultConsentRevision++
        confirmedChallengeSeq = null
        lastManualConfirmAt = 0L
        clearChallenge()
        _actionChallenge.value = null
        invalidateMemoryCache()
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                val cookies = CookieManager.getInstance()
                suspendCoroutine<Unit> { continuation ->
                    cookies.removeAllCookies { continuation.resume(Unit) }
                }
                cookies.flush()
            }
        }
    }

    fun rememberAdultConsent() {
        ConsentStore.markAdultConsent(context)
    }
}
