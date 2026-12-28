package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

fun HmcClient.personApi(): PersonApi = PersonApi(this)

/** The person's own routes and the one update Attention offers. Settings, People and the rest of the
 * administration are HMC's web pages (docs/architecture.md). They share HmcClient's Bearer renewal and error handling. */
class PersonApi internal constructor(private val client: HmcClient) {
    private fun get(path: String, parameters: Map<String, String> = emptyMap()): JsonObject =
        client.api("GET", path, parameters = parameters) ?: throw ProtocolException("Missing person response")
    private fun write(method: String, path: String, body: JsonObject? = null): JsonObject =
        client.api(method, path, body) ?: throw ProtocolException("Missing person response")
    fun account(): JsonObject = get("account")
    fun setEmail(email: String): JsonObject = write("PATCH", "account", jsonBody("email" to email))
    /** How app icons are drawn for this person (contract 2.34). Read `GET apps` again afterwards. */
    fun setStyle(style: String): JsonObject = write("PATCH", "account", jsonBody("style" to style))
    fun changePassphrase(current: String, replacement: String): SessionInfo = client.changePassphrase(current, replacement)
    fun attention(): JsonObject = get("attention")
    fun acknowledge(key: String, reason: String = "", dismiss: Boolean = false): JsonObject = write("POST", "attention/ack", JsonObject(jsonBody("key" to key, "reason" to reason) + if (dismiss) mapOf("dismiss" to JsonPrimitive(true)) else emptyMap()))
    fun updateHmc(tag: String): JsonObject = write("POST", "system/update", jsonBody("tag" to tag))
    fun opsRun(app: String, action: String, tag: String? = null, choices: JsonObject? = null, confirm: String? = null): JsonObject {
        require(action in setOf("update", "refresh", "rollback", "restart")) { "Unknown operation" }
        return write("POST", "ops/apps/${routeSegment(app)}/$action", buildJsonObject {
            tag?.let { put("tag", it) }; choices?.let { put("choices", it) }; confirm?.let { put("confirm", it) }
        })
    }
}
