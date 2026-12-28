package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.net.URI

class ContractTest {
    private val base = URI("https://hmc.example/demo/")
    private val document = jsonBody("contract" to "2.${ContractVersion.PINNED.minor}", "app" to "demo", "version" to "0.01.0",
        "health" to "healthz", "base_path" to "/demo")
    private fun parse(changes: Map<String, JsonElement> = emptyMap()): AppContract =
        AppContract.parse(JsonObject(document + ("settings" to JsonArray(emptyList())) + changes).toString().toByteArray(), base)

    @Test fun validatesAndResolvesMountedContract() {
        assertEquals(URI("https://hmc.example/demo/healthz"), parse().route("healthz"))
    }

    @Test fun additiveMinorIgnoresUnknownButValidatesKnownFields() {
        assertEquals(ContractVersion.PINNED.minor + 1, parse(mapOf("contract" to JsonPrimitive("2.${ContractVersion.PINNED.minor + 1}"), "future" to JsonPrimitive(true))).version.minor)
        assertThrows(ProtocolException::class.java) { parse(mapOf("contract" to JsonPrimitive("2.${ContractVersion.PINNED.minor + 1}"), "app" to JsonPrimitive(42))) }
    }

    @TestFactory fun unsafeRoutes() = listOf("/health", "https://evil.example/", "../up", "a/../../up", "a b",
        "//evil.example/", "a\\b", "%2e%2e/up", "a/%2e%2e/up", "%252e%252e/up", "a?token=x", "health/{id}").map { route ->
        dynamicTest("reject unsafe route $route") {
            assertThrows(ProtocolException::class.java) { parse(mapOf("health" to JsonPrimitive(route))) }
        }
    }
    @Test fun validatesNestedTypesAndMinimum() {
        val bad = buildJsonObject { put("url", "ingest"); put("accepts", JsonArray(listOf(JsonPrimitive("text/plain")))); put("max_bytes", 0) }
        assertThrows(ProtocolException::class.java) { parse(mapOf("ingest" to bad)) }
    }
    @Test fun rejectsNonObjectJson() {
        assertThrows(ProtocolException::class.java) { AppContract.parse("[]".toByteArray(), base) }
    }

    @Test fun anIconCarriesItsVersionAndStaysInTheApp() {
        parse(mapOf("icon" to JsonPrimitive("static/icon.svg?v=c10838c11b")))
        listOf("../icon.svg?v=1", "https://example.com/icon.svg", "/icon.svg?v=1", "static/icon.svg#a", "static/%2e%2e/icon.svg?v=1").forEach { icon ->
            assertThrows(ProtocolException::class.java) { parse(mapOf("icon" to JsonPrimitive(icon))) }
        }
        assertThrows(ProtocolException::class.java) { parse(mapOf("health" to JsonPrimitive("healthz?v=1"))) }
    }
}
