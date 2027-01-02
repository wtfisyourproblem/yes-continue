package org.ao3reader.core.data.online

import org.ao3reader.core.data.platform.PlatformContext

expect object SessionStore {
    fun save(context: PlatformContext, username: String, sessionValue: String)
    fun username(context: PlatformContext): String?
    fun sessionValue(context: PlatformContext): String?
    fun cookieHeader(context: PlatformContext): String?
    fun isSignedIn(context: PlatformContext): Boolean
    fun clear(context: PlatformContext)
}
