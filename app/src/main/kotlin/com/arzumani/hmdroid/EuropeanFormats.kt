package com.arzumani.hmdroid

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale

// locale-check: formatter
internal object EuropeanFormats {
    val weekFields: WeekFields = WeekFields.ISO
    const val use24HourClock = true
    private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)
    private val monthFormat = DateTimeFormatter.ofPattern("MM.uuuu", Locale.ROOT)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    fun date(value: LocalDate): String = value.format(dateFormat)
    fun longDate(value: LocalDate, locale: Locale): String =
        value.format(DateTimeFormatter.ofPattern("d MMM uuuu", locale))

    fun dayTitle(value: LocalDate, locale: Locale): String = value.format(DateTimeFormatter.ofPattern("EEE, d MMM uuuu", locale))
    fun dayMonth(value: LocalDate, locale: Locale): String = value.format(DateTimeFormatter.ofPattern("d MMM", locale))
    fun monthTitle(value: YearMonth, locale: Locale): String = value.format(DateTimeFormatter.ofPattern("LLLL uuuu", locale))
    fun weekday(value: java.time.DayOfWeek, locale: Locale): String = value.getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE, locale)

    fun time(value: LocalTime): String = value.format(timeFormat)

    fun dateValue(value: String): String = runCatching {
        if (value.length == 7) YearMonth.parse(value).format(monthFormat) else date(LocalDate.parse(value))
    }.getOrDefault(value)

    fun dateTimeValue(value: String): String = runCatching {
        val timestamp = OffsetDateTime.parse(value)
        dateTime(timestamp.toLocalDate(), timestamp.toLocalTime())
    }.getOrDefault(value)

    /** App-owned sync completion is an instant; its status uses the current device zone. */
    fun completionTime(value: String, zone: ZoneId = ZoneId.systemDefault()): String = runCatching {
        val timestamp = Instant.parse(value).atZone(zone)
        dateTime(timestamp.toLocalDate(), timestamp.toLocalTime())
    }.getOrDefault(value)

    fun receiptTime(seconds: Long, zone: ZoneId = ZoneId.systemDefault()): String? = try {
        val timestamp = Instant.ofEpochSecond(seconds).atZone(zone)
        dateTime(timestamp.toLocalDate(), timestamp.toLocalTime())
    } catch (_: DateTimeException) {
        null
    }

    private fun dateTime(date: LocalDate, time: LocalTime): String = "${date(date)} ${time(time)}"
}
