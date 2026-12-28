package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.*

class WidgetTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()
    private fun feed(text: String) = WidgetFeed(Json.parseToJsonElement(text).jsonObject)
    private val sample = feed("""{"surface":"home","cards":[
        {"id":"today","app":"hmbi","title":{"en":"Today","ru":"Сегодня"},"template":"list","role":"agenda","refresh":60,"sensitivity":"personal","data":{"rows":[
            {"text":"All day","at":"2026-12-24T00:00:00+01:00"},{"text":"Lunch","at":"2026-12-24T12:30:00+01:00","uri":"hm://hmbi/event/7"},{"text":"Tomorrow","at":"2026-12-25T09:00:00+01:00"}]}},
        {"id":"trip","app":"hmtrip","title":{"en":"Trip"},"template":"stat","role":"trip","refresh":3600,"uri":"hm://hmtrip/trip/1","starts":"2026-12-27T08:00:00+01:00","data":{"value":"3","note":"Lisbon"}},
        {"id":"legs","app":"hmtrip","title":{"en":"Legs"},"template":"list","role":"trip","refresh":3600,"uri":"hm://hmtrip/trip/1","data":{"rows":[{"text":"Train","at":"2026-12-24T18:00:00+01:00"}]}},
        {"id":"other","app":"hmtrip","title":{"en":"Legs"},"template":"list","role":"trip","refresh":3600,"uri":"hm://hmtrip/trip/2","data":{"rows":[{"text":"Wrong trip","at":"2026-12-24T19:00:00+01:00"}]}},
        {"id":"bad id!","title":{"en":"Broken"},"template":"stat","refresh":900,"data":{"value":"1"}}],
        "apps":[{"app":"hmtrip","state":"stale"},{"app":"hmbi","state":"ok"}]}""")

    @Test fun aCardThatCannotBeReadLeavesTheOthers() {
        assertEquals(listOf("today", "trip", "legs", "other"), sample.cards.map { it.id })
        assertEquals("Сегодня", sample.cards[0].title("ru")); assertEquals("Trip", sample.cards[1].title("ru"))
        assertEquals(900, sample.cards[0].refresh); assertTrue(sample.stale(sample.cards[1])); assertFalse(sample.stale(sample.cards[0]))
    }
    @Test fun oneReadingFollowsTheDay() {
        val schedule = WidgetSchedule(sample, at("2026-12-24T08:00:00"), zone)
        assertEquals(listOf("All day", "Lunch", "Train"), schedule.today(at("2026-12-24T08:00:00")).map { it.row.text })
        assertEquals(listOf("All day", "Train"), schedule.today(at("2026-12-24T13:00:00")).map { it.row.text })
        assertEquals(LocalDate.of(2026, 12, 25), schedule.nextEventDay(at("2026-12-24T13:00:00")))
        assertEquals(3L, schedule.daysUntilTrip(at("2026-12-24T13:00:00"))); assertNull(schedule.daysUntilTrip(at("2026-12-27T09:00:00")))
        assertEquals("Train", schedule.nextLeg(at("2026-12-24T13:00:00"))?.row?.text); assertNull(schedule.nextLeg(at("2026-12-24T18:30:00")))
    }
    @Test fun theDrawingChangesAtTheNextRowMidnightOrDeparture() {
        val schedule = WidgetSchedule(sample, at("2026-12-24T08:00:00"), zone)
        assertEquals(at("2026-12-24T12:30:01"), schedule.nextChange(at("2026-12-24T08:00:00")))
        assertEquals(at("2026-12-25T00:00:01"), schedule.nextChange(at("2026-12-24T19:30:00")))
        assertEquals(at("2026-12-27T08:00:01"), schedule.nextChange(at("2026-12-27T01:00:00")))
    }
}
