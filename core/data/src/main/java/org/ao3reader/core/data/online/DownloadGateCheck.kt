package org.ao3reader.core.data.online

internal object DownloadGateCheck {

    fun epubFailure(bytes: ByteArray, downloadUrl: String, workUrl: String): Exception? {
        val isZip = bytes.size >= 4 &&
            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
        if (isZip) return null
        val head = bytes.copyOf(minOf(bytes.size, HEAD_BYTES))
            .toString(Charsets.UTF_8)
            .trimStart('\uFEFF', '\r', '\n', ' ', '\t')
        return when {
            head.startsWith("{") ->
                Ao3NetworkException("AO3 返回的是 JSON 而不是 EPUB，请稍后重试。")
            isAdultGate(head) -> Ao3AdultConsentRequired(workUrl)
            isLoginWall(head) ->
                Ao3AuthenticationRequired("登录状态已失效，请先在「在线」页重新登录 AO3。")
            isChallenge(head) ->
                Ao3ChallengeRequiredException(downloadUrl, "AO3 要求完成一次人工验证，完成后点「缓存」重试。")
            else ->
                Ao3NetworkException("AO3 返回的不是 EPUB（可能是错误页），请稍后重试。")
        }
    }

    fun htmlFailure(page: String, downloadUrl: String, workUrl: String): Exception? {
        if (WORK_PAGE_CHAPTERS.containsMatchIn(page) && page.contains("<h1", ignoreCase = true)) return null
        val head = page.take(HEAD_BYTES).trimStart('\uFEFF', '\r', '\n', ' ', '\t')
        return when {
            head.startsWith("{") ->
                Ao3NetworkException("AO3 返回的是 JSON 而不是作品页，请稍后重试。")
            isAdultGate(head) -> Ao3AdultConsentRequired(workUrl)
            isLoginWall(head) ->
                Ao3AuthenticationRequired("登录状态已失效，请先在「在线」页重新登录 AO3。")
            isChallenge(head) ->
                Ao3ChallengeRequiredException(downloadUrl, "AO3 要求完成一次人工验证，完成后点「缓存」重试。")
            else ->
                Ao3NetworkException("AO3 返回的不是作品页（可能是错误页），请稍后重试。")
        }
    }

    private fun isAdultGate(head: String): Boolean =
        head.contains("view_adult", true) || head.contains("Adult Content", true)

    private fun isLoginWall(head: String): Boolean = head.contains("/users/login", true)

    private fun isChallenge(head: String): Boolean =
        head.contains("challenge-platform", true) || head.contains("_cf_chl", true)

    private const val HEAD_BYTES = 2048

    private val WORK_PAGE_CHAPTERS =
        Regex("""id\s*=\s*["']chapters["']""", RegexOption.IGNORE_CASE)
}
