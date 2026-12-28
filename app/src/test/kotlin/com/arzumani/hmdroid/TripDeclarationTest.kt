package com.arzumani.hmdroid

import com.arzumani.hmdroid.sdk.ViewsDocument
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TripDeclarationTest {
    private fun fixture(name: String) = Json.parseToJsonElement(File("../docs/fixtures/$name.json").readText()).jsonObject
    private fun declaration(): TripDeclaration {
        val tools = fixture("hmtrip-tools-views")
        val trip = fixture("hmtrip-trip-lifecycle")
        val pass = fixture("hmtrip-pass-cards")["entity"]!!
        val views = JsonObject(tools + ("entities" to JsonArray(listOf(trip) + tools.objects("entities").drop(1) + pass)))
        return TripDeclaration(ViewsDocument.parse(views.toString().toByteArray(), app = "hmtrip"))
    }
    @Test fun publishedToolsDecodeAndKeepTheirDeclaredRoutesAndForms() {
        val d = declaration()
        val trip = buildJsonObject { put("id", "t1"); put("archived", false) }
        assertEquals("api/hm/trips", d.start!!.word("path"))
        assertEquals("api/hm/trips/{id}/ai", d.action(trip, "ai")!!.word("path"))
        assertTrue(d.action(trip, "ai")!!.objects("form").any { it.word("type") == "file" })
        assertEquals("api/hm/trips/{id}", d.archive(trip)!!.word("path"))
        assertTrue(d.searchable("record")); assertTrue(d.searchable("document"))
        assertFalse(d.searchable("trip")); assertFalse(d.filtered("unknown"))
    }
    @Test fun missingPassesAndCoordinatesNeverInventCapabilities() {
        val d = declaration()
        val file = buildJsonObject { put("path", "kit?trip=t1"); put("name", "trip.pdf"); put("mime", "application/pdf") }
        val trip = buildJsonObject { put("id", "t1"); put("kit", file); put("passes", JsonNull) }
        assertEquals(listOf(file), d.files(trip, "kit"))
        assertTrue(d.files(trip, "passes").isEmpty()); assertTrue(d.files(trip, "unknown").isEmpty())
        assertFalse(d.map(listOf(buildJsonObject { put("title", "No location") })))
        assertTrue(d.map(listOf(buildJsonObject { put("where", buildJsonObject { put("lat", 50); put("lon", 10) }) })))
    }
    @Test fun bookingImportNeedsBothDeclarationsAndBindsTheSelectedTrip() {
        val d = declaration()
        val trip = buildJsonObject { put("id", "t1") }
        assertNull(d.importTarget(buildJsonObject {}, trip))
        assertNull(d.importTarget(buildJsonObject { put("ingest", buildJsonObject { put("into", JsonArray(listOf(JsonPrimitive("trip")))) }) }, trip))
        val contract = buildJsonObject { put("ingest", buildJsonObject { put("into", JsonArray(listOf(JsonPrimitive("trip")))); put("hints", JsonArray(listOf(JsonPrimitive("booking")))) }) }
        val target = d.importTarget(contract, trip)!!.single().jsonObject
        assertEquals("hmtrip", target.word("app")); assertEquals("booking", target.word("hint")); assertEquals("hm://hmtrip/trip/t1", target.word("into"))
    }
}
