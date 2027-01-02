package org.ao3reader.ui.online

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fleeksoft.ksoup.Ksoup
import kotlinx.coroutines.flow.drop
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.platform.PlatformWebView
import org.ao3reader.platform.flushPlatformWebCookies
import org.ao3reader.ui.common.Inset

@Composable
fun LoginDialog(
    onDismiss: () -> Unit,
    onLoggedIn: (String, String) -> Unit,
    onMessage: (String) -> Unit,
) {
    var detected by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var progress by remember { mutableIntStateOf(0) }
    var reloadTrigger by remember { mutableIntStateOf(0) }

    // 切源后会话与 Cookie 已被清空，开着的旧站登录页必须关闭，防止把旧站会话写进新站。
    LaunchedEffect(Unit) {
        SiteEndpoint.revisionFlow.drop(1).collect { onDismiss() }
    }

    val reload: () -> Unit = {
        detected = ""
        session = null
        loading = true
        progress = 0
        reloadTrigger++
    }

    val loginUrl = remember { SiteEndpoint.url("/users/login") }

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
                    PlatformWebView(
                        url = loginUrl,
                        modifier = Modifier.fillMaxSize(),
                        reloadTrigger = reloadTrigger,
                        acceptThirdPartyCookies = false,
                        onPageStarted = {
                            loading = true
                            progress = 0
                            detected = ""
                            session = null
                        },
                        onProgressChanged = { newProgress ->
                            if (loading) progress = newProgress
                        },
                        onPageFinished = { _, html, cookies ->
                            loading = false
                            val value = extractSessionToken(cookies)
                            val name = extractLoggedInUsernameFromDom(html)
                            if (!value.isNullOrBlank() && !name.isNullOrBlank() && name != "login") {
                                detected = name
                                session = value
                            } else {
                                detected = ""
                                session = null
                            }
                        },
                        onPageError = {
                            loading = false
                        },
                    )
                }

                Column(Modifier.fillMaxWidth().padding(horizontal = Inset.Page, vertical = 6.dp)) {
                    Button(
                        onClick = {
                            val cookie = session
                            if (detected.isBlank() || cookie.isNullOrBlank()) {
                                onMessage("还没有检测到会话，请先在网页里完成登录。")
                            } else {
                                flushPlatformWebCookies(SiteEndpoint.origin) {
                                    onLoggedIn(detected, cookie)
                                }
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

private val SESSION_TOKEN_REGEX = Regex("""(?:^|;\s*)_otwarchive_session=([^;]+)""")

private fun extractSessionToken(cookies: String?): String? =
    cookies?.let { SESSION_TOKEN_REGEX.find(it)?.groupValues?.getOrNull(1)?.trim() }
        ?.takeIf { it.isNotBlank() }

private fun extractLoggedInUsernameFromDom(html: String?): String? {
    if (html.isNullOrBlank()) return null
    val doc = runCatching { Ksoup.parse(html) }.getOrNull() ?: return null

    // 严格限定在 #greeting / #header 子树内，避免整页正则跨出 header 误匹配正文作者链接。
    val href = doc.selectFirst("#greeting a[href^=\"/users/\"], #header a[href^=\"/users/\"]")
        ?.attr("href")
        .orEmpty()
    val fromHeader = href
        .substringAfter("/users/", "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .trim()
    if (fromHeader.isNotBlank() && fromHeader != "login" && fromHeader != "logout") {
        return fromHeader
    }

    val fromAttr = doc.selectFirst("[data-current-user]")
        ?.attr("data-current-user")
        ?.trim()
        .orEmpty()
    return fromAttr.takeIf { it.isNotBlank() && it != "login" && it != "logout" }
}
