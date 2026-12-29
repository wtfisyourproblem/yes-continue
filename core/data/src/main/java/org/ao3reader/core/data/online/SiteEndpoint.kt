package org.ao3reader.core.data.online

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.ao3reader.core.model.Ao3Hosts

object SiteEndpoint {
    const val OFFICIAL_ORIGIN: String = Ao3Hosts.OFFICIAL_ORIGIN

    private const val PREFS = "ao3_site_endpoint"
    private const val KEY_ORIGIN = "origin"
    private const val KEY_RECENT = "recent_origins"
    private const val MAX_RECENT = 5

    private val lock = Any()

    @Volatile
    private var current: String = OFFICIAL_ORIGIN

    @Volatile
    private var initialized = false

    @Volatile
    var generation: Long = 0L
        private set

    private val _originFlow = MutableStateFlow(OFFICIAL_ORIGIN)
    val originFlow: StateFlow<String> = _originFlow.asStateFlow()

    private val _revisionFlow = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = _revisionFlow.asStateFlow()

    val origin: String get() = current

    val isOfficial: Boolean get() = current == OFFICIAL_ORIGIN

    /** 冷启动恢复持久化的源与历史镜像；多次调用幂等。 */
    fun attach(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_ORIGIN, null)?.let(::normalizeOrigin) ?: OFFICIAL_ORIGIN
            val recent = decodeRecent(prefs.getString(KEY_RECENT, null))
            current = saved
            initialized = true
            refreshKnownHosts(listOf(saved) + recent)
            _originFlow.value = saved
        }
    }

    fun recentMirrors(context: Context): List<String> {
        attach(context)
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECENT, null)
        return decodeRecent(raw).filter { it != current }
    }

    fun label(origin: String = current): String {
        if (normalizeOrigin(origin) == OFFICIAL_ORIGIN) return "官方主站"
        val u = origin.toHttpUrlOrNull() ?: return origin
        return if (u.port == 443) u.host else "${u.host}:${u.port}"
    }

    fun normalizeOrigin(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val u = trimmed.toHttpUrlOrNull() ?: return null
        if (u.scheme != "https") return null
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) return null
        if (u.query != null || u.fragment != null) return null
        if (u.encodedPath.trim('/').isNotEmpty()) return null
        if (u.host.isBlank()) return null
        return "https://" + u.host + if (u.port != 443) ":${u.port}" else ""
    }

    /** 原子切换当前源：先更新内存 origin 与代际号并持久化，再发射 Flow 通知 UI 与弹窗。 */
    fun commitOrigin(newOrigin: String, context: Context) {
        val normalized = normalizeOrigin(newOrigin) ?: throw IllegalArgumentException("无效的镜像地址：$newOrigin")
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val recent = (listOfNotNull(normalized.takeIf { it != OFFICIAL_ORIGIN }) +
                decodeRecent(prefs.getString(KEY_RECENT, null)) + listOf(current))
                .mapNotNull { normalizeOrigin(it) }
                .filter { it != OFFICIAL_ORIGIN }
                .distinct()
                .take(MAX_RECENT)
            current = normalized
            generation++
            refreshKnownHosts(recent)
            prefs.edit()
                .putString(KEY_ORIGIN, normalized)
                .putString(KEY_RECENT, recent.joinToString("\n"))
                .commit()
        }
        _originFlow.value = normalized
        _revisionFlow.value = _revisionFlow.value + 1L
    }

    fun baseHttpUrl(): HttpUrl = current.toHttpUrlOrNull() ?: OFFICIAL_ORIGIN.toHttpUrlOrNull()!!

    fun url(path: String): String {
        val suffix = if (path.startsWith("/")) path else "/$path"
        return current + suffix
    }

    fun toTransport(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return rawUrl
        val base = baseHttpUrl()
        val resolved = base.resolve(trimmed) ?: return rawUrl
        if (!Ao3Hosts.isKnownAo3Host(resolved.host)) return rawUrl
        return rebuildOnBase(base, resolved).toString()
    }

    fun toCanonical(rawUrl: String): String {
        val base = OFFICIAL_ORIGIN.toHttpUrlOrNull() ?: return rawUrl
        val resolved = base.resolve(rawUrl.trim()) ?: return rawUrl
        if (!Ao3Hosts.isKnownAo3Host(resolved.host)) return rawUrl
        return rebuildOnBase(base, resolved).toString()
    }

    private fun rebuildOnBase(base: HttpUrl, resolved: HttpUrl): HttpUrl =
        resolved.newBuilder()
            .scheme(base.scheme)
            .host(base.host)
            .port(base.port)
            .username("")
            .password("")
            .build()

    internal val interceptor: Interceptor = Interceptor { chain ->
        chain.proceed(rewriteRequest(chain.request()))
    }

    private fun rewriteRequest(request: Request): Request {
        val originalUrl = request.url
        val rewrittenUrl = runCatching { toTransport(originalUrl.toString()).toHttpUrlOrNull() }
            .getOrNull() ?: originalUrl
        if (rewrittenUrl == originalUrl &&
            request.header("Origin").isNullOrBlank() &&
            request.header("Referer").isNullOrBlank()
        ) return request

        val builder = request.newBuilder().url(rewrittenUrl)
        // BridgeInterceptor 先于 network interceptor 写 Host 头，跨 origin 改写时必须同步覆盖。
        builder.header("Host", hostHeaderOf(rewrittenUrl))

        request.header("Origin")?.let { originHeader ->
            if (Ao3Hosts.isKnownAo3Host(runCatching { originHeader.toHttpUrlOrNull()?.host }.getOrNull())) {
                builder.header("Origin", current)
            }
        }
        request.header("Referer")?.let { refererHeader ->
            val refUrl = runCatching { refererHeader.toHttpUrlOrNull() }.getOrNull()
            if (refUrl != null && Ao3Hosts.isKnownAo3Host(refUrl.host)) {
                builder.header("Referer", toTransport(refererHeader))
            }
        }
        return builder.build()
    }

    private fun hostHeaderOf(url: HttpUrl): String =
        if (url.port == 443) url.host else "${url.host}:${url.port}"

    private fun refreshKnownHosts(recent: List<String>) {
        val hosts = recent.mapNotNull { it.toHttpUrlOrNull()?.host }
        Ao3Hosts.registerExtraHosts(hosts)
    }

    private fun decodeRecent(raw: String?): List<String> =
        raw.orEmpty().split('\n').mapNotNull { normalizeOrigin(it) }.filter { it != OFFICIAL_ORIGIN }.distinct()
}
