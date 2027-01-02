package org.ao3reader.core.model

data class IndentPolicy(
    val paragraphFirstLineEm: Float = 2f,
    val softBreakContinuationEm: Float = 2f,
    val authorTextIndentEm: Float? = null,
    val enabled: Boolean = true,
    val preformatted: Boolean = false,
) {
    val paragraphFirstLine: Boolean
        get() = enabled && !preformatted && paragraphFirstLineEm > 0f

    val softBreakContinuation: Boolean
        get() = enabled && !preformatted && softBreakContinuationEm > 0f

    companion object {
        /** 阅读设置转换：开 = 2em，关 = 0；preformatted 在块级别覆盖。 */
        fun fromReaderSetting(indentEnabled: Boolean): IndentPolicy = IndentPolicy(
            paragraphFirstLineEm = if (indentEnabled) 2f else 0f,
            softBreakContinuationEm = if (indentEnabled) 2f else 0f,
            enabled = indentEnabled,
        )
    }
}
