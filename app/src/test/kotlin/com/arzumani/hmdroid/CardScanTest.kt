package com.arzumani.hmdroid

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class CardScanTest {
    @Test fun aPhotoIsBoundedAndKeepsItsShape() {
        assertEquals(1200 to 900, CardPhoto.scaled(1200, 900))
        assertEquals(1950 to 2600, CardPhoto.scaled(3000, 4000))
        assertEquals(2600 to 1, CardPhoto.scaled(100000, 1))
    }

    @Test fun theStateDecidesTheStepAndAnUnknownOneIsAMessage() {
        assertEquals(CardStep.AGAIN, cardStep("retake"))
        for (state in listOf("matches", "unsure", "none")) assertEquals(CardStep.PICK, cardStep(state))
        for (state in listOf("confirmed", "saved")) assertEquals(CardStep.RESULT, cardStep(state))
        assertEquals(CardStep.MESSAGE, cardStep("later"))
        assertEquals(CardStep.MESSAGE, cardStep(null))
    }

    @Test fun onlyAPricedOrUnpricedCardIsFolded() {
        fun scan(value: JsonElement) = JsonObject(mapOf("state" to JsonPrimitive("saved"), "value" to value))
        assertTrue(cardFolded(scan(JsonPrimitive("€0.05")))); assertTrue(cardFolded(scan(JsonPrimitive("No price available"))))
        assertFalse(cardFolded(scan(JsonNull)))      // a Pokémon that is no card
    }

    @Test fun theVariantsOfTheCardAreOffered() {
        val known = listOf("normal", "holo", "reverse holo")
        fun scan(variants: List<String>?, own: String) = buildJsonObject { put("variant", own); variants?.let { put("variants", JsonArray(it.map(::JsonPrimitive))) } }
        assertEquals(listOf("normal", "reverse holo"), cardVariants(scan(listOf("normal", "reverse holo"), "normal"), known))
        assertEquals(listOf("normal", "holo"), cardVariants(scan(listOf("normal"), "holo"), known))
        assertEquals(known, cardVariants(scan(null, "normal"), known)); assertEquals(known, cardVariants(scan(emptyList(), "normal"), known))
    }

    @Test fun aLanguageIsNamedInTheReadersOwn() {
        assertEquals("Deutsch", cardLanguage("German", Locale.GERMAN))
        assertEquals("Japanese", cardLanguage("Japanese", Locale.ENGLISH))
        assertEquals("Korean", cardLanguage("Korean", Locale.GERMAN))
    }

    @Test fun aPlaceIsDecimalDegreesOrNothing() {
        assertEquals("52.52000,13.40500", CardPlace.text(52.52, 13.405))
        assertEquals("-33.85680,-70.12346", CardPlace.text(-33.8568, -70.123456))
        assertNull(CardPlace.text(91.0, 0.0)); assertNull(CardPlace.text(0.0, 180.1)); assertNull(CardPlace.text(Double.NaN, 0.0))
        assertNull(CardPlace.inPhoto(0.0, 0.0)); assertEquals("0.00000,13.40500", CardPlace.inPhoto(0.0, 13.405))
    }

    @Test fun thePhotosCardsAreOneListInTheirOrder() {
        fun one(id: String, photo: String?, state: String = "confirmed") = buildJsonObject { put("id", id); put("together", photo); put("state", state); put("value", "€2"); put("message", "In a collection.") }
        val scans = listOf(one("a", "p"), one("b", null), one("c", "q"), one("d", "p", "unsure"), one("e", "p", "matches"), one("f", "p", "saved"))
        assertEquals(listOf("a", "d", "e", "f"), cardsOf(scans, "p").map { it.word("id") })
        assertNull(cardPhoto(scans[1])); assertNull(cardPhoto(JsonObject(emptyMap())))
        assertEquals(listOf("e"), scans.filter(::cardLate).map { it.word("id") })
        assertEquals(listOf("€2"), cardBrief(scans[0], "?")); assertEquals(listOf("?"), cardBrief(scans[3], "?"))
        assertEquals(listOf("€2", "In a collection."), cardBrief(scans[5], "?"))
    }
}
