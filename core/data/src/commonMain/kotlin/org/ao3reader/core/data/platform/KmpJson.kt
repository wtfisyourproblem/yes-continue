package org.ao3reader.core.data.platform

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

private val kmpJson = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * Pure Kotlin `org.json.JSONObject` compatible wrapper backed by `kotlinx.serialization.json`.
 */
internal class KmpJsonObject(
    private val map: LinkedHashMap<String, JsonElement> = linkedMapOf(),
) {
    constructor(raw: String) : this(parseObject(raw))

    constructor(src: Map<*, *>) : this(
        linkedMapOf<String, JsonElement>().apply {
            src.forEach { (k, v) -> if (k != null) put(k.toString(), toJsonElement(v)) }
        },
    )

    fun put(name: String, value: Any?): KmpJsonObject {
        if (value == null) map.remove(name) else map[name] = toJsonElement(value)
        return this
    }

    fun put(name: String, value: Int): KmpJsonObject = apply { map[name] = JsonPrimitive(value) }
    fun put(name: String, value: Long): KmpJsonObject = apply { map[name] = JsonPrimitive(value) }
    fun put(name: String, value: Double): KmpJsonObject = apply { map[name] = JsonPrimitive(value) }
    fun put(name: String, value: Boolean): KmpJsonObject = apply { map[name] = JsonPrimitive(value) }

    fun has(name: String): Boolean = map.containsKey(name)

    fun isNull(name: String): Boolean {
        val el = map[name]
        return el == null || el is JsonNull
    }

    fun length(): Int = map.size

    fun keys(): Iterator<String> = map.keys.iterator()

    fun opt(name: String): Any? = unwrap(map[name])

    fun optString(name: String, fallback: String = ""): String {
        val el = map[name] ?: return fallback
        if (el is JsonNull) return fallback
        return (el as? JsonPrimitive)?.contentOrNull ?: el.toString()
    }

    fun getString(name: String): String = optString(name)

    fun optInt(name: String, fallback: Int = 0): Int {
        val p = map[name] as? JsonPrimitive ?: return fallback
        return p.intOrNull ?: p.longOrNull?.toInt() ?: p.doubleOrNull?.toInt() ?: fallback
    }

    fun getInt(name: String): Int = optInt(name)

    fun optLong(name: String, fallback: Long = 0L): Long {
        val p = map[name] as? JsonPrimitive ?: return fallback
        return p.longOrNull ?: p.doubleOrNull?.toLong() ?: fallback
    }

    fun getLong(name: String): Long = optLong(name)

    fun optDouble(name: String, fallback: Double = Double.NaN): Double {
        val p = map[name] as? JsonPrimitive ?: return fallback
        return p.doubleOrNull ?: fallback
    }

    fun optBoolean(name: String, fallback: Boolean = false): Boolean {
        val p = map[name] as? JsonPrimitive ?: return fallback
        return p.booleanOrNull ?: fallback
    }

    fun getBoolean(name: String): Boolean = optBoolean(name)

    fun optJSONObject(name: String): KmpJsonObject? {
        val obj = map[name] as? JsonObject ?: return null
        return KmpJsonObject(LinkedHashMap(obj))
    }

    fun getJSONObject(name: String): KmpJsonObject =
        optJSONObject(name) ?: throw IllegalArgumentException("No JSONObject for $name")

    fun optJSONArray(name: String): KmpJsonArray? {
        val arr = map[name] as? JsonArray ?: return null
        return KmpJsonArray(ArrayList(arr))
    }

    fun getJSONArray(name: String): KmpJsonArray =
        optJSONArray(name) ?: throw IllegalArgumentException("No JSONArray for $name")

    internal fun toJsonObject(): JsonObject = JsonObject(map)

    override fun toString(): String = toJsonObject().toString()

    companion object {
        val NULL: Any = JsonNull

        private fun parseObject(raw: String): LinkedHashMap<String, JsonElement> {
            val el = kmpJson.parseToJsonElement(raw)
            require(el is JsonObject) { "Expected JSON object" }
            return LinkedHashMap(el)
        }
    }
}

/**
 * Pure Kotlin `org.json.JSONArray` compatible wrapper backed by `kotlinx.serialization.json`.
 */
