package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.time.*
import java.time.format.DateTimeParseException
import java.util.Locale

/** The open tasks in the order somebody asks for them, the finished ones last. */
internal data class TaskGroup(val title: Int, val items: List<JsonObject>) {
    companion object {
        fun done(item: JsonObject) = item.flag("completed")
        fun due(item: JsonObject, zone: ZoneId): ZonedDateTime? = item.word("due")?.let { text ->
            try { if (text.length == 10) LocalDate.parse(text).atStartOfDay(zone) else OffsetDateTime.parse(text).atZoneSameInstant(zone) } catch (_: DateTimeParseException) { null }
        }
        /** Due at midnight means that day, so it is late only when the day has gone. */
        private fun late(due: ZonedDateTime, now: ZonedDateTime) = if (due.toLocalTime() == LocalTime.MIDNIGHT) due.toLocalDate() < now.toLocalDate() else due < now
        fun of(all: List<JsonObject>, finished: Boolean, now: ZonedDateTime): List<TaskGroup> {
            val open = all.filterNot(::done); val dated = open.mapNotNull { item -> due(item, now.zone)?.let { item to it } }.sortedWith(compareBy({ it.second.toInstant() }, { it.first.word("id") }))
            val tomorrow = now.toLocalDate().plusDays(1)
            return listOf(
                TaskGroup(R.string.tasks_overdue, dated.filter { late(it.second, now) }.map { it.first }),
                TaskGroup(R.string.tasks_today, dated.filter { !late(it.second, now) && it.second.toLocalDate() < tomorrow }.map { it.first }),
                TaskGroup(R.string.tasks_later, dated.filter { it.second.toLocalDate() >= tomorrow }.map { it.first }),
                TaskGroup(R.string.tasks_no_date, open.filter { due(it, now.zone) == null }),
                TaskGroup(R.string.tasks_finished, if (finished) all.filter(::done) else emptyList())
            ).filter { it.items.isNotEmpty() }
        }
        fun words(due: ZonedDateTime, locale: Locale) = EuropeanFormats.dayTitle(due.toLocalDate(), locale) + if (due.toLocalTime() == LocalTime.MIDNIGHT) "" else ", " + EuropeanFormats.time(due.toLocalTime())
    }
}

/** HMBI: Calendar, Tasks and Review under the shared bars. Review is the web's own page, so there is one of it. */
@Composable internal fun TimeHome(model: NativeViewsModel, calendar: CalendarModel, palette: NativePalette, places: BarPlaces, review: (@Composable (PaddingValues) -> Unit)? = null, open: (String) -> Unit = model::openTimeSection) {
    val section = if (review != null) "review" else model.timeSection
    val state = places.state(section)
    val locale = Locale.forLanguageTag(model.document.language)
    val now = LocalDate.now(calendar.zone)
    val page = model.page
    var finished by rememberSaveable { mutableStateOf(false) }
    val searched = page.parameters["q"].orEmpty()
    var query by rememberSaveable(section, model.timeSearching) { mutableStateOf(searched) }
    val searching = model.timeSearching && review == null
    LaunchedEffect(query, searching) {
        if (!searching || query.trim() == searched) return@LaunchedEffect
        delay(400); while (model.busy) delay(50)
        if (query.trim() != model.page.parameters["q"].orEmpty()) model.search(query.trim())
    }
    val strip = rememberStrip(calendar)
    val sections = model.timeSections
    val tasks = section != "review" && section != "calendar"
    val scrolled = calendar.mode.days != null
    val away = section == "calendar" && !searching && when (calendar.mode) {
        CalendarMode.MONTH -> YearMonth.from(calendar.anchor) != YearMonth.from(now)
        CalendarMode.YEAR -> calendar.anchor.year != now.year
        else -> now.toEpochDay() !in strip.visible
    }
    val subtitle = when { tasks || review != null -> sections.first { it.id == section }.title; searching -> stringResource(R.string.native_search)
        else -> calendarTitle(calendar, strip, locale) }
    val options = when {
        tasks -> listOf(BarItem(stringResource(R.string.tasks_show_finished), finished) { finished = !finished })
        section == "calendar" && !searching -> CalendarMode.entries.mapIndexed { at, mode -> BarItem(stringResource(mode.label), calendar.mode == mode, divided = at == 4) { showMode(calendar, strip, mode, now) } }
        else -> emptyList()
    }
    val make = if (tasks) createItems(model) else if (model.canCreateEvent && review == null) listOf(BarItem(stringResource(R.string.calendar_new)) { model.newEvent() }) else emptyList()
    val today = stringResource(R.string.calendar_today)
    FloatingBars(palette, state, "HMBI", subtitle, sections = sections, section = section, open = open, options = options, enabled = !model.busy || review != null,
        search = if (searching) BarSearch(query, stringResource(if (tasks) R.string.bar_search_in else R.string.calendar_search_hint, subtitle.lowercase(locale)), { query = it }) { query = ""; model.closeTimeSearch() } else null,
        openSearch = { if (review != null) open("calendar"); model.openTimeSearch() },
        corner = {
            if (tasks && make.size == 1) BarButton(make[0].title, palette, size = BAR_BOTTOM, enabled = !model.busy, action = make[0].act) { SharedIcon("add", it) }
            else ToolsButton(appTools(model, make), palette, !model.busy)
        },
        act = if (away) ({ BarText(today, palette) { calendar.go(now); if (scrolled) strip.go(calendar.anchor, calendar.mode.days!!) } }) else null,
        notice = { FloatingNotices(model, palette) }
    ) { room ->
        when {
            review != null -> review(room)
            tasks || searching && searched.isNotEmpty() -> places.holder.SaveableStateProvider(if (searching) "search" else section) {
                TimeList(model, palette, locale, room, state, if (tasks) TaskGroup.of(page.rows, finished, ZonedDateTime.now(calendar.zone)) else null)
            }
            else -> CalendarScreen(model, calendar, strip, palette, Modifier.padding(top = room.calculateTopPadding()), room.calculateBottomPadding(), state)
        }
    }
}

