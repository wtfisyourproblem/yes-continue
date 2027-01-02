package org.ao3reader.core.translation

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object AiThinkingPolicy {

    data class Plan(
        val family: String,
        val fields: Map<String, JsonElement> = emptyMap(),
        val dropTemperature: Boolean = false,
        val useMaxCompletionTokens: Boolean = false,
    ) {
        val isEmpty: Boolean get() = fields.isEmpty()

        fun withoutSuppression(): Plan = copy(fields = emptyMap())
    }

    private val THINKING_DISABLED: JsonElement = buildJsonObject { put("type", "disabled") }

    private val OPENAI_O = Regex("^o\\d")

    /** GLM 5.3 起强制思考，传 disabled 会报错；只对能关的版本注入。 */
    private val GLM_FORCED_THINKING = Regex("glm[-_ ]?(5[.-]3|[6-9])")

    private fun effort(value: String): Map<String, JsonElement> =
        mapOf("reasoning_effort" to JsonPrimitive(value))

    fun planFor(model: String): Plan {
        val id = model.trim().lowercase()
        if (id.isEmpty()) return Plan("none")

        if (id.contains("gpt-6") || id.contains("gpt6")) {
            return Plan("openai-gpt6", effort("low"), dropTemperature = true, useMaxCompletionTokens = true)
        }
        if (id.contains("gpt-5") || id.contains("gpt5")) {
            return Plan("openai-gpt5", effort("minimal"), dropTemperature = true, useMaxCompletionTokens = true)
        }
        if (OPENAI_O.containsMatchIn(id)) {
            return Plan("openai-o", effort("low"), dropTemperature = true, useMaxCompletionTokens = true)
        }

        if (id.contains("qwen") || id.contains("qwq")) {
            return Plan("qwen", mapOf("enable_thinking" to JsonPrimitive(false)))
        }

        if (id.contains("glm")) {
            if (GLM_FORCED_THINKING.containsMatchIn(id)) return Plan("glm-forced")
            return Plan("glm", mapOf("thinking" to THINKING_DISABLED))
        }

        if (id.contains("gemini")) {
            return Plan("gemini", effort("minimal"))
        }

        if (THINKING_TYPE_FAMILIES.any { id.contains(it) }) {
            return Plan("thinking-type", mapOf("thinking" to THINKING_DISABLED))
        }

        return Plan("none")
    }

    private val THINKING_TYPE_FAMILIES = listOf(
        "claude", "deepseek", "kimi", "moonshot", "minimax",
        "doubao", "seed", "step-", "hunyuan", "ernie",
    )

    fun isParameterRejection(message: String): Boolean {
        val lower = message.lowercase()
        if (THINKING_HINTS.any { lower.contains(it) }) return true
        return UNKNOWN_PARAM_HINTS.any { lower.contains(it) }
    }

    private val THINKING_HINTS = listOf(
        "thinking", "reasoning_effort", "reasoning", "enable_thinking",
    )

    private val UNKNOWN_PARAM_HINTS = listOf(
        "unknown", "unrecognized", "unexpected", "unsupported", "not supported",
        "extra fields", "invalid_request", "不支持", "未知", "多余", "无法识别",
    )
}
