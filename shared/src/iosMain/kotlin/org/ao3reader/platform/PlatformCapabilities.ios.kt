@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.ao3reader.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileManager
import platform.Foundation.NSInputStream
import platform.Foundation.NSNumber
import platform.Foundation.NSOutputStream
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLFileSizeKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIPasteboard
import platform.UIKit.UIPresentationController
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController
import platform.UIKit.presentationController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeHTML
import platform.UniformTypeIdentifiers.UTTypePDF
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy
import kotlin.concurrent.Volatile

private const val STREAM_CHUNK_BYTES = 64 * 1024
private val externalImportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val incomingLock = PlatformLock()
private val _incomingExternalBookFiles = MutableStateFlow<List<PickedBookFile>>(emptyList())

actual val incomingExternalBookFiles: StateFlow<List<PickedBookFile>> =
    _incomingExternalBookFiles.asStateFlow()

actual fun consumeIncomingExternalBookFiles(): List<PickedBookFile> =
    incomingLock.withSync {
        val current = _incomingExternalBookFiles.value
        if (current.isNotEmpty()) _incomingExternalBookFiles.value = emptyList()
        current
    }

private fun queryFileSizeBytes(url: NSURL): Long? = memScoped {
    val valuePtr = alloc<ObjCObjectVar<Any?>>()
    val ok = url.getResourceValue(valuePtr.ptr, forKey = NSURLFileSizeKey, error = null)
    if (ok) (valuePtr.value as? NSNumber)?.longLongValue else null
}

private fun <T> withCoordinatedFileRead(
    url: NSURL,
    ownsTempCopy: Boolean,
    block: (NSURL) -> T,
): T {
    if (ownsTempCopy) return block(url)
    val accessed = url.startAccessingSecurityScopedResource()
    try {
        var result: Result<T>? = null
        memScoped {
            val coordError = alloc<ObjCObjectVar<NSError?>>()
            val coordinator = NSFileCoordinator(filePresenter = null)
            coordinator.coordinateReadingItemAtURL(
                url = url,
                options = 0u,
                error = coordError.ptr,
                byAccessor = { resolvedUrl ->
                    result = runCatching { block(resolvedUrl ?: url) }
                },
            )
            result?.let { return it.getOrThrow() }
            val errMsg = coordError.value?.localizedDescription
            error(if (!errMsg.isNullOrBlank()) "无法访问所选文件：$errMsg" else "无法访问所选文件。")
        }
    } finally {
        if (accessed) url.stopAccessingSecurityScopedResource()
    }
}

private fun copyStreamToFile(sourceUrl: NSURL, destUrl: NSURL, maxBytes: Long? = null, checkActive: () -> Unit = {}): Long {
    val input = NSInputStream(uRL = sourceUrl)
    val output = NSOutputStream(uRL = destUrl, append = false) ?: error("无法创建临时文件。")
    input.open()
    output.open()
    try {
        val buffer = ByteArray(STREAM_CHUNK_BYTES)
        var total = 0L
        buffer.usePinned { pinned ->
            val rawPtr = pinned.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>()
            while (true) {
                checkActive()
                val read = input.read(rawPtr, maxLength = buffer.size.toULong()).toInt()
                if (read < 0) error("读取文件失败。")
                if (read == 0) break
                total += read
                if (maxBytes != null) require(total <= maxBytes) { "文件超过 128 MB。" }
                var writtenTotal = 0
                while (writtenTotal < read) {
                    val written = output.write(
                        pinned.addressOf(writtenTotal).reinterpret(),
                        maxLength = (read - writtenTotal).toULong(),
                    ).toInt()
                    if (written <= 0) error("写入临时文件失败。")
                    writtenTotal += written
                }
            }
        }
        return total
    } finally {
        input.close()
        output.close()
    }
}

internal fun enqueueIncomingIosFileUrl(url: NSURL) {
    if (!url.fileURL) return
    val displayName = url.lastPathComponent?.takeIf { it.isNotBlank() } ?: "import.epub"
    val safeName = displayName.replace('/', '_').replace('\\', '_').ifBlank { "import.epub" }
    val originalPath = url.path
    externalImportScope.launch {
        val tempPath = "${NSTemporaryDirectory()}external-import-${randomUuidString()}-$safeName"
        val tempUrl = NSURL.fileURLWithPath(tempPath)
        val picked = runCatching {
            val copiedBytes = withCoordinatedFileRead(url, ownsTempCopy = false) { resolved ->
                copyStreamToFile(resolved, tempUrl, maxBytes = 128L * 1024L * 1024L)
            }
            if (originalPath != null && originalPath.contains("/Documents/Inbox/")) {
                runCatching { NSFileManager.defaultManager.removeItemAtPath(originalPath, error = null) }
            }
            val sizeBytes = copiedBytes.takeIf { it > 0L } ?: queryFileSizeBytes(tempUrl)
            PickedBookFile(url = tempUrl, displayName = displayName, sizeBytes = sizeBytes, ownsTempCopy = true)
        }.onFailure {
            runCatching { NSFileManager.defaultManager.removeItemAtURL(tempUrl, error = null) }
        }.getOrNull() ?: return@launch
        incomingLock.withSync {
            _incomingExternalBookFiles.value = _incomingExternalBookFiles.value + picked
        }
    }
}

