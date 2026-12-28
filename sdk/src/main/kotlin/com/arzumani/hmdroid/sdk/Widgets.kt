package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.time.*

/** One row of a list card, with the item a tap opens. */
data class WidgetRow(val text: String, val sub: String?, val at: Instant?, val uri: String?)

/** A card as HMC answers it (contract 2.22 and 2.29). A masked card has a title and no values. */
class WidgetCard internal constructor(val document: JsonObject) {
    val id = document.text("id")?.takeIf { it.matches(CARD_ID) } ?: throw ProtocolException("Invalid card id")
    val app = document.text("app")
    val template = document.text("template") ?: throw ProtocolException("Missing card template")
    val role = document.text("role")
    val masked = document.flag("masked")
    val uri = document.text("uri")?.takeIf { it.startsWith("hm://") }
    val refresh = (document.integer("refresh") ?: throw ProtocolException("Missing card refresh")).coerceIn(900, 86400)
    val data = document["data"] as? JsonObject ?: throw ProtocolException("Missing card data")
    val starts = document.text("starts")?.let(::moment)
    val rows = (if ("rows" in data) data.objects("rows") else emptyList()).take(5).map { row ->
        WidgetRow(row.text("text") ?: throw ProtocolException("Missing row text"), row.text("sub"), row.text("at")?.let(::moment), row.text("uri")?.takeIf { it.startsWith("hm://") })
    }
    fun title(language: String): String = (document["title"] as? JsonObject)?.let { it.text(language) ?: it.text("en") } ?: throw ProtocolException("Missing card title")
    private companion object {
        val CARD_ID = Regex("[A-Za-z0-9._:-]{1,128}")
        fun moment(value: String): Instant? = runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
    }
}

class WidgetFeed(val document: JsonObject) {
    val surface = document.text("surface") ?: throw ProtocolException("Missing surface")
    /** A card this client cannot read is left out; the others stay. */
    val cards = (document["cards"] as? JsonArray ?: throw ProtocolException("Missing cards")).mapNotNull { card -> runCatching { WidgetCard(card.jsonObject) }.getOrNull() }
    private val stale = (if ("apps" in document) document.objects("apps") else emptyList()).filter { it.text("state") == "stale" }.mapNotNull { it.text("app") }.toSet()
    fun stale(card: WidgetCard) = card.app in stale
}

data class WallpaperSource(val app: String, val id: String, val title: String)

/** What one reading of the feed says at a later moment, without another reading. */
class WidgetSchedule(feed: WidgetFeed, private val readAt: Instant, private val zone: ZoneId) {
    data class Line(val card: WidgetCard, val row: WidgetRow)
    val agenda = feed.cards.filter { it.role == "agenda" && it.template == "list" }
    val trip = feed.cards.firstOrNull { it.role == "trip" && it.template == "stat" }
    val legs = feed.cards.firstOrNull { it.role == "trip" && it.template == "list" && it.app == trip?.app && (it.masked || it.uri == trip?.uri) }
    private fun day(moment: Instant) = moment.atZone(zone).toLocalDate()
    private fun ordered(cards: List<WidgetCard>) = cards.flatMap { card -> card.rows.map { Line(card, it) } }.sortedBy { it.row.at ?: Instant.MAX }
    fun today(now: Instant): List<Line> = ordered(agenda + listOfNotNull(legs)).filter { line ->
        val at = line.row.at ?: return@filter false
        // An all-day event began at midnight, before the feed was read, and still counts.
        day(at) == day(now) && (at >= now || line.card.role == "agenda" && at < readAt && at == day(at).atStartOfDay(zone).toInstant())
    }
    fun nextEventDay(now: Instant): LocalDate? = ordered(agenda).mapNotNull { it.row.at }.firstOrNull { it > now && day(it) != day(now) }?.let(::day)
    fun nextLeg(now: Instant): Line? = ordered(listOfNotNull(legs)).firstOrNull { line -> line.row.at?.let { it >= now } ?: true }
    fun daysUntilTrip(now: Instant): Long? = trip?.starts?.takeIf { it > now }?.let { java.time.temporal.ChronoUnit.DAYS.between(day(now), day(it)) }
    /** The next moment the drawing changes by itself: a passed row, midnight or the departure. */
    fun nextChange(now: Instant): Instant = (ordered(agenda + listOfNotNull(legs)).mapNotNull { it.row.at } + listOfNotNull(trip?.starts, day(now).plusDays(1).atStartOfDay(zone).toInstant()))
        .filter { it > now }.min().plusSeconds(1)
}
