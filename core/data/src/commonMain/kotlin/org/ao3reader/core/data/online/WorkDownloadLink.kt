package org.ao3reader.core.data.online

import com.fleeksoft.ksoup.Ksoup

internal data class WorkDownloadLinks(
    val epub: String? = null,
    val html: String? = null,
) {
    val isEmpty: Boolean get() = epub == null && html == null
}

internal object WorkDownloadLink {

    fun parse(html: String, pageUrl: String): WorkDownloadLinks {
        if (html.isBlank()) return WorkDownloadLinks()
        var epub: String? = null
        var htmlUrl: String? = null
        for (anchor in Ksoup.parse(html).select("a[href]")) {
            val href = anchor.attr("href").trim()
            if (href.isEmpty() || !href.contains("/downloads/")) continue
            val path = href.substringBefore('?')
            when {
                epub == null && path.endsWith(".epub", ignoreCase = true) ->
                    epub = SiteEndpoint.resolveAgainst(pageUrl, href)

                htmlUrl == null && path.endsWith(".html", ignoreCase = true) ->
                    htmlUrl = SiteEndpoint.resolveAgainst(pageUrl, href)
            }
            if (epub != null && htmlUrl != null) break
        }
        return WorkDownloadLinks(epub, htmlUrl)
    }
}
