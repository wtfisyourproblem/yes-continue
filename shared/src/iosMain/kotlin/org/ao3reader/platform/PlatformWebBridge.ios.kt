@file:OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)

package org.ao3reader.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.platform.MirroredCookie
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.PlatformWebSession
import org.ao3reader.core.data.platform.withSync
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.timeIntervalSince1970
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

private const val JSON_BRIDGE_NAME = "Ao3ReaderJson"
private const val FETCH_TIMEOUT_MS = 15_000L
private const val IDLE_RELEASE_SEC = 3L
private const val NS_URL_ERROR_CANCELLED = -999L

internal fun syncWkCookiesToSession(origin: String, onDone: ((String?) -> Unit)? = null) {
    val store = WKWebsiteDataStore.defaultDataStore().httpCookieStore
    store.getAllCookies { rawList ->
        val cookies = rawList.orEmpty().filterIsInstance<NSHTTPCookie>()
        val mirrored = cookies.mapNotNull { cookie ->
            val domain = cookie.domain.trimStart('.').lowercase()
            if (domain.isEmpty()) return@mapNotNull null
            val expiresAtMs = cookie.expiresDate?.let { (it.timeIntervalSince1970 * 1000.0).toLong() }
            MirroredCookie(
                domain = domain,
                path = cookie.path.ifBlank { "/" },
                name = cookie.name,
                value = cookie.value,
                expiresAtMs = expiresAtMs,
            )
        }
        PlatformWebSession.replaceAllMirroredCookies(mirrored)
        val matched = PlatformWebSession.getCookie(origin)
        onDone?.invoke(matched)
    }
}

internal fun warmUpIosWebSession() {
    dispatch_async(dispatch_get_main_queue()) {
        var cookiesDone = false
        var uaDone = PlatformWebSession.hasRegisteredUserAgent()
        fun tryFinish() {
            if (cookiesDone && uaDone) {
                PlatformWebSession.markWarmUpComplete()
            }
        }
        syncWkCookiesToSession(SiteEndpoint.origin) {
            cookiesDone = true
            tryFinish()
        }
        if (!uaDone) {
            runCatching {
                val config = WKWebViewConfiguration().apply {
                    websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                }
                val probe = WKWebView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = config)
                probe.evaluateJavaScript("navigator.userAgent") { value, _ ->
                    val ua = value as? String
                    if (!ua.isNullOrBlank()) {
                        PlatformWebSession.registerUserAgent(ua)
                    }
                    probe.stopLoading()
                    uaDone = true
                    tryFinish()
                }
            }.onFailure {
                uaDone = true
                tryFinish()
            }
        }
    }
}

internal fun captureWkUserAgent(webView: WKWebView) {
    webView.evaluateJavaScript("navigator.userAgent") { value, _ ->
        val ua = value as? String
        if (!ua.isNullOrBlank()) {
            PlatformWebSession.registerUserAgent(ua)
        }
    }
}

private fun jsQuote(value: String): String = buildString {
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

private fun effectivePort(url: NSURL): Int {
    val explicit = url.port?.intValue
    if (explicit != null && explicit > 0) return explicit
    return if (url.scheme?.equals("https", ignoreCase = true) == true) 443 else 80
}

/**
 * 仅在主帧 HTTP(S) 导航的传输源（scheme/host/port）确实需要切换时返回改写后的 URL。
 * 过滤 about:blank / about:srcdoc / javascript: / blob: / data: 等非 HTTP(S) 协议，
 * 并避免因 URL 序列化差异（编码、末尾斜杠等）触发 WKWebView 死循环重载。
 */
private fun rewriteNavigationUrlIfNeeded(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) &&
        !trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }
    val current = NSURL.URLWithString(trimmed) ?: return null
    val rewritten = SiteEndpoint.toTransport(trimmed)
    if (rewritten == trimmed) return null
    val target = NSURL.URLWithString(rewritten) ?: return null
    val sameScheme = current.scheme?.lowercase() == target.scheme?.lowercase()
    val sameHost = current.host?.lowercase() == target.host?.lowercase()
    val samePort = effectivePort(current) == effectivePort(target)
    if (sameScheme && sameHost && samePort) return null
    return rewritten
}

