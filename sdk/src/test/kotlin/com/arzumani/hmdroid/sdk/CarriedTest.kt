package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.URI

class CarriedTest {
    @TempDir lateinit var root: File
    private val base = URI("https://fixture.invalid/demo/")
    private fun account(name: String = "alice", origin: URI = URI("https://fixture.invalid/")) = CarriedAccount(root, origin, name)
    /** A cold start: nothing read before is remembered. */
    private fun store(): CarriedStore { CarriedAccount.forgetCached(); return account().app("demo") }
    private fun obj(value: String) = parseObject(value.toByteArray())
    private fun resource(bytes: ByteArray, optional: Boolean = false) = buildJsonObject {
        put("path", "files/document"); put("sha256", digest(bytes)); put("bytes", bytes.size); put("mime", "application/pdf"); put("optional", optional)
    }
    private fun change(id: String = "1", revision: Long = 1, title: String = "Old", resources: List<JsonObject> = emptyList()): JsonObject = buildJsonObject {
        put("uri", "hm://demo/note/$id"); put("rev", revision); put("item", jsonBody("id" to id, "title" to title)); put("resources", JsonArray(resources))
    }
    private fun page(revision: Long = 1, scope: String = "scope", next: String? = null, vararg rows: JsonObject) = buildJsonObject {
        put("as_of", revision); put("scope", scope); put("next", next?.let(::JsonPrimitive) ?: JsonNull); put("changes", JsonArray(rows.toList()))
    }
    private fun publish(store: CarriedStore = store(), vararg rows: JsonObject = arrayOf(change())) {
        store.pull({ _, _ -> page(rows.maxOfOrNull { it.integer("rev")!! } ?: 1, rows = rows) }, { error("Unexpected resource") })
    }
    private val edit = obj("""{"id":"edit","method":"PATCH","path":"notes/{id}","form":[{"key":"title","type":"string","label":"Title"}]}""")
    private val create = obj("""{"id":"create","method":"POST","path":"notes","form":[{"key":"title","type":"string","label":"Title"},{"key":"relative","type":"item","of":"note","label":"Relative"}]}""")
    private fun views(): ViewsDocument = ViewsDocument.parse("""{"schema":"hm-views/1","entities":[{"kind":"note","title":{"en":"Notes"},"list":{"path":"notes","search":true,"filters":[{"key":"missing","path":"trees","label":{"en":"Tree"}}]},"detail":{"path":"notes/{id}"},"layouts":["list"],"fields":[{"key":"title","type":"text","role":"title"}],"actions":[]}]}""".toByteArray(), app = "demo")
    private fun metadata(s: CarriedStore) { s.metadata(obj("""{"contract":{"sync":{"kinds":["note"]}}}""")) }
    private fun client(send: (WireRequest) -> WireResponse) = AppClient(base, Transport { error("Unexpected declaration read") }, send)
    private fun accepted(id: String? = null, rev: Long = 2, body: String = "{\"id\":\"1\",\"title\":\"New\"}") = WireResponse(200, body.toByteArray(),
        mapOf("ETag" to "\"$rev\"") + if (id == null) emptyMap() else mapOf("Location" to "hm://demo/note/$id"))

    @Test fun syncResourcesKeepTheirFixedQueryInsideTheAppMount() {
        val contract = AppContract.parse("""{"contract":"2.36","app":"demo","base_path":"/demo","version":"1.0.0","settings":[],"health":"healthz","entities":["note"],"views":"views","sync":{"url":"sync","kinds":["note"]}}""".toByteArray(), base)
        val bytes = "Invented tree graph".toByteArray()
        fun wire(path: String): SyncClient {
            val descriptor = JsonObject(resource(bytes) + ("path" to JsonPrimitive(path)))
            val response = page(rows = arrayOf(change(resources = listOf(descriptor))))
            return SyncClient(client { WireResponse(200, response.toString().toByteArray()) }.withCarriedContract(contract))
        }
        val path = "api/graph?tree=3"
        val store = store()
        store.pull({ since, after -> wire(path).page(since, after) }) { fetched ->
            assertEquals(path, fetched)
            bytes
        }
        assertArrayEquals(bytes, store.resource(path))
        for (invalid in listOf("../graph?tree=3", "//elsewhere.invalid/graph?tree=3", "api/graph?tree=3#part")) {
            assertThrows(ProtocolException::class.java) { wire(invalid).page() }
        }
    }

