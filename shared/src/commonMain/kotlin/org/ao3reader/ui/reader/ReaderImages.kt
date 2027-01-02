package org.ao3reader.ui.reader

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

data class ChapterImage(
    val path: String?,
    val width: Int,
    val height: Int,
) {
    val drawable: Boolean get() = !path.isNullOrBlank()
}

internal data class DecodedReaderImage(
    val bitmap: ImageBitmap,
    val byteCount: Int,
)

internal data class ReaderImageBox(
    val widthPx: Int,
    val heightPx: Int,
    val clamped: Boolean,
)

private const val DEFAULT_IMAGE_RATIO = 0.75f
private const val IMAGE_MAX_VIEWPORT_RATIO = 0.9f

/**
 * Exact port of Android `ReaderTextComposer.imageBlockSize`: lay out the image across the full
 * content width by its aspect ratio, then clamp to 90% of the viewport height (cropping width
 * proportionally). No minimum height and no hard 240/120px floors.
 */
internal fun readerImageBox(
    image: ChapterImage?,
    contentWidthPx: Int,
    contentHeightPx: Int,
): ReaderImageBox {
    val maxWidth = contentWidthPx.coerceAtLeast(1)
    val ratio = if (image != null && image.width > 0 && image.height > 0) {
        image.height.toFloat() / image.width.toFloat()
    } else {
        DEFAULT_IMAGE_RATIO
    }
    var width = maxWidth
    var height = (maxWidth * ratio).toInt().coerceAtLeast(1)
    val maxHeight = (contentHeightPx * IMAGE_MAX_VIEWPORT_RATIO).toInt().coerceAtLeast(1)
    val clamped = height > maxHeight
    if (clamped) {
        height = maxHeight
        width = (maxHeight / ratio).toInt().coerceIn(1, maxWidth)
    }
    return ReaderImageBox(width, height, clamped)
}

internal expect fun decodeImageBitmapFile(path: String, maxWidthPx: Int): DecodedReaderImage?

object ReaderImageCache {
    private const val MAX_BYTES = 32L * 1024L * 1024L
    private val lock = PlatformLock()
    private val cache = LinkedHashMap<String, DecodedReaderImage>()
    private var totalBytes = 0L
    private val inFlight = HashMap<String, CompletableDeferred<ImageBitmap?>>()
    private val unreachable = HashSet<String>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(1)

    fun peek(path: String, targetWidthPx: Int): ImageBitmap? {
        if (targetWidthPx <= 0) return null
        val key = "$path@$targetWidthPx"
        return lock.withSync {
            val hit = cache.remove(key) ?: return@withSync null
            cache[key] = hit
            hit.bitmap
        }
    }

    suspend fun load(path: String, targetWidthPx: Int): ImageBitmap? {
        if (targetWidthPx <= 0) return null
        val key = "$path@$targetWidthPx"
        val plan: Pair<CompletableDeferred<ImageBitmap?>, Boolean>? = lock.withSync {
            val hit = cache.remove(key)
            if (hit != null) {
                cache[key] = hit
                return hit.bitmap
            }
            if (key in unreachable) return null
            val existing = inFlight[key]
            if (existing != null) {
                existing to false
            } else {
                val created = CompletableDeferred<ImageBitmap?>()
                inFlight[key] = created
                created to true
            }
        }
        val (deferredToAwait, shouldDecode) = plan ?: return null
        if (!shouldDecode) return deferredToAwait.await()

        var decoded: DecodedReaderImage? = null
        var decodeFinished = false
        try {
            decoded = withContext(decodeDispatcher) {
                runCatching { decodeImageBitmapFile(path, targetWidthPx) }.getOrNull()
            }
            decodeFinished = true
        } finally {
            lock.withSync {
                inFlight.remove(key)
                if (decodeFinished) {
                    val done = decoded
                    if (done == null) {
                        // Only a decode that actually ran and failed marks the key unreachable;
                        // cancellation must never poison it.
                        unreachable += key
                    } else {
                        val prev = cache.remove(key)
                        if (prev != null) totalBytes -= prev.byteCount.toLong()
                        cache[key] = done
                        totalBytes += done.byteCount.toLong()
                        while (totalBytes > MAX_BYTES && cache.size > 1) {
                            val iter = cache.entries.iterator()
                            val evicted = iter.next()
                            totalBytes -= evicted.value.byteCount.toLong()
                            iter.remove()
                        }
                    }
                }
            }
            // Waiters share this deferred; always complete it so cancellation cannot leave them
            // suspended forever (previously inFlight stayed stale and images kept the placeholder).
            deferredToAwait.complete(if (decodeFinished) decoded?.bitmap else null)
        }
        return decoded?.bitmap
    }

    fun clear() {
        lock.withSync {
            cache.clear()
            totalBytes = 0L
            unreachable.clear()
            val pending = inFlight.values.toList()
            inFlight.clear()
            pending.forEach { it.complete(null) }
        }
    }
}
