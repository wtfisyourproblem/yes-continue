package org.ao3reader.core.data.online

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class TransportFailureTest {
    private class CustomIoTimeoutPolicyException : Exception("not transport")

    @Test
    fun nonTransportExceptionsReturnFalse() {
        val cases = listOf(
            IllegalStateException("作品已不可访问。"),
            Ao3ChallengeRequiredException("https://archiveofourown.org/works/1", "需要验证"),
            Ao3RateLimitedException(1000L, "请求过于频繁"),
            Ao3IncompleteSnapshotException("目录不完整"),
            Ao3ParserException("解析失败"),
            Ao3AuthenticationRequired("请先登录"),
            Ao3WorkRestricted("https://archiveofourown.org/works/1"),
            Ao3AdultConsentRequired("https://archiveofourown.org/works/1"),
            Ao3HttpException(404, "未找到"),
            Ao3SiteSwitchedException(),
            Ao3NetworkException("AO3 返回的不是 EPUB"),
            Ao3NetworkException("解析失败", IllegalStateException("bad json")),
            Ao3NetworkException("已取消", CancellationException("cancelled")),
            IllegalStateException("wrapped", IOException("inner")),
            CustomIoTimeoutPolicyException(),
        )
        for (error in cases) {
            assertFalse("Expected non-transport for ${error::class.simpleName}: $error", error.isTransportFailure())
        }
    }

    @Test
    fun transportExceptionsReturnTrue() {
        val cases = listOf(
            Ao3TimeoutException("超时"),
            Ao3TransportIoException("网络错误"),
            IOException("broken pipe"),
            SocketTimeoutException("read timed out"),
            UnknownHostException("archiveofourown.org"),
            SSLHandshakeException("handshake failed"),
            Ao3NetworkException("无法连接 AO3", Ao3TransportIoException("Network error")),
            Ao3NetworkException("无法连接 AO3", IOException("reset")),
            Ao3NetworkException("outer", Ao3NetworkException("inner", Ao3TransportIoException("io"))),
        )
        for (error in cases) {
            assertTrue("Expected transport for ${error::class.simpleName}: $error", error.isTransportFailure())
        }
    }
}
