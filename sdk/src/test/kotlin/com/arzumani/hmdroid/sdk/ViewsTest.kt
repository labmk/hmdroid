package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest.dynamicTest
import java.net.URI

/** Platform decoder regressions supplement, never replace, the immutable shared cases. */
class ViewsTest {
    private val base = URI("https://fixture.invalid/demo/")
    private val field = parseObject("""{"key":"title","type":"text","role":"title"}""".toByteArray())
    private val entity = parseObject("""{"kind":"note","title":{"en":"Notes"},"list":{"path":"api/notes"},"detail":{"path":"api/notes/{id}"},"fields":[{"key":"title","type":"text","role":"title"}],"layouts":["list"]}""".toByteArray())
    private fun parse(e: JsonObject): ViewsDocument = ViewsDocument.parse(buildJsonObject {
        put("schema", "hm-views/1"); put("entities", JsonArray(listOf(e)))
    }.toString().toByteArray(), app = "demo", declaredKinds = setOf("note"))
    private fun content(e: JsonObject = entity, body: String): ViewsClient = ViewsClient(
        AppClient.standalone(base, transport = Transport { WireResponse(200, body.toByteArray()) }), parse(e))

    @TestFactory fun malformedDeclarationsFail(): List<org.junit.jupiter.api.DynamicTest> {
        fun with(key: String, value: JsonElement) = JsonObject(entity + (key to value))
        fun fields(vararg values: JsonObject) = with("fields", JsonArray(values.toList()))
        val invalid = listOf(
            "missing layouts" to JsonObject(entity - "layouts"),
            "wrong layouts type" to with("layouts", JsonPrimitive("list")),
            "nonstring layout" to with("layouts", JsonArray(listOf(JsonPrimitive(42)))),
            "missing field type" to fields(JsonObject(field - "type")),
            "repeated field" to fields(field, field),
            "wrong role type" to fields(JsonObject(field + ("type" to JsonPrimitive("number")))),
            "unsafe route" to with("list", jsonBody("path" to "../escape")),
            "list route with query" to with("list", jsonBody("path" to "api/notes?mode=all")),
            "undeclared kind" to with("kind", JsonPrimitive("secret")),
            "another app module" to with("layouts", JsonArray(listOf(JsonPrimitive("custom:other.board")))),
            "invalid detail template" to with("detail", jsonBody("path" to "api/{id}/{id}")),
            "filter shadows cursor" to with("list", buildJsonObject {
                put("path", "api/notes"); put("filters", JsonArray(listOf(jsonBody("key" to "after"))))
            }),
            "missing gallery role" to with("layouts", JsonArray(listOf(JsonPrimitive("gallery"))))
        )
        return invalid.map { (name, value) -> dynamicTest(name) { assertThrows(ContractException::class.java) { parse(value) } } }
    }

    @Test fun futureLayoutFallsBackToWebAndUnknownFieldsAreNotDrawn() {
        val e = JsonObject(entity + mapOf("layouts" to JsonArray(listOf(JsonPrimitive("future"))),
            "fields" to JsonArray(listOf(field, jsonBody("key" to "audio", "type" to "sound")))))
        assertEquals("web", parse(e).layout("note"))
        assertEquals(jsonBody("id" to "1", "title" to "Known"), content(e, """{"id":"1","title":"Known","audio":"ignored","private":"ignored"}""").detail("note", "1"))
    }
    @TestFactory fun malformedPagesFail() = listOf(
        """{"items":[{"id":"1","title":7}],"next":null}""",
        """{"items":[{"id":"1"},{"id":"1"}],"next":null}""",
        """{"items":[],"next":7}""",
        """{"items":[],"next":""}""",
        """{"items":[],"next":null,"private":true}""",
        """{"items":[]}"""
    ).mapIndexed { i, body -> dynamicTest("malformed page $i") { assertThrows(ProtocolException::class.java) { content(body = body).list("note") } } }
    @Test fun pageNoneRefusesPagination() {
        val e = JsonObject(entity + ("list" to jsonBody("path" to "api/notes", "page" to "none")))
        assertThrows(ProtocolException::class.java) { content(e, """{"items":[],"next":"again"}""").list("note") }
    }
    @TestFactory fun typedItemValues() = listOf(
        "number" to JsonPrimitive("7"), "bool" to JsonPrimitive(1), "date" to JsonPrimitive("2026-13"),
        "datetime" to JsonPrimitive("2026-01-01T00:00"), "image" to JsonPrimitive("../escape"),
        "video" to JsonPrimitive("https://elsewhere.invalid/video"),
        "geo" to buildJsonObject { put("lat", 91); put("lon", 0) },
        "ref" to JsonPrimitive("hm://demo/wrong/1"), "enum" to JsonPrimitive("unknown")
    ).map { (type, value) -> dynamicTest("reject wrong $type") {
        val extra = buildJsonObject {
            put("key", "value"); put("type", type)
            if (type == "ref") put("of", "note")
            if (type == "enum") put("choices", JsonArray(listOf(JsonPrimitive("known"))))
        }
        val e = JsonObject(entity + ("fields" to JsonArray(listOf(field, extra))))
        val body = buildJsonObject { put("id", "1"); put("value", value) }
        assertThrows(ProtocolException::class.java) { content(e, body.toString()).detail("note", "1") }
    } }
    @Test fun nullManyAndGeographicValuesRemainTyped() {
        val extra = buildJsonObject { put("key", "points"); put("type", "geo"); put("many", true) }
        val e = JsonObject(entity + ("fields" to JsonArray(listOf(field, extra))))
        val body = """{"id":"1","title":null,"points":[{"lat":-90,"lon":180},null]}"""
        assertEquals(parseObject(body.toByteArray()), content(e, body).detail("note", "1"))
    }

