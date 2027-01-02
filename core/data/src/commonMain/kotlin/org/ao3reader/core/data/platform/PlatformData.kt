package org.ao3reader.core.data.platform

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.RoomDatabase
import io.ktor.client.HttpClient
import org.ao3reader.core.data.db.ReaderDatabase

expect abstract class PlatformContext

expect class PlatformLock()

expect inline fun <T> PlatformLock.withSync(block: () -> T): T

internal expect class PlatformWeakRef<T : Any>(referred: T) {
    fun get(): T?
}

internal expect fun platformKVGetString(context: PlatformContext, file: String, key: String): String?
internal expect fun platformKVPutString(context: PlatformContext, file: String, key: String, value: String?, sync: Boolean = false)
internal expect fun platformKVGetLong(context: PlatformContext, file: String, key: String): Long
internal expect fun platformKVPutLong(context: PlatformContext, file: String, key: String, value: Long)
internal expect fun platformKVRemove(context: PlatformContext, file: String, key: String)

expect object PlatformWebSession {
    fun defaultUserAgent(context: PlatformContext, fallback: String): String
    fun getCookie(origin: String): String?
    fun setCookie(origin: String, cookie: String)
    fun removeAllCookies(onDone: (() -> Unit)? = null)
    suspend fun removeAllCookiesSuspend()
}

internal expect fun createDataHttpClient(
    connectTimeoutMs: Long = 15_000L,
    readTimeoutMs: Long = 35_000L,
    callTimeoutMs: Long? = null,
    followRedirects: Boolean = true,
): HttpClient

internal expect fun createSettingsDataStore(context: PlatformContext): DataStore<Preferences>

internal expect fun createReaderDatabaseBuilder(context: PlatformContext): RoomDatabase.Builder<ReaderDatabase>

internal expect fun appFilesDirPath(context: PlatformContext): String

internal expect fun usableSpaceBytes(path: String): Long

internal expect fun decodeImageBounds(bytes: ByteArray): Pair<Int, Int>?

internal expect fun sha256Hex(bytes: ByteArray): String

expect fun elapsedRealtimeMs(): Long

internal expect fun sleepBlockingMs(millis: Long)

internal expect fun readOpenCcTsvText(): String

expect fun currentCalendarDate(): CalendarDate

expect fun epochMillisToCalendarDate(epochMillis: Long): CalendarDate

expect fun calendarDateStartMillis(date: CalendarDate): Long

internal expect fun formatHttpDateMillis(rfc1123: String): Long?

internal expect fun isTimeoutFailure(error: Throwable): Boolean

internal expect fun isPlatformTransportIoFailure(error: Throwable): Boolean
