package org.ao3reader.core.model

object TagInput {
    fun lastTerm(value: String): String {
        val index = lastSeparatorIndex(value)
        return if (index < 0) value.trim() else value.substring(index + 1).trim()
    }

    fun isReady(value: String): Boolean = lastTerm(value).length >= 2

    fun replaceLastTerm(value: String, suggestion: String): String {
        val replacement = suggestion.trim()
        val index = lastSeparatorIndex(value)
        if (index < 0) return replacement
        val prefix = value.substring(0, index + 1).trimEnd()
        return if (prefix.isEmpty()) replacement else "$prefix $replacement"
    }

    private fun lastSeparatorIndex(value: String): Int =
        value.indexOfLast { it == ',' || it == '，' }
}
