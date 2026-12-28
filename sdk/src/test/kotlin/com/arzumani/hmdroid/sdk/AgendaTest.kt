package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.*

/** `custom:hmbi.calendar` over invented occurrences, the cases hmobile's AgendaTests hold. */
class AgendaTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val entity = Json.parseToJsonElement("""{"kind":"occurrence","list":{"path":"api/hm/occurrences","histogram":true,"range":{"end":"end","days":62}},
        "fields":[{"key":"title","type":"text","role":"title"},{"key":"start","type":"datetime","role":"date"},{"key":"end","type":"datetime"},{"key":"all_day","type":"bool"}]}""").jsonObject
    private fun event(id: String, start: String, end: String? = null, allDay: Boolean = false) = AgendaEvent.of(buildJsonObject {
        put("id", id); put("title", id); put("start", start); put("end", end); put("all_day", allDay) }, entity)!!
    private fun day(value: String) = LocalDate.parse(value)

    @Test fun aMidnightEndLeavesTheDayOut() {
        val fair = event("fair", "2026-10-30T00:00:00+01:00", "2026-11-04T00:00:00+01:00", allDay = true)
        assertEquals(day("2026-10-30")..day("2026-11-03"), fair.days(zone))
        val late = event("late", "2026-10-31T23:30:00+01:00", "2026-11-01T00:00:00+01:00")
        assertEquals(day("2026-10-31")..day("2026-10-31"), late.days(zone))
        assertEquals(23 * 60 + 30..24 * 60, late.minutes(day("2026-10-31"), zone))
        assertEquals(day("2026-10-31")..day("2026-11-01"), event("over", "2026-10-31T23:30:00+01:00", "2026-11-01T01:00:00+01:00").days(zone))
    }
    @Test fun allDayDatesAreTheOnesPrintedInAnyZone() {
        val school = event("school", "2026-11-01T00:00:00+14:00", "2026-11-03T00:00:00+14:00", allDay = true)
        assertEquals(day("2026-11-01")..day("2026-11-02"), school.days(ZoneId.of("America/Los_Angeles")))
    }
    @Test fun withoutAnEndAnEventIsAnHour() {
        assertEquals(3600, event("a", "2026-10-26T09:30:00+01:00").let { it.end.epochSecond - it.start.epochSecond })
        assertEquals(3600, event("b", "2026-10-26T09:30:00+01:00", "2026-10-26T09:00:00+01:00").let { it.end.epochSecond - it.start.epochSecond })
    }
    @Test fun theDayTheClockChangesKeepsClockTimes() {
        val dinner = event("dinner", "2026-10-25T19:00:00+01:00", "2026-10-25T20:00:00+01:00")
        assertEquals(19 * 60..20 * 60, dinner.minutes(day("2026-10-25"), zone))
    }
    @Test fun aWindowKeepsWhatRunsIntoItAndADayListsAllDayFirst() {
        val rows = listOf(event("long", "2026-07-01T00:00:00+02:00", "2026-11-03T00:00:00+01:00", true), event("done", "2026-07-01T00:00:00+02:00", "2026-11-01T00:00:00+01:00", true),
            event("early", "2026-11-01T06:00:00+01:00"))
        val agenda = Agenda(rows).within(day("2026-11-01"), day("2026-12-01"), zone)
        assertEquals(listOf("long", "early"), agenda.on(day("2026-11-01"), zone).map { it.id })
        assertTrue(agenda.on(day("2026-11-03"), zone).isEmpty())
    }
    @Test fun overlappingEventsShareTheirDayInLanes() {
        val lanes = Agenda.lanes(listOf(event("a", "2026-11-02T09:00:00+01:00", "2026-11-02T11:00:00+01:00"), event("b", "2026-11-02T10:00:00+01:00", "2026-11-02T12:00:00+01:00"),
            event("c", "2026-11-02T11:00:00+01:00", "2026-11-02T11:30:00+01:00"), event("d", "2026-11-02T14:00:00+01:00")))
        assertEquals(mapOf("a" to (0 to 2), "b" to (1 to 2), "c" to (0 to 2), "d" to (0 to 1)), lanes)
    }
    @Test fun aMonthStartsOnMondayAndCountsWhatDoesNotFit() {
        assertEquals(6, Agenda.weeks(YearMonth.of(2026, 11)).size) // The first is a Sunday.
        val agenda = Agenda(listOf(event("one", "2026-11-03T09:00:00+01:00"), event("two", "2026-11-03T10:00:00+01:00"), event("trip", "2026-11-02T00:00:00+01:00", "2026-11-05T00:00:00+01:00", true)))
        val week = agenda.month(YearMonth.of(2026, 11), zone)[1]
        assertEquals("trip", week.rows[0].single().event.id); assertEquals(0..2, week.rows[0].single().columns)
        assertEquals("one", week.rows[1].single().event.id)
        assertEquals(listOf(1, 3, 1, 0, 0, 0, 0), week.counts); assertEquals(listOf(0, 1, 0, 0, 0, 0, 0), week.hidden)
    }
    @Test fun onlyADatedAndRestartableEntityFits() {
        assertTrue(Agenda.fits(entity))
        assertFalse(Agenda.fits(JsonObject(entity + ("list" to buildJsonObject { put("path", "x") }))))
    }
}
