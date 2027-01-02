package org.ao3reader.core.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.Ao3WorkRestricted
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.model.WorkActionResult

class WorkActionRepository(
    private val session: OnlineSessionController,
) {
    private val client: Ao3Client get() = session.client

    suspend fun performAction(remoteId: String, action: String): WorkActionResult = withContext(Dispatchers.IO) {
        runCatching {
            client.performAction(remoteId, action)
        }.getOrElse { failure ->
            val challenged = failure is Ao3ChallengeRequiredException
            if (challenged) {
                session.publishActionChallenge(
                    OnlineChallenge(
                        url = failure.url,
                        message = "AO3 要求完成一次人工浏览器验证，完成后会自动重试这次操作。",
                        userAgent = Ao3Client.DESKTOP_USER_AGENT,
                    ),
                )
            }
            WorkActionResult(
                success = false,
                message = if (challenged) "需要先完成 AO3 验证。" else failure.toUserMessage(),
                requiresLogin = failure is Ao3AuthenticationRequired ||
                    failure is Ao3WorkRestricted,
                needsVerification = challenged,
            )
        }
    }
}
