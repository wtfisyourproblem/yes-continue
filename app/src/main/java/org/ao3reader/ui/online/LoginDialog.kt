package org.ao3reader.ui.online

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import org.ao3reader.ui.common.disableAnimations
import org.ao3reader.ui.common.EinkWebFlipBar
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.redirectAo3WebNavigation

@Composable
fun LoginDialog(
    onDismiss: () -> Unit,
    onLoggedIn: (String, String) -> Unit,
    onMessage: (String) -> Unit,
) {
    var detected by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    // 切源后会话与 Cookie 已被清空，开着的旧站登录页必须关闭，防止把旧站会话写进新站。
    LaunchedEffect(Unit) {
        SiteEndpoint.revisionFlow.drop(1).collect { onDismiss() }
    }

    val reload: () -> Unit = {
        detected = ""
        session = null
        loading = true
        progress = 0
        webView?.reload()
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "登录 AO3",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    TextButton(onClick = onDismiss) { Text("稍后再说") }
                }

                val statusText = when {
                    loading -> if (progress > 0) "正在加载 AO3 页面… $progress%" else "正在打开 AO3 页面…"
                    session == null -> "未登录"
                    else -> "已登录：$detected"
                }
                Text(
                    text = statusText,
                    Modifier.padding(start = Inset.Page, end = Inset.Page, top = 2.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (session != null) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )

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
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    redirectAo3WebNavigation(view, request.url?.toString())

                                @Deprecated("Deprecated in Java")
                                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                                    redirectAo3WebNavigation(view, url)

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    loading = true
                                    progress = 0
                                    detected = ""
                                    session = null
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    view.disableAnimations()
                                    loading = false
                                    val cookie = CookieManager.getInstance()
                                        .getCookie(SiteEndpoint.origin).orEmpty()
                                    val value = Regex("_otwarchive_session=([^;]+)").find(cookie)?.groupValues?.get(1)
                                    if (value == null) return
                                    view.evaluateJavascript(
                                        "(function(){var a=document.querySelector('#greeting a[href^=\\\"/users/\\\"], #header a[href^=\\\"/users/\\\"]');return a?a.getAttribute('href'):'';})()",
                                    ) { href ->
                                        val clean = href.trim().trim('"')
                                        val name = clean.substringAfter("/users/").substringBefore('/').substringBefore('?')
                                        if (name.isNotBlank() && name != "login") {
                                            detected = name
                                            session = value
                                        } else {
                                            detected = ""
                                            session = null
                                        }
                                    }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    if (loading) progress = newProgress
                                }
                            }
                            loadUrl(SiteEndpoint.url("/users/login"))
                        }
                    },
                    update = { webView = it },
                )
                }
                EinkWebFlipBar(webViewProvider = { webView })

                Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp)) {
                    Button(
                        onClick = {
                            val cookie = session
                            if (detected.isBlank() || cookie.isNullOrBlank()) {
                                onMessage("还没有检测到会话，请先在网页里完成登录。")
                            } else {
                                onLoggedIn(detected, cookie)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                    ) { Text("完成读取会话") }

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
