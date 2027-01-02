package org.ao3reader.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.isIosPlatform
import org.ao3reader.platform.readBundledAssetText
import androidx.compose.ui.unit.dp
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.DialogText

private val licenseDocuments = listOf(
    "项目 GPL-3.0" to "licenses/GPL-3.0.txt",
    "第三方来源与声明" to "licenses/THIRD_PARTY_NOTICES.md",
    "Apache-2.0" to "licenses/Apache-2.0.txt",
    "jsoup" to "licenses/jsoup-LICENSE.txt",
    "PDFBox 许可证" to "licenses/PdfBox-Android-LICENSE.txt",
    "PDFBox NOTICE" to "licenses/PdfBox-Android-NOTICE.txt",
    "MPL-2.0" to "licenses/MPL-2.0.txt",
    "Public Suffix List" to "licenses/Public-Suffix-List-NOTICE.txt",
    "断词数据来源与许可" to "licenses/hyphenation-NOTICE.txt",
    "LPPL 1.2" to "licenses/hyphenation-LPPL-1-2.txt",
    "LPPL 1.3c" to "licenses/hyphenation-LPPL-1-3c.txt",
    "词典来源" to "dictionary/NOTICE.txt",
    "词典许可" to "dictionary/LICENSE.txt",
    "词典署名" to "dictionary/ATTRIBUTION.txt",
    "WordNet" to "dictionary/WordNet.txt",
    "Chinese Open Wordnet" to "dictionary/ChineseOpenWordnet.txt",
    "OpenCC" to "dictionary/OpenCC.txt",
    "思源宋体" to "fonts/OFL-SourceHanSerif.txt",
    "思源黑体" to "fonts/OFL-SourceHanSans.txt",
    "Charis SIL" to "fonts/OFL-CharisSIL.txt",
    "Yrsa" to "fonts/OFL-Yrsa.txt",
)

@Composable
internal fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val context = LocalPlatformContext.current
    var selected by remember { mutableStateOf<Pair<String, String>?>(null) }
    val document = selected
    val text = remember(document, context) {
        document?.let { (_, path) ->
            readBundledAssetText(context, path) ?: "无法读取许可文件。"
        }
    }
    AppDialog(
        title = document?.first ?: "开源许可与第三方声明",
        onDismiss = onDismiss,
        confirmLabel = if (document == null) "关闭" else "返回列表",
        onConfirm = { if (document == null) onDismiss() else selected = null },
        dismissLabel = null,
    ) {
        key(document) {
            Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                if (text == null) {
                    val visibleDocs = if (isIosPlatform) {
                        licenseDocuments.filterNot { it.second.contains("PdfBox-Android") }
                    } else {
                        licenseDocuments
                    }
                    visibleDocs.forEach { entry ->
                        DialogText(entry.first, Modifier.fillMaxWidth().clickable { selected = entry })
                    }
                } else {
                    DialogText(text)
                }
            }
        }
    }
}