internal class KmpJsonArray(
    private val list: ArrayList<JsonElement> = arrayListOf(),
) {
    constructor(raw: String) : this(parseArray(raw))

    constructor(collection: Collection<*>) : this(
        ArrayList<JsonElement>(collection.size).apply {
            collection.forEach { add(toJsonElement(it)) }
        },
    )

    fun put(value: Any?): KmpJsonArray = apply { list.add(toJsonElement(value)) }
    fun put(value: Int): KmpJsonArray = apply { list.add(JsonPrimitive(value)) }
    fun put(value: Long): KmpJsonArray = apply { list.add(JsonPrimitive(value)) }
    fun put(value: Double): KmpJsonArray = apply { list.add(JsonPrimitive(value)) }
    fun put(value: Boolean): KmpJsonArray = apply { list.add(JsonPrimitive(value)) }

    fun put(index: Int, value: Any?): KmpJsonArray = apply {
        require(index >= 0) { "Negative index: $index" }
        while (list.size <= index) list.add(JsonNull)
        list[index] = toJsonElement(value)
    }
    fun put(index: Int, value: Int): KmpJsonArray = put(index, value as Any)
    fun put(index: Int, value: Long): KmpJsonArray = put(index, value as Any)

    fun length(): Int = list.size

    fun isNull(index: Int): Boolean {
        val el = list.getOrNull(index)
        return el == null || el is JsonNull
    }

    fun opt(index: Int): Any? = unwrap(list.getOrNull(index))

    fun optString(index: Int, fallback: String = ""): String {
        val el = list.getOrNull(index) ?: return fallback
        if (el is JsonNull) return fallback
        return (el as? JsonPrimitive)?.contentOrNull ?: el.toString()
    }

    fun getString(index: Int): String = optString(index)

    fun optInt(index: Int, fallback: Int = 0): Int {
        val p = list.getOrNull(index) as? JsonPrimitive ?: return fallback
        return p.intOrNull ?: p.longOrNull?.toInt() ?: p.doubleOrNull?.toInt() ?: fallback
    }

    fun optLong(index: Int, fallback: Long = 0L): Long {
        val p = list.getOrNull(index) as? JsonPrimitive ?: return fallback
        return p.longOrNull ?: p.doubleOrNull?.toLong() ?: fallback
    }

    fun optDouble(index: Int, fallback: Double = Double.NaN): Double {
        val p = list.getOrNull(index) as? JsonPrimitive ?: return fallback
        return p.doubleOrNull ?: fallback
    }

    fun optBoolean(index: Int, fallback: Boolean = false): Boolean {
        val p = list.getOrNull(index) as? JsonPrimitive ?: return fallback
        return p.booleanOrNull ?: fallback
    }

    fun optJSONObject(index: Int): KmpJsonObject? {
        val obj = list.getOrNull(index) as? JsonObject ?: return null
        return KmpJsonObject(LinkedHashMap(obj))
    }

    fun getJSONObject(index: Int): KmpJsonObject =
        optJSONObject(index) ?: throw IllegalArgumentException("No JSONObject at $index")

    fun optJSONArray(index: Int): KmpJsonArray? {
        val arr = list.getOrNull(index) as? JsonArray ?: return null
        return KmpJsonArray(ArrayList(arr))
    }

    internal fun toJsonArray(): JsonArray = JsonArray(list)

    override fun toString(): String = toJsonArray().toString()

    companion object {
        private fun parseArray(raw: String): ArrayList<JsonElement> {
            val el = kmpJson.parseToJsonElement(raw)
            require(el is JsonArray) { "Expected JSON array" }
            return ArrayList(el)
        }
    }
}

private fun toJsonElement(value: Any?): JsonElement = when (value) {
    null, JsonNull -> JsonNull
    is JsonElement -> value
    is KmpJsonObject -> value.toJsonObject()
    is KmpJsonArray -> value.toJsonArray()
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Collection<*> -> JsonArray(value.map { toJsonElement(it) })
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJsonElement(v) })
    else -> JsonPrimitive(value.toString())
}

private fun unwrap(el: JsonElement?): Any? = when (el) {
    null, is JsonNull -> null
    is JsonObject -> KmpJsonObject(LinkedHashMap(el))
    is JsonArray -> KmpJsonArray(ArrayList(el))
    is JsonPrimitive -> when {
        el.isString -> el.content
        el.booleanOrNull != null -> el.booleanOrNull
        el.longOrNull != null -> el.longOrNull
        el.doubleOrNull != null -> el.doubleOrNull
        else -> el.content
    }
}
