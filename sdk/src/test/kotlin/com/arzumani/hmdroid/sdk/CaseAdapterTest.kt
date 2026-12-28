package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Path

class CaseAdapterTest {
    private fun manifest(): JsonObject {
        val contract = Path.of(System.getProperty("hmdroid.root"), "contract").toFile().listFiles()!!.single { it.isDirectory }
        return parseObject(contract.resolve("sdk-cases.json").readBytes())
    }
    private fun alteredStep(step: JsonObject): JsonObject {
        val doc = manifest()
        val case = JsonObject(doc["cases"]!!.jsonArray.first().jsonObject + ("steps" to JsonArray(listOf(step))))
        return JsonObject(doc + ("cases" to JsonArray(listOf(case))))
    }
    @Test fun unknownOperationFails() {
        val doc = alteredStep(buildJsonObject { put("op", "pretend") })
        assertThrows(IllegalStateException::class.java) { SharedCaseRun.validate(doc) }
    }
    @Test fun unknownMatcherFails() {
        val doc = alteredStep(buildJsonObject {
            put("op", "me")
            put("expect", buildJsonObject { put("result", buildJsonObject { put("\$pretend", 1) }) })
        })
        assertThrows(IllegalStateException::class.java) { SharedCaseRun.validate(doc) }
        assertThrows(IllegalStateException::class.java) {
            SharedCaseRun.matches(buildJsonObject { put("\$pretend", 1) }, JsonPrimitive(1))
        }
    }
    @Test fun matchersKeepTypesKeysAndArrayBoundaries() {
        fun match(w: String, g: String) = SharedCaseRun.matches(Json.parseToJsonElement(w), Json.parseToJsonElement(g))
        assertFalse(match("1", "\"1\""))
        assertFalse(match("true", "1"))
        assertFalse(match("{\"a\":null}", "{}"))
        assertFalse(match("[1]", "[1,2]"))
        assertTrue(match("{\"a\":1}", "{\"a\":1,\"extra\":2}"))
        assertFalse(match("{\"\$type\":\"integer\"}", "true"))
        assertTrue(match("{\"\$min\":1,\"\$max\":2}", "2"))
        assertFalse(match("{\"\$min\":1,\"\$max\":2}", "3"))
        assertTrue(match("{\"\$has\":{\"a\":1}}", "[{\"a\":1,\"b\":2}]"))
    }
}
