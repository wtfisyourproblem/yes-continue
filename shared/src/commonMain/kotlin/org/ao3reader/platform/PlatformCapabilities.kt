package org.ao3reader.platform

import kotlinx.coroutines.flow.StateFlow
import org.ao3reader.core.data.platform.PlatformContext

expect class PickedBookFile {
    val displayName: String
    val sizeBytes: Long?
    fun copyToTempFile(maxBytes: Long, checkActive: () -> Unit = {}): String
    fun readBytesLimited(maxBytes: Long, checkActive: () -> Unit = {}): ByteArray
    fun release()
}

expect fun deleteTempFile(path: String)

expect val isIosPlatform: Boolean

expect fun platformAppVersionName(context: PlatformContext): String

expect fun openExternalUrl(
    context: PlatformContext,
    url: String,
    onError: (String) -> Unit = {},
)

expect fun copyTextToClipboard(context: PlatformContext, text: String)

/** Three-state export result: completion, user cancellation and failure must be distinguishable. */
enum class ExportOutcome { COMPLETED, CANCELLED, FAILED }

/**
 * Maps an [ExportOutcome] to the reader notes controller's `Boolean?` completion convention:
 * `true` = completed, `null` = user cancelled (do not show failure UI), `false` = failed.
 */
fun ExportOutcome.toCompletionFlag(): Boolean? = when (this) {
    ExportOutcome.COMPLETED -> true
    ExportOutcome.CANCELLED -> null
    ExportOutcome.FAILED -> false
}

expect fun shareOrExportTextFile(
    context: PlatformContext,
    fileName: String,
    content: String,
    mimeType: String = "text/markdown",
    onResult: (ExportOutcome) -> Unit = {},
)

expect fun pickBookFiles(
    context: PlatformContext,
    onPicked: (List<PickedBookFile>) -> Unit,
)

expect val incomingExternalBookFiles: StateFlow<List<PickedBookFile>>

expect fun consumeIncomingExternalBookFiles(): List<PickedBookFile>

expect fun readBundledAssetText(context: PlatformContext, relativePath: String): String?

expect fun readHyphenationData(context: PlatformContext, langCode: String): ByteArray?

expect fun setIosEdgeSwipeBackEnabled(enabled: Boolean)

expect val iosEdgeSwipeBackEnabled: StateFlow<Boolean>