    @Test fun downloadableFilesKeepTheirQueryInsideTheAppMount() {
        val file = jsonBody("key" to "kit", "type" to "file")
        val e = JsonObject(entity + ("fields" to JsonArray(listOf(field, file))))
        fun item(path: String) = buildJsonObject {
            put("id", "1")
            put("kit", jsonBody("path" to path, "mime" to "application/pdf", "name" to "Trip kit.pdf"))
        }
        val data = item("api/trips/1/kit?lang=en&name=Trip%20kit")
        assertEquals(data, content(e, data.toString()).detail("note", "1"))
        for (path in listOf("../kit?lang=en", "//elsewhere.invalid/kit?lang=en", "kit?lang=en#part")) {
            assertThrows(ProtocolException::class.java) { content(e, item(path).toString()).detail("note", "1") }
        }
    }

    @Test fun itemActionKeepsItsFixedQueryAndUsesNoDeleteBody() {
        fun declaration(path: String) = JsonObject(entity + ("actions" to buildJsonArray {
            add(buildJsonObject {
                put("id", "delete_device")
                put("method", "DELETE")
                put("path", path)
                put("label", buildJsonObject { put("en", "Delete on device") })
            })
        }))
        val app = AppClient.standalone(base, transport = Transport { request ->
            assertEquals(URI("https://fixture.invalid/demo/api/notes/12?device=true"), request.uri)
            assertEquals("DELETE", request.method)
            assertNull(request.body)
            WireResponse(204, ByteArray(0))
        })
        val views = ViewsClient(app, parse(declaration("api/notes/{id}?device=true")))
        assertNull(views.act("note", "delete_device", id = "12"))
        for (path in listOf("../notes/{id}?device=true", "api/notes?item={id}", "api/notes/{id}#device")) {
            assertThrows(ContractException::class.java) { parse(declaration(path)) }
        }
    }

    @Test fun fieldFilterMayMatchOneReferenceInAManyField() {
        fun declaration(type: String) = JsonObject(entity + mapOf(
            "fields" to buildJsonArray {
                add(field)
                add(buildJsonObject {
                    put("key", "who")
                    put("type", type)
                    put("many", true)
                    if (type == "ref") put("of", "note")
                })
            },
            "list" to buildJsonObject {
                put("path", "api/notes")
                put("filters", buildJsonArray { add(jsonBody("key" to "who")) })
            }
        ))
        val body = """{"items":[{"id":"1","who":["hm://demo/note/2","hm://demo/note/3"]}],"next":null}"""
        val app = AppClient.standalone(base, transport = Transport { request ->
            assertEquals("who=3", request.uri.rawQuery)
            WireResponse(200, body.toByteArray())
        })
        assertEquals(parseObject(body.toByteArray()), ViewsClient(app, parse(declaration("ref"))).list("note", filters = mapOf("who" to "3")))
        assertThrows(ContractException::class.java) { parse(declaration("bool")) }
    }
}