    /** The date field names the day; the carried files say when within it. */
    @Test fun photosOfOneDayFollowTheirCaptureTimeAcrossPages() {
        val s = store()
        fun photo(id: String, day: String, at: String?) = buildJsonObject {
            put("uri", "hm://demo/photo/$id"); put("rev", 1); put("item", jsonBody("id" to id, "title" to "p$id", "date" to day))
            put("resources", JsonArray(at?.let { listOf(buildJsonObject { put("path", "p/$id"); put("sha256", id.padStart(64, '0')); put("bytes", 1); put("optional", true); put("at", it) }) }.orEmpty()))
        }
        val photoViews = ViewsDocument.parse("""{"schema":"hm-views/1","entities":[{"kind":"photo","title":{"en":"Photos"},"list":{"path":"photos","order":true},"detail":{"path":"photos/{id}"},"fields":[{"key":"title","type":"text","role":"title"},{"key":"date","type":"date","role":"date"}],"layouts":["list"],"actions":[]}]}""".toByteArray())
        s.pull({ _, _ -> page(rows = arrayOf(photo("2", "2026-05-01", "2026-05-01T09:00:00"), photo("10", "2026-05-01", "2026-05-01T18:00:00"), photo("9", "2026-05-01", null),
            photo("3", "2026-05-02", "2026-04-01T23:00:00"), photo("4", "2026-05-01", "2026-05-01T18:00:00"))) }, { ByteArray(1) })
        s.metadata(obj("""{"contract":{"sync":{"kinds":["photo"]}}}"""))
        val reader = CarriedReader(s, photoViews)
        val first = reader.list("photo", mapOf("limit" to "2"), emptyMap())!!
        val second = reader.list("photo", mapOf("limit" to "2", "after" to first.text("next")!!), emptyMap())!!
        val third = reader.list("photo", mapOf("limit" to "2", "after" to second.text("next")!!), emptyMap())!!
        assertEquals(listOf("3", "10"), first.objects("items").map { it.text("id") })
        assertEquals(listOf("4", "2", "9"), (second.objects("items") + third.objects("items")).map { it.text("id") })
    }

    /** hmobile#443: Cloudflare marks the tag weak when it compresses the answer. */
    @Test fun weakRevisionIsAcceptedAndSentOnce() {
        val s = store(); publish(s); val box = CarriedOutbox(s); var sent = 0
        box.enqueue("note", edit, "1", jsonBody("title" to "New"))
        val live = client { sent++; WireResponse(200, """{"id":"1","title":"New"}""".toByteArray(), mapOf("ETag" to "W/\"1118\"")) }
        box.drain(live); box.drain(live)
        assertEquals("sent", box.operations().single().text("state"))
        assertEquals(1118, (box.operations().single()["answer"] as JsonObject).integer("rev")); assertEquals(1, sent)
        for (bad in listOf("7", "\"7-gzip\"", "w/\"7\"", "\"\""))
            assertThrows(ProtocolException::class.java) { WireResponse(200, ByteArray(0), mapOf("ETag" to bad)).revision() }
        assertNull(WireResponse(200, ByteArray(0)).revision())
    }

