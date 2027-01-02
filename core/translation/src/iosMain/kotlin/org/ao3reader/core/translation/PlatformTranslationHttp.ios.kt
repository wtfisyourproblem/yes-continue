package org.ao3reader.core.translation

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

internal actual fun createTranslationHttpClient(
    connectTimeoutMs: Long,
    readTimeoutMs: Long,
): HttpClient = HttpClient(Darwin) {
    expectSuccess = false
    engine {
        configureRequest {
            setTimeoutInterval(readTimeoutMs / 1000.0)
        }
        configureSession {
            timeoutIntervalForRequest = readTimeoutMs / 1000.0
            timeoutIntervalForResource = (readTimeoutMs * 2L) / 1000.0
        }
    }
}
