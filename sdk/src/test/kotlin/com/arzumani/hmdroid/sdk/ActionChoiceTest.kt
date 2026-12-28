package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.URI

class ActionChoiceTest {
    private fun document() = ViewsDocument.parse("""{"schema":"hm-views/1","entities":[{"kind":"note","title":{"en":"Notes"},"list":{"path":"api/notes","filters":[{"key":"album","label":{"en":"Albums"},"path":"api/albums"}]},"detail":{"path":"api/notes/{id}"},"fields":[{"key":"title","type":"text","role":"title"}],"layouts":["list"],"actions":[{"id":"new","label":{"en":"New"},"method":"POST","path":"api/notes","form":[{"key":"title","type":"string","label":"Title"}]},{"id":"edit","label":{"en":"Edit"},"method":"PATCH","path":"api/notes/{id}","form":[]}]}]}""".toByteArray())
    @Test fun entityCreationCarriesTheSelectedDeclaredChoice() {
        var sent: WireRequest? = null
        val client = ViewsClient(AppClient.standalone(URI("https://fixture.invalid/demo/"), transport = Transport { sent = it; WireResponse(201, """{"id":"new","title":"Invented"}""".toByteArray()) }), document())
        client.act("note", "new", form = buildJsonObject { put("title", "Invented") }, filters = mapOf("album" to "chosen"))
        val request = requireNotNull(sent)
        assertEquals("album=chosen", request.uri.rawQuery)
        assertEquals("/demo/api/notes", request.uri.path)
        assertEquals("Invented", Json.parseToJsonElement(request.body!!.toString(Charsets.UTF_8)).jsonObject["title"]!!.jsonPrimitive.content)
    }
    @Test fun wrongChoiceOrItemScopeNeverSendsAWritingRequest() {
        var writes = 0
        val client = ViewsClient(AppClient.standalone(URI("https://fixture.invalid/demo/"), transport = Transport { writes++; WireResponse(204, byteArrayOf()) }), document())
        assertThrows(ContractException::class.java) { client.act("note", "new", filters = mapOf("private" to "bad")) }
        assertThrows(ContractException::class.java) { client.act("note", "edit", id = "one", filters = mapOf("album" to "chosen")) }
        assertEquals(0, writes)
    }
}
