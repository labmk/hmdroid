package com.arzumani.hmdroid

import androidx.compose.runtime.*
import com.arzumani.hmdroid.sdk.*
import java.io.IOException
import java.time.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** The periods the calendar can show. Each has a page number, so a swipe is one page. */
internal enum class CalendarMode(val label: Int, val pages: Int, /** Visible days of the one strip; null for a month and a year. */ val days: Int? = null) {
    DAY(R.string.calendar_day, 0, 1), THREE(R.string.calendar_three, 0, 3), WORK(R.string.calendar_work, 0, 5), WEEK(R.string.calendar_week, 0, 7),
    MONTH(R.string.calendar_month, 3_000), YEAR(R.string.calendar_year, 250);

    /** Of a month or a year. The strip has no pages: it stands at any day. */
    fun page(day: LocalDate): Int = (if (this == YEAR) day.year - 1970 else (day.year - 1970) * 12 + day.monthValue - 1).coerceIn(0, pages - 1)
    fun start(page: Int): LocalDate = if (this == YEAR) LocalDate.of(1970 + page, 1, 1) else LocalDate.of(1970, 1, 1).plusMonths(page.toLong())
    /** Where the mode puts a chosen day: the two weeks start on Monday, every other width at the day itself. */
    fun first(day: LocalDate): LocalDate = if (this == WORK || this == WEEK) day.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) else day
    companion object { fun of(days: Int) = entries.first { it.days == days } }
}
internal data class CalendarWindow(val from: LocalDate, val until: LocalDate) {
    operator fun contains(other: CalendarWindow) = from <= other.from && other.until <= until
    val days get() = java.time.temporal.ChronoUnit.DAYS.between(from, until)
    companion object { fun month(month: YearMonth) = CalendarWindow(month.atDay(1), month.plusMonths(1).atDay(1)) }
}

