package org.ao3reader.core.data.online

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.platformKVGetString
import org.ao3reader.core.data.platform.platformKVPutLong
import org.ao3reader.core.data.platform.platformKVPutString
import org.ao3reader.core.data.platform.platformKVRemove
import org.ao3reader.core.data.settings.IosKeychain
import org.ao3reader.core.model.currentTimeMillis

actual object SessionStore {
    private const val SERVICE = "org.ao3reader.ios.session"
    private const val ACCOUNT = "otwarchive_session"
    private const val PREFS = "ao3_session_v1"
    private const val USERNAME = "username"
    private const val LAST_VERIFIED = "last_verified"

    actual fun save(context: PlatformContext, username: String, sessionValue: String) {
        require(username.isNotBlank()) { "AO3 用户名不能为空。" }
        require(sessionValue.isNotBlank()) { "AO3 会话为空。" }
        IosKeychain.save(SERVICE, ACCOUNT, sessionValue)
        platformKVPutString(context, PREFS, USERNAME, username.trim())
        platformKVPutLong(context, PREFS, LAST_VERIFIED, currentTimeMillis())
    }

    actual fun username(context: PlatformContext): String? =
        platformKVGetString(context, PREFS, USERNAME)

    actual fun sessionValue(context: PlatformContext): String? =
        IosKeychain.load(SERVICE, ACCOUNT)?.takeIf { it.isNotBlank() }

    actual fun cookieHeader(context: PlatformContext): String? {
        val session = sessionValue(context) ?: return null
        return "_otwarchive_session=$session; user_credentials=1"
    }

    actual fun isSignedIn(context: PlatformContext): Boolean =
        !username(context).isNullOrBlank() && !sessionValue(context).isNullOrBlank()

    actual fun clear(context: PlatformContext) {
        IosKeychain.delete(SERVICE, ACCOUNT)
        platformKVRemove(context, PREFS, USERNAME)
        platformKVRemove(context, PREFS, LAST_VERIFIED)
    }
}
