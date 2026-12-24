package com.danielpetty.accessibilitv.core.assistant

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Builds the narrow kind of JSON Schema that strict tool use accepts: every field listed as required, no extra fields,
 * and "null" for "leave this as it is". Strict mode ignores or refuses numeric limits, so limits are stated in words
 * here and enforced again when the values are used.
 */
internal fun strictObject(fields: JsonObjectBuilder.() -> Unit): JsonObject {
    val properties = buildJsonObject(fields)
    return buildJsonObject {
        put("type", "object")
        put("properties", properties)
        putJsonArray("required") { properties.keys.forEach { add(it) } }
        put("additionalProperties", false)
    }
}

internal fun JsonObjectBuilder.field(name: String, type: String, description: String, optional: Boolean = false) =
    putJsonObject(name) {
        if (optional) putJsonArray("type") { add(type); add("null") } else put("type", type)
        put("description", description)
    }

internal fun JsonObjectBuilder.choice(name: String, options: List<String>, description: String, optional: Boolean = false) =
    putJsonObject(name) {
        if (optional) {
            putJsonArray("anyOf") {
                addJsonObject {
                    put("type", "string")
                    putJsonArray("enum") { options.forEach { add(it) } }
                }
                addJsonObject { put("type", "null") }
            }
        } else {
            put("type", "string")
            putJsonArray("enum") { options.forEach { add(it) } }
        }
        put("description", description)
    }

/** Reads model output. Anything missing, null or of the wrong type comes back as null and is never guessed at. */
internal fun JsonObject.text(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull?.trim()?.ifEmpty { null }

internal fun JsonObject.number(name: String): Double? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

internal fun JsonObject.flag(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.booleanOrNull
