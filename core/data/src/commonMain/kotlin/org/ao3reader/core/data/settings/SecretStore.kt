package org.ao3reader.core.data.settings

import org.ao3reader.core.data.platform.PlatformContext

internal expect object SecretStore {
    val AI_KEY: String
    fun save(context: PlatformContext, name: String, value: String)
    fun load(context: PlatformContext, name: String): String
    fun clear(context: PlatformContext, name: String)
}
