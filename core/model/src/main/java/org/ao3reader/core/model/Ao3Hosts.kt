package org.ao3reader.core.model

import java.net.URI

object Ao3Hosts {
    const val OFFICIAL_HOST = "archiveofourown.org"
    const val OFFICIAL_ORIGIN = "https://$OFFICIAL_HOST"

    @Volatile
    private var extraHosts: Set<String> = emptySet()

    fun registerExtraHosts(hosts: Collection<String>) {
        extraHosts = hosts.mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
    }

    fun isOfficialHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == OFFICIAL_HOST || h == "www.$OFFICIAL_HOST"
    }

    fun isKnownAo3Host(host: String?): Boolean {
        if (isOfficialHost(host)) return true
        val h = host?.lowercase() ?: return false
        return h in extraHosts
    }

    fun isKnownAo3Url(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return isKnownAo3Host(runCatching { URI(url).host }.getOrNull())
    }

    fun pathAndQueryOf(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return runCatching {
            val uri = URI(raw)
            val path = uri.rawPath ?: raw.substringBefore('#').substringBefore('?')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            path + query
        }.getOrElse { raw.substringBefore('#') }
    }

    fun comparableUrl(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return if (raw.startsWith("/") || isKnownAo3Url(raw)) pathAndQueryOf(raw) else raw
    }
}
