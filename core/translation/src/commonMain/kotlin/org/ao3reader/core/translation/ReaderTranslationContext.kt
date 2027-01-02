package org.ao3reader.core.translation

data class ReaderTranslationContext(
    val workTitle: String = "",
    val chapterTitle: String = "",
    val fandoms: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val terms: List<String> = emptyList(),
    val previousParagraph: String? = null,
    val nextParagraph: String? = null,
    /** 上下文提示版本号：提示词结构变化时递增，让旧译文缓存整体失效。 */
    val promptVersion: Int = PROMPT_VERSION,
) {
    val isEmpty: Boolean
        get() = workTitle.isBlank() && chapterTitle.isBlank() &&
            fandoms.isEmpty() && characters.isEmpty() && relationships.isEmpty() &&
            terms.isEmpty() && previousParagraph.isNullOrBlank() && nextParagraph.isNullOrBlank()

    fun cacheFingerprint(): String = buildString {
        append("ctx-v").append(promptVersion)
        append('\u0000').append(workTitle.trim().replace(WHITESPACE, " "))
        append('\u0000').append(chapterTitle.trim().replace(WHITESPACE, " "))
        appendTags("fandoms", fandoms)
        appendTags("characters", characters)
        appendTags("relationships", relationships)
        appendTags("terms", terms)
        appendNeighbor("before", previousParagraph)
        appendNeighbor("after", nextParagraph)
    }

    private fun StringBuilder.appendTags(label: String, values: List<String>) {
        val normalized = values.asSequence()
            .map { it.trim().replace(WHITESPACE, " ").lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()
        if (normalized.isEmpty()) return
        append('\u0000').append(label).append('=').append(normalized.joinToString("\u001f"))
    }

    private fun StringBuilder.appendNeighbor(label: String, value: String?) {
        val normalized = value?.trim()?.replace(WHITESPACE, " ").orEmpty()
        if (normalized.isEmpty()) return
        append('\u0000').append(label).append('=').append(normalized)
    }

    companion object {
        const val PROMPT_VERSION: Int = 3

        private val WHITESPACE = Regex("\\s+")
    }
}

internal val AI_CONTEXT_CONTRACT = """
    # 关于 context
    输入可能附带 context：作品标题、章节标题、Fandom、相关人物/关系、前后相邻段落。
    1. 用 context 判断人物指代（he/she/they 到底指谁）、人物关系、语气和专有名词的译法；
       但 context 只是理解线索，**不要翻译、复述或输出 context 的任何内容**。
    2. 只翻译 paragraphs 中的正文。上下文与当前原文冲突时以当前原文为准；标签不能作为补写剧情或确定含混指代的依据。
    3. 同一请求内，人名、称谓、专名的译法必须前后一致。
    4. Fandom / 人物 / 关系标签是提示线索，不是官方译名；不要把标签里的名字机械地塞进译文，
       只有当该名字确实出现在对应段落里时才按统一译法处理。
""".trimIndent()
