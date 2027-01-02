package org.ao3reader.core.data.online

/** [items] 为空且 [error] 为 null 表示查询成功，匹配数为零。 */
data class TagSuggestionResult(
    val items: List<String> = emptyList(),
    val error: String? = null,
    val needsVerification: Boolean = false,
) {
    val isEmpty: Boolean get() = items.isEmpty() && error == null
}
