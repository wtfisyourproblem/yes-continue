package org.ao3reader.core.data.dictionary

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.ao3reader.core.data.platform.PlatformContext

internal expect class BundledDictionary(context: PlatformContext) {
    fun prepare()
    fun find(key: String): List<DictionaryHit>
}

internal fun decodeSenses(data: String): List<DictionarySense> =
    Json.parseToJsonElement(data).jsonArray.map { value ->
        val item = value.jsonObject
        val chinese = item["zh"]?.jsonPrimitive?.content.orEmpty()
        val english = item["en"]?.jsonPrimitive?.content.orEmpty()
        require(chinese.isNotBlank() || english.isNotBlank()) { "Missing definition" }
        DictionarySense(
            partOfSpeech = item.getValue("pos").jsonPrimitive.content,
            chinese = TraditionalChineseConverter.toSimplified(chinese)
                .replace("+的", "的").replace("+地", "地")
                .split(", ", " /").map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("，"),
            english = english,
            usage = item["usage"]?.jsonPrimitive?.content.orEmpty(),
            examples = item["examples"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
        )
    }
