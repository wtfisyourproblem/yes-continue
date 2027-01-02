package org.ao3reader.core.data.repository

import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3ChapterRemovedException
import org.ao3reader.core.data.online.Ao3HttpException
import org.ao3reader.core.data.online.Ao3NetworkException
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.data.online.Ao3WorkRestricted

/** 异常到用户可见文案的唯一映射。 */
internal fun Throwable.toUserMessage(): String = when (this) {
    is Ao3ChapterRemovedException -> message ?: "该章已被作者删除。"
    is Ao3ChallengeRequiredException -> message ?: "AO3 需要人工验证。"
    is Ao3RateLimitedException -> message ?: "AO3 正在限流。"
    is Ao3NetworkException -> message ?: "无法连接 AO3。"
    is Ao3AuthenticationRequired -> message ?: "需要登录 AO3。"
    is Ao3WorkRestricted -> message ?: "这篇作品需要登录 AO3 后才能查看。"
    is Ao3HttpException -> message ?: "AO3 请求失败。"
    else -> when {
        org.ao3reader.core.data.platform.isTimeoutFailure(this) -> "连接 AO3 超时，请稍后重试。"
        this::class.simpleName == "UnknownHostException" ||
            message?.contains("UnknownHost", ignoreCase = true) == true ||
            message?.contains("offline", ignoreCase = true) == true ||
            message?.contains("cannot find host", ignoreCase = true) == true ||
            message?.contains("not connected to the Internet", ignoreCase = true) == true ->
            "无法连接网络，请检查 Wi-Fi 或移动数据。"
        else -> message ?: "操作失败，请重试。"
    }
}