actual class PlatformWebFetcher actual constructor(
    private val context: PlatformContext,
) {
    private val lock = PlatformLock()
    private var webView: WKWebView? = null
    private var activeDelegate: NSObject? = null
    private var activeHandler: NSObject? = null
    private var idleToken = 0

    actual fun fetchBlocking(url: String): String? {
        if (NSThread.isMainThread) return null
        return lock.withSync {
            idleToken++
            val deferred = CompletableDeferred<String?>()
            dispatch_async(dispatch_get_main_queue()) {
                runCatching { startHtmlFetch(url, deferred) }
                    .onFailure { if (!deferred.isCompleted) deferred.complete(null) }
            }
            try {
                runBlocking {
                    withTimeoutOrNull(FETCH_TIMEOUT_MS) { deferred.await() }
                }
            } finally {
                scheduleRelease(idleToken)
            }
        }
    }

    actual fun fetchJsonBlocking(url: String): String? {
        if (NSThread.isMainThread) return null
        val targetUrl = SiteEndpoint.toTransport(url)
        if (!targetUrl.startsWith(SiteEndpoint.origin + "/")) return null
        return lock.withSync {
            idleToken++
            val deferred = CompletableDeferred<String?>()
            dispatch_async(dispatch_get_main_queue()) {
                runCatching { startJsonFetch(targetUrl, deferred) }
                    .onFailure { if (!deferred.isCompleted) deferred.complete(null) }
            }
            try {
                runBlocking {
                    withTimeoutOrNull(FETCH_TIMEOUT_MS) { deferred.await() }
                }
            } finally {
                scheduleRelease(idleToken)
            }
        }
    }

    private fun scheduleRelease(token: Int) {
        val whenTime = dispatch_time(DISPATCH_TIME_NOW, IDLE_RELEASE_SEC * NSEC_PER_SEC.toLong())
        dispatch_after(whenTime, dispatch_get_main_queue()) {
            val shouldDestroy = lock.withSync { token == idleToken }
            if (shouldDestroy) {
                destroyOnMain()
            }
        }
    }

    private fun destroyOnMain() {
        webView?.stopLoading()
        webView?.navigationDelegate = null
        webView?.configuration?.userContentController?.removeScriptMessageHandlerForName(JSON_BRIDGE_NAME)
        webView?.removeFromSuperview()
        webView = null
        activeDelegate = null
        activeHandler = null
    }

    actual fun destroy() {
        lock.withSync { idleToken++ }
        dispatch_async(dispatch_get_main_queue()) {
            destroyOnMain()
        }
    }

    private fun ensureOffscreenWebView(): WKWebView {
        val hostView = keyAppWindow() ?: topViewController()?.view
        webView?.let { existing ->
            if (existing.superview == null) {
                hostView?.addSubview(existing)
            }
            return existing
        }
        val config = WKWebViewConfiguration().apply {
            websiteDataStore = WKWebsiteDataStore.defaultDataStore()
            userContentController = WKUserContentController()
        }
        val created = WKWebView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = config).apply {
            alpha = 0.01
            userInteractionEnabled = false
        }
        hostView?.addSubview(created)
        captureWkUserAgent(created)
        webView = created
        return created
    }

    private fun startHtmlFetch(rawUrl: String, deferred: CompletableDeferred<String?>) {
        val targetUrl = SiteEndpoint.toTransport(rawUrl)
        val nsUrl = NSURL.URLWithString(targetUrl) ?: run {
            deferred.complete(null)
            return
        }
        val view = ensureOffscreenWebView()
        view.stopLoading()
        val delegate = object : NSObject(), WKNavigationDelegateProtocol {
            override fun webView(
                webView: WKWebView,
                decidePolicyForNavigationAction: WKNavigationAction,
                decisionHandler: (WKNavigationActionPolicy) -> Unit,
            ) {
                val isMainFrame = decidePolicyForNavigationAction.targetFrame?.isMainFrame() ?: false
                val reqUrl = decidePolicyForNavigationAction.request.URL?.absoluteString
                if (isMainFrame && !reqUrl.isNullOrBlank()) {
                    val rewritten = rewriteNavigationUrlIfNeeded(reqUrl)
                    if (rewritten != null) {
                        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                        NSURL.URLWithString(rewritten)?.let { webView.loadRequest(NSURLRequest.requestWithURL(it)) }
                        return
                    }
                }
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
            }

            override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
                captureWkUserAgent(webView)
                val currentUrl = webView.URL?.absoluteString ?: targetUrl
                syncWkCookiesToSession(currentUrl) {
                    webView.evaluateJavaScript(
                        "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                    ) { result, _ ->
                        if (!deferred.isCompleted) {
                            val html = (result as? String)?.takeIf { it.isNotBlank() }
                            deferred.complete(html)
                        }
                    }
                }
            }

            @ObjCSignatureOverride
            override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
                if (!deferred.isCompleted) deferred.complete(null)
            }

            @ObjCSignatureOverride
            override fun webView(
                webView: WKWebView,
                didFailProvisionalNavigation: WKNavigation?,
                withError: NSError,
            ) {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        activeDelegate = delegate
        view.navigationDelegate = delegate
        view.loadRequest(NSURLRequest.requestWithURL(nsUrl))
    }

    private fun startJsonFetch(targetUrl: String, deferred: CompletableDeferred<String?>) {
        val origin = SiteEndpoint.origin
        val robotsUrl = NSURL.URLWithString("$origin/robots.txt") ?: run {
            deferred.complete(null)
            return
        }
        val view = ensureOffscreenWebView()
        view.stopLoading()
        val ucc = view.configuration.userContentController
        ucc.removeScriptMessageHandlerForName(JSON_BRIDGE_NAME)
        val handler = object : NSObject(), WKScriptMessageHandlerProtocol {
            override fun userContentController(
                userContentController: WKUserContentController,
                didReceiveScriptMessage: WKScriptMessage,
            ) {
                if (!deferred.isCompleted) {
                    val text = (didReceiveScriptMessage.body as? String)?.takeIf { it.isNotBlank() }
                    deferred.complete(text)
                }
            }
        }
        activeHandler = handler
        ucc.addScriptMessageHandler(handler, name = JSON_BRIDGE_NAME)

        var started = false
        val delegate = object : NSObject(), WKNavigationDelegateProtocol {
            override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
                if (started || deferred.isCompleted) return
                started = true
                val script = """
                    (function() {
                      fetch(${jsQuote(targetUrl)}, {
                        credentials: 'include',
                        headers: { 'Accept': 'application/json' }
                      }).then(function(r) { return r.text(); })
                        .then(function(t) { window.webkit.messageHandlers.$JSON_BRIDGE_NAME.postMessage(t); })
                        .catch(function() { window.webkit.messageHandlers.$JSON_BRIDGE_NAME.postMessage(''); });
                    })();
                """.trimIndent()
                webView.evaluateJavaScript(script, completionHandler = null)
            }

            @ObjCSignatureOverride
            override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
                if (!deferred.isCompleted) deferred.complete(null)
            }

            @ObjCSignatureOverride
            override fun webView(
                webView: WKWebView,
                didFailProvisionalNavigation: WKNavigation?,
                withError: NSError,
            ) {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        activeDelegate = delegate
        view.navigationDelegate = delegate
        view.loadRequest(NSURLRequest.requestWithURL(robotsUrl))
    }
}

