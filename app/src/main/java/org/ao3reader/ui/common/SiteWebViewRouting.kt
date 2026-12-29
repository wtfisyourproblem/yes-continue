package org.ao3reader.ui.common

import android.webkit.WebView
import org.ao3reader.core.data.online.SiteEndpoint

fun redirectAo3WebNavigation(view: WebView, rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    if (!rawUrl.startsWith("https://", ignoreCase = true) && !rawUrl.startsWith("http://", ignoreCase = true)) {
        return false
    }
    val target = SiteEndpoint.toTransport(rawUrl)
    if (target == rawUrl) return false
    view.loadUrl(target)
    return true
}
