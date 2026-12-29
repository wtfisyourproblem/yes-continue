package org.ao3reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.ui.common.redirectAo3WebNavigation
import org.json.JSONTokener
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** WebView 复用当前会话。再次遇到验证时交由用户处理。 */
class Ao3WebFetcher(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var webView: WebView? = null
    private var idleToken = 0

    fun fetchBlocking(url: String): String? {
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

    /** 在同源页面中用 fetch 读取 JSON 原文，避免 WebView 将响应包装为 HTML。 */
    fun fetchJsonBlocking(url: String): String? {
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

    fun destroy() {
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
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                redirectAo3WebNavigation(view, request.url?.toString())

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                redirectAo3WebNavigation(view, url)

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                view.evaluateJavascript(
                    "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                ) { value ->
                    if (result.isDone) return@evaluateJavascript
                    val html = runCatching { JSONTokener(value).nextValue() as? String }.getOrNull()
                    if (html.isNullOrBlank()) result.complete(null) else result.complete(html)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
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
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                redirectAo3WebNavigation(view, request.url?.toString())

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                redirectAo3WebNavigation(view, url)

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

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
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
        private const val BRIDGE_NAME = "Ao3ReaderJson"

        private const val TIMEOUT_SECONDS = 15L
    }
}