actual fun flushPlatformWebCookies(origin: String, onDone: () -> Unit) {
    dispatch_async(dispatch_get_main_queue()) {
        syncWkCookiesToSession(origin) {
            onDone()
        }
    }
}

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
    val holder = remember { InteractiveWebHolder() }
    var isLoading by remember { mutableStateOf(false) }

    holder.onUrlChanged = onUrlChanged
    holder.onPageStarted = { startedUrl ->
        isLoading = true
        onPageStarted(startedUrl)
    }
    holder.onProgressChanged = onProgressChanged
    holder.onPageFinished = { current, html, cookies ->
        isLoading = false
        onProgressChanged(100)
        onPageFinished(current, html, cookies)
    }
    holder.onPageError = {
        isLoading = false
        onPageError()
    }

    LaunchedEffect(isLoading) {
        while (isLoading) {
            val p = holder.webView?.estimatedProgress ?: 0.0
            holder.onProgressChanged((p * 100.0).toInt().coerceIn(0, 100))
            delay(100L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isLoading = false
            holder.webView?.stopLoading()
            holder.webView?.navigationDelegate = null
            holder.webView = null
            holder.delegate = null
        }
    }

    // WKWebView 的三方 Cookie 由系统 ITP 统一管控，无单实例开关；保留 acceptThirdPartyCookies 参数以维持 expect/actual 签名一致。
    LaunchedEffect(url, userAgent) {
        val target = SiteEndpoint.toTransport(url)
        holder.pendingUrl = target
        holder.customUserAgent = userAgent?.takeIf { it.isNotBlank() }
        val view = holder.webView ?: return@LaunchedEffect
        view.customUserAgent = holder.customUserAgent
        val nsUrl = NSURL.URLWithString(target)
        if (nsUrl != null) {
            isLoading = true
            holder.onPageStarted(target)
            view.loadRequest(NSURLRequest.requestWithURL(nsUrl))
        } else {
            isLoading = false
            holder.onPageError()
        }
    }

    LaunchedEffect(reloadTrigger) {
        if (reloadTrigger == 0) return@LaunchedEffect
        val view = holder.webView ?: return@LaunchedEffect
        isLoading = true
        val current = view.URL?.absoluteString?.takeIf { it.isNotBlank() }
        if (current != null) {
            holder.onPageStarted(current)
            view.reload()
        } else {
            val nsUrl = NSURL.URLWithString(holder.pendingUrl)
            if (nsUrl != null) {
                holder.onPageStarted(holder.pendingUrl)
                view.loadRequest(NSURLRequest.requestWithURL(nsUrl))
            } else {
                isLoading = false
                holder.onPageError()
            }
        }
    }

    UIKitView(
        factory = {
            val ucc = WKUserContentController()
            if (textZoomPercent != 100) {
                val js = "(function(){try{document.documentElement.style.webkitTextSizeAdjust='$textZoomPercent%';}catch(e){}})();"
                val script = WKUserScript(
                    source = js,
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd,
                    forMainFrameOnly = true,
                )
                ucc.addUserScript(script)
            }
            val config = WKWebViewConfiguration().apply {
                websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                userContentController = ucc
            }
            val view = WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = config)
            if (!holder.customUserAgent.isNullOrBlank()) {
                view.customUserAgent = holder.customUserAgent
            }
            val delegate = object : NSObject(), WKNavigationDelegateProtocol {
                override fun webView(
                    webView: WKWebView,
                    decidePolicyForNavigationAction: WKNavigationAction,
                    decisionHandler: (WKNavigationActionPolicy) -> Unit,
                ) {
                    val isMainFrame = decidePolicyForNavigationAction.targetFrame?.isMainFrame() ?: false
                    val next = decidePolicyForNavigationAction.request.URL?.absoluteString.orEmpty()
                    if (isMainFrame && next.isNotBlank()) {
                        holder.onUrlChanged(next)
                        val rewritten = rewriteNavigationUrlIfNeeded(next)
                        if (rewritten != null) {
                            decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                            NSURL.URLWithString(rewritten)?.let {
                                webView.loadRequest(NSURLRequest.requestWithURL(it))
                            }
                            return
                        }
                    }
                    decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
                }

                @ObjCSignatureOverride
                override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) {
                    val current = webView.URL?.absoluteString ?: holder.pendingUrl
                    holder.onPageStarted(current)
                }

                @ObjCSignatureOverride
                override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
                    if (holder.customUserAgent.isNullOrBlank()) {
                        captureWkUserAgent(webView)
                    }
                    val current = webView.URL?.absoluteString ?: holder.pendingUrl
                    holder.onUrlChanged(current)
                    syncWkCookiesToSession(current) { cookies ->
                        webView.evaluateJavaScript(
                            "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                        ) { raw, _ ->
                            val html = raw as? String
                            holder.onPageFinished(current, html, cookies)
                        }
                    }
                }

                @ObjCSignatureOverride
                override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
                    if (withError.code == NS_URL_ERROR_CANCELLED) return
                    holder.onPageError()
                }

                @ObjCSignatureOverride
                override fun webView(
                    webView: WKWebView,
                    didFailProvisionalNavigation: WKNavigation?,
                    withError: NSError,
                ) {
                    if (withError.code == NS_URL_ERROR_CANCELLED) return
                    holder.onPageError()
                }
            }
            holder.delegate = delegate
            holder.webView = view
            view.navigationDelegate = delegate
            if (holder.pendingUrl.isNotBlank()) {
                val nsUrl = NSURL.URLWithString(holder.pendingUrl)
                if (nsUrl != null) {
                    isLoading = true
                    holder.onPageStarted(holder.pendingUrl)
                    view.loadRequest(NSURLRequest.requestWithURL(nsUrl))
                } else {
                    isLoading = false
                    holder.onPageError()
                }
            }
            view
        },
        modifier = modifier,
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
        ),
    )
}

private class InteractiveWebHolder {
    var webView: WKWebView? = null
    var delegate: WKNavigationDelegateProtocol? = null
    var pendingUrl: String = ""
    var customUserAgent: String? = null
    var onUrlChanged: (String) -> Unit = {}
    var onPageStarted: (String) -> Unit = {}
    var onProgressChanged: (Int) -> Unit = {}
    var onPageFinished: (String, String?, String?) -> Unit = { _, _, _ -> }
    var onPageError: () -> Unit = {}
}
