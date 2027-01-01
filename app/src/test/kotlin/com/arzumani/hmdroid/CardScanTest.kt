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
}
