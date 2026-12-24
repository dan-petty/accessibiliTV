package com.danielpetty.accessibilitv.connect

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Turns parsed JSON into plain maps, lists and values, the form that other JSON libraries understand. */
internal fun JsonElement.toPlain(): Any? = when (this) {
    is JsonObject -> mapValues { it.value.toPlain() }
    is JsonArray -> map { it.toPlain() }
    is JsonNull -> null
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull ?: content
}

internal fun Map<String, Any?>.toJson(): JsonObject = JsonObject(mapValues { it.value.toElement() })

private fun Any?.toElement(): JsonElement = when (this) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(entries.associate { it.key.toString() to it.value.toElement() })
    is Iterable<*> -> JsonArray(map { it.toElement() })
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}

/** Reads one JSON object from a model's answer, or null when it is anything else. */
internal fun parseObject(text: String): JsonObject? = try {
    (Json.parseToJsonElement(text) as? JsonObject)?.takeUnless { it.hasBareWords() }
} catch (e: SerializationException) {
    null
}

/** The parser lets values such as True or 6dB pass, which are not JSON and which other programs refuse. */
private fun JsonElement.hasBareWords(): Boolean = when (this) {
    is JsonObject -> values.any { it.hasBareWords() }
    is JsonArray -> any { it.hasBareWords() }
    is JsonPrimitive -> !isString && !UNQUOTED.matches(content)
}

private val UNQUOTED = Regex("null|true|false|-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
