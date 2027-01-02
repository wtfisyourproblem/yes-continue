package org.ao3reader.platform

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.platform.PlatformContext
import org.json.JSONTokener
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

actual class PlatformWebFetcher actual constructor(context: PlatformContext) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var webView: WebView? = null
    private var idleToken = 0

    actual fun fetchBlocking(url: String): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        synchronized(lock) {
            idleToken++
            val result = CompletableFuture<String?>()
            main.post {
                runCatching { load(url, result) }
                    .onFailure { if (!result.isDone) result.complete(null) }
            }
            return try {
                result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: Exception) {
                null
            } finally {
                scheduleRelease()
            }
        }
    }

    actual fun fetchJsonBlocking(url: String): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val targetUrl = SiteEndpoint.toTransport(url)
        if (!targetUrl.startsWith(SiteEndpoint.origin + "/")) return null
        synchronized(lock) {
            idleToken++
            val result = CompletableFuture<String?>()
            main.post {
                runCatching { loadJson(url, result) }
                    .onFailure { if (!result.isDone) result.complete(null) }
            }
            return try {
                result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: Exception) {
                null
            } finally {
                scheduleRelease()
            }
        }
    }

    private fun scheduleRelease() {
        val token = idleToken
        main.postDelayed({
            if (token == idleToken) {
                runCatching { webView?.destroy() }
                webView = null
            }
        }, 3_000L)
    }

    actual fun destroy() {
        main.post {
            runCatching { webView?.destroy() }
            webView = null
        }
    }

    private fun load(url: String, result: CompletableFuture<String?>) {
        val targetUrl = SiteEndpoint.toTransport(url)
        val view = webView ?: createWebView().also { webView = it }
        view.stopLoading()
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                redirectSiteUrl(view, request.url?.toString())

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                view.evaluateJavascript(
                    "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                ) { value ->
                    if (result.isDone) return@evaluateJavascript
                    val html = runCatching { JSONTokener(value).nextValue() as? String }.getOrNull()
                    if (html.isNullOrBlank()) result.complete(null) else result.complete(html)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && !result.isDone) result.complete(null)
            }
        }
        view.loadUrl(targetUrl)
    }

    private fun loadJson(url: String, result: CompletableFuture<String?>) {
        val targetUrl = SiteEndpoint.toTransport(url)
        val origin = SiteEndpoint.origin
        val view = webView ?: createWebView().also { webView = it }
        view.stopLoading()
        view.removeJavascriptInterface(BRIDGE_NAME)
        view.addJavascriptInterface(JsonBridge(result), BRIDGE_NAME)
        var started = false
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                redirectSiteUrl(view, request.url?.toString())

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                if (started || result.isDone) return
                started = true
                val script = """
                    (function() {
                      fetch(${jsString(targetUrl)}, {
                        credentials: 'include',
                        headers: { 'Accept': 'application/json' }
                      }).then(function(r) { return r.text(); })
                        .then(function(t) { window.$BRIDGE_NAME.onResult(t); })
                        .catch(function() { window.$BRIDGE_NAME.onResult(''); });
                    })();
                """.trimIndent()
                view.evaluateJavascript(script, null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && !result.isDone) result.complete(null)
            }
        }
        view.loadUrl("$origin/robots.txt")
    }

    class JsonBridge(private val result: CompletableFuture<String?>) {
        @JavascriptInterface
        fun onResult(value: String?) {
            if (!result.isDone) result.complete(value?.takeIf(String::isNotBlank))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        CookieManager.getInstance().setAcceptCookie(true)
        return WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.userAgentString = WebSettings.getDefaultUserAgent(appContext)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        }
    }

    private companion object {
        const val BRIDGE_NAME = "Ao3ReaderJson"
        const val TIMEOUT_SECONDS = 15L
    }
}

private fun redirectSiteUrl(view: WebView, rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val rewritten = SiteEndpoint.toTransport(rawUrl)
    if (rewritten == rawUrl) return false
    view.loadUrl(rewritten)
    return true
}

private fun jsString(value: String): String = buildString {
    append('"')
    value.forEach { char ->
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(char)
        }
    }
    append('"')
}

actual fun flushPlatformWebCookies(origin: String, onDone: () -> Unit) {
    runCatching { CookieManager.getInstance().flush() }
    onDone()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun PlatformWebView(
    url: String,
    modifier: Modifier,
    reloadTrigger: Int,
    userAgent: String?,
    textZoomPercent: Int,
    acceptThirdPartyCookies: Boolean,
    onUrlChanged: (String) -> Unit,
    onPageStarted: (String) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onPageFinished: (currentUrl: String, html: String?, cookies: String?) -> Unit,
    onPageError: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(false) }
    val webView = remember(context) {
        CookieManager.getInstance().setAcceptCookie(true)
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.textZoom = textZoomPercent
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.userAgentString = userAgent?.takeIf { it.isNotBlank() }
                ?: WebSettings.getDefaultUserAgent(context)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, acceptThirdPartyCookies)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.webViewClient = WebViewClient()
                webView.destroy()
            }
        }
    }

    LaunchedEffect(webView, url, reloadTrigger, userAgent, textZoomPercent, acceptThirdPartyCookies) {
        val target = SiteEndpoint.toTransport(url)
        webView.settings.textZoom = textZoomPercent
        webView.settings.userAgentString = userAgent?.takeIf { it.isNotBlank() }
            ?: WebSettings.getDefaultUserAgent(context)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, acceptThirdPartyCookies)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val next = request.url?.toString().orEmpty()
                if (next.isNotBlank()) onUrlChanged(next)
                return redirectSiteUrl(view, next)
            }

            override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                loading = true
                onPageStarted(pageUrl ?: target)
            }

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                loading = false
                runCatching { CookieManager.getInstance().flush() }
                val current = pageUrl ?: target
                onUrlChanged(current)
                val cookies = runCatching { CookieManager.getInstance().getCookie(current) }.getOrNull()
                view.evaluateJavascript(
                    "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                ) { raw ->
                    val html = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                    onPageFinished(current, html, cookies)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    loading = false
                    onPageError()
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (loading) onProgressChanged(newProgress)
            }
        }
        webView.loadUrl(target)
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
    )
}
