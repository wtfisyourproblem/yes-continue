package org.ao3reader.ui.common

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.drop
import org.ao3reader.core.data.online.SiteEndpoint

private sealed interface ConsentPage {
    /** 正在加载；[progress] 是 0..100 的百分比，0 表示刚起步。 */
    data class Loading(val progress: Int = 0) : ConsentPage

    data object Loaded : ConsentPage

    data object Failed : ConsentPage
}

@Composable
fun AdultConsentDialog(
    url: String,
    onConfirmed: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) {
        SiteEndpoint.revisionFlow.drop(1).collect { onDismiss() }
    }
    val transportUrl = remember(url) { SiteEndpoint.toTransport(url) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        key(transportUrl) {
            ConsentPageContent(url = transportUrl, onConfirmed = onConfirmed, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun ConsentPageContent(
    url: String,
    onConfirmed: () -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf<ConsentPage>(ConsentPage.Loading()) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webView?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.destroy()
            }
            webView = null
        }
    }

    val reload: () -> Unit = {
        page = ConsentPage.Loading()
        webView?.reload()
    }
    val failed = page is ConsentPage.Failed

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "成人内容",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                )
                TextButton(onClick = onDismiss) { Text("稍后再说") }
            }

            val statusText = when (val current = page) {
                is ConsentPage.Loading ->
                    if (current.progress > 0) "正在加载 AO3 页面… ${current.progress}%"
                    else "正在打开 AO3 页面…"

                ConsentPage.Loaded -> null
                ConsentPage.Failed -> "打不开 AO3 · 检查网络后点「刷新」"
            }
            if (statusText != null) {
                Text(
                    text = statusText,
                    Modifier.padding(start = Inset.Page, end = Inset.Page, top = 2.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.textZoom = 130
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                redirectAo3WebNavigation(view, request.url?.toString())

                            @Deprecated("Deprecated in Java")
                            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                                redirectAo3WebNavigation(view, url)

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                page = ConsentPage.Loading()
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                CookieManager.getInstance().flush()
                                if (page !is ConsentPage.Failed) page = ConsentPage.Loaded
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (request.isForMainFrame) page = ConsentPage.Failed
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                if (page is ConsentPage.Loading) {
                                    page = ConsentPage.Loading(newProgress)
                                }
                            }
                        }
                        webView = this
                        loadUrl(url)
                    }
                },
            )
            }
            EinkWebFlipBar(webViewProvider = { webView })

            Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp)) {
                Button(
                    onClick = {
                        if (failed) {
                            reload()
                            return@Button
                        }
                        // 重试请求前先持久化网页 Cookie。
                        CookieManager.getInstance().flush()
                        onConfirmed()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                ) {
                    Text(if (failed) "刷新" else "完成确认")
                }

                if (!failed) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = reload) { Text("刷新") }
                    }
                }
            }
        }
    }
}
