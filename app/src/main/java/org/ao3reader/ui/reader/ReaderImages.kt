package org.ao3reader.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import android.text.style.ReplacementSpan
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

data class ChapterImage(
    val path: String?,
    val width: Int,
    val height: Int,
) {
    val drawable: Boolean get() = !path.isNullOrBlank()
}

object ReaderImageCache {
    private val maxBytes: Int = run {
        val heap = Runtime.getRuntime().maxMemory()
        (heap / 8).coerceIn(16L * 1024 * 1024, 48L * 1024 * 1024).toInt()
    }

    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 解码线程与主线程回调。解码串行：几张大图同时抢堆只会更容易 OOM。 */
    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "reader-image-decode").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val gate = Any()
    private val inFlight = HashMap<String, MutableList<() -> Unit>>()
    private val unreachable = HashSet<String>()

    /** 主线程排版时只查内存缓存。 */
    fun peek(path: String, targetWidth: Int): Bitmap? {
        if (targetWidth <= 0) return null
        val key = "$path@$targetWidth"
        val hit = cache.get(key) ?: return null
        if (hit.isRecycled) {
            cache.remove(key)
            return null
        }
        return hit
    }

    /** 相同路径和目标宽度共享解码任务，[onReady] 在主线程执行。 */
    fun decodeAsync(path: String, targetWidth: Int, onReady: () -> Unit) {
        if (targetWidth <= 0) return
        val key = "$path@$targetWidth"
        if (peek(path, targetWidth) != null) {
            mainHandler.post(onReady)
            return
        }
        synchronized(gate) {
            if (key in unreachable) return
            val waiting = inFlight[key]
            if (waiting != null) {
                waiting += onReady
                return
            }
            inFlight[key] = mutableListOf(onReady)
        }
        decodeExecutor.execute {
            val bitmap = decode(path, targetWidth)
            val waiters = synchronized(gate) { inFlight.remove(key).orEmpty() }
            if (bitmap == null) {
                synchronized(gate) { unreachable += key }
                return@execute
            }
            cache.put(key, bitmap)
            if (waiters.isNotEmpty()) mainHandler.post { waiters.forEach { it() } }
        }
    }

    fun clear() {
        cache.evictAll()
        synchronized(gate) { unreachable.clear() }
    }

    private fun decode(path: String, targetWidth: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val orientation = runCatching {
                ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val swapped = orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270
            val displayWidth = if (swapped) bounds.outHeight else bounds.outWidth

            var sample = 1
            while (displayWidth / (sample * 2) >= targetWidth) sample *= 2

            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val raw = BitmapFactory.decodeFile(path, options) ?: return null
            applyExifOrientation(raw, orientation)
        }.getOrNull()
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        val transformed = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrNull() ?: return bitmap
        if (transformed !== bitmap) bitmap.recycle()
        return transformed
    }
}

class ImageBlockSpan(
    private val path: String?,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val lineWidth: Int,
) : ReplacementSpan() {

    private var bitmap: Bitmap? = null

    private fun bitmapOrNull(): Bitmap? {
        val cached = bitmap
        if (cached != null && !cached.isRecycled) return cached
        val resolved = path?.let { ReaderImageCache.peek(it, targetWidth) } ?: return null
        bitmap = resolved
        return resolved
    }

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        if (fm != null) {
            // 行高定成图片高度：ascent 负、descent 0，基线落在图片底边。
            fm.ascent = -targetHeight
            fm.descent = 0
            fm.top = -targetHeight
            fm.bottom = 0
        }
        return targetWidth
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val left = x + ((lineWidth - targetWidth).coerceAtLeast(0)) / 2f
        val rect = RectF(left, y - targetHeight.toFloat(), left + targetWidth, y.toFloat())
        val drawn = bitmapOrNull()
        if (drawn != null) {
            canvas.drawBitmap(drawn, null, rect, IMAGE_PAINT)
        } else {
            canvas.drawRoundRect(rect, 6f, 6f, FILL_DAY)
            val stroke = RectF(rect).apply { inset(1f, 1f) }
            canvas.drawRoundRect(stroke, 6f, 6f, STROKE_DAY)
        }
    }

    private companion object {
        val IMAGE_PAINT = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    }
}

/** 正文段落内部残留的图片占位符。 */
class InlineImageStubSpan(
    private val width: Int,
    private val height: Int,
) : ReplacementSpan() {

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        if (fm != null) {
            // 高度贴着字高（见 ReaderPageView 的取法），ascent 取负、descent 归零， 基线落在方块底边。高度若压得比正文行高还小，会把整行挤矮、上下行重叠。
            fm.ascent = -height
            fm.descent = 0
            fm.top = -height
            fm.bottom = 0
        }
        return width
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val rect = RectF(x, y - height.toFloat(), x + width, y.toFloat())
        canvas.drawRoundRect(rect, 3f, 3f, FILL_DAY)
        val stroke = RectF(rect).apply { inset(1f, 1f) }
        canvas.drawRoundRect(stroke, 3f, 3f, STROKE_DAY)
    }
}

private val FILL_DAY = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(238, 238, 238)
    style = Paint.Style.FILL
}
private val STROKE_DAY = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(210, 210, 210)
    style = Paint.Style.STROKE
    strokeWidth = 1f
}

