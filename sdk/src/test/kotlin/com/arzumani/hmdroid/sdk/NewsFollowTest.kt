package com.arzumani.hmdroid.sdk

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlinx.serialization.json.*

class NewsFollowTest {
    private fun read(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun aThreadIsSentAsItWasRead() {
        val t = NewsThread.of(read("""{"id":"7","name":"Energy","words_any":"wind farm, grid,, Grid","words_none":null,"days":30,"feeds":"A, B","feed_ids":["2","9"],"household":true,"editable":true}"""))
        assertEquals(listOf("wind farm", "grid"), t.any); assertTrue(t.none.isEmpty() && t.editable)
        assertEquals(read("""{"name":"Energy","words_any":"wind farm, grid","words_none":"","days":30,"feed_ids":["2","9"],"household":true}"""), t.body)
    }

    @Test fun aCopyWithoutHmcIsNotEditable() {
        val t = NewsThread.of(read("""{"id":"3","name":"Berlin","days":7,"feeds":"A"}"""))
        assertEquals("A", t.feeds); assertFalse(t.editable)
        assertFalse(t.copy(editable = true).locked().editable)
    }

    @Test fun aRuleNeedsANameAndSomethingToDo() {
        val r = NewsRule.of(read("""{"name":"Mute: x","about":"x","do_mute":true,"do_feed":false,"min_heat":"2.5"}"""))
        assertTrue(r.valid); assertEquals("2.5", r.look["min_heat"]!!.jsonPrimitive.content)
        assertFalse(r.copy(mute = false).valid); assertFalse(r.copy(name = " ").valid)
        assertEquals("0", NewsRule().look["min_heat"]!!.jsonPrimitive.content)
    }

    @Test fun aTypedWordCountsOnce() = assertEquals(listOf("rail", "harbour"), NewsWords.adding("Rail, harbour", listOf("rail")))
}