/** Reads the calendar's windows beside the page's own work: what is on screen first, then its neighbours. */
internal class CalendarModel(private val client: ViewsClient, val kind: String, mode: CalendarMode, private val main: android.os.Handler,
    private val connected: () -> Boolean, private val refused: (Exception) -> Unit, private val keep: (CalendarMode) -> Unit) {
    val zone: ZoneId get() = ZoneId.systemDefault()
    var mode by mutableStateOf(mode); private set
    var anchor by mutableStateOf<LocalDate>(mode.first(LocalDate.now())); private set
    /** The day whose schedule is open under the year. */
    var yearDay by mutableStateOf<LocalDate?>(null); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var fromCopy by mutableStateOf(false); private set
    /** Counts every request to go to a day, so choosing the same one again scrolls back to it. */
    var jump by mutableIntStateOf(0); private set
    var scroll = -1

    private class Held(val window: CalendarWindow, val agenda: Agenda, val epoch: Int, val read: Long, val copy: Boolean)
    private var held by mutableStateOf<List<Held>>(emptyList())
    private var epoch = 0
    private val turn = AtomicLong()
    private val reads = Executors.newSingleThreadExecutor()
    private val ahead = Executors.newSingleThreadExecutor()
    private val range = ((client.views.entity(kind)["list"] as kotlinx.serialization.json.JsonObject)["range"] as? kotlinx.serialization.json.JsonObject)
        ?.word("days")?.toLongOrNull()

    /** Whole months, so a changed width never waits for data; a year reads only the day open under it. */
    private fun windows(): List<CalendarWindow> = mode.days?.let { days -> listOf(YearMonth.from(anchor), YearMonth.from(anchor.plusDays(days - 1L))).distinct().map(CalendarWindow::month) }
        ?: if (mode == CalendarMode.YEAR) listOfNotNull(yearDay?.let { CalendarWindow(it, it.plusDays(1)) }) else listOf(CalendarWindow.month(YearMonth.from(anchor)))
    fun agenda(window: CalendarWindow): Agenda? = held.lastOrNull { window in it.window }?.let { if (it.window == window) it.agenda else it.agenda.within(window.from, window.until, zone) }
    fun month(month: YearMonth): Agenda? = held.lastOrNull { it.window == CalendarWindow.month(month) }?.agenda
    /** What a day holds, or null while it is not read. */
    fun on(day: LocalDate): List<AgendaEvent>? = (month(YearMonth.from(day)) ?: agenda(CalendarWindow(day, day.plusDays(1))))?.on(day, zone)
    val empty get() = windows().any { agenda(it) == null }
    private fun fresh(window: CalendarWindow) = held.any { window in it.window && !it.copy && it.epoch == epoch && android.os.SystemClock.elapsedRealtime() - it.read < 300_000 }

    fun pick(value: CalendarMode, day: LocalDate = anchor) { if (value == mode && day == anchor) return; mode = value; anchor = value.first(day); yearDay = null; keep(value); load() }
    /** To a chosen day. In a year its schedule opens. */
    fun go(day: LocalDate) { anchor = mode.first(day); if (mode == CalendarMode.YEAR) yearDay = day; jump++; load() }
    /** The strip came to rest with [day] at its left edge, as wide as [days]. */
    fun rest(day: LocalDate, days: Int) { val value = CalendarMode.of(days); if (value != mode) { mode = value; keep(value) }; anchor = day; load() }
    fun step(by: Int) = settle(mode.page(anchor) + by)
    /** A month or a year came to rest, by a swipe or a button. */
    fun settle(page: Int) {
        if (page == mode.page(anchor) || page !in 0 until mode.pages) return
        anchor = if (mode == CalendarMode.YEAR) mode.start(page) else anchor.plusMonths((page - mode.page(anchor)).toLong())
        yearDay = null; load()
    }
    fun openYearDay(day: LocalDate?) { yearDay = day; if (day != null) anchor = day; load() }
    /** Something changed on the server or here. What is drawn stays until its replacement is read. */
    fun refresh() { epoch++; load() }
    fun clear() { turn.incrementAndGet(); held = emptyList(); loading = false }
    fun close() { clear(); reads.shutdownNow(); ahead.shutdownNow() }

    fun load() {
        val stamp = turn.incrementAndGet(); val asked = windows().filterNot(::fresh); failed = false
        if (asked.isEmpty()) { loading = false; warm(stamp); return }
        loading = true; val asOf = epoch
        reads.execute { asked.forEachIndexed { at, window -> if (!read(window, stamp, asOf, at == asked.lastIndex)) return@execute } }
    }
    /** One window: the offline copy at once, then the server's answer. False when nothing after it is to be read. */
    private fun read(asked: CalendarWindow, stamp: Long, asOf: Int, last: Boolean): Boolean {
        if (stamp != turn.get()) return false
        fun show(agenda: Agenda, copy: Boolean, done: Boolean) = main.post {
            if (stamp != turn.get()) return@post
            add(listOf(asked to agenda), asOf, copy); fromCopy = copy && done; if (done && last) { loading = false; if (!copy) warm(stamp) }
        }
        try {
            val local = client.carried?.agenda(kind, asked.from, asked.until, zone)
            val online = connected()
            if (local != null) { val rest = !online || local.second; show(local.first, true, rest); if (rest) return true }
            try { show(live().agenda(kind, asked.from, asked.until, zone), copy = false, done = true) }
            catch (failure: Exception) {
                val passing = failure is HttpException && (failure.status in setOf(408, 429) || failure.status >= 500) || failure is IOException && failure !is HttpException
                if (local != null && passing) show(local.first, copy = true, done = true) else throw failure
            }
            return true
        } catch (failure: Exception) {
            main.post {
                if (stamp != turn.get()) return@post
                if (failure is HttpException && failure.status in setOf(401, 403, 404)) held = emptyList()
                loading = false; failed = true; refused(failure)
            }
            return false
        }
    }
    private fun live() = ViewsClient(client.app, client.views)
    private fun add(found: List<Pair<CalendarWindow, Agenda>>, asOf: Int, copy: Boolean) {
        val windows = found.map { it.first }.toSet(); val now = android.os.SystemClock.elapsedRealtime()
        held = (held.filter { it.window !in windows } + found.map { (window, agenda) -> Held(window, agenda, asOf, now, copy) }).takeLast(48)
    }
    /** The months around the one in sight, the nearest first. */
    private fun warm(stamp: Long) {
        if (range == null || mode == CalendarMode.YEAR || !connected()) return
        val here = YearMonth.from(anchor); val asOf = epoch
        val batches = listOf(1L, -1L, 2L, -2L, 3L).map { CalendarWindow.month(here.plusMonths(it)) }.filterNot(::fresh).map { listOf(it) }
        ahead.execute {
            for (batch in batches) {
                if (stamp != turn.get()) return@execute
                val read = runCatching { live().agenda(kind, batch.first().from, batch.last().until, zone) }.getOrNull() ?: return@execute // A visit reads it again.
                main.post { if (stamp == turn.get()) add(batch.map { it to read.within(it.from, it.until, zone) }, asOf, false) }
            }
        }
    }
}
