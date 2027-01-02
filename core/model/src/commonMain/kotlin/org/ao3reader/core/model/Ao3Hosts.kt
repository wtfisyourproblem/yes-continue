package org.ao3reader.core.model

import kotlin.concurrent.Volatile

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
        return isKnownAo3Host(parseUrlParts(url)?.host)
    }

    fun pathAndQueryOf(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val parsed = parseUrlParts(raw) ?: return raw.substringBefore('#')
        val path = parsed.rawPath ?: raw.substringBefore('#').substringBefore('?')
        val query = parsed.rawQuery?.let { "?$it" }.orEmpty()
        return path + query
    }

    fun comparableUrl(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return if (raw.startsWith("/") || isKnownAo3Url(raw)) pathAndQueryOf(raw) else raw
    }
}
