package org.ao3reader.core.data.online

import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.encodedPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.platformKVGetString
import org.ao3reader.core.data.platform.platformKVPutString
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.Ao3Hosts
import kotlin.concurrent.Volatile

object SiteEndpoint {
    const val OFFICIAL_ORIGIN: String = Ao3Hosts.OFFICIAL_ORIGIN

    private const val PREFS = "ao3_site_endpoint"
    private const val KEY_ORIGIN = "origin"
    private const val KEY_RECENT = "recent_origins"
    private const val MAX_RECENT = 5

    private val lock = PlatformLock()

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
    fun attach(context: PlatformContext) {
        if (initialized) return
        lock.withSync {
            if (initialized) return@withSync
            val saved = platformKVGetString(context, PREFS, KEY_ORIGIN)?.let(::normalizeOrigin) ?: OFFICIAL_ORIGIN
            val recent = decodeRecent(platformKVGetString(context, PREFS, KEY_RECENT))
            current = saved
            initialized = true
            refreshKnownHosts(listOf(saved) + recent)
            _originFlow.value = saved
        }
    }

    fun recentMirrors(context: PlatformContext): List<String> {
        attach(context)
        val raw = platformKVGetString(context, PREFS, KEY_RECENT)
        return decodeRecent(raw).filter { it != current }
    }

    fun label(origin: String = current): String {
        if (normalizeOrigin(origin) == OFFICIAL_ORIGIN) return "官方主站"
        val u = parseHttpsUrl(origin) ?: return origin
        return if (u.port == 443) u.host else "${u.host}:${u.port}"
    }

    fun normalizeOrigin(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val u = parseHttpsUrl(trimmed) ?: return null
        if (u.protocol != URLProtocol.HTTPS) return null
        if (!u.user.isNullOrEmpty() || !u.password.isNullOrEmpty()) return null
        if (trimmed.contains('?') || trimmed.contains('#')) return null
        if (u.encodedPath.trim('/').isNotEmpty()) return null
        if (u.host.isBlank()) return null
        return "https://" + u.host + if (u.port != 443) ":${u.port}" else ""
    }

    /** 原子切换当前源：先更新内存 origin 与代际号并持久化，再发射 Flow 通知 UI 与弹窗。 */
    fun commitOrigin(newOrigin: String, context: PlatformContext) {
        val normalized = normalizeOrigin(newOrigin) ?: throw IllegalArgumentException("无效的镜像地址：$newOrigin")
        lock.withSync {
            val recent = (listOfNotNull(normalized.takeIf { it != OFFICIAL_ORIGIN }) +
                decodeRecent(platformKVGetString(context, PREFS, KEY_RECENT)) + listOf(current))
                .mapNotNull { normalizeOrigin(it) }
                .filter { it != OFFICIAL_ORIGIN }
                .distinct()
                .take(MAX_RECENT)
            current = normalized
            generation++
            refreshKnownHosts(recent)
            platformKVPutString(context, PREFS, KEY_ORIGIN, normalized, sync = true)
            platformKVPutString(context, PREFS, KEY_RECENT, recent.joinToString("\n"), sync = true)
        }
        _originFlow.value = normalized
        _revisionFlow.value = _revisionFlow.value + 1L
    }

    fun baseUrl(): Url = parseUrl(current) ?: Url(OFFICIAL_ORIGIN)

    fun url(path: String): String {
        val suffix = if (path.startsWith("/")) path else "/$path"
        return current + suffix
    }

    fun toTransport(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return rawUrl
        val resolvedStr = resolveAgainst(current, trimmed) ?: return rawUrl
        val resolved = parseUrl(resolvedStr) ?: return rawUrl
        if (!Ao3Hosts.isKnownAo3Host(resolved.host)) return rawUrl
        return rebuildOnBase(baseUrl(), resolved)
    }

    fun toCanonical(rawUrl: String): String {
        val resolvedStr = resolveAgainst(OFFICIAL_ORIGIN, rawUrl.trim()) ?: return rawUrl
        val resolved = parseUrl(resolvedStr) ?: return rawUrl
        if (!Ao3Hosts.isKnownAo3Host(resolved.host)) return rawUrl
        return rebuildOnBase(Url(OFFICIAL_ORIGIN), resolved)
    }

    internal fun resolveAgainst(baseUrl: String, href: String): String? {
        val rel = href.trim()
        if (rel.isEmpty()) return baseUrl
        if (rel.startsWith("http://", true) || rel.startsWith("https://", true)) return rel
        val base = parseUrl(baseUrl) ?: return null
        val origin = buildString {
            append(base.protocol.name).append("://").append(base.host)
            if (base.specifiedPort != 0 && base.specifiedPort != base.protocol.defaultPort) {
                append(':').append(base.specifiedPort)
            }
        }
        if (rel.startsWith("//")) return "${base.protocol.name}:$rel"
        if (rel.startsWith("/")) return "$origin$rel"
        val basePath = base.encodedPath.ifEmpty { "/" }
        if (rel.startsWith("?")) return "$origin$basePath$rel"
        if (rel.startsWith("#")) return "${baseUrl.substringBefore('#')}$rel"

        val relPath = rel.substringBefore('#').substringBefore('?')
        val suffix = rel.substring(relPath.length)
        val baseDir = basePath.substringBeforeLast('/', "")
        val segments = "$baseDir/$relPath".split('/')
        val stack = mutableListOf<String>()
        for (seg in segments) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack += seg
            }
        }
        val trailingSlash = if (relPath.endsWith("/") && stack.isNotEmpty()) "/" else ""
        return "$origin/${stack.joinToString("/")}$trailingSlash$suffix"
    }

    private fun rebuildOnBase(base: Url, resolved: Url): String =
        URLBuilder(resolved).apply {
            protocol = base.protocol
            host = base.host
            port = base.specifiedPort
            user = null
            password = null
        }.buildString()

    private fun parseUrl(raw: String): Url? =
        runCatching { Url(raw) }.getOrNull()?.takeIf { it.host.isNotBlank() }

    private fun parseHttpsUrl(raw: String): Url? =
        parseUrl(raw)?.takeIf { it.protocol == URLProtocol.HTTPS }

    private fun refreshKnownHosts(recent: List<String>) {
        val hosts = recent.mapNotNull { parseUrl(it)?.host }
        Ao3Hosts.registerExtraHosts(hosts)
    }

    private fun decodeRecent(raw: String?): List<String> =
        raw.orEmpty().split('\n').mapNotNull { normalizeOrigin(it) }.filter { it != OFFICIAL_ORIGIN }.distinct()
}