actual class PickedBookFile internal constructor(
    private val url: NSURL,
    actual val displayName: String,
    actual val sizeBytes: Long?,
    private val ownsTempCopy: Boolean = false,
) {
    @Volatile
    private var released = false

    actual fun copyToTempFile(maxBytes: Long, checkActive: () -> Unit): String {
        check(!released) { "文件句柄已释放。" }
        sizeBytes?.let { require(it <= maxBytes) { "文件超过 128 MB。" } }
        val tempPath = "${NSTemporaryDirectory()}local-book-${randomUuidString()}.tmp"
        val tempUrl = NSURL.fileURLWithPath(tempPath)
        var succeeded = false
        try {
            val total = withCoordinatedFileRead(url, ownsTempCopy = ownsTempCopy) { resolved ->
                copyStreamToFile(resolved, tempUrl, maxBytes = maxBytes, checkActive = checkActive)
            }
            require(total > 0L) { "文件为空，无法导入。" }
            succeeded = true
            return tempPath
        } finally {
            if (!succeeded) deleteTempFile(tempPath)
        }
    }

    actual fun readBytesLimited(maxBytes: Long, checkActive: () -> Unit): ByteArray {
        check(!released) { "文件句柄已释放。" }
        sizeBytes?.let { require(it <= maxBytes) { "文件超过 128 MB。" } }
        return withCoordinatedFileRead(url, ownsTempCopy = ownsTempCopy) { resolved ->
            val input = NSInputStream(uRL = resolved)
            input.open()
            try {
                val chunks = mutableListOf<ByteArray>()
                val buffer = ByteArray(STREAM_CHUNK_BYTES)
                var total = 0L
                buffer.usePinned { pinned ->
                    val rawPtr = pinned.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>()
                    while (true) {
                        checkActive()
                        val read = input.read(rawPtr, maxLength = buffer.size.toULong()).toInt()
                        if (read < 0) error("读取文件失败。")
                        if (read == 0) break
                        total += read
                        require(total <= maxBytes) { "文件超过 128 MB。" }
                        chunks += buffer.copyOf(read)
                    }
                }
                require(total > 0L) { "文件为空，无法导入。" }
                val out = ByteArray(total.toInt())
                var offset = 0
                for (c in chunks) {
                    c.copyInto(out, offset)
                    offset += c.size
                }
                out
            } finally {
                input.close()
            }
        }
    }

    actual fun release() {
        val shouldDelete = if (!released) {
            released = true
            ownsTempCopy
        } else {
            false
        }
        if (shouldDelete) {
            runCatching { NSFileManager.defaultManager.removeItemAtURL(url, error = null) }
        }
    }
}

