package com.arzumani.hmdroid

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoGalleryTest {
    @Test fun searchAndDeclaredFiltersCombineAndClearIndependently() {
        val page = NativePage("photo", listOf(JsonObject(emptyMap())), "previous", null,
            mapOf("place" to "c1"), emptyMap(), "gallery")
        val filtered = page.searched("blue sky", false).filtered("favorite", "true").filtered("label", "art")
        assertEquals(mapOf("q" to "blue sky", "favorite" to "true", "label" to "art", "place" to "c1"),
            filtered.filters + filtered.parameters)
        assertEquals(emptyList<JsonObject>(), filtered.rows)
        assertNull(filtered.next)
        assertEquals(mapOf("q" to "blue sky", "favorite" to "true", "label" to "food", "place" to "c1"),
            filtered.filtered("label", "food").let { it.filters + it.parameters })
        val cleared = filtered.searched("", false).filtered("favorite", null).filtered("label", null)
        assertEquals(mapOf("place" to "c1"), cleared.filters + cleared.parameters)
    }
}
