@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package org.ao3reader.core.data.platform

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.ao3reader.core.data.db.ReaderDatabase
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSBundle
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSData
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFNumberRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFNumberIntType
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPCookieDomain
import platform.Foundation.NSHTTPCookieExpires
import platform.Foundation.NSHTTPCookieMaximumAge
import platform.Foundation.NSHTTPCookieName
import platform.Foundation.NSHTTPCookiePath
import platform.Foundation.NSHTTPCookieSecure
import platform.Foundation.NSHTTPCookieValue
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT
import platform.Foundation.timeZoneWithAbbreviation
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.WebKit.WKWebsiteDataStore
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

actual abstract class PlatformContext

object IosPlatformContext : PlatformContext()

actual class PlatformLock {
    @PublishedApi
    internal val nativeLock = NSRecursiveLock()
}

actual inline fun <T> PlatformLock.withSync(block: () -> T): T {
    nativeLock.lock()
    return try {
        block()
    } finally {
        nativeLock.unlock()
    }
}

internal actual class PlatformWeakRef<T : Any> actual constructor(referred: T) {
    private val ref = kotlin.native.ref.WeakReference(referred)
    actual fun get(): T? = ref.value
}

private fun kvKey(file: String, key: String): String = "ao3.$file.$key"

internal actual fun platformKVGetString(context: PlatformContext, file: String, key: String): String? =
    NSUserDefaults.standardUserDefaults.stringForKey(kvKey(file, key))

internal actual fun platformKVPutString(
    context: PlatformContext,
    file: String,
    key: String,
    value: String?,
    sync: Boolean,
) {
    val defaults = NSUserDefaults.standardUserDefaults
    if (value == null) defaults.removeObjectForKey(kvKey(file, key))
    else defaults.setObject(value, forKey = kvKey(file, key))
    if (sync) defaults.synchronize()
}

internal actual fun platformKVGetLong(context: PlatformContext, file: String, key: String): Long {
    val num = NSUserDefaults.standardUserDefaults.objectForKey(kvKey(file, key)) as? NSNumber
    return num?.longLongValue ?: 0L
}

internal actual fun platformKVPutLong(context: PlatformContext, file: String, key: String, value: Long) {
    NSUserDefaults.standardUserDefaults.setObject(NSNumber(longLong = value), forKey = kvKey(file, key))
}

internal actual fun platformKVRemove(context: PlatformContext, file: String, key: String) {
    NSUserDefaults.standardUserDefaults.removeObjectForKey(kvKey(file, key))
}

data class MirroredCookie(
    val domain: String,
    val path: String = "/",
    val name: String,
    val value: String,
    val expiresAtMs: Long? = null,
)

