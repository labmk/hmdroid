package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URI

class CollectionAlbumsTest {
    @TempDir lateinit var root: File
    private val originals = (1..5).associate { it.toString() to "invented-original-$it".toByteArray() }
    private fun resource(id: String) = buildJsonObject {
        put("path", "api/memes/$id/file"); put("sha256", digest(originals.getValue(id)))
        put("bytes", originals.getValue(id).size); put("mime", "image/png"); put("optional", true)
    }
    private fun album(id: String, rev: Long, vararg members: String) = buildJsonObject {
        put("uri", "hm://hmfoto/collection/$id"); put("rev", rev)
        put("item", buildJsonObject { put("id", id); put("title", "Album $id"); put("count", members.size)
            put("items", JsonArray(members.map { JsonPrimitive("hm://hmfoto/photograph/$it") })) })
        put("resources", JsonArray(members.map(::resource)))
    }
    private fun page(rev: Long, vararg rows: JsonObject) = buildJsonObject {
        put("as_of", rev); put("scope", "invented"); put("next", JsonNull); put("changes", JsonArray(rows.toList()))
    }
    private fun store(): CarriedStore = CarriedAccount(root, URI("https://fixture.invalid/"), "alice").app("hmfoto").also {
        it.metadata(parseObject("""{"contract":{"sync":{"kinds":["collection"]}}}""".toByteArray()))
    }
    private fun fetch(resource: JsonObject, file: File) { file.writeBytes(originals.getValue(resource.text("path")!!.split('/')[2])) }
    @Test fun exactDeviceIdentityRejectsChangedMissingAndDifferentLengthBytes() {
        val r = resource("1")
        assertTrue(AlbumOriginals.matches(r) { originals.getValue("1").inputStream() })
        assertFalse(AlbumOriginals.matches(r) { originals.getValue("2").inputStream() })
        assertFalse(AlbumOriginals.matches(r) { (originals.getValue("1") + 0).inputStream() })
        assertFalse(AlbumOriginals.matches(r) { throw SecurityException("revoked") })
    }
    @Test fun publicationReconcilesMembersInOrderAndKeepsServerAlbumOrderAcrossRepublish() {
        val s = store()
        s.pullFiles({ _, _ -> page(2, album("20", 1, "3", "1", "2", "4"), album("10", 2, "1", "2")) }, ::fetch)
        s.pullFiles({ _, _ -> page(3, album("20", 3, "4", "1", "5", "3")) }, ::fetch)
        val albums = CollectionAlbums.read(s, "photograph")
        assertEquals(listOf("20", "10"), albums.map { it.uri.substringAfterLast('/') })
        assertEquals(listOf("4", "1", "5", "3"), albums.first().members.map { it.uri.substringAfterLast('/') })
        assertEquals(5, File(s.directory, "blobs").listFiles()!!.size)
        val cold = store()
        assertEquals(albums, CollectionAlbums.read(cold, "photograph"))
    }
    @Test fun deviceOriginalIsNotCopiedAndTombstoneCollectsOnlyUnsharedPrivateBlobs() {
        val s = store()
        val external: (JsonObject) -> Boolean = { AlbumOriginals.matches(it) { originals.getValue("1").inputStream() } }
        s.pullFiles({ _, _ -> page(2, album("20", 1, "3", "1", "2", "4"), album("10", 2, "1", "2")) }, external, ::fetch)
        assertNull(s.resource("api/memes/1/file"))
        s.pullFiles({ _, _ -> page(3, album("20", 3, "4", "1", "5", "3")) }, external, ::fetch)
        val gone = buildJsonObject { put("uri", "hm://hmfoto/collection/20"); put("rev", 4); put("deleted", true) }
        s.pullFiles({ _, _ -> page(4, gone) }, external, ::fetch)
        assertEquals(listOf("hm://hmfoto/collection/10"), CollectionAlbums.read(s, "photograph").map { it.uri })
        assertEquals(listOf(digest(originals.getValue("2"))), File(s.directory, "blobs").listFiles()!!.map { it.name })
        assertArrayEquals(originals.getValue("2"), s.resource("api/memes/2/file"))
        assertThrows(ProtocolException::class.java) { s.recoverResource("api/memes/4/file") { error("Removed member fetched") } }
    }
    @Test fun permissionLossRecoversOriginalOnceAndOnDemandCacheChecksHashesAndAuthorization() {
        val s = store(); var downloads = 0
        s.pullFiles({ _, _ -> page(1, album("20", 1, "1")) }, { true }, { _, _ -> fail<Unit>("Device original copied") })
        repeat(2) {
            s.pullFiles({ _, _ -> page(1) }, { false }, { r, f -> downloads++; fetch(r, f) })
        }
        assertEquals(1, downloads)
        // An on-demand cache also verifies content before retaining it and deduplicates subsequent reads.
        File(s.directory, "blobs/${digest(originals.getValue("1"))}").delete()
        assertThrows(IllegalArgumentException::class.java) { s.recoverResource("api/memes/1/file") { "wrong".toByteArray() } }
        repeat(2) { s.recoverResource("api/memes/1/file") { downloads++; originals.getValue("1") } }
        assertEquals(2, downloads)
        s.refuse()
        assertThrows(IllegalStateException::class.java) { s.recoverResource("api/memes/1/file") { error("Locked") } }
    }
    @Test fun requiredResourceIsFetchedEvenWhenExternalCallbackClaimsIt() {
        val s = store()
        val row = album("20", 1, "1")
        val required = JsonObject(resource("1") + ("optional" to JsonPrimitive(false)))
        val requiredRow = JsonObject(row + ("resources" to JsonArray(listOf(required))))
        s.pullFiles({ _, _ -> page(1, requiredRow) }, { true }, ::fetch)
        assertArrayEquals(originals.getValue("1"), s.resource("api/memes/1/file"))
    }
    @Test fun malformedOrCrossKindMembershipIsRefusedBeforeProjection() {
        val s = store()
        s.pullFiles({ _, _ -> page(1, album("20", 1, "1", "1")) }, ::fetch)
        assertThrows(IllegalArgumentException::class.java) { CollectionAlbums.read(s, "photograph") }
        assertThrows(IllegalArgumentException::class.java) { CollectionAlbums.read(s, "photo") }
        assertThrows(IllegalArgumentException::class.java) { CollectionAlbums.read(s, "collection") }
        s.refuse()
        assertThrows(IllegalStateException::class.java) { CollectionAlbums.read(s, "photograph") }
    }
}
