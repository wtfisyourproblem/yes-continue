package org.ao3reader.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.ao3reader.core.data.platform.PlatformContext

/**
 * Offscreen WebView fetcher sharing the app's WebView cookie store for AO3 HTML and same-origin JSON fetches.
 */
expect class PlatformWebFetcher(context: PlatformContext) {
    fun fetchBlocking(url: String): String?
    fun fetchJsonBlocking(url: String): String?
    fun destroy()
}

/**
 * Interactive WebView composable used for AO3 login, Cloudflare challenge verification, and adult consent.
 */
@Composable
expect fun PlatformWebView(
    url: String,
    modifier: Modifier = Modifier,
    reloadTrigger: Int = 0,
    userAgent: String? = null,
    textZoomPercent: Int = 100,
    acceptThirdPartyCookies: Boolean = true,
    onUrlChanged: (String) -> Unit = {},
    onPageStarted: (String) -> Unit = {},
    onProgressChanged: (Int) -> Unit = {},
    onPageFinished: (currentUrl: String, html: String?, cookies: String?) -> Unit = { _, _, _ -> },
    onPageError: () -> Unit = {},
)

expect fun flushPlatformWebCookies(origin: String, onDone: () -> Unit)
