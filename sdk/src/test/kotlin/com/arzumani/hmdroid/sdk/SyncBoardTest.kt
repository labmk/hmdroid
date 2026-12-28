package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant

class SyncBoardTest {
    private val names = listOf("new_items", "new_albums", "album_contents", "deleted_items", "deleted_albums")
    private fun board(sync: Boolean = true, app: String? = "hmfoto", values: Map<String, String> = emptyMap(), days: Int? = null, extra: String? = null) = buildJsonObject {
        put("revision", 3); put("sync", sync); put("app", app); put("preset", "custom")
        putJsonObject("rows") {
            for (name in names + listOfNotNull(extra)) putJsonObject(name) {
                val value = values[name] ?: "off"
                put("value", value); put("since", if (value == "off") null else "2026-12-20T10:00:00Z")
                putJsonArray("allowed") { listOf("off", "to_hmfoto", "to_device", "both").forEach { add(it) } }
            }
        }
        putJsonObject("cleanup") { put("after_days", days); put("keep_favourites", true) }
    }
    private fun declaration(vararg rows: Pair<String, List<String>>) = PhotoSyncDeclaration.of(AppContract.parse(buildJsonObject {
        put("contract", "2.30"); put("app", "hmfoto"); put("version", "1.00.0"); put("health", "healthz"); put("base_path", "/hmfoto"); putJsonArray("settings") {}
        putJsonObject("photo_sync") { put("path", "api/hm/photo-sync"); putJsonObject("rows") { rows.forEach { (name, ways) -> putJsonArray(name) { ways.forEach { add(it) } } } } }
    }.toString().toByteArray()))

    @Test fun uploadsFollowTheNewItemsRowOnlyWhileSyncIsOn() {
        assertTrue(SyncBoard(board(sync = false)).uploadsNewItems)
        assertFalse(SyncBoard(board()).uploadsNewItems)
        assertTrue(SyncBoard(board(values = mapOf("new_items" to "to_hmfoto"))).uploadsNewItems)
        assertFalse(SyncBoard(board(app = null, values = mapOf("new_items" to "to_hmfoto"))).uploadsNewItems)
    }

    @Test fun aDirectionActsOnlyWhereTheBoardAndTheAppBothAllowIt() {
        val both = declaration("deleted_items" to listOf("to_hmfoto", "to_device")); val since = Instant.parse("2026-12-20T10:00:00Z")
        val equal = SyncBoard(board(values = mapOf("deleted_items" to "both")))
        assertEquals(since, equal.since("deleted_items", SyncBoard.TO_DEVICE, both)); assertEquals(since, equal.since("deleted_items", SyncBoard.TO_HMFOTO, both))
        assertNull(equal.since("deleted_items", SyncBoard.TO_DEVICE, declaration("deleted_items" to listOf("to_hmfoto"))))
        assertNull(equal.since("deleted_items", SyncBoard.TO_DEVICE, null))
        assertNull(SyncBoard(board(sync = false, values = mapOf("deleted_items" to "both"))).since("deleted_items", SyncBoard.TO_DEVICE, both))
        assertNull(SyncBoard(board(app = "hmother", values = mapOf("deleted_items" to "both"))).since("deleted_items", SyncBoard.TO_DEVICE, both))
        assertNull(SyncBoard(board(values = mapOf("deleted_items" to "to_device"))).since("deleted_items", SyncBoard.TO_HMFOTO, both))
    }

    @Test fun anUnfamiliarPolicyIsRefusedWhole() {
        assertThrows(SyncBoard.UnknownPolicy::class.java) { SyncBoard(board(extra = "future_row")) }
        assertThrows(SyncBoard.UnknownPolicy::class.java) { SyncBoard(board(values = mapOf("new_items" to "future"))) }
        assertThrows(ProtocolException::class.java) { SyncBoard(board(days = 4000)) }
        assertThrows(ProtocolException::class.java) { SyncBoard(JsonObject(board() - "revision")) }
        assertTrue(SyncBoard(board(days = 30)).cleans); assertFalse(SyncBoard(board(sync = false, days = 30)).cleans)
    }
}
