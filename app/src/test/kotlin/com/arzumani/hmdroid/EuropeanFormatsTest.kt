package com.arzumani.hmdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

class EuropeanFormatsTest {
    @Test fun completionInstantsUseDeviceZonesAcrossSeasonsAndDaylightSavingBoundaries() {
        val berlin = ZoneId.of("Europe/Berlin")
        val cases = listOf(
            "2026-11-29T12:57:00Z" to "29.11.2026 13:57",
            "2026-07-02T12:57:00Z" to "02.07.2026 14:57",
            "2026-11-29T23:30:00Z" to "30.11.2026 00:30",
            "2026-03-29T00:59:00Z" to "29.03.2026 01:59",
            "2026-03-29T01:00:00Z" to "29.03.2026 03:00",
            "2026-10-25T00:59:00Z" to "25.10.2026 02:59",
            "2026-10-25T01:00:00Z" to "25.10.2026 02:00"
        )
        for ((instant, expected) in cases) assertEquals(instant, expected, EuropeanFormats.completionTime(instant, berlin))
        assertEquals("28.11.2026 19:30", EuropeanFormats.completionTime("2026-11-29T00:30:00Z", ZoneId.of("America/New_York")))
        assertEquals("invalid", EuropeanFormats.completionTime("invalid", berlin))
    }

    @Test fun completionUsesCurrentDeviceZoneWhileDeclaredDatetimesRetainTheirOffset() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
            assertEquals("29.11.2026 13:57", EuropeanFormats.completionTime("2026-11-29T12:57:00Z"))
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals("29.11.2026 21:57", EuropeanFormats.completionTime("2026-11-29T12:57:00Z"))
            assertEquals("29.11.2026 12:57", EuropeanFormats.dateTimeValue("2026-11-29T12:57:00Z"))
            assertEquals("29.11.2026 14:57", EuropeanFormats.dateTimeValue("2026-11-29T14:57:00+02:00"))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test fun datesTimesAndWeeksUseEuropeanOrderWithUsDeviceLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val sunday = LocalDate.of(2026, 10, 25)
            assertEquals("25.10.2026", EuropeanFormats.date(sunday))
            assertEquals("25 Oct 2026", EuropeanFormats.longDate(sunday, Locale.US))
            assertEquals("14:05", EuropeanFormats.time(LocalTime.of(14, 5)))
            assertEquals(LocalDate.of(2026, 10, 19), sunday.with(EuropeanFormats.weekFields.dayOfWeek(), 1))
            assertEquals("25.10.2026 14:05", EuropeanFormats.dateTimeValue("2026-10-25T14:05:00+01:00"))
            assertEquals("10.2026", EuropeanFormats.dateValue("2026-10"))
            assertEquals("25.10.2026 14:05", EuropeanFormats.receiptTime(1792937100, ZoneId.of("UTC")))
            assertNull(EuropeanFormats.receiptTime(Long.MAX_VALUE, ZoneId.of("UTC")))
        } finally {
            Locale.setDefault(original)
        }
    }
}