actual object PlatformWebSession {
    private const val UA_STORAGE_KEY = "ao3.web.wk_user_agent"
    private const val WARMUP_WAIT_SECONDS = 1.5
    private const val IOS_FALLBACK_USER_AGENT =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
    private val lock = PlatformLock()
    private val warmUpCondition = NSCondition()
    private val cookieJar = mutableListOf<MirroredCookie>()

    @Volatile
    private var warmUpDone: Boolean = false

    @Volatile
    private var cachedUserAgent: String? = NSUserDefaults.standardUserDefaults
        .stringForKey(UA_STORAGE_KEY)
        ?.takeIf { it.isNotBlank() }

    fun hasRegisteredUserAgent(): Boolean = !cachedUserAgent.isNullOrBlank()

    fun markWarmUpComplete() {
        warmUpCondition.lock()
        try {
            warmUpDone = true
            warmUpCondition.broadcast()
        } finally {
            warmUpCondition.unlock()
        }
    }

    private fun awaitWarmUpIfBackground() {
        if (warmUpDone || NSThread.isMainThread) return
        warmUpCondition.lock()
        try {
            if (!warmUpDone) {
                val deadline = NSDate.dateWithTimeIntervalSinceNow(WARMUP_WAIT_SECONDS)
                warmUpCondition.waitUntilDate(deadline)
            }
        } finally {
            warmUpCondition.unlock()
        }
    }

    fun registerUserAgent(ua: String) {
        val trimmed = ua.trim()
        if (trimmed.isNotBlank() && cachedUserAgent != trimmed) {
            cachedUserAgent = trimmed
            NSUserDefaults.standardUserDefaults.setObject(trimmed, forKey = UA_STORAGE_KEY)
        }
    }

    /** Atomically replaces the mirrored cookie snapshot with the authoritative WKHTTPCookieStore state. */
    fun replaceAllMirroredCookies(cookies: List<MirroredCookie>) {
        lock.withSync {
            cookieJar.clear()
            cookieJar.addAll(cookies)
        }
    }

    /** Called by iOS WKWebView navigation delegates whenever a single cookie updates. */
    fun mirrorCookie(origin: String, name: String, value: String, path: String = "/", expiresAtMs: Long? = null) {
        val host = extractHost(origin) ?: return
        lock.withSync {
            cookieJar.removeAll { it.domain == host && it.path == path && it.name == name }
            cookieJar.add(MirroredCookie(domain = host, path = path, name = name, value = value, expiresAtMs = expiresAtMs))
        }
    }

    actual fun defaultUserAgent(context: PlatformContext, fallback: String): String {
        if (cachedUserAgent.isNullOrBlank()) {
            awaitWarmUpIfBackground()
        }
        return cachedUserAgent ?: IOS_FALLBACK_USER_AGENT
    }

    actual fun getCookie(origin: String): String? {
        awaitWarmUpIfBackground()
        val parsed = NSURL.URLWithString(origin) ?: return null
        val targetHost = parsed.host?.lowercase() ?: return null
        val targetPath = parsed.path?.takeIf { it.isNotEmpty() } ?: "/"
        val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
        return lock.withSync {
            val matched = cookieJar
                .filter { c ->
                    val domainOk = targetHost == c.domain || targetHost.endsWith(".${c.domain}")
                    val pathOk = targetPath.startsWith(c.path)
                    val notExpired = c.expiresAtMs == null || c.expiresAtMs > nowMs
                    domainOk && pathOk && notExpired && c.name.isNotBlank()
                }
                .sortedWith(compareBy<MirroredCookie>({ it.domain.length }, { it.path.length }))
            if (matched.isEmpty()) return@withSync null
            val merged = linkedMapOf<String, String>()
            matched.forEach { merged[it.name] = it.value }
            merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
    }

    actual fun setCookie(origin: String, cookie: String) {
        val parsedOrigin = NSURL.URLWithString(origin) ?: return
        val originHost = parsedOrigin.host?.lowercase() ?: return
        val parts = cookie.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val firstPair = parts.firstOrNull() ?: return
        val name = firstPair.substringBefore('=', "").trim()
        val value = firstPair.substringAfter('=', "").trim()
        if (name.isBlank()) return

        var domain = originHost
        var path = "/"
        var secure = parsedOrigin.scheme?.equals("https", ignoreCase = true) == true
        var expiresAtMs: Long? = null
        var maxAgeSec: Long? = null

        parts.drop(1).forEach { attr ->
            val key = attr.substringBefore('=').trim().lowercase()
            val attrVal = attr.substringAfter('=', "").trim()
            when (key) {
                "domain" -> attrVal.trimStart('.').lowercase().takeIf { it.isNotEmpty() }?.let { domain = it }
                "path" -> attrVal.takeIf { it.isNotEmpty() }?.let { path = it }
                "secure" -> secure = true
                "max-age" -> attrVal.toLongOrNull()?.let { sec ->
                    maxAgeSec = sec
                    expiresAtMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong() + sec * 1000L
                }
                "expires" -> if (maxAgeSec == null) {
                    formatHttpDateMillis(attrVal)?.let { expiresAtMs = it }
                }
            }
        }

        lock.withSync {
            cookieJar.removeAll { it.domain == domain && it.path == path && it.name == name }
            val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
            if (expiresAtMs == null || expiresAtMs > nowMs) {
                cookieJar.add(
                    MirroredCookie(
                        domain = domain,
                        path = path,
                        name = name,
                        value = value,
                        expiresAtMs = expiresAtMs,
                    ),
                )
            }
        }

        val props = mutableMapOf<Any?, Any>(
            NSHTTPCookieDomain to domain,
            NSHTTPCookiePath to path,
            NSHTTPCookieName to name,
            NSHTTPCookieValue to value,
        )
        if (secure) props[NSHTTPCookieSecure] = "TRUE"
        val maxAge = maxAgeSec
        val expiresAt = expiresAtMs
        if (maxAge != null) {
            props[NSHTTPCookieMaximumAge] = NSNumber(longLong = maxAge)
        } else if (expiresAt != null) {
            props[NSHTTPCookieExpires] = NSDate.dateWithTimeIntervalSince1970(expiresAt / 1000.0)
        }

        val nsCookie = NSHTTPCookie.cookieWithProperties(props) ?: return
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
            WKWebsiteDataStore.defaultDataStore().httpCookieStore.setCookie(nsCookie, completionHandler = null)
        }
    }

    actual fun removeAllCookies(onDone: (() -> Unit)?) {
        lock.withSync { cookieJar.clear() }
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
            val store = WKWebsiteDataStore.defaultDataStore().httpCookieStore
            store.getAllCookies { list ->
                val cookies = list.orEmpty().filterIsInstance<NSHTTPCookie>()
                if (cookies.isEmpty()) {
                    onDone?.invoke()
                    return@getAllCookies
                }
                var remaining = cookies.size
                cookies.forEach { c ->
                    store.deleteCookie(c) {
                        remaining--
                        if (remaining == 0) onDone?.invoke()
                    }
                }
            }
        }
    }

    actual suspend fun removeAllCookiesSuspend() {
        lock.withSync { cookieJar.clear() }
        withContext(Dispatchers.Main.immediate) {
            suspendCoroutine<Unit> { cont ->
                removeAllCookies { cont.resume(Unit) }
            }
        }
    }

    private fun extractHost(origin: String): String? =
        NSURL.URLWithString(origin)?.host?.lowercase()
}

