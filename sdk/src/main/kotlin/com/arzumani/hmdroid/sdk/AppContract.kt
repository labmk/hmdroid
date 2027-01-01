package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class ContractVersion(val major: Int, val minor: Int) {
    companion object {
        val PINNED = ContractVersion(2, 36)
        fun parse(value: String): ContractVersion {
            if (!value.matches(Regex("[0-9]+\\.[0-9]+"))) throw ProtocolException("Invalid contract version")
            val parts = value.split('.').map { it.toIntOrNull() ?: throw ProtocolException("Invalid contract version") }
            return ContractVersion(parts[0], parts[1])
        }
    }
}

internal fun origin(value: URI): URI {
    require(value.scheme in listOf("http", "https") && !value.host.isNullOrEmpty()
        && value.userInfo == null && value.query == null && value.fragment == null
        && value.path in listOf("", "/")) { "Expected HTTP(S) origin without credentials or path" }
    return URI("${value.scheme}://${value.rawAuthority}/")
}

internal fun relative(base: URI, path: String): URI {
    require(path.isNotEmpty() && !path.startsWith('/') && !path.contains(Regex("[\\s\\\\?#:]"))) { "Unsafe relative route" }
    val decoded = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrElse { throw IllegalArgumentException("Invalid route encoding") }
    require(!decoded.contains(Regex("[\\s\\\\?#:%]")) && !decoded.startsWith('/')
        && decoded.split('/').none { it == ".." || it == "." }) { "Unsafe relative route" }
    val result = base.resolve(path)
    require(result.scheme == base.scheme && result.rawAuthority == base.rawAuthority
        && result.path.startsWith(base.path)) { "Route escapes base" }
    return result
}

/** Resolve a mounted resource or view action with an optional fixed query. */
internal fun resourcePath(base: URI, path: String): URI {
    val uri = URI(path)
    require(!uri.isAbsolute && uri.rawAuthority == null && uri.fragment == null)
    val safe = relative(base, uri.rawPath)
    return URI(safe.toASCIIString() + (uri.rawQuery?.let { "?$it" } ?: ""))
}

internal fun query(uri: URI, values: Map<String, String>): URI {
    if (values.isEmpty()) return uri
    val separator = when (uri.rawQuery) {
        null -> "?"
        "" -> ""
        else -> "&"
    }
    val encoded = values.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
    return URI(uri.toASCIIString() + separator + encoded)
}
internal fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

class AppContract private constructor(val document: JsonObject, val base: URI, val version: ContractVersion) {
    val app: String get() = document.text("app")!!
    fun route(path: String): URI = relative(base, path)

    companion object {
        private val appSchema = JsonSchema("hm-app.schema.json")
        fun parse(bytes: ByteArray, fetchedFrom: URI? = null): AppContract {
            val doc = parseObject(bytes)
            val base = fetchedFrom?.let { URI(it.toASCIIString().trimEnd('/') + "/") }
                ?: URI("https://contract.invalid" + (doc.text("base_path") ?: "/").trimEnd('/') + "/")
            require(base.scheme in listOf("http", "https") && base.host != null && base.userInfo == null
                && base.query == null && base.fragment == null && base.path.endsWith('/'))
            val version = ContractVersion.parse(doc.text("contract") ?: throw ProtocolException("Missing contract"))
            if (version.major != ContractVersion.PINNED.major) throw ProtocolException("Incompatible contract major")
            appSchema.validate(doc, version.minor > ContractVersion.PINNED.minor)
            val mount = base.path.removeSuffix("/").ifEmpty { "/" }
            doc.text("base_path")?.let { if (fetchedFrom != null && it != mount) throw ProtocolException("Contract mount mismatch") }
            return AppContract(doc, base, version)
        }
    }
}

/** Only the closed JSON Schema subset declared in the pinned schema is interpreted. */
internal class JsonSchema(resource: String, private val templates: Boolean = false) {
    private val root = parseObject(requireNotNull(javaClass.getResourceAsStream("/$resource")).use { it.readBytes() })
    fun validate(value: JsonElement, newerMinor: Boolean = false) = check(value, root, newerMinor, "document")

    private fun check(value: JsonElement, rule: JsonObject, newer: Boolean, path: String) {
        fun invalid(): Nothing = throw ProtocolException("Invalid contract field: $path")
        rule.text("\$ref")?.let { ref ->
            val target = root["\$defs"]!!.jsonObject[ref.substringAfterLast('/')]!!.jsonObject
            check(value, target, newer, path)
            if (ref == "#/\$defs/rel") try {
                val base = URI("https://contract.invalid/base/"); val route = value.jsonPrimitive.content.let { if (templates) it.replace("{id}", "item") else it }
                // Icons and view actions can declare a fixed query. Other endpoints take separate parameters.
                if (path == "document.icon" || templates && viewActionPath.matches(path)) resourcePath(base, route)
                else relative(base, route)
            }
            catch (_: IllegalArgumentException) { invalid() } catch (_: java.net.URISyntaxException) { invalid() }
            return
        }
        val types = when (val t = rule["type"]) {
            is JsonArray -> t.map { it.jsonPrimitive.content }
            is JsonPrimitive -> listOf(t.content)
            else -> emptyList()
        }
        if (types.isNotEmpty() && types.none { type -> when (type) {
            "null" -> value == JsonNull
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> value is JsonPrimitive && value.isString
            "boolean" -> value is JsonPrimitive && !value.isString && value.booleanOrNull != null
            "integer" -> value is JsonPrimitive && !value.isString && value.content.matches(Regex("-?(0|[1-9][0-9]*)"))
            "number" -> value is JsonPrimitive && !value.isString && value.doubleOrNull != null
            else -> false
        } }) invalid()
        (rule["enum"] as? JsonArray)?.let { if (value !in it) invalid() }
        rule.text("pattern")?.let { if (!Regex(it).containsMatchIn(value.jsonPrimitive.content)) invalid() }
        rule["minimum"]?.takeIf { value is JsonPrimitive && value != JsonNull }?.let { if (value.jsonPrimitive.content.toBigDecimal() < it.jsonPrimitive.content.toBigDecimal()) invalid() }
        if (value is JsonObject) {
            (rule["required"] as? JsonArray).orEmpty().forEach { if (it.jsonPrimitive.content !in value) invalid() }
            val props = rule["properties"] as? JsonObject ?: JsonObject(emptyMap())
            for ((key, entry) in value) {
                val child = props[key] as? JsonObject
                if (child != null) check(entry, child, newer, "$path.$key")
                else when (val other = rule["additionalProperties"]) {
                    is JsonObject -> check(entry, other, newer, "$path.$key")
                    else -> if (!newer && other == JsonPrimitive(false)) invalid()
                }
            }
        }
        if (value is JsonArray) (rule["items"] as? JsonObject)?.let { child ->
            value.forEachIndexed { index, entry -> check(entry, child, newer, "$path[$index]") }
        }
    }

    private companion object {
        val viewActionPath = Regex("""document\.entities\[\d+\]\.actions\[\d+\]\.path""")
    }
}
