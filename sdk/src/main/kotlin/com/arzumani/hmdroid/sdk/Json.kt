package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

open class ProtocolException(message: String) : Exception(message)

internal fun parseObject(bytes: ByteArray): JsonObject = try {
    Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
        ?: throw ProtocolException("Expected JSON object")
} catch (_: Exception) { throw ProtocolException("Invalid JSON object") }

internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content

internal fun JsonObject.integer(key: String): Long? = (get(key) as? JsonPrimitive)
    ?.takeIf { !it.isString && it.content.matches(Regex("-?(0|[1-9][0-9]*)")) }?.longOrNull

internal fun jsonBody(vararg fields: Pair<String, String>): JsonObject =
    JsonObject(fields.associate { it.first to JsonPrimitive(it.second) })

/** A document or operation violates the pinned contract; contains no input values. */
class ContractException(message: String) : ProtocolException(message)

internal fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.objects(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.map { it as? JsonObject ?: throw ProtocolException("Expected object row") }
        ?: throw ProtocolException("Expected array")
internal fun routeSegment(value: String): String {
    require(value.matches(Regex("[A-Za-z0-9._-]{1,64}")) && value !in listOf(".", "..")) { "Invalid path segment" }
    return value
}
