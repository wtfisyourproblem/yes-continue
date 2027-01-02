package org.ao3reader.core.translation

import io.ktor.client.HttpClient

internal expect fun createTranslationHttpClient(
    connectTimeoutMs: Long = 15_000L,
    readTimeoutMs: Long = 45_000L,
): HttpClient