internal actual fun createDataHttpClient(
    connectTimeoutMs: Long,
    readTimeoutMs: Long,
    callTimeoutMs: Long?,
    followRedirects: Boolean,
): HttpClient = HttpClient(Darwin) {
    expectSuccess = false
    this.followRedirects = followRedirects
    engine {
        val effectiveReadSec = (callTimeoutMs ?: readTimeoutMs) / 1000.0
        configureRequest {
            setTimeoutInterval(effectiveReadSec)
        }
        configureSession {
            timeoutIntervalForRequest = effectiveReadSec
            timeoutIntervalForResource = (callTimeoutMs ?: (readTimeoutMs * 2L)) / 1000.0
            HTTPShouldSetCookies = false
        }
    }
}

private val settingsStoreLock = PlatformLock()
private var settingsDataStoreInstance: DataStore<Preferences>? = null

internal actual fun createSettingsDataStore(context: PlatformContext): DataStore<Preferences> =
    settingsStoreLock.withSync {
        settingsDataStoreInstance ?: run {
            val dir = iosAppDataDir()
            val filePath = "$dir/reader_settings.preferences_pb"
            PreferenceDataStoreFactory.createWithPath(
                produceFile = { filePath.toPath() },
            ).also { settingsDataStoreInstance = it }
        }
    }

internal actual fun createReaderDatabaseBuilder(context: PlatformContext): RoomDatabase.Builder<ReaderDatabase> {
    val dbPath = "${iosAppDataDir()}/ao3-reader.db"
    return Room.databaseBuilder<ReaderDatabase>(name = dbPath)
        .setDriver(BundledSQLiteDriver())
}

internal actual fun appFilesDirPath(context: PlatformContext): String = iosAppDataDir()

internal fun iosAppDataDir(): String {
    val url = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    val base = requireNotNull(url?.path) { "Cannot resolve iOS Documents directory" }
    val dir = "$base/AO3ReaderData"
    val fm = NSFileManager.defaultManager
    if (!fm.fileExistsAtPath(dir)) {
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    }
    NSURL.fileURLWithPath(dir).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
    return dir
}

internal actual fun usableSpaceBytes(path: String): Long {
    val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(path, error = null)
    val free = attrs?.get(NSFileSystemFreeSize) as? NSNumber
    return free?.longLongValue ?: Long.MAX_VALUE
}

