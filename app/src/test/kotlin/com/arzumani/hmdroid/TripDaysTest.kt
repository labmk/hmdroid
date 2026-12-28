package com.arzumani.hmdroid

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TripDaysTest {
    private fun item(id: String, vararg fields: Pair<String, String>) = buildJsonObject { put("id", id); fields.forEach { put(it.first, it.second) } }
    private fun gap(id: String, starts: String? = null, vararg records: String) = buildJsonObject { put("id", id); starts?.let { put("starts", it) }; put("records", JsonArray(records.map { JsonPrimitive("hm://hmtrip/record/$it") })) }
    private val trip = item("t", "start" to "2027-05-10", "end" to "2027-05-14")

    @Test fun warningsStandBeforeTheirBookingAndTodayIsADayOfTheTrip() {
        val records = listOf(item("wish"), item("a", "day" to "2027-05-10"), item("b", "day" to "2027-05-12"), item("c", "day" to "2027-05-12"))
        val gaps = listOf(gap("about-c", "2027-05-10", "a", "c"), gap("night", "2027-05-10"), gap("alone", "2027-05-13", "gone"))
        fun ids(today: String) = TripDays.of(trip, records, gaps, today).map { day -> day.day to day.entries.map { it.item.word("id") } }
        assertEquals(listOf("2027-05-10" to listOf("a", "night"), "2027-05-12" to listOf("b", "about-c", "c"), "2027-05-13" to listOf("alone"), null to listOf("wish")), ids("2027-01-01"))
        assertEquals("2027-05-11" to emptyList<String>(), ids("2027-05-11")[1])
        assertEquals(4, ids("2027-05-12").size)
    }

    @Test fun tripsStandAsAPersonReachesForThem() {
        val past = item("past", "start" to "2027-01-01", "end" to "2027-01-03"); val older = item("older", "start" to "2026-01-01")
        val next = item("next", "start" to "2027-06-01"); val open = item("open"); val away = buildJsonObject { put("id", "away"); put("start", "2027-05-12"); put("archived", true) }
        val all = listOf(older, next, open, past, trip, away)
        assertEquals(listOf("t", "next", "open", "past", "older"), TripDays.order(all, "2027-05-12").map { it.word("id") })
        assertEquals("t", TripDays.current(all, "2027-05-14")!!.word("id"))
        assertEquals("next", TripDays.current(all, "2027-05-15")!!.word("id"))
        assertEquals("next", TripDays.current(all, "2028-01-01")!!.word("id"))
        assertEquals("away", TripDays.current(listOf(away), "2028-01-01")!!.word("id"))
    }

    @Test fun theNextJourneyIsTheOneUnderWayOrStillToLeave() {
        val records = listOf(item("out", "type" to "transport", "starts" to "2027-05-10T09:00:00Z", "ends" to "2027-05-10T11:00:00Z"), item("room", "type" to "lodging", "starts" to "2027-05-10T15:00:00Z"),
            item("home", "type" to "transport", "starts" to "2027-05-14T18:00:00Z"))
        fun at(now: String) = TripDays.nextJourney(trip, records, now)?.word("id")
        assertEquals(listOf("out", "out", "home", null, null), listOf("2027-05-10T07:00", "2027-05-10T10:59", "2027-05-10T11:01", "2027-05-14T18:01", "2027-05-09T07:00").map(::at))
    }

    @Test fun onePinAPlaceNumberedInOrder() {
        fun place(id: String, lat: Double, lon: Double) = buildJsonObject { put("id", id); putJsonObject("where") { put("lat", lat); put("lon", lon) } }
        val stops = TripDays.stops(listOf(place("a", 50.0, 10.0), item("none"), place("nowhere", 0.0, 0.0), place("b", 48.0, 11.0), place("c", 50.0001, 10.0001)), "where")
        assertEquals(listOf(1 to listOf("a", "c"), 2 to listOf("b")), stops.map { stop -> stop.number to stop.items.map { it.word("id") } })
    }
}
