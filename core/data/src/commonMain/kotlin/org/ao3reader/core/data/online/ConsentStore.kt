package org.ao3reader.core.data.online

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.platformKVGetLong
import org.ao3reader.core.data.platform.platformKVPutLong
import org.ao3reader.core.data.platform.platformKVRemove
import org.ao3reader.core.model.currentTimeMillis

object ConsentStore {
    private const val FILE = "ao3_consent"
    private const val KEY_ADULT_AT = "adult_consent_at"

    fun hasAdultConsent(context: PlatformContext): Boolean =
        platformKVGetLong(context, FILE, KEY_ADULT_AT) > 0L

    fun markAdultConsent(context: PlatformContext, at: Long = currentTimeMillis()) {
        platformKVPutLong(context, FILE, KEY_ADULT_AT, at)
    }

    /** 切换站点（含切回主站）时清除：`view_adult=true` 会作为 Cookie 发给新站点，必须重新确认。 */
    fun clear(context: PlatformContext) {
        platformKVRemove(context, FILE, KEY_ADULT_AT)
    }
}
