package org.ao3reader.ui.common

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val creditsFiles = listOf("NOTICE", "LICENSE", "ATTRIBUTION", "WordNet", "ChineseOpenWordnet", "OpenCC")

@Composable
internal fun DictionaryCreditsDialog(headwords: List<String> = emptyList(), onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val credits by produceState(initialValue = "", assets) {
        value = withContext(Dispatchers.IO) {
            creditsFiles.joinToString("\n\n") { name ->
                try {
                    assets.open("dictionary/$name.txt").bufferedReader().use { it.readText().trim() }
                } catch (_: IOException) {
                    "无法读取 $name.txt"
                }
            }
        }
    }
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * .6f }
    AppDialog(title = "词典来源与许可", confirmLabel = "关闭", dismissLabel = null, onDismiss = onDismiss) {
        val scroll = rememberScrollState()
        val flip = rememberScrollFlipController(scroll, signature = credits)
        val body: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                if (headwords.isNotEmpty()) {
                    DialogText("英文维基词典贡献者与词条历史可通过以下词头查阅。\n" +
                        headwords.joinToString("\n") { "https://en.wiktionary.org/wiki/" + Uri.encode(it.replace(' ', '_')) } +
                        "\n")
                }
                DialogText(credits)
            }
        }
        if (LocalEinkUi.current.enabled) {
            EinkFlipFrame(flip, Modifier.fillMaxWidth().heightIn(max = maxHeight), wrapContent = true) { body() }
        } else {
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)) { body() }
        }
    }
}