internal actual fun decodeImageBounds(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
    }
    val cfData = platform.Foundation.CFBridgingRetain(data) ?: return null
    try {
        val source = CGImageSourceCreateWithData(cfData.reinterpret(), null) ?: return null
        try {
            val props = CGImageSourceCopyPropertiesAtIndex(source, 0u, null) ?: return null
            try {
                fun readInt(key: platform.CoreFoundation.CFStringRef?): Int? {
                    val raw = CFDictionaryGetValue(props, key) ?: return null
                    memScoped {
                        val out = alloc<IntVar>()
                        return if (CFNumberGetValue(raw.reinterpret(), kCFNumberIntType, out.ptr)) out.value else null
                    }
                }
                val rawW = readInt(kCGImagePropertyPixelWidth) ?: return null
                val rawH = readInt(kCGImagePropertyPixelHeight) ?: return null
                if (rawW <= 0 || rawH <= 0) return null
                val orientation = readInt(kCGImagePropertyOrientation) ?: 1
                return if (orientation in 5..8) rawH to rawW else rawW to rawH
            } finally {
                CFRelease(props)
            }
        } finally {
            CFRelease(source)
        }
    } finally {
        CFRelease(cfData)
    }
}

internal actual fun sha256Hex(bytes: ByteArray): String {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    if (bytes.isEmpty()) {
        CC_SHA256(null, 0u, digest.refTo(0))
    } else {
        bytes.usePinned { pinned ->
            CC_SHA256(pinned.addressOf(0), bytes.size.toUInt(), digest.refTo(0))
        }
    }
    val hex = "0123456789abcdef"
    return buildString(digest.size * 2) {
        for (b in digest) {
            val v = b.toInt() and 0xFF
            append(hex[v ushr 4])
            append(hex[v and 0x0F])
        }
    }
}

actual fun elapsedRealtimeMs(): Long = (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

internal actual fun sleepBlockingMs(millis: Long) {
    if (millis > 0L) NSThread.sleepForTimeInterval(millis / 1000.0)
}

internal actual fun readOpenCcTsvText(): String {
    val path = NSBundle.mainBundle.pathForResource("opencc_t2s", ofType = "tsv")
        ?: return ""
    return NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null) ?: ""
}

actual fun currentCalendarDate(): CalendarDate = dateToCalendarDate(NSDate())

actual fun epochMillisToCalendarDate(epochMillis: Long): CalendarDate =
    dateToCalendarDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))

private fun dateToCalendarDate(date: NSDate): CalendarDate {
    val cal = NSCalendar.currentCalendar
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay
    val comps = cal.components(units, fromDate = date)
    return CalendarDate(comps.year.toInt(), comps.month.toInt(), comps.day.toInt())
}

actual fun calendarDateStartMillis(date: CalendarDate): Long {
    val cal = NSCalendar.currentCalendar
    val comps = NSDateComponents().apply {
        year = date.year.toLong()
        month = date.month.toLong()
        day = date.day.toLong()
        hour = 0
        minute = 0
        second = 0
    }
    val nsDate = cal.dateFromComponents(comps) ?: return 0L
    return (nsDate.timeIntervalSince1970 * 1000.0).toLong()
}

internal actual fun formatHttpDateMillis(rfc1123: String): Long? {
    val formatter = NSDateFormatter().apply {
        dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        locale = NSLocale("en_US_POSIX")
        timeZone = NSTimeZone.timeZoneWithAbbreviation("GMT")
            ?: NSTimeZone.timeZoneForSecondsFromGMT(0)
    }
    val date = formatter.dateFromString(rfc1123) ?: return null
    return (date.timeIntervalSince1970 * 1000.0).toLong()
}

internal actual fun isTimeoutFailure(error: Throwable): Boolean {
    if (error is HttpRequestTimeoutException) return true
    val msg = error.message?.lowercase().orEmpty()
    return msg.contains("timed out") || msg.contains("timeout") || msg.contains("-1001")
}

internal actual fun isPlatformTransportIoFailure(error: Throwable): Boolean =
    error is kotlinx.io.IOException ||
        error is okio.IOException ||
        error is DarwinHttpRequestException ||
        error is HttpRequestTimeoutException
