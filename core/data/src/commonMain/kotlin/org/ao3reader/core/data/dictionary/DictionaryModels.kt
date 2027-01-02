package org.ao3reader.core.data.dictionary

data class DictionarySense(
    val partOfSpeech: String,
    val chinese: String = "",
    val english: String = "",
    val usage: String = "",
    val examples: List<String> = emptyList(),
)

data class DictionaryEntry(
    val headword: String,
    val phonetic: String?,
    val senses: List<DictionarySense>,
)

sealed interface DictionaryResult {
    data class Success(val entries: List<DictionaryEntry>) : DictionaryResult
    data object NotFound : DictionaryResult
    data object Unavailable : DictionaryResult
}

/** 同一个拼写可以同时是独立词头和其他词条的索引键。 */
internal data class DictionaryHit(val entry: DictionaryEntry, val alias: Boolean)
