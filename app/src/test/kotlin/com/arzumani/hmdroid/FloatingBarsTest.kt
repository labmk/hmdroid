package com.arzumani.hmdroid

import kotlinx.serialization.json.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class FloatingBarsTest {
    private fun ScrollTuck.through(vararg offsets: Float) = offsets.fold(this) { tuck, at -> tuck.moved(at) }

    @Test fun barsTuckOnTheWayDownAndReturnOnTheWayUp() {
        assertFalse(ScrollTuck().through(0f, 30f).pastTop)
        assertTrue(ScrollTuck().through(0f, 30f, 90f).tucked)
        val away = ScrollTuck().through(0f, 60f, 200f, 800f)
        assertTrue("a resting finger changes nothing", away.through(790f, 760f).tucked)
        assertFalse(away.through(700f).tucked)
        assertEquals(ScrollTuck(), away.moved(0f))
    }

    @Test fun aPinchSettlesAtOneThreeOrSevenDaysAndPastAWeekAtAMonth() {
        assertEquals(listOf(1, 1, 3, 3, 7, 7, null), listOf(.8f, 1.6f, 2f, 4.5f, 5f, 7.8f, 8.2f).map(::settledSpan))
    }

    @Test fun theTwoWeeksStartOnMondayAndOtherWidthsAtTheDay() {
        val saturday = LocalDate.of(2026, 12, 26)
        assertEquals(LocalDate.of(2026, 12, 21), CalendarMode.WEEK.first(saturday))
        assertEquals(LocalDate.of(2026, 12, 21), CalendarMode.WORK.first(saturday))
        assertEquals(saturday, CalendarMode.THREE.first(saturday))
        assertEquals(CalendarMode.THREE, CalendarMode.of(3))
        assertEquals(LocalDate.of(2027, 1, 1), CalendarWindow.month(YearMonth.of(2026, 12)).until)
    }

    @Test fun tasksStandInTheOrderSomebodyAsksForThem() {
        fun task(id: String, due: String?, done: Boolean = false) = buildJsonObject { put("id", id); due?.let { put("due", it) }; put("completed", done) }
        val now = ZonedDateTime.of(2026, 12, 26, 15, 0, 0, 0, ZoneId.of("UTC"))
        val all = listOf(task("later", "2026-12-27"), task("none", null), task("done", "2026-12-01", true), task("this-morning", "2026-12-26T09:00:00Z"), task("all-day", "2026-12-26"), task("broken", "soon"))
        fun ids(finished: Boolean) = TaskGroup.of(all, finished, now).map { group -> group.title to group.items.map { it.word("id") } }
        assertEquals(listOf(R.string.tasks_overdue to listOf("this-morning"), R.string.tasks_today to listOf("all-day"), R.string.tasks_later to listOf("later"), R.string.tasks_no_date to listOf("none", "broken")), ids(false))
        assertEquals(R.string.tasks_finished to listOf("done"), ids(true).last())
    }
}
