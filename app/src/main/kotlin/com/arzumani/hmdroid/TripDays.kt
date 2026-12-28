package com.arzumani.hmdroid

import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** A booking, or a warning about one. */
internal data class TripEntry(val gap: Boolean, val item: JsonObject) { val id get() = (if (gap) "gap:" else "record:") + item.word("id") }
internal data class TripDay(val day: String?, val entries: List<TripEntry>)
/** One place on the map with every booking there, numbered in the order of the days. */
internal data class TripStop(val number: Int, val lat: Double, val lon: Double, val items: List<JsonObject>)

/** The rules of a trip's days, the same as on the web and the iPhone. Dates are `YYYY-MM-DD`. */
internal object TripDays {
    fun key(text: String?): String? = text?.take(10)?.takeIf { it.length == 10 && runCatching { LocalDate.parse(it) }.isSuccess }
    private fun start(trip: JsonObject) = key(trip.word("start"))
    private fun end(trip: JsonObject) = key(trip.word("end")) ?: start(trip)

    fun underway(trip: JsonObject, today: String): Boolean = start(trip)?.let { it <= today && end(trip)!! >= today } == true

    /**
     * Days in date order. A warning stands before the booking it is about, the last it names; one about no booking
     * ends the day it starts. Bookings with no date are the last day. During the trip today is a day even with nothing on it.
     */
    fun of(trip: JsonObject, records: List<JsonObject>, gaps: List<JsonObject>, today: String): List<TripDay> {
        val known = records.mapNotNull { it.word("id") }.toSet()
        val before = gaps.groupBy { gap -> gap.words("records").lastOrNull()?.substringAfterLast('/')?.takeIf(known::contains) }
        val days = sortedMapOf<String, MutableList<TripEntry>>(); val undated = mutableListOf<TripEntry>()
        records.forEach { record ->
            val entries = before[record.word("id")].orEmpty().map { TripEntry(true, it) } + TripEntry(false, record)
            (key(record.word("day"))?.let { days.getOrPut(it) { mutableListOf() } } ?: undated) += entries
        }
        before[null].orEmpty().forEach { gap -> key(gap.word("starts"))?.let { days.getOrPut(it) { mutableListOf() } += TripEntry(true, gap) } }
        if (underway(trip, today)) days.getOrPut(today) { mutableListOf() }
        return days.map { TripDay(it.key, it.value) } + if (undated.isEmpty()) emptyList() else listOf(TripDay(null, undated))
    }

    /** The one under way or coming next first, then later ones, those with no dates, and the past, latest first. Archived ones are left out. */
    fun order(trips: List<JsonObject>, today: String): List<JsonObject> {
        val live = trips.filterNot { it.flag("archived") }
        val (dated, open) = live.partition { start(it) != null }
        val (past, ahead) = dated.partition { end(it)!! < today }
        return ahead.sortedBy(::start) + open + past.sortedByDescending(::end)
    }

    /** The trip to open on: under way, else the next to start, else the one that ended last. */
    fun current(trips: List<JsonObject>, today: String): JsonObject? {
        val pool = trips.filterNot { it.flag("archived") }.ifEmpty { trips }
        return pool.firstOrNull { underway(it, today) } ?: pool.filter { (start(it) ?: "") > today }.minByOrNull { start(it)!! }
            ?: pool.filter { end(it) != null }.maxByOrNull { end(it)!! } ?: pool.firstOrNull()
    }

    /** The journey to have ready: the one under way or the first still to leave. Bookings hold their own local time, so `now` is the phone's clock. */
    fun nextJourney(trip: JsonObject, records: List<JsonObject>, now: String): JsonObject? {
        if (!underway(trip, now.take(10))) return null
        return records.firstOrNull { r ->
            val starts = r.word("starts")?.take(16) ?: return@firstOrNull false
            r.word("type") == "transport" && (starts >= now || r.word("ends")?.take(16)?.let { it >= now } == true)
        }
    }

    fun stops(records: List<JsonObject>, geo: String): List<TripStop> {
        val stops = linkedMapOf<Pair<Long, Long>, TripStop>()
        records.forEach { record ->
            val place = record[geo] as? JsonObject ?: return@forEach
            val lat = place.word("lat")?.toDoubleOrNull() ?: return@forEach; val lon = place.word("lon")?.toDoubleOrNull() ?: return@forEach
            if (lat == 0.0 && lon == 0.0) return@forEach
            val key = Math.round(lat * 1000) to Math.round(lon * 1000); val known = stops[key]
            stops[key] = known?.copy(items = known.items + record) ?: TripStop(stops.size + 1, lat, lon, listOf(record))
        }
        return stops.values.toList()
    }
}