actual fun deleteTempFile(path: String) {
    runCatching {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
}

actual val isIosPlatform: Boolean = true

actual fun platformAppVersionName(context: PlatformContext): String {
    val v = NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String
    return v?.takeIf { it.isNotBlank() } ?: "1.0"
}

@Volatile
private var activePickerDelegate: DocumentPickerDelegate? = null

private val _iosEdgeSwipeBackEnabled = MutableStateFlow(true)

actual val iosEdgeSwipeBackEnabled: StateFlow<Boolean> = _iosEdgeSwipeBackEnabled.asStateFlow()

actual fun openExternalUrl(
    context: PlatformContext,
    url: String,
    onError: (String) -> Unit,
) {
    val nsUrl = NSURL.URLWithString(url)
    if (nsUrl == null) {
        onError("链接地址无效")
        return
    }
    dispatch_async(dispatch_get_main_queue()) {
        UIApplication.sharedApplication.openURL(
            nsUrl,
            options = emptyMap<Any?, Any>(),
            completionHandler = { success ->
                if (!success) {
                    onError("没有可以打开该链接的应用")
                }
            },
        )
    }
}

actual fun copyTextToClipboard(context: PlatformContext, text: String) {
    dispatch_async(dispatch_get_main_queue()) {
        UIPasteboard.generalPasteboard.string = text
    }
}

actual fun shareOrExportTextFile(
    context: PlatformContext,
    fileName: String,
    content: String,
    mimeType: String,
    onResult: (ExportOutcome) -> Unit,
) {
    dispatch_async(dispatch_get_main_queue()) {
        val safeName = fileName.replace('/', '_').ifBlank { "export.md" }
        val fileUrl = NSURL.fileURLWithPath("${NSTemporaryDirectory()}$safeName")
        val nsText = NSString.create(string = content)
        val written = runCatching {
            nsText.writeToURL(fileUrl, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        }.getOrDefault(false)
        if (!written) {
            onResult(ExportOutcome.FAILED)
            return@dispatch_async
        }
        val presenter = topViewController() ?: run {
            runCatching { NSFileManager.defaultManager.removeItemAtURL(fileUrl, error = null) }
            onResult(ExportOutcome.FAILED)
            return@dispatch_async
        }
        val sheet = UIActivityViewController(
            activityItems = listOf(fileUrl),
            applicationActivities = null,
        )
        sheet.completionWithItemsHandler = { _, completed, _, activityError ->
            runCatching { NSFileManager.defaultManager.removeItemAtURL(fileUrl, error = null) }
            val outcome = when {
                completed -> ExportOutcome.COMPLETED
                activityError != null -> ExportOutcome.FAILED
                else -> ExportOutcome.CANCELLED
            }
            dispatch_async(dispatch_get_main_queue()) {
                onResult(outcome)
            }
        }
        sheet.popoverPresentationController?.sourceView = presenter.view
        presenter.presentViewController(sheet, animated = true, completion = null)
    }
}

actual fun pickBookFiles(
    context: PlatformContext,
    onPicked: (List<PickedBookFile>) -> Unit,
) {
    dispatch_async(dispatch_get_main_queue()) {
        val presenter = topViewController() ?: run {
            onPicked(emptyList())
            return@dispatch_async
        }
        if (activePickerDelegate != null && presenter is UIDocumentPickerViewController) {
            return@dispatch_async
        }
        val types = buildList {
            UTType.typeWithFilenameExtension("epub")?.let(::add)
            add(UTTypePDF)
            add(UTTypeHTML)
            UTType.typeWithIdentifier("com.amazon.mobipocket-ebook")?.let(::add)
            UTType.typeWithFilenameExtension("mobi")?.let(::add)
            add(UTTypeData)
        }.distinct()
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = types,
            asCopy = true,
        )
        picker.allowsMultipleSelection = true
        val delegate = DocumentPickerDelegate { files ->
            activePickerDelegate = null
            onPicked(files)
        }
        activePickerDelegate = delegate
        picker.delegate = delegate
        picker.presentationController?.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

private class DocumentPickerDelegate(
    private val onDone: (List<PickedBookFile>) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {

    private var completed = false

    private fun finish(files: List<PickedBookFile>) {
        if (completed) return
        completed = true
        onDone(files)
    }

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) {
        val urls = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
        // With asCopy = true, UIKit provides local sandbox copies already downloaded from iCloud/File Providers.
        val results = urls.map { url ->
            val sizeBytes = queryFileSizeBytes(url)
            val name = url.lastPathComponent?.takeIf { it.isNotBlank() } ?: "import.epub"
            PickedBookFile(url = url, displayName = name, sizeBytes = sizeBytes, ownsTempCopy = true)
        }
        finish(results)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        finish(emptyList())
    }

    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
        finish(emptyList())
    }
}

actual fun readBundledAssetText(context: PlatformContext, relativePath: String): String? {
    val clean = relativePath.trimStart('/')
    val resourceRoot = NSBundle.mainBundle.resourcePath ?: return null
    val direct = "$resourceRoot/assets/$clean"
    val fallback = "$resourceRoot/$clean"
    return NSString.stringWithContentsOfFile(direct, encoding = NSUTF8StringEncoding, error = null)
        ?: NSString.stringWithContentsOfFile(fallback, encoding = NSUTF8StringEncoding, error = null)
}

actual fun readHyphenationData(context: PlatformContext, langCode: String): ByteArray? {
    val resourceRoot = NSBundle.mainBundle.resourcePath ?: return null
    val path = "$resourceRoot/hyphenation/$langCode.dat"
    val data = NSData.dataWithContentsOfFile(path) ?: return null
    return data.toByteArray()
}

actual fun setIosEdgeSwipeBackEnabled(enabled: Boolean) {
    _iosEdgeSwipeBackEnabled.value = enabled
}

internal fun keyAppWindow(): UIWindow? {
    val scenes = UIApplication.sharedApplication.connectedScenes
    return scenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows.filterIsInstance<UIWindow>() }
        .firstOrNull { it.isKeyWindow() }
        ?: scenes
            .filterIsInstance<UIWindowScene>()
            .flatMap { it.windows.filterIsInstance<UIWindow>() }
            .firstOrNull()
        ?: UIApplication.sharedApplication.keyWindow
}

internal fun topViewController(): UIViewController? {
    var vc = keyAppWindow()?.rootViewController
    while (vc?.presentedViewController != null) {
        vc = vc.presentedViewController
    }
    return vc
}

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned ->
        memcpy(pinned.addressOf(0), bytes, length)
    }
    return out
}
