package org.ao3reader.ui.online

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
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
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.ui.common.disableAnimations
import org.ao3reader.ui.common.EinkWebFlipBar
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.redirectAo3WebNavigation

private class WebViewRef {
    var view: WebView? = null
}

private sealed interface ChallengePage {
    /** 正在加载；[progress] 是 0..100 的百分比，0 表示刚起步。 */
    data class Loading(val progress: Int = 0) : ChallengePage

    data object Loaded : ChallengePage

    data object Failed : ChallengePage
}

/** 用户在 WebView 中手动完成站点验证。 */
@Composable
fun ChallengeDialog(
    challenge: OnlineChallenge,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    VerificationWebDialog(
        url = remember(challenge.url) { SiteEndpoint.toTransport(challenge.url) },
        userAgent = challenge.userAgent,
        mirrorHome = false,
        onVerified = onVerified,
        onCancel = onCancel,
    )
}

@Composable
internal fun MirrorVerificationDialog(
    origin: String,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    VerificationWebDialog(
        url = origin,
        userAgent = "",
        mirrorHome = true,
        onVerified = onVerified,
        onCancel = onCancel,
    )
}

@Composable
private fun VerificationWebDialog(
    url: String,
    userAgent: String,
    mirrorHome: Boolean,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    LaunchedEffect(Unit) {
        SiteEndpoint.revisionFlow.drop(1).collect { onCancel() }
    }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        key(url) {
            ChallengePageContent(
                initialUrl = url,
                userAgent = userAgent,
                mirrorHome = mirrorHome,
                onVerified = onVerified,
                onCancel = onCancel,
            )
        }
    }
}

@Composable
private fun ChallengePageContent(
    initialUrl: String,
    userAgent: String,
    mirrorHome: Boolean,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    var page by remember { mutableStateOf<ChallengePage>(ChallengePage.Loading()) }
    val webViewRef = remember { WebViewRef() }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef.view?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.destroy()
            }
            webViewRef.view = null
        }
    }

    val reload: () -> Unit = {
        page = ChallengePage.Loading()
        webViewRef.view?.reload()
    }
    val failed = page is ChallengePage.Failed

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (mirrorHome) "镜像站点验证" else "需要人工验证",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                )
                TextButton(onClick = onCancel) { Text(if (mirrorHome) "返回" else "稍后再说") }
            }

            if (mirrorHome) {
                Text(
                    text = initialUrl,
                    modifier = Modifier.padding(start = Inset.Page, end = Inset.Page, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val site = if (mirrorHome) "镜像" else "AO3"
            val statusText = when (val current = page) {
                is ChallengePage.Loading ->
                    if (current.progress > 0) "正在加载 $site 页面… ${current.progress}%"
                    else "正在打开 $site 页面…"

                ChallengePage.Loaded -> null
                ChallengePage.Failed -> "打不开 $site · 检查网络后点「刷新」"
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
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        settings.userAgentString = userAgent.ifBlank {
                            WebSettings.getDefaultUserAgent(viewContext)
                        }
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
                                page = ChallengePage.Loading()
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                view.disableAnimations()
                                CookieManager.getInstance().flush()
                                if (page !is ChallengePage.Failed) page = ChallengePage.Loaded
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (request.isForMainFrame) page = ChallengePage.Failed
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                if (page is ChallengePage.Loading) {
                                    page = ChallengePage.Loading(newProgress)
                                }
                            }
                        }
                        webViewRef.view = this
                        loadUrl(initialUrl)
                    }
                },
            )
            }
            EinkWebFlipBar(webViewProvider = { webViewRef.view })

            Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp)) {
                Button(
                    onClick = {
                        if (failed) {
                            reload()
                            return@Button
                        }
                        CookieManager.getInstance().flush()
                        onVerified()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                ) {
                    Text(if (failed) "刷新" else if (mirrorHome) "完成" else "我已完成验证")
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
