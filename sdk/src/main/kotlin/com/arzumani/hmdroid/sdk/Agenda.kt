package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.time.*

/** One dated item placed in time. An all-day one covers the dates its own value prints, whatever zone reads it. */
class AgendaEvent internal constructor(val item: JsonObject, val start: Instant, val end: Instant, val allDay: Boolean,
    private val localStart: OffsetDateTime, private val localEnd: OffsetDateTime?) {
    val id: String get() = item.text("id")!!
    /** An end at 00:00 ends the day before. */
    fun days(zone: ZoneId): ClosedRange<LocalDate> {
        fun last(end: LocalDateTime): LocalDate = if (end.toLocalTime() == LocalTime.MIDNIGHT) end.toLocalDate().minusDays(1) else end.toLocalDate()
        val first = if (allDay) localStart.toLocalDate() else start.atZone(zone).toLocalDate()
        val until = if (allDay) localEnd?.let { last(it.toLocalDateTime()) } ?: first else last(end.atZone(zone).toLocalDateTime())
        return first..maxOf(first, until)
    }
    /** The minutes of [day] the event covers, for a timed one. */
    fun minutes(day: LocalDate, zone: ZoneId): IntRange {
        val from = start.atZone(zone); val until = end.atZone(zone)
        val first = if (from.toLocalDate() < day) 0 else from.hour * 60 + from.minute
        val last = if (until.toLocalDate() > day) 24 * 60 else until.hour * 60 + until.minute
        return first..maxOf(first, last)
    }
    companion object {
        fun of(item: JsonObject, entity: JsonObject): AgendaEvent? {
            fun moment(key: String?) = key?.let { item.text(it) }?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
            val start = moment(entity.objects("fields").firstOrNull { it.text("role") == "date" }?.text("key")) ?: return null
            val end = moment((entity["list"]!!.jsonObject["range"] as? JsonObject)?.text("end") ?: "end")?.takeIf { it.toInstant() > start.toInstant() }
            return AgendaEvent(item, start.toInstant(), end?.toInstant() ?: start.toInstant().plusSeconds(3600), item.flag("all_day"), start, end)
        }
    }
}

/** The events of a window of days (`custom:hmbi.calendar`). The server has expanded what repeats. */
class Agenda(events: List<AgendaEvent>) {
    val events = events.sortedWith(compareBy({ it.start }, { it.id }))
    fun on(day: LocalDate, zone: ZoneId): List<AgendaEvent> = events.filter { day in it.days(zone) }.sortedByDescending { it.allDay }
    fun within(from: LocalDate, until: LocalDate, zone: ZoneId) = Agenda(events.filter { touches(it, from, until, zone) })

    /** One event in a week row of a month, over its columns of that row. */
    data class Band(val event: AgendaEvent, val columns: IntRange)
    data class Week(val days: List<LocalDate?>, val rows: List<List<Band>>, val counts: List<Int>, val hidden: List<Int>)
    /** Monday-first weeks. An event of several days keeps one lane across its row, before single days fill the rest. */
    fun month(month: YearMonth, zone: ZoneId, lanes: Int = 2): List<Week> {
        val spans = events.map { it to it.days(zone) }.sortedWith(compareBy({ (_, days) -> days.start == days.endInclusive }, { (event, _) -> !event.allDay }, { (event, _) -> event.start }, { (event, _) -> event.id }))
        return weeks(month).map { days ->
            val rows = List(lanes) { mutableListOf<Band>() }; val counts = IntArray(7); val hidden = IntArray(7)
            spans.forEach { (event, span) ->
                val touched = days.indices.filter { days[it]?.let(span::contains) == true }
                if (touched.isEmpty()) return@forEach
                val band = Band(event, touched.first()..touched.last())
                band.columns.forEach { counts[it]++ }
                val row = rows.firstOrNull { row -> row.none { it.columns.first <= band.columns.last && band.columns.first <= it.columns.last } }
                if (row != null) row += band else band.columns.forEach { hidden[it]++ }
            }
            Week(days, rows.filter { it.isNotEmpty() }, counts.toList(), hidden.toList())
        }
    }

