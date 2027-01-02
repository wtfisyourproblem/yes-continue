package org.ao3reader.core.data.platform

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import androidx.room.RoomDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.ReaderDatabase
import java.io.File
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

actual typealias PlatformContext = Context

actual class PlatformLock

actual inline fun <T> PlatformLock.withSync(block: () -> T): T = synchronized(this, block)

internal actual class PlatformWeakRef<T : Any> actual constructor(referred: T) {
    private val ref = java.lang.ref.WeakReference(referred)
    actual fun get(): T? = ref.get()
}

internal actual fun platformKVGetString(context: PlatformContext, file: String, key: String): String? =
    context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE).getString(key, null)

internal actual fun platformKVPutString(
    context: PlatformContext,
    file: String,
    key: String,
    value: String?,
    sync: Boolean,
) {
    val editor = context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
    if (value == null) editor.remove(key) else editor.putString(key, value)
    if (sync) editor.commit() else editor.apply()
}

internal actual fun platformKVGetLong(context: PlatformContext, file: String, key: String): Long =
    context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE).getLong(key, 0L)

internal actual fun platformKVPutLong(context: PlatformContext, file: String, key: String, value: Long) {
    context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
        .putLong(key, value)
        .apply()
}

internal actual fun platformKVRemove(context: PlatformContext, file: String, key: String) {
    context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
        .remove(key)
        .apply()
}

actual object PlatformWebSession {
    actual fun defaultUserAgent(context: PlatformContext, fallback: String): String =
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault(fallback)

    actual fun getCookie(origin: String): String? =
        runCatching { CookieManager.getInstance().getCookie(origin) }.getOrNull()

    actual fun setCookie(origin: String, cookie: String) {
        runCatching {
            CookieManager.getInstance().setCookie(origin, cookie)
            CookieManager.getInstance().flush()
        }
    }

    actual fun removeAllCookies(onDone: (() -> Unit)?) {
        runCatching {
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies {
                onDone?.invoke()
                cookies.flush()
            }
        }
    }

    actual suspend fun removeAllCookiesSuspend() {
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                val cookies = CookieManager.getInstance()
                suspendCoroutine<Unit> { continuation ->
                    cookies.removeAllCookies { continuation.resume(Unit) }
                }
                cookies.flush()
            }
        }
    }
}

internal actual fun createDataHttpClient(
    connectTimeoutMs: Long,
    readTimeoutMs: Long,
    callTimeoutMs: Long?,
    followRedirects: Boolean,
): HttpClient = HttpClient(OkHttp) {
    expectSuccess = false
    this.followRedirects = followRedirects
    engine {
        config {
            connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            if (callTimeoutMs != null) callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
            followRedirects(followRedirects)
            followSslRedirects(followRedirects)
        }
    }
}

private val Context.androidSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "reader_settings")

internal actual fun createSettingsDataStore(context: PlatformContext): DataStore<Preferences> =
    context.applicationContext.androidSettingsStore

internal actual fun createReaderDatabaseBuilder(context: PlatformContext): RoomDatabase.Builder<ReaderDatabase> =
    Room.databaseBuilder(
        context.applicationContext,
        ReaderDatabase::class.java,
        "ao3-reader.db",
    )

internal actual fun appFilesDirPath(context: PlatformContext): String =
    context.applicationContext.filesDir.absolutePath

internal actual fun usableSpaceBytes(path: String): Long {
    val target = File(path)
    val dir = if (target.exists()) target else target.parentFile ?: return Long.MAX_VALUE
    return dir.usableSpace
}

internal actual fun decodeImageBounds(bytes: ByteArray): Pair<Int, Int>? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    val orientation = runCatching {
        ExifInterface(java.io.ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    return when (orientation) {
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270,
        -> options.outHeight to options.outWidth
        else -> options.outWidth to options.outHeight
    }
}

internal actual fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

actual fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

internal actual fun sleepBlockingMs(millis: Long) {
    Thread.sleep(millis)
}

internal actual fun readOpenCcTsvText(): String {
    val stream = PlatformLock::class.java.classLoader
        ?.getResourceAsStream("org/ao3reader/core/data/dictionary/opencc_t2s.tsv")
        ?: error("缺少繁简转换词典资源：opencc_t2s.tsv")
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

actual fun currentCalendarDate(): CalendarDate {
    val d = LocalDate.now()
    return CalendarDate(d.year, d.monthValue, d.dayOfMonth)
}

actual fun epochMillisToCalendarDate(epochMillis: Long): CalendarDate {
    val d = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    return CalendarDate(d.year, d.monthValue, d.dayOfMonth)
}

actual fun calendarDateStartMillis(date: CalendarDate): Long =
    LocalDate.of(date.year, date.month, date.day)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

internal actual fun formatHttpDateMillis(rfc1123: String): Long? = runCatching {
    SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT")
    }.parse(rfc1123)?.time
}.getOrNull()

internal actual fun isTimeoutFailure(error: Throwable): Boolean =
    error is SocketTimeoutException ||
        error is InterruptedIOException ||
        error is HttpRequestTimeoutException

internal actual fun isPlatformTransportIoFailure(error: Throwable): Boolean =
    error is java.io.IOException || error is HttpRequestTimeoutException