    @Test fun interruptedWalkResumesAfterLastAcceptedPageAndKeepsPrevious() {
        val s = store(); publish(s)
        var calls = 0
        assertThrows(IOException::class.java) {
            s.pull({ since, cursor ->
                calls++; if (cursor == null) { assertEquals("1", since); page(2, next = "page2", rows = arrayOf(change("2",2,"Second"))) }
                else throw IOException()
            }, { error("resource") })
        }
        assertEquals("Old", s.change("hm://demo/note/1")!!["item"]!!.jsonObject.text("title"))
        val cold = store()
        cold.pull({ since, cursor -> assertNull(since); assertEquals("page2",cursor); page(2, rows = arrayOf(change("3",2,"Third"))) }, { error("resource") })
        assertEquals(3, cold.publication()!!["rows"]!!.jsonObject.size)
        assertEquals(2, calls)
    }
    @Test fun failedOrCorruptRequiredResourceNeverPublishesAndRetryNeedsNoPages() {
        val s = store(); publish(s)
        val bytes = "%PDF-invented".toByteArray()
        val original = s.publication()
        assertThrows(ProtocolException::class.java) { s.pull({_,_-> page(2, rows = arrayOf(change(revision=2,title="New",resources=listOf(resource(bytes))))) }, { "bad".toByteArray() }) }
        assertEquals(original, s.publication())
        s.pull({_,_-> error("All pages already journaled") }, { bytes })
        assertArrayEquals(bytes, s.resource("files/document"))
        File(s.directory,"blobs/${digest(bytes)}").writeText("corrupt")
        assertThrows(IllegalStateException::class.java) { s.resource("files/document") }
    }
    @Test fun onlyChangedContentIsANewGeneration() {
        val s = store(); val bytes = "invented".toByteArray(); val row = change(resources = listOf(resource(bytes)))
        s.pull({ _, _ -> page(rows = arrayOf(row)) }, { bytes })
        fun generation() = s.publication()!!.text("generation")
        val first = generation()
        s.pull({ _, _ -> page(2, rows = emptyArray()) }, { error("resource") })
        assertEquals(first, generation()); assertEquals(2L, s.publication()!!.integer("as_of"))
        File(s.directory, "blobs/${digest(bytes)}").writeText("corrupt")
        s.pull({ _, _ -> page(3, rows = emptyArray()) }, { bytes })
        val repaired = generation(); assertNotEquals(first, repaired)
        s.pull({ _, _ -> page(4, rows = arrayOf(change(revision = 4, title = "New", resources = listOf(resource(bytes))))) }, { error("resource") })
        assertNotEquals(repaired, generation())
    }
    @Test fun storageFailureLeavesPreviousPublication() {
        val s = store(); publish(s)
        val bytes = "invented".toByteArray()
        File(s.directory,"blobs").writeText("storage unavailable")
        assertThrows(Exception::class.java) { s.pull({_,_->page(2,rows=arrayOf(change(revision=2,resources=listOf(resource(bytes))))) }, {bytes}) }
        assertEquals(1L,s.publication()!!.integer("as_of"))
    }
    @Test fun scopeAndStaleCursorRestartSnapshotWithoutExposingPartialRows() {
        val s = store(); publish(s)
        var calls=0
        s.pull({since,_ -> when(++calls) {
            1 -> { assertEquals("1",since); page(3,"new",rows=arrayOf(change("2",3))) }
            else -> { assertNull(since); assertNotNull(s.change("hm://demo/note/1")); page(3,"new",rows=arrayOf(change("2",3))) }
        } }, {error("resource")})
        assertNull(s.change("hm://demo/note/1")); assertNotNull(s.change("hm://demo/note/2"))
        calls=0
        s.pull({ since,_ -> if (++calls==1) throw HttpException(410,ByteArray(0)) else { assertNull(since); page(4,"new") } },{error("resource")})
        assertTrue(s.publication()!!["rows"]!!.jsonObject.isEmpty())
    }
    @Test fun repeatedCursorAndTornWalkAreRejected() {
        val s=store(); publish(s)
        assertThrows(ProtocolException::class.java) { s.pull({_,_->page(2,next="same",rows=emptyArray())},{error("resource")}) }
        assertEquals(1L,s.publication()!!.integer("as_of"))
    }
    @Test fun identityIsolationRefusalAndSignoutAreDurable() {
        val s=store(); publish(s)
        assertNull(account("bob").app("demo").publication())
        assertNull(account(origin=URI("https://other.invalid/")).app("demo").publication())
        assertEquals(account().directory,account(origin=URI("https://FIXTURE.invalid:443/")).directory)
        assertThrows(HttpException::class.java) {s.pull({_,_->throw HttpException(403,ByteArray(0))},{error("resource")})}
        assertThrows(IllegalStateException::class.java){store().publication()}
        s.pull({since,_->assertNull(since);page(rows=arrayOf(change()))},{error("resource")})
        assertNotNull(s.publication())
        s.owner.wipe()
        assertNull(store().publication())
    }
    @Test fun localSearchAndUnvisitedDetailsUseNoTransportAndUnsupportedMembershipFallsBack() {
        val s=store(); publish(s,change("1",title="Unvisited document text"),change("2",title="Relative"));metadata(s)
        val reader=CarriedReader(s,views())
        assertEquals("Unvisited document text",reader.detail("note","1")!!.text("title"))
        assertEquals(1,reader.list("note",mapOf("q" to "DOCUMENT"),emptyMap())!!.objects("items").size)
        assertNull(reader.list("note",emptyMap(),mapOf("missing" to "tree")))
    }
    @Test fun heldEditAndDeleteKeepTheirReadRevisionAfterPublication() {
        val s=store();publish(s);metadata(s);val reader=CarriedReader(s,views())
        val held=reader.capture("note","1")
        s.pull({_,_->page(3,rows=arrayOf(change(revision=3,title="Remote")))},{error("resource")})
        reader.write("note",edit,"1",jsonBody("title" to "Mine"),draft=held)
        val deletion=obj("""{"id":"delete","method":"DELETE","path":"notes/{id}?device=true","form":[]}""")
        reader.write("note",deletion,"1",JsonObject(emptyMap()),draft=held)
        val cold=CarriedOutbox(store())
        assertEquals(listOf(1L,1L),cold.operations().map{it.integer("base")})
        val sent=mutableListOf<Pair<String,String?>>()
        cold.drain(client{request->
            if (request.method == "DELETE") {
                assertEquals(URI("https://fixture.invalid/demo/notes/1?device=true"), request.uri)
                assertNull(request.body)
            }
            sent+=request.method to request.headers["If-Match"]
            when(sent.size){
                1,3->WireResponse(412,"""{"rev":${sent.size+2},"current":{"id":"1","title":"Remote"}}""".toByteArray())
                2->{assertEquals("Mine",parseObject(request.body!!).text("title"));accepted(rev=4)}
                else->WireResponse(204,ByteArray(0),mapOf("ETag" to "\"6\""))
            }
        })
        assertEquals(listOf("PATCH" to "\"1\"","PATCH" to "\"3\"","DELETE" to "\"1\"","DELETE" to "\"5\""),sent)
        assertEquals(listOf("sent","sent"),cold.operations().map{it.text("state")})
    }
    @Test fun referenceTitlesStayInsideTheAuthorizedNamespaceAndFollowCreateAliases() {
        val s=store();publish(s);metadata(s);val reader=CarriedReader(s,views())
        assertEquals("Old",reader.referenceTitle("hm://demo/note/1"))
        for (uri in listOf("hm://other/note/1","hm://demo/unknown/1","hm://demo/note/missing",
            "https://demo/note/1","hm://demo/note/1?extra=1","hm://demo/note/1#fragment","hm://demo/note/1%2fextra"))
            assertNull(reader.referenceTitle(uri))
        val operation=reader.write("note",create,null,jsonBody("title" to "Pending relative"))
        val local=operation.text("local")!!
        assertEquals("Pending relative",reader.referenceTitle("hm://demo/note/$local"))
        reader.outbox.drain(client{accepted("confirmed",4)})
        assertEquals("Pending relative",reader.referenceTitle("hm://demo/note/$local"))
        assertEquals("Pending relative",reader.referenceTitle("hm://demo/note/confirmed"))
        s.refuse()
        assertNull(reader.referenceTitle("hm://demo/note/1"))
        assertNull(reader.referenceTitle("hm://demo/note/confirmed"))
    }
    @Test fun heldEditDoesNotAdoptAnEditAcceptedAfterItOpened() {
        val s=store();publish(s);metadata(s);val reader=CarriedReader(s,views())
        val held=reader.capture("note","1")
        reader.write("note",edit,"1",jsonBody("title" to "Later accepted"))
        reader.outbox.drain(client{accepted(rev=4,body="""{"id":"1","title":"Later accepted"}""")})
        val latest=reader.capture("note","1")
        assertEquals(4L,latest.revision);assertEquals("Later accepted",latest.item.text("title"))
        reader.write("note",edit,"1",jsonBody("title" to "Held draft"),draft=held)
        var attempt=0
        reader.outbox.drain(client{request->
            if(++attempt==1){assertEquals("\"1\"",request.headers["If-Match"])
                WireResponse(412,"""{"rev":4,"current":{"id":"1","title":"Later accepted"}}""".toByteArray())}
            else{assertEquals("\"4\"",request.headers["If-Match"]);accepted(rev=5,body="""{"id":"1","title":"Held draft"}""")}
        })
        assertEquals("sent",reader.outbox.operations().last().text("state"))
        val other=account("bob").app("demo");publish(other);metadata(other)
        assertThrows(IllegalArgumentException::class.java){CarriedReader(other,views()).write("note",edit,"1",jsonBody("title" to "Wrong account"),draft=held)}
        assertTrue(CarriedOutbox(other).operations().isEmpty())
    }
    @Test fun lostAndMalformedAnswerFreezeEveryWireByteAcrossRestart() {
        val s=store(); publish(s)
        val op=CarriedOutbox(s).enqueue("note",edit,"1",jsonBody("title" to "New"))
        var held: WireRequest?=null
        CarriedOutbox(s).drain(client { request -> held=request; throw IOException() })
        assertThrows(IllegalArgumentException::class.java){CarriedOutbox(s).discard(op.text("id")!!)}
        s.pull({_,_->page(7,rows=arrayOf(change(revision=7,title="Remote")))},{error("resource")})
        val cold=CarriedOutbox(store());cold.retry()
        cold.drain(client { request ->
            assertEquals(held!!.uri,request.uri);assertEquals(held!!.headers,request.headers);assertArrayEquals(held!!.body,request.body)
            WireResponse(200,"{}".toByteArray()) // Missing ETag is uncertain too.
        })
        assertEquals("retry",cold.operations().single().text("state"));cold.retry()
        cold.drain(client { request ->assertEquals("\"1\"",request.headers["If-Match"]);accepted()})
        assertEquals("sent",cold.operations().single().text("state"))
    }
    @Test fun localTargetAndTypedReferenceWaitThenUseAcceptedIdentityAndRevision() {
        val s=store();publish(s)
        val box=CarriedOutbox(s)
        val first=box.enqueue("note",create,null,jsonBody("title" to "New"))
        val local=first.text("local")!!
        box.enqueue("note",edit,local,jsonBody("title" to "Later"))
        box.enqueue("note",create,null,jsonBody("title" to "Relative","relative" to local))
        var calls=0
        box.drain(client {request -> when(++calls) {
            1 -> accepted("created",4)
            2 -> {assertEquals("/demo/notes/created",request.uri.path);assertEquals("\"4\"",request.headers["If-Match"]);accepted(rev=5)}
            else -> {assertEquals("created",parseObject(request.body!!).text("relative"));accepted("child",6)}
        }})
        assertEquals(3,calls);assertEquals("created",CarriedOutbox(store()).resolve(local))
    }
    @Test fun pendingItemAndItemListReferencesOpenThroughTheOrdinaryNativeReader() {
        val s=store();publish(s);metadata(s)
        val entity=views().entity("note")
        val fields=entity.array("fields") + listOf(obj("""{"key":"relative","type":"ref","of":"note"}"""),obj("""{"key":"relatives","type":"ref","of":"note","many":true}"""))
        val declaration=ViewsDocument.parse(JsonObject(views().document + ("entities" to JsonArray(listOf(JsonObject(entity + ("fields" to JsonArray(fields))))))).toString().toByteArray(),app="demo")
        val reader=CarriedReader(s,declaration)
        val first=reader.write("note",create,null,jsonBody("title" to "First pending person"))
        val local=first.text("local")!!
        val action=JsonObject(create + ("form" to JsonArray(create.array("form") + obj("""{"key":"relatives","type":"items","of":"note","label":"Relatives"}"""))))
        val second=reader.write("note",action,null,buildJsonObject{put("title","Second pending person");put("relative",local);put("relatives",JsonArray(listOf(JsonPrimitive(local),JsonPrimitive("1"))))})
        val row=reader.detail("note",second.text("local")!!)!!
        assertEquals("hm://demo/note/$local",row.text("relative"))
        assertEquals(listOf("hm://demo/note/$local","hm://demo/note/1"),row.array("relatives").map{it.jsonPrimitive.content})
        val native=ViewsClient(client{error("Offline reference must not use HTTP")},declaration,reader)
        assertEquals("First pending person",native.openReference(row.text("relative")!!)["item"]!!.jsonObject.text("title"))
        var writes=0
        reader.outbox.drain(client{request->
            if(++writes==1)accepted("confirmed",4) else {
                assertEquals(listOf("confirmed","1"),parseObject(request.body!!).array("relatives").map{it.jsonPrimitive.content})
                accepted("second",5)
            }
        })
        assertEquals("hm://demo/note/confirmed",reader.detail("note",second.text("local")!!)!!.text("relative"))
    }
    @Test fun firstCopyPendingNeverFallsBackToAnUnconditionalChoiceWrite() {
        val s=store();metadata(s)
        val entity=views().entity("note")
        val filter=obj("""{"key":"tree","path":"trees","of":"note","label":{"en":"Tree"},"create":{"label":{"en":"New tree"},"form":[{"key":"name","type":"string","label":"Name"}]}}""")
        val list=JsonObject(entity["list"]!!.jsonObject + ("filters" to JsonArray(listOf(filter))))
        val declaration=ViewsDocument.parse(JsonObject(views().document + ("entities" to JsonArray(listOf(JsonObject(entity + ("list" to list)))))).toString().toByteArray(),app="demo")
        val reader=CarriedReader(s,declaration)
        assertTrue(reader.declares("note"));assertFalse(reader.carries("note"))
        val native=ViewsClient(client{error("No unconditional write before the complete copy")},declaration,reader)
        assertThrows(IllegalStateException::class.java){native.createChoice("note","tree",jsonBody("name" to "Draft"))}
        assertTrue(reader.outbox.operations().isEmpty())
    }
    @Test fun appendCommandKeepsItsIdempotencyKeyWithoutAnEditRevision() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        box.enqueue("note",edit,"1",jsonBody("title" to "Edited"))
        val append=obj("""{"id":"append","method":"POST","path":"notes/{id}/children","form":[{"key":"title","type":"string","label":"Title"}]}""")
        box.enqueue("note",append,"1",jsonBody("title" to "New child"))
        var calls=0
        box.drain(client{request->
            if(++calls==1){assertEquals("\"1\"",request.headers["If-Match"]);accepted(rev=3)}
            else {assertNotNull(request.headers["Idempotency-Key"]);assertNull(request.headers["If-Match"]);accepted("child",4)}
        })
        assertEquals(2,calls);assertTrue(box.operations().all{it.text("state")=="sent"})
    }
    @Test fun latestChangeWinsOverAChangedRevisionAtMostThreeTimes() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        box.enqueue("note",edit,"1",jsonBody("title" to "Mine"))
        val keys=mutableListOf<String>();val bases=mutableListOf<String?>()
        fun changed(rev:Int)=WireResponse(412,"""{"rev":$rev,"current":{"id":"1","title":"Theirs"}}""".toByteArray())
        box.drain(client {request->keys+=request.headers["Idempotency-Key"]!!;bases+=request.headers["If-Match"]
            assertEquals("Mine",parseObject(request.body!!).text("title"));changed(2+keys.size)})
        assertEquals(listOf<String?>("\"1\"","\"3\"","\"4\"","\"5\""),bases);assertEquals(4,keys.toSet().size)
        val failed=box.operations().single()
        assertEquals("failed",failed.text("state"));assertEquals("Mine",failed["form"]!!.jsonObject.text("title"))
        assertTrue(box.removable(failed));box.discard(failed.text("id")!!)
        box.enqueue("note",edit,"1",jsonBody("title" to "Mine again"));var sends=0
        box.drain(client {if(++sends==1)changed(9) else accepted(rev=10)})
        assertEquals(2,sends);assertEquals("sent",box.operations().last().text("state"))
    }
    @Test fun aStoppedConflictOfAnOlderVersionIsSentAgain() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        val op=box.enqueue("note",edit,"1",jsonBody("title" to "Mine"))
        s.save(File(s.directory,"outbox.json"),buildJsonObject{put("aliases",JsonObject(emptyMap()));put("operations",JsonArray(listOf(
            JsonObject(op+mapOf("state" to JsonPrimitive("conflict"),"current_rev" to JsonPrimitive(3),"current" to jsonBody("id" to "1"),"wire" to jsonBody("key" to "old"))))))})
        box.drain(client {request->assertEquals("\"3\"",request.headers["If-Match"]);assertNotEquals(op.text("key"),request.headers["Idempotency-Key"]);accepted(rev=4)})
        assertEquals("sent",box.operations().single().text("state"))
    }
    @Test fun editOfADeletedItemKeepsItsDraft() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        box.enqueue("note",edit,"1",jsonBody("title" to "Mine"))
        box.drain(client {WireResponse(410,"""{"tombstone":{"uri":"hm://demo/note/1","rev":4,"deleted":true}}""".toByteArray())})
        assertNull(s.change("hm://demo/note/1"));assertEquals("failed",box.operations().single().text("state"))
        assertEquals("Mine",box.operations().single()["form"]!!.jsonObject.text("title"))
    }
    @Test fun offlineWaitsStayShortAndUnreadableAnswersCanBeRemoved() {
        val s=store();publish(s);var clock=1_000L;val box=CarriedOutbox(s,{clock})
        val op=box.enqueue("note",edit,"1",jsonBody("title" to "Mine"))
        repeat(10){box.drain(client{throw IOException()});clock=box.nextAttempt()!!}
        box.drain(client{throw IOException()});assertEquals(60_000L,box.nextAttempt()!!-clock)
        assertThrows(IllegalArgumentException::class.java){box.discard(op.text("id")!!)}
        repeat(3){clock=box.nextAttempt()!!;box.drain(client{WireResponse(200,"{}".toByteArray())})}
        assertTrue(box.removable(box.operations().single()));box.discard(op.text("id")!!)
        assertNull(box.nextAttempt())
    }
    @Test fun aHeldFetchBlocksNeitherReadersNorPublication() {
        val bytes="invented image".toByteArray();val s=store();publish(s,change(resources=listOf(resource(bytes,true))))
        File(s.directory,"blobs/${digest(bytes)}").delete()
        val started=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val fetch=pool.submit<ByteArray>{s.recoverResource("files/document"){started.countDown();release.await();bytes}}
            started.await()
            val other=pool.submit<Int>{s.status("Downloading");s.publication();s.pull({_,_->page(2,rows=arrayOf(change("2",2)))},{error("resource")});2}
            assertEquals(2,other.get(5,java.util.concurrent.TimeUnit.SECONDS))
            release.countDown();assertArrayEquals(bytes,fetch.get(5,java.util.concurrent.TimeUnit.SECONDS))
            assertArrayEquals(bytes,s.resource("files/document"))
        } finally {release.countDown();pool.shutdownNow()}
    }
    @Test fun aFetchThatOutlivesAccessCommitsNothing() {
        val bytes="invented image".toByteArray();val s=store();publish(s,change(resources=listOf(resource(bytes,true))))
        val blob=File(s.directory,"blobs/${digest(bytes)}");blob.delete()
        assertThrows(IllegalStateException::class.java){s.recoverResource("files/document"){s.owner.refuseReaders();bytes}}
        assertFalse(blob.exists());s.owner.authorize()
        assertThrows(ProtocolException::class.java){s.recoverResource("files/document"){
            s.pull({_,_->page(2,rows=arrayOf(change(revision=2)))},{error("resource")});bytes}}
        assertFalse(blob.exists())
        val wiped=store();wiped.pull({_,_->page(3,rows=arrayOf(change(revision=3,resources=listOf(resource(bytes,true)))))},{throw IOException()})
        assertThrows(IllegalStateException::class.java){wiped.recoverResource("files/document"){wiped.owner.wipe();bytes}}
        assertFalse(wiped.directory.exists())
    }
    @Test fun aLargeLibraryIsParsedOnceHoweverOftenItIsRead() {
        val s=store();val rows=(1..2000).map{change("$it",title="Note $it",resources=listOf(JsonObject(resource("$it".toByteArray(),true)+("path" to JsonPrimitive("files/$it")))))}
        s.pull({_,_->page(rows=rows.toTypedArray())},{throw IOException()});metadata(s)
        val cold=store();val reader=CarriedReader(cold,views());val read=mutableListOf<String>()
        CarriedAccount.diskRead={read+=it.name}
        try {
            reader.publicationWarm()
            read.clear()
            repeat(500){n->assertEquals("Note ${n+1}",reader.referenceTitle("hm://demo/note/${n+1}"));assertNotNull(cold.descriptor("files/${n+1}"))}
            assertEquals(emptyList<String>(),read)
        } finally {CarriedAccount.diskRead={}}
    }
    @Test fun foreignAnswerNeverOverwritesCollidingTargetRows() {
        val s=store();publish(s);metadata(s);val box=CarriedOutbox(s)
        val related=JsonObject(create + ("form" to JsonArray(emptyList())))
        val op=box.enqueue("note",related,null,jsonBody("command" to "related"))
        box.drain(client {accepted("2",2,"""{"id":"1","title":"Foreign parent"}""")})
        assertEquals(listOf("Old"),box.projected("note",views()).map {it.text("title")})
        assertEquals("2",box.resolve(op.text("local")!!))
    }
    @Test fun ownedAttachmentSurvivesSourceDeletionAndRestart() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        val source=File(root,"picked").apply{writeText("Invented original")}
        val descriptor=box.own(source.inputStream(),"file","invented.txt","text/plain",1024)
        source.delete()
        assertEquals(digest("Invented original".toByteArray()),descriptor.text("sha256"))
        assertEquals("Invented original",File(store().directory,"originals/${descriptor.text("id")}").readText())
        assertThrows(IllegalArgumentException::class.java){box.own("too big".byteInputStream(),"file","test.txt","text/plain",1)}
    }
    @Test fun stageLostReplyAndExpiryRetainBytesAndStableUuidUntilDefinitiveExpiry() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        val bytes="Invented attachment".toByteArray()
        val file=box.own(bytes.inputStream(),"file","invented.txt","text/plain",1024)
        val action=obj("""{"id":"attach","method":"POST","path":"notes/{id}/attach","form":[{"key":"file","type":"file","label":"File"}]}""")
        box.enqueue("note",action,"1",JsonObject(emptyMap()),attachments=listOf(file))
        val contract=AppContract.parse("""{"contract":"2.30","app":"demo","version":"0.01.0","health":"healthz","base_path":"/demo","settings":[],"entities":["note"],"sync":{"url":"sync","kinds":["note"],"stage":"stage"}}""".toByteArray(),base)
        var stages=0;var writes=0;var firstStage="";var firstKey=""
        val live=client { request ->
            if(request.method=="PUT") {
                val id=request.uri.path.substringAfterLast('/')
                stages++
                if(stages==1){firstStage=id;throw IOException("Invented lost stage reply")}
                if(stages==2)assertEquals(firstStage,id) else assertNotEquals(firstStage,id)
                val output=java.io.ByteArrayOutputStream();request.stream!!.writeTo(output)
                assertTrue(output.toString().contains("Invented attachment"))
                WireResponse(200,buildJsonObject{put("id",id);put("sha256",digest(bytes));put("bytes",bytes.size);put("mime","text/plain");put("name","invented.txt");put("expires","2030-01-01T00:00:00Z");put("attached",JsonNull)}.toString().toByteArray())
            } else {
                writes++
                if(writes==1){firstKey=request.headers["Idempotency-Key"]!!;WireResponse(410,buildJsonObject{put("stage",jsonBody("id" to firstStage))}.toString().toByteArray())}
                else {assertNotEquals(firstKey,request.headers["Idempotency-Key"]);accepted(rev=2)}
            }
        }.withCarriedContract(contract)
        box.drain(live);assertEquals("retry",box.operations().single().text("state"))
        val cold=CarriedOutbox(store());cold.retry();cold.drain(live)
        assertEquals("sent",cold.operations().single().text("state"));assertEquals(3,stages);assertEquals(2,writes)
    }
    @Test fun terminalNonJsonRefusalStopsAndDiscardedStagesAreDeleted() {
        val s=store();publish(s);val box=CarriedOutbox(s)
        val f=box.own("fixture".byteInputStream(),"file","fixture.txt","text/plain",100)
        val op=box.enqueue("note",edit,"1",jsonBody("title" to "Draft"))
        box.drain(client {WireResponse(400,"refused".toByteArray())})
        assertEquals("failed",box.operations().single().text("state"));box.discard(op.text("id")!!)
        val canceled=box.enqueue("note",edit,"1",jsonBody("title" to "Draft"),attachments=listOf(f));box.discard(canceled.text("id")!!)
        val contract=AppContract.parse("""{"contract":"2.30","app":"demo","version":"0.01.0","health":"healthz","base_path":"/demo","settings":[],"entities":["note"],"sync":{"url":"sync","kinds":["note"],"stage":"stage"}}""".toByteArray(),base)
        var deleted=0
        box.drain(client{request->assertEquals("DELETE",request.method);deleted++;WireResponse(204,ByteArray(0))}.withCarriedContract(contract))
        assertEquals(1,deleted);assertFalse(File(s.directory,"originals/${f.text("id")}").exists())
    }

    /** hmdroid#107: the copy goes, the queue with its files stays and is still sent. */
    @Test fun removedCopyKeepsAndSendsWhatWaits() {
        val s=store();val bytes="Invented attachment".toByteArray();val held=resource("Carried file".toByteArray())
        s.metadata(obj("""{"contract":{"sync":{"kinds":["note"]}}}"""))
        s.pull({_,_->page(rows=arrayOf(change(resources=listOf(held))))},{"Carried file".toByteArray()})
        assertTrue(s.copyBytes()>0)
        val box=CarriedOutbox(s);val file=box.own(bytes.inputStream(),"attachment","invented.txt","text/plain",100)
        val upload=obj("""{"id":"upload","method":"PATCH","path":"notes/{id}","form":[{"key":"attachment","type":"file","label":"File"}]}""")
        box.enqueue("note",upload,"1",JsonObject(emptyMap()),attachments=listOf(file))
        s.removeCopy()
        assertEquals(0,s.copyBytes());assertTrue(s.removed);assertNull(s.publication());assertNull(s.resource("files/document"))
        val cold=store();val reader=CarriedReader(cold,views())
        assertTrue(cold.removed);assertFalse(reader.declares("note"));assertNull(reader.list("note",emptyMap(),emptyMap()));assertEquals(1,reader.outbox.waiting())
        assertEquals(1,reader.outbox.operations().size)
        assertThrows(IllegalStateException::class.java){publish(cold)}
        val contract=AppContract.parse("""{"contract":"2.30","app":"demo","version":"0.01.0","health":"healthz","base_path":"/demo","settings":[],"entities":["note"],"sync":{"url":"sync","kinds":["note"],"stage":"stage"}}""".toByteArray(),base)
        var staged=false
        reader.outbox.drain(client{request->if(request.uri.path.contains("/stage/")){staged=true
            WireResponse(200,buildJsonObject{put("id",request.uri.path.substringAfterLast('/'));put("sha256",digest(bytes));put("bytes",bytes.size);put("mime","text/plain");put("name","invented.txt");put("expires","2030-01-01T00:00:00Z");put("attached",JsonNull)}.toString().toByteArray())
        } else {assertEquals("\"1\"",request.headers["If-Match"]);accepted()}}.withCarriedContract(contract))
        assertTrue(staged);assertEquals(0,reader.outbox.waiting());assertEquals("sent",reader.outbox.operations().single().text("state"))
        cold.keepCopy();assertFalse(cold.removed);assertNull(cold.publication());publish(cold);assertNotNull(store().publication())
    }
    @Test fun aRemovalCutShortIsFinishedAndADamagedCopyCanGo() {
        val s=store();publish(s);val complete=File(s.directory,"complete.json").readBytes()
        s.removeCopy()
        // As if the process had died between the mark and the erase.
        File(s.directory,"complete.json").writeBytes(complete);File(s.directory,"blobs").mkdirs();File(s.directory,"blobs/left").writeText("left")
        val cold=store();assertNull(cold.publication());assertTrue(cold.copyBytes()>0)
        cold.finishRemoval();assertEquals(0,cold.copyBytes());assertTrue(cold.removed)
        cold.keepCopy();publish(cold)
        File(s.directory,"complete.json").writeText("{");File(s.directory,"state.json").writeText("{")
        val damaged=store();assertThrows(Exception::class.java){damaged.publication()}
        damaged.removeCopy();assertEquals(0,damaged.copyBytes());assertTrue(damaged.removed);assertTrue(damaged.status().flag("locked"))
        // A refusal while nothing is kept leaves nothing behind either.
        damaged.refuse();assertEquals(0,damaged.copyBytes())
    }
    @Test fun oneAppsRemovalLeavesTheOther() {
        CarriedAccount.forgetCached();val owner=account();val a=owner.app("demo");val b=owner.app("other")
        publish(a);b.status("Complete");File(b.directory,"blobs").mkdirs();File(b.directory,"blobs/kept").writeText("kept")
        assertEquals(listOf("demo","other"),owner.apps());a.removeCopy()
        assertEquals(0,a.copyBytes());assertEquals(4,b.copyBytes());assertFalse(b.removed)
    }
    @Test fun anAnsweredPageIsPartOfTheCopyAndGoesWithIt() {
        val s=store();publish(s);val page=obj("""{"path":"Home","total":3}""")
        s.keepPage("folder|Home",page);assertEquals(page,s.keptPage("folder|Home"));assertNull(s.keptPage("folder|"));assertEquals(page,store().keptPage("folder|Home"))
        s.removeCopy();assertEquals(0,s.copyBytes());assertNull(s.keptPage("folder|Home"));s.keepPage("folder|Home",page);assertEquals(0,s.copyBytes())
        s.keepCopy();assertNull(s.keptPage("folder|Home"))
        s.keepPage("folder|Home",page);s.refuse();assertThrows(IllegalStateException::class.java){s.keptPage("folder|Home")}
    }
}
