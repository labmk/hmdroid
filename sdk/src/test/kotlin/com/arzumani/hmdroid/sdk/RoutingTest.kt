package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Instant

class RoutingTest {
    private fun client(mock: MockHmc, user: String = "alice") = HmcClient(mock.origin).also { it.login(user, "$user-pass") }
    private fun text(value: String) = value.toByteArray()

    @Test fun searchResolveAndEmptyQuery(): Unit = MockHmc().use { mock ->
        val client = client(mock)
        val delivered = client.ingest("example.txt", "text/plain", text("invented sdk search"), JsonPrimitive("auto"))
        val uri = delivered["receipts"]!!.jsonArray.first().jsonObject.text("uri")!!
        assertEquals(uri, client.resolve(uri).text("uri"))
        assertEquals("note", client.search("note").text("q"))
        assertEquals(400, assertThrows(HttpException::class.java) { client.search("") }.status)
    }

    @Test fun multipartMetadataCannotInjectHeaders(): Unit = MockHmc().use { mock ->
        val client = client(mock)
        assertThrows(IllegalArgumentException::class.java) { client.ingest("bad\r\nX-Header: yes", "text/plain", text("fake")) }
        assertThrows(IllegalArgumentException::class.java) { client.ingest("example.txt", "text/plain\r\nX: bad", text("fake")) }
    }

    @Test fun personApiPreservesStructured502() {
        val store = SessionStore()
        val client = HmcClient(URI("https://test.invalid"), Transport {
            WireResponse(502, text("{\"error\":\"app refused\",\"display\":\"synthetic\"}"))
        }, store)
        store.grant = Grant("invented", "invented", Instant.now().epochSecond + 900)
        val error = assertThrows(HttpException::class.java) { client.api("PATCH", "people/alice", jsonBody("display" to "synthetic")) }
        assertEquals(502, error.status)
        assertEquals("synthetic", parseObject(error.responseBody).text("display"))
        assertFalse(error.toString().contains("synthetic"))
    }
}
