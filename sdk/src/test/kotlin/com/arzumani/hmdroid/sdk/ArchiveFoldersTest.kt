package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ArchiveFoldersTest {
    private fun read(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun aPathIsReadInWords() {
        assertEquals("Home / Bills", ArchivePath.words("Home/Bills")); assertEquals("Bills", ArchivePath.name("Home/Bills"))
        assertEquals("Home", ArchivePath.parent("Home/Bills")); assertEquals("", ArchivePath.parent("Home"))
        assertTrue(ArchivePath.holds("Home", "Home/Bills") && ArchivePath.holds("", "Home"))
        assertFalse(ArchivePath.holds("", "Home/Bills") || ArchivePath.holds("Home", "Home") || ArchivePath.holds("Home", "Homes/Bills"))
    }

    @Test fun aFolderIsReadWithNothingWhereNothingWasSaid() {
        val f = ArchiveFolder.of(read("""{"path":"","name":"","about":null,"total":0,"folders":[{"path":"Home","name":"Home","total":9}],"lost":{"path":"_Inbox","name":"_Inbox","total":4,"asks":4},
            "documents":[{"id":"7","title":"Letter","sender":null,"date":"2026-06-21","state":"failed","picture":null},{"id":"7","title":"Letter"}],"next":null,"persons":["Alice"],"kinds":[],"asks":5,"send":true}"""))
        assertEquals("", f.about); assertNull(f.next); assertEquals(4, f.lost!!.asks); assertEquals(5, f.asks); assertTrue(f.send)
        // A document named twice would close the list.
        assertEquals(1, f.documents.size); assertTrue(f.documents[0].unread); assertEquals("", f.documents[0].picture)
    }

    @Test fun aSearchFindsTheNameBeforeThePlace() {
        val c = ArchiveChoices(listOf("Home", "Home/Bills", "Taxes/Homework").map { ArchiveShelf(it, ArchivePath.name(it), 1) }, emptyList(), null)
        assertEquals(listOf("Home", "Taxes/Homework", "Home/Bills"), c.named(" home ").map { it.path }); assertTrue(c.named(" ").isEmpty())
        assertEquals(listOf("Home/Bills"), c.inside("Home").map { it.path })
    }

    @Test fun onlyWhatNarrowsIsAskedFor() {
        assertEquals(emptyMap<String, String>(), ArchiveLook().query("", null))
        assertEquals(mapOf("path" to "Home", "order" to "date", "kind" to "letter", "after" to "x"), ArchiveLook(true, "", "letter").query("Home", "x"))
        assertFalse(ArchiveLook(byDate = true).narrowed)
    }
}
