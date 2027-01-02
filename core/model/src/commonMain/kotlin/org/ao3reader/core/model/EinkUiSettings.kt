package org.ao3reader.core.model

/** 墨水屏界面优化：自动识别 / 始终开启 / 关闭。 */
enum class EinkUiMode { AUTO, ON, OFF }

data class EinkUiSettings(
    val mode: EinkUiMode = EinkUiMode.AUTO,
) {
    companion object {
        fun modeFrom(raw: String?): EinkUiMode =
            runCatching { EinkUiMode.valueOf(raw.orEmpty()) }.getOrDefault(EinkUiMode.AUTO)
    }
}
