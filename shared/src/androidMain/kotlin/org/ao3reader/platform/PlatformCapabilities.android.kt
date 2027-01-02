package org.ao3reader.platform

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.ao3reader.core.data.platform.PlatformContext
import java.io.File

actual class PickedBookFile(
    actual val displayName: String,
    private val bytes: ByteArray,
) {
    actual val sizeBytes: Long? get() = bytes.size.toLong()

    actual fun copyToTempFile(maxBytes: Long, checkActive: () -> Unit): String {
        checkActive()
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }
        require(bytes.size.toLong() <= maxBytes) { "文件超过 128 MB。" }
        val tmp = File.createTempFile("local-book-", ".tmp")
        try {
            tmp.writeBytes(bytes)
            return tmp.absolutePath
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    actual fun readBytesLimited(maxBytes: Long, checkActive: () -> Unit): ByteArray {
        checkActive()
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }
        require(bytes.size.toLong() <= maxBytes) { "文件超过 128 MB。" }
        return bytes
    }

    actual fun release() = Unit
}

actual fun deleteTempFile(path: String) {
    runCatching { File(path).delete() }
}

actual val isIosPlatform: Boolean = false

actual fun platformAppVersionName(context: PlatformContext): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName?.takeIf { it.isNotBlank() }
}.getOrNull() ?: "1.0"

actual fun openExternalUrl(
    context: PlatformContext,
    url: String,
    onError: (String) -> Unit,
) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        onError("没有可以打开该链接的应用")
    } catch (_: SecurityException) {
        onError("系统拒绝了打开该链接的请求")
    } catch (_: Throwable) {
        onError("无法打开该链接")
    }
}

actual fun copyTextToClipboard(context: PlatformContext, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("AO3Reader", text))
}

actual fun shareOrExportTextFile(
    context: PlatformContext,
    fileName: String,
    content: String,
    mimeType: String,
    onResult: (ExportOutcome) -> Unit,
) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, fileName)
        putExtra(Intent.EXTRA_TEXT, content)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val ok = runCatching {
        context.startActivity(Intent.createChooser(send, fileName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    onResult(if (ok) ExportOutcome.COMPLETED else ExportOutcome.FAILED)
}

actual fun pickBookFiles(
    context: PlatformContext,
    onPicked: (List<PickedBookFile>) -> Unit,
) {
    // Android uses ActivityResultContracts.OpenMultipleDocuments directly inside the Compose screen.
    onPicked(emptyList())
}

private val emptyExternalBookFiles = MutableStateFlow<List<PickedBookFile>>(emptyList())

actual val incomingExternalBookFiles: StateFlow<List<PickedBookFile>> = emptyExternalBookFiles

actual fun consumeIncomingExternalBookFiles(): List<PickedBookFile> = emptyList()

actual fun readBundledAssetText(context: PlatformContext, relativePath: String): String? = runCatching {
    context.assets.open(relativePath).bufferedReader(Charsets.UTF_8).use { it.readText() }
}.getOrNull()

actual fun readHyphenationData(context: PlatformContext, langCode: String): ByteArray? = runCatching {
    PlatformContext::class.java.classLoader
        ?.getResourceAsStream("hyphenation/$langCode.dat")
        ?.use { it.readBytes() }
}.getOrNull()

actual fun setIosEdgeSwipeBackEnabled(enabled: Boolean) {
    // No-op on Android.
}

actual val iosEdgeSwipeBackEnabled: StateFlow<Boolean> = MutableStateFlow(false)
