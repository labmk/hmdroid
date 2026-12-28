package com.arzumani.hmdroid

import org.junit.Assert.assertEquals
import org.junit.Test

class MemeLineTest {
    @Test fun wordsWrapInCapitalsAndALongWordStandsAlone() {
        val across = { text: String -> text.length.toFloat() }
        assertEquals(listOf("ONE MORE", "EPISODE"), memeRows(" one  more episode", 9f, across))
        assertEquals(listOf("A", "UNBREAKABLE", "B"), memeRows("a unbreakable b", 5f, across))
        assertEquals(emptyList<String>(), memeRows("  ", 5f, across))
    }
    @Test fun aTurnSnapsToLevelAndUpright() {
        assertEquals(0f, MemeLine.snapped(-3f)); assertEquals(90f, MemeLine.snapped(93f)); assertEquals(20f, MemeLine.snapped(20f)); assertEquals(-90f, MemeLine.snapped(-88f))
    }
}
