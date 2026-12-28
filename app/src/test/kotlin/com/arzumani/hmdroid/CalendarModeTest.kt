package com.arzumani.hmdroid

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarModeTest {
    private val dates = generateSequence(LocalDate.of(2023, 12, 25)) { it.plusDays(1) }.takeWhile { it.year < 2027 }.toList()

    private val paged = CalendarMode.entries.filter { it.days == null }

    @Test fun everyDateLiesInsideItsOwnPeriod() = paged.forEach { mode -> dates.forEach { day ->
        val page = mode.page(day)
        assertTrue("$mode $day", page in 0 until mode.pages && day >= mode.start(page) && day < mode.start(page + 1))
    } }

    @Test fun weeksStartOnMondayAndHoldTheirDay() = listOf(CalendarMode.WORK, CalendarMode.WEEK).forEach { mode -> dates.forEach { day ->
        val first = mode.first(day)
        assertEquals(DayOfWeek.MONDAY, first.dayOfWeek)
        assertTrue("$mode $day", ChronoUnit.DAYS.between(first, day) in 0..6)
    } }
}