@Composable private fun TimeList(model: NativeViewsModel, palette: NativePalette, locale: Locale, room: PaddingValues, state: FloatingState, groups: List<TaskGroup>?) {
    val zone = ZoneId.systemDefault()
    LazyColumn(Modifier.fillMaxSize().nestedScroll(state), rememberLazyListState(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (groups == null) items(model.page.rows, key = { it.word("id")!! }) { NativeListItem(model, it, palette) }
        else groups.forEach { group ->
            item(key = "group:${group.title}") { Box(Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() }) { Label(stringResource(group.title), palette.text) } }
            items(group.items, key = { it.word("id")!! }) { TaskRow(model, it, palette, zone, locale) }
        }
        if (model.page.rows.isEmpty() && !model.busy && model.error == null) item { Label(stringResource(R.string.native_empty), palette.muted) }
        if (model.page.next != null) item { NativeButton(stringResource(R.string.native_more), null, palette, !model.busy) { model.more() } }
    }
}

@Composable private fun TaskRow(model: NativeViewsModel, item: JsonObject, palette: NativePalette, zone: ZoneId, locale: Locale) {
    val title = model.itemTitle(item); val done = TaskGroup.done(item); val tick = model.taskTick(item)
    val name = stringResource(if (done) R.string.tasks_reopen else R.string.tasks_finish, title)
    Row(Modifier.fillMaxWidth().background(palette.raised, RoundedCornerShape(12.dp)).border(1.dp, palette.border, RoundedCornerShape(12.dp)), verticalAlignment = Alignment.CenterVertically) {
        if (tick != null) Box(Modifier.size(48.dp).clickable(enabled = !model.busy, role = Role.Checkbox) { model.finishTask(item) }
            .semantics { contentDescription = name; selected = done }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).background(if (done) palette.accent else palette.raised, CircleShape).border(2.dp, if (done) palette.accent else palette.muted, CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                if (done) Label("✓", palette.background)
            }
        }
        Column(Modifier.weight(1f).clickable(enabled = !model.busy, role = Role.Button) { model.detail(item) }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
            Label(title, if (done) palette.muted else palette.text)
            TaskGroup.due(item, zone)?.let { Label(TaskGroup.words(it, locale), palette.muted) }
            model.field("subtitle")?.takeIf { it != "due" }?.let { key -> item[key]?.takeUnless { it == JsonNull }?.let { value -> nativePlain(value, null).takeIf(String::isNotBlank)?.let { Label(it, palette.muted) } } }
        }
    }
}
