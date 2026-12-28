package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.io.IOException
import java.time.Duration

/** A caller may explicitly display/store this once. No generated toString, equality or copy. */
class ShownSecret(private val value: String) {
    fun reveal(): String = value
}
class CreatedApiToken(val metadata: JsonObject, val text: ShownSecret)

/**
 * The administrator's side of the shared cases. The app has none of these calls: administration is
 * HMC's web pages (docs/architecture.md). The cases still need someone to change a person's level.
 */
class AdminApi(private val client: HmcClient) {
    private fun get(path: String, parameters: Map<String, String> = emptyMap()): JsonObject =
        client.api("GET", path, parameters = parameters) ?: throw ProtocolException("Missing person response")
    private fun write(method: String, path: String, body: JsonObject? = null): JsonObject =
        client.api(method, path, body) ?: throw ProtocolException("Missing person response")
    private fun personPath(handle: String) = "people/${routeSegment(handle)}"
    fun people(): JsonObject = get("people")
    fun person(handle: String): JsonObject = get(personPath(handle))
    fun createPerson(handle: String, passphrase: String, display: String? = null, isAdmin: Boolean? = null): JsonObject =
        write("POST", "people", buildJsonObject {
            put("handle", handle); put("passphrase", passphrase)
            display?.let { put("display", it) }; isAdmin?.let { put("is_admin", it) }
        })
    fun updatePerson(handle: String, changes: JsonObject): JsonObject {
        require(changes.keys.all { it in setOf("display", "email", "is_admin", "disabled") }) { "Unknown person field" }
        return write("PATCH", personPath(handle), changes)
    }
    fun setAccess(handle: String, levels: JsonObject? = null, links: JsonObject? = null): JsonObject =
        write("PUT", personPath(handle) + "/access", buildJsonObject {
            levels?.let { put("levels", it) }; links?.let { put("links", it) }
        })
    fun setPassphrase(handle: String, passphrase: String): JsonObject =
        write("POST", personPath(handle) + "/passphrase", jsonBody("passphrase" to passphrase))
    fun resetPassphrase(handle: String): ShownSecret {
        val b = write("POST", personPath(handle) + "/passphrase", buildJsonObject { put("reset", true) })
        return ShownSecret(b.text("passphrase")?.takeIf { it.isNotEmpty() } ?: throw ProtocolException("Missing passphrase"))
    }
    fun settingsSchema(): JsonObject = get("settings/schema")
    fun settingsConfig(): JsonObject = get("settings/config")
    fun putSettings(values: JsonObject): JsonObject = write("PUT", "settings/config", JsonObject(values.mapValues {
        buildJsonObject { put("value", it.value) }
    }))
    fun system(): JsonObject = get("system")
    fun createToken(name: String, scopes: List<String>): CreatedApiToken {
        val b = write("POST", "api-tokens", buildJsonObject {
            put("name", name); put("scopes", JsonArray(scopes.map(::JsonPrimitive)))
        })
        val text = b.text("token")?.takeIf { it.isNotEmpty() } ?: throw ProtocolException("Missing token text")
        return CreatedApiToken(JsonObject(b - "token"), ShownSecret(text))
    }
    fun setTokenScopes(id: Long, scopes: List<String>): JsonObject {
        require(id > 0)
        return write("PUT", "api-tokens/$id/scopes", buildJsonObject { put("scopes", JsonArray(scopes.map(::JsonPrimitive))) })
    }
    fun revokeToken(id: Long): JsonObject {
        require(id > 0)
        return write("DELETE", "api-tokens/$id")
    }
    fun opsApps(): JsonObject = get("ops/apps")
    fun operations(app: String): JsonObject = get("ops/apps/${routeSegment(app)}/operations")
    fun operation(app: String, op: Long): JsonObject {
        require(op > 0)
        return get("ops/apps/${routeSegment(app)}/operations/$op")
    }
    /** Bounded polling between transport-bounded calls; stops on interruption or any finished state. */
    fun opsWait(app: String, op: Long, timeout: Duration = Duration.ofSeconds(30), pollInterval: Duration = Duration.ofMillis(250)): JsonObject {
        require(!timeout.isNegative && !timeout.isZero && timeout <= Duration.ofMinutes(10))
        require(pollInterval >= Duration.ofMillis(1) && pollInterval <= timeout)
        val started = System.nanoTime()
        val budget = timeout.toNanos()
        while (System.nanoTime() - started < budget) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Operation polling interrupted")
            val b = operation(app, op)
            val finished = b["finished"] ?: throw ProtocolException("Missing operation finish state")
            if (finished != JsonNull) {
                if ((b.integer("finished") ?: 0) <= 0) throw ProtocolException("Invalid operation finish time")
                return b
            }
            val remaining = budget - (System.nanoTime() - started)
            if (remaining <= 0) break
            try { java.util.concurrent.TimeUnit.NANOSECONDS.sleep(minOf(pollInterval.toNanos(), remaining)) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw java.io.InterruptedIOException("Operation polling interrupted") }
        }
        throw IOException("Operation polling deadline exceeded")
    }
    fun auditEvents(parameters: Map<String, String> = emptyMap()): JsonObject {
        val b = get("audit/events", parameters)
        b.objects("events")
        val next = b["next"] ?: throw ProtocolException("Missing audit cursor")
        if (next != JsonNull && (b.integer("next") ?: 0) < 1) throw ProtocolException("Invalid audit cursor")
        return b
    }
    fun auditAll(parameters: Map<String, String> = emptyMap()): List<JsonObject> {
        val all = mutableListOf<JsonObject>(); val seen = mutableSetOf<Long>(); var args = parameters
        repeat(10_000) {
            val b = auditEvents(args); all.addAll(b.objects("events"))
            if (b["next"] == JsonNull) return all
            val next = b.integer("next")!!
            if (!seen.add(next)) throw ContractException("Repeated pagination cursor")
            args = parameters + ("before" to next.toString())
        }
        throw ContractException("Pagination limit exceeded")
    }
}
