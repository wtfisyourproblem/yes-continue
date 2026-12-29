package org.ao3reader.core.data.online

import android.content.Context

object ConsentStore {
    private const val FILE = "ao3_consent"
    private const val KEY_ADULT_AT = "adult_consent_at"

    fun hasAdultConsent(context: Context): Boolean =
        prefs(context).getLong(KEY_ADULT_AT, 0L) > 0L

    fun markAdultConsent(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_ADULT_AT, at).apply()
    }

    /** 切换站点（含切回主站）时清除：`view_adult=true` 会作为 Cookie 发给新站点，必须重新确认。 */
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ADULT_AT).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