    companion object {
        const val MODULE = "hmbi.calendar"
        /** Dated by a moment, and read by a range of days or restarted at a month. */
        fun fits(entity: JsonObject): Boolean {
            val list = entity["list"] as? JsonObject ?: return false
            return entity.objects("fields").any { it.text("role") == "date" && it.text("type") == "datetime" } && (list["range"] is JsonObject || list.flag("histogram"))
        }
        fun weeks(month: YearMonth): List<List<LocalDate?>> {
            val lead = month.atDay(1).dayOfWeek.value - 1
            val cells = List<LocalDate?>(lead) { null } + (1..month.lengthOfMonth()).map(month::atDay)
            return (cells + List<LocalDate?>((7 - cells.size % 7) % 7) { null }).chunked(7)
        }
        private fun touches(event: AgendaEvent, from: LocalDate, until: LocalDate, zone: ZoneId) = event.days(zone).let { it.start < until && it.endInclusive >= from }
        /** [until] is the first day after the window. */
        fun of(items: List<JsonObject>, entity: JsonObject, from: LocalDate, until: LocalDate, zone: ZoneId) =
            Agenda(items.mapNotNull { AgendaEvent.of(it, entity) }.filter { touches(it, from, until, zone) })
        /** Lane and number of lanes for each of one day's timed events, so those that overlap stand side by side. */
        fun lanes(events: List<AgendaEvent>): Map<String, Pair<Int, Int>> {
            val placed = mutableMapOf<String, Pair<Int, Int>>(); val cluster = mutableListOf<Pair<String, Int>>(); val ends = mutableListOf<Instant>()
            var until = Instant.MIN
            fun close() { cluster.forEach { (id, lane) -> placed[id] = lane to maxOf(1, ends.size) }; cluster.clear(); ends.clear() }
            events.sortedBy { it.start }.forEach { event ->
                if (event.start >= until) close()
                val free = ends.indexOfFirst { it <= event.start }
                if (free >= 0) ends[free] = event.end else ends += event.end
                cluster += event.id to (if (free >= 0) free else ends.lastIndex)
                until = maxOf(until, event.end)
            }
            close(); return placed
        }
    }
}

/** Reads the window from the server. An app without a day range is paged back by start, 62 days before the window. */
fun ViewsClient.agenda(kind: String, from: LocalDate, until: LocalDate, zone: ZoneId): Agenda {
    val entity = views.entity(kind)
    if (entity["list"]!!.jsonObject["range"] is JsonObject)
        return Agenda.of(listAll(kind, mapOf("from" to from.toString(), "to" to until.minusDays(1).toString())), entity, from, until, zone)
    val floor = from.minusDays(62).atStartOfDay(zone).toInstant().minusSeconds(26 * 3600) // All-day dates use the event's own offset.
    val found = mutableListOf<JsonObject>(); var after: String? = null
    repeat(20) {
        val page = list(kind, listOfNotNull("limit" to "100", "until" to YearMonth.from(until.minusDays(1)).toString(), after?.let { "after" to it }).toMap())
        val rows = page.objects("items"); found += rows
        after = (page["next"] as? JsonPrimitive)?.contentOrNull
        if (after == null || rows.any { row -> AgendaEvent.of(row, entity)?.let { it.start < floor } == true }) return Agenda.of(found, entity, from, until, zone)
    }
    return Agenda.of(found, entity, from, until, zone)
}

/** The carried occurrences, without those whose event the person deleted here. Second: a change is still waiting. */
fun CarriedReader.agenda(kind: String, from: LocalDate, until: LocalDate, zone: ZoneId): Pair<Agenda, Boolean>? {
    if (!carries(kind)) return null
    val entity = views.entity(kind)
    val parent = entity.objects("fields").firstOrNull { it.text("type") == "ref" && it.text("of") == "event" }?.text("key")
    val asOf = store.publication()?.integer("as_of") ?: 0
    val open = outbox.operations().filter { op -> op.text("kind") in setOf(kind, "event") && op.text("state") !in setOf("discarded", "failed") &&
        !(op.text("state") == "sent" && ((op["answer"] as? JsonObject)?.integer("rev") ?: 0) <= asOf) }
    val deleted = open.filter { it.text("kind") == "event" && it["action"]?.jsonObject?.text("method") == "DELETE" }.mapNotNull { it.text("target")?.let(outbox::resolve) }.toSet()
    val rows = outbox.projected(kind, views).filter { row -> parent == null || row.text(parent)?.substringAfterLast('/') !in deleted }
    return Agenda.of(rows, entity, from, until, zone) to open.isNotEmpty()
}
