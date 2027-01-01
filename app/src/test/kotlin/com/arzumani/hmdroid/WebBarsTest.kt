package com.arzumani.hmdroid

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class WebBarsTest {
    private fun answer(body: String) = JsonPrimitive(body).toString()

    @Test fun aPagesBarsAreRead() {
        val presentation = WebBars.parse(answer("""{"bars":true,"back":true,"context":"Finanzen","dot":false,"label":"Tools",
            "options":[{"text":"Newest first","on":true,"rule":false}],"corner":[{"text":"New folder","on":false,"rule":true}]}"""))
        assertTrue(presentation.fillsScreen)
        val page = presentation.page!!
        assertTrue(page.back); assertEquals("Finanzen", page.context)
        assertEquals(listOf(WebBars.Row("Newest first", on = true, rule = false)), page.options)
        assertEquals(listOf(WebBars.Row("New folder", on = false, rule = true)), page.corner)
    }

    @Test fun aPageWithoutBarsOrWithoutAnAnswerHasNone() {
        listOf(null, "null", "", "not json", answer("""{"bars":false}"""), answer("[]")).forEach {
            assertEquals(it, WebBars.Presentation(), WebBars.parse(it))
        }
    }

    @Test fun aGameUsesTheFullScreenWithoutSharedBars() {
        val presentation = WebBars.parse(answer("""{"bars":false,"game":true}"""))
        assertTrue(presentation.fillsScreen)
        assertNull(presentation.page)
    }

    @Test fun livingMeansNoRecordedDeathAndNoImpossibleAge() {
        fun living(vararg fields: Pair<String, String>) = isLiving(JsonObject(fields.associate { it.first to JsonPrimitive(it.second) }), 2026)
        assertTrue(living()); assertTrue(living("born" to "09.06.1961")); assertTrue(living("born" to "1916"))
        assertFalse(living("born" to "1915")); assertFalse(living("born" to "1934", "died" to "2015"))
    }
}
