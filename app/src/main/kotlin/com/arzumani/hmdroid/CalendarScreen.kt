package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arzumani.hmdroid.sdk.*
import java.net.URI
import java.time.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val hour = 48.dp
private val gutter = 32.dp

@Composable private fun Words(text: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 12.sp, bold: Boolean = false, lines: Int = 1, align: TextAlign = TextAlign.Start) =
    BasicText(text, modifier, TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable internal fun rememberStrip(calendar: CalendarModel): StripState {
    val scope = rememberCoroutineScope()
    return remember(calendar) {
        StripState(calendar.anchor, calendar.mode.days ?: 7, scope) { day, days -> if (days == null) calendar.pick(CalendarMode.MONTH, day) else calendar.rest(day, days) }
    }
}

/** From the menu or a pinch. A narrower width keeps the day that was in sight, today before any other. */
internal fun showMode(calendar: CalendarModel, strip: StripState, mode: CalendarMode, today: LocalDate, near: LocalDate? = null) {
    val was = calendar.mode.days
    val day = near ?: when { was == null -> calendar.yearDay ?: if (YearMonth.from(today) == YearMonth.from(calendar.anchor)) today else calendar.anchor
        today.toEpochDay() in strip.visible -> today; else -> strip.first }
    calendar.pick(mode, day)
    mode.days?.let { strip.go(calendar.anchor, it, jump = was == null) }
}

/** HMBI's calendar (`custom:hmbi.calendar`): one strip of days, a month or a year, and what the person has in it. */
@Composable internal fun CalendarScreen(model: NativeViewsModel, calendar: CalendarModel, strip: StripState, palette: NativePalette, modifier: Modifier, below: androidx.compose.ui.unit.Dp, bars: FloatingState) {
    val locale = Locale.forLanguageTag(model.document.language)
    val today = LocalDate.now(calendar.zone)
    Column(modifier.fillMaxSize()) {
        if (calendar.failed) Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Label(stringResource(R.string.calendar_failed), palette.text) }
            NativeButton(stringResource(R.string.retry_page), null, palette) { calendar.load() }
        } else if (calendar.fromCopy) Words(stringResource(R.string.calendar_copy), palette.muted, Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (calendar.mode.days != null) TimeGrid(model, calendar, strip, palette, locale, today, below)
            else key(calendar.mode) { Box(Modifier.fillMaxSize().pinch(calendar.mode) { closer ->
                if (calendar.mode == CalendarMode.YEAR) { if (closer) showMode(calendar, strip, CalendarMode.MONTH, today) }
                else showMode(calendar, strip, if (closer) CalendarMode.WEEK else CalendarMode.YEAR, today)
            }) { CalendarPages(model, calendar, strip, palette, locale, today, below) } }
            if (calendar.loading && calendar.empty) androidx.compose.ui.viewinterop.AndroidView(
                factory = { android.widget.ProgressBar(it) }, modifier = Modifier.align(Alignment.Center).size(48.dp))
        }
    }
}

@Composable private fun Arrow(sign: String, label: String, palette: NativePalette, action: () -> Unit) =
    Box(Modifier.size(48.dp).clickable(role = Role.Button, onClick = action).clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { action(); true } }, contentAlignment = Alignment.Center) {
        Words(sign, palette.accent, size = 28.sp)
    }

internal fun calendarTitle(calendar: CalendarModel, strip: StripState, locale: Locale): String = when (calendar.mode) {
    CalendarMode.MONTH -> EuropeanFormats.monthTitle(YearMonth.from(calendar.anchor), locale)
    CalendarMode.YEAR -> calendar.anchor.year.toString()
    else -> { val days = strip.visible; val first = LocalDate.ofEpochDay(days.first); val last = LocalDate.ofEpochDay(days.last)
        if (first == last) EuropeanFormats.dayTitle(first, locale)
        else (if (YearMonth.from(first) == YearMonth.from(last)) first.dayOfMonth.toString() else EuropeanFormats.dayMonth(first, locale)) + " – " + EuropeanFormats.longDate(last, locale) }
}

/** Two fingers step between the periods, once per gesture: apart goes closer, to fewer days. */
private fun Modifier.pinch(key: Any, step: (Boolean) -> Unit) = pointerInput(key) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var scale = 1f; var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } > 1) pinching = true
            if (pinching) { scale *= event.calculateZoom(); event.changes.forEach { it.consume() } }
        } while (event.changes.any { it.pressed })
        if (scale >= 1.2f) step(true) else if (scale <= 1 / 1.2f) step(false)
    }
}

@Composable private fun CalendarPages(model: NativeViewsModel, calendar: CalendarModel, strip: StripState, palette: NativePalette, locale: Locale, today: LocalDate, below: androidx.compose.ui.unit.Dp) {
    val mode = calendar.mode
    val pager = rememberPagerState(mode.page(calendar.anchor)) { mode.pages }
    var dragged by remember { mutableStateOf(false) }
    LaunchedEffect(pager) { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true } }
    // Only a finger's swipe moves the date: a button has moved it already, and its page follows.
    LaunchedEffect(pager) { snapshotFlow { pager.isScrollInProgress to pager.settledPage }.collect { (moving, page) -> if (!moving && dragged) { dragged = false; calendar.settle(page) } } }
    val target = mode.page(calendar.anchor)
    LaunchedEffect(target) { if (target != pager.currentPage && !dragged) { if (abs(target - pager.currentPage) == 1) pager.animateScrollToPage(target) else pager.scrollToPage(target) } }
    val previous = stringResource(R.string.calendar_previous); val next = stringResource(R.string.calendar_next)
    HorizontalPager(pager, Modifier.fillMaxSize().semantics { customActions = listOf(CustomAccessibilityAction(previous) { calendar.step(-1); true }, CustomAccessibilityAction(next) { calendar.step(1); true }) }, key = { it }) { page ->
        if (mode == CalendarMode.MONTH) MonthPage(model, calendar, strip, page, palette, locale, today, below) else YearPage(model, calendar, page, palette, locale, today, below)
    }
}

@Composable private fun eventTime(event: AgendaEvent, zone: ZoneId, locale: Locale): String {
    val days = event.days(zone)
    return if (days.start != days.endInclusive) EuropeanFormats.dayMonth(days.start, locale) + " – " + EuropeanFormats.longDate(days.endInclusive, locale)
        else if (event.allDay) stringResource(R.string.calendar_all_day)
        else EuropeanFormats.time(event.start.atZone(zone).toLocalTime()) + " – " + EuropeanFormats.time(event.end.atZone(zone).toLocalTime())
}

@Composable private fun DayNumber(day: LocalDate, chosen: Boolean, today: Boolean, palette: NativePalette) {
    val shape = RoundedCornerShape(12.dp)
    Words(day.dayOfMonth.toString(), if (chosen || today) palette.accent else palette.text, Modifier.widthIn(min = 28.dp)
        .background(if (chosen) palette.accent.copy(alpha = .15f) else Color.Transparent, shape)
        .border(1.dp, if (today) palette.accent else Color.Transparent, shape).padding(horizontal = 4.dp, vertical = 3.dp), 15.sp, bold = chosen || today, align = TextAlign.Center)
}
@Composable private fun dayName(day: LocalDate, today: LocalDate, locale: Locale) =
    EuropeanFormats.dayTitle(day, locale).let { if (day == today) stringResource(R.string.calendar_is_today, it) else it }

@Composable private fun EventCard(model: NativeViewsModel, event: AgendaEvent, time: String, palette: NativePalette, modifier: Modifier,
    place: Boolean = true, titleLines: Int = 1) {
    val title = model.calendarTitle(event)
    Row(modifier.padding(horizontal = 1.dp).background(palette.background, RoundedCornerShape(4.dp)).background(palette.accent.copy(alpha = .15f), RoundedCornerShape(4.dp))
        .clickable(enabled = !model.busy, role = Role.Button) { model.openOccurrence(event) }
        .clearAndSetSemantics { contentDescription = "$title, $time"; role = Role.Button; onClick { model.openOccurrence(event); true } }) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(palette.accent))
        Column(Modifier.padding(horizontal = 3.dp, vertical = 1.dp)) {
            Words(title, palette.text, size = 11.sp, bold = true, lines = titleLines)
            if (place) event.item.word("location")?.takeIf { it.isNotBlank() }?.let { Words(it, palette.muted, size = 11.sp) }
        }
    }
}

private data class Slot(val day: LocalDate, val minute: Int) { fun at(): LocalDateTime = day.atTime(minute / 60, minute % 60) }
private class Grab(val event: AgendaEvent, val from: Offset, val slot: Slot)

/** Days side by side over 24 hours, whole days above them. Holding an empty place makes an event there; holding a card moves it. */
@Composable private fun TimeGrid(model: NativeViewsModel, calendar: CalendarModel, strip: StripState, palette: NativePalette, locale: Locale, today: LocalDate, below: androidx.compose.ui.unit.Dp) {
    val zone = calendar.zone; val density = LocalDensity.current; val haptics = LocalHapticFeedback.current
    val clock = rememberScrollState(if (calendar.scroll >= 0) calendar.scroll else with(density) { (hour * 8).roundToPx() })
    DisposableEffect(clock) { onDispose { calendar.scroll = clock.value } }
    val previous = stringResource(R.string.calendar_previous); val next = stringResource(R.string.calendar_next)
    val span = calendar.mode.days ?: 7
    fun step(by: Int) { val day = strip.first.plusDays((by * if (span < 5) span else 7).toLong()); calendar.rest(day, span); strip.go(day, span) }
    val inset = with(density) { gutter.toPx() }
    // How many rows of whole days the days in sight need; the hours below them stay where they are while a day passes.
    val whole = strip.visible.maxOfOrNull { day -> calendar.on(LocalDate.ofEpochDay(day))?.count { it.allDay } ?: 0 } ?: 0
    val line = with(density) { 16.sp.toDp() } + 6.dp
    Column(Modifier.fillMaxSize().stripGestures(strip, inset).semantics {
        customActions = listOf(CustomAccessibilityAction(previous) { step(-1); true }, CustomAccessibilityAction(next) { step(1); true })
    }) {
        DayRow(strip, Modifier.padding(start = gutter, top = 6.dp, bottom = 4.dp)) { day ->
            val name = dayName(day, today, locale)
            Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = name }, horizontalAlignment = Alignment.CenterHorizontally) {
                Words(EuropeanFormats.weekday(day.dayOfWeek, locale), palette.muted, size = 11.sp)
                DayNumber(day, false, day == today, palette)
            }
        }
        if (whole > 0) Box(Modifier.fillMaxWidth().heightIn(max = line * 3.5f).verticalScroll(rememberScrollState())) {
            DayRow(strip, Modifier.padding(start = gutter, bottom = 4.dp)) { day ->
                Column(Modifier.fillMaxWidth().heightIn(min = line), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    calendar.on(day).orEmpty().filter { it.allDay }.forEach { EventCard(model, it, eventTime(it, zone, locale), palette, Modifier.fillMaxWidth().height(line), place = false) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        Box(Modifier.weight(1f).verticalScroll(clock).padding(bottom = below)) {
            var held by remember { mutableStateOf<Slot?>(null) }
            var grab by remember { mutableStateOf<Grab?>(null) }
            fun minuteAt(y: Float) = with(density) { ((y / hour.toPx() * 60 - 30) / 15).roundToInt().times(15).coerceIn(0, 23 * 60) }
            fun eventAt(point: Offset): AgendaEvent? = with(density) {
                val day = strip.day(point.x - inset); val timed = calendar.on(day).orEmpty().filter { !it.allDay }; val lanes = Agenda.lanes(timed)
                val column = strip.width / strip.span; val inside = point.x - inset - strip.offset(day.toEpochDay(), column); val minute = point.y / hour.toPx() * 60
                timed.lastOrNull { event -> event.minutes(day, zone).let { range -> val (lane, count) = lanes.getValue(event.id); val width = column / count
                    minute >= range.first && minute <= maxOf(range.last, range.first + 22) && inside >= lane * width && inside < (lane + 1) * width } }
            }
            Box(Modifier.fillMaxWidth().height(hour * 24)) {
                (0..23).forEach { h ->
                    Box(Modifier.offset(y = hour * h).fillMaxWidth()) {
                        Box(Modifier.padding(start = gutter).fillMaxWidth().height(1.dp).background(palette.border))
                        Words("%02d".format(Locale.ROOT, h), palette.muted, Modifier.width(gutter - 4.dp), 11.sp, align = TextAlign.End)
                    }
                }
                Box(Modifier.fillMaxSize().pointerInput(strip, model.busy) {
                    if (!model.busy) detectDragGesturesAfterLongPress(onDragStart = { point ->
                        if (point.x < inset || strip.moving) return@detectDragGesturesAfterLongPress
                        val event = eventAt(point)
                        if (event != null) {
                            if (model.canMove(event)) event.start.atZone(zone).let { start -> grab = Grab(event, point, Slot(start.toLocalDate(), start.hour * 60 + start.minute)); held = grab?.slot }
                        } else if (model.canCreateEvent) held = Slot(strip.day(point.x - inset), minuteAt(point.y))
                        if (held != null) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }, onDragCancel = { held = null; grab = null }, onDragEnd = {
                        val slot = held; val moved = grab; held = null; grab = null
                        if (slot != null) { if (moved == null) model.newEvent(slot.at()) else if (slot != moved.slot) model.moveEvent(moved.event, slot.at()) }
                    }) { change, _ ->
                        if (held == null) return@detectDragGesturesAfterLongPress
                        change.consume(); val moved = grab
                        held = if (moved == null) held!!.copy(minute = minuteAt(change.position.y))
                            else if ((change.position - moved.from).getDistance() < 12.dp.toPx()) moved.slot
                            else Slot(strip.day((change.position.x - inset).coerceIn(0f, strip.width - 1f)), (moved.slot.minute + ((change.position.y - moved.from.y) / hour.toPx() * 4).roundToInt() * 15).coerceIn(0, 23 * 60 + 45))
                    }
                }) {
                    DayRow(strip, Modifier.padding(start = gutter).fillMaxHeight()) { day ->
                        val timed = remember(calendar.on(day)) { calendar.on(day).orEmpty().filter { !it.allDay } }
                        val lanes = remember(timed) { Agenda.lanes(timed) }
                        val slot = held?.takeIf { it.day == day }
                        Box(Modifier.width(1.dp).height(hour * 24).background(palette.border))
                        DayEvents(timed, lanes, day, zone, slot, grab) { event ->
                            EventCard(model, event, eventTime(event, zone, locale), palette,
                                Modifier.fillMaxSize().alpha(if (grab?.event?.id == event.id) .35f else 1f),
                                titleLines = if (span >= 5) 1 else 2)
                        }
                        if (slot != null) {
                            val length = grab?.event?.let { (it.end.epochSecond - it.start.epochSecond) / 3600f } ?: 1f
                            Box(Modifier.offset(y = hour * (slot.minute / 60f)).fillMaxWidth().height(maxOf(18.dp, hour * minOf(length, 24 - slot.minute / 60f))).background(palette.accent, RoundedCornerShape(4.dp)).padding(3.dp)) {
                                Words(listOfNotNull(EuropeanFormats.time(slot.at().toLocalTime()), grab?.let { model.calendarTitle(it.event) }).joinToString(" "), palette.background, size = 11.sp, bold = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One day's cards, each in its lane. Measured by the column's width of the moment, so a pinch composes nothing anew. */
@Composable private fun DayEvents(events: List<AgendaEvent>, lanes: Map<String, Pair<Int, Int>>, day: LocalDate, zone: ZoneId, slot: Slot?, grab: Grab?, card: @Composable (AgendaEvent) -> Unit) =
    androidx.compose.ui.layout.Layout(content = { events.forEach { event -> key(event.id) { Box { card(event) } } } }, modifier = Modifier.fillMaxWidth().height(hour * 24)) { cards, limits ->
        val scale = hour.toPx() / 60
        val placed = cards.mapIndexed { at, card ->
            val range = events[at].minutes(day, zone); val (lane, count) = lanes.getValue(events[at].id); val width = limits.maxWidth / count
            val height = maxOf(18.dp.roundToPx(), ((range.last - range.first) * scale).roundToInt() - 1.dp.roundToPx())
            Triple(card.measure(androidx.compose.ui.unit.Constraints.fixed(width, height)), lane * width, (range.first * scale).roundToInt())
        }
        layout(limits.maxWidth, limits.maxHeight) { placed.forEach { (card, x, y) -> card.place(x, y) } }
    }

/** The weeks of a month. With an [agenda] a week shows its events as bands, without one it is dates only. */
@OptIn(ExperimentalFoundationApi::class)
@Composable private fun MonthGrid(model: NativeViewsModel, month: YearMonth, agenda: Agenda?, bands: Boolean, calendar: CalendarModel, palette: NativePalette, locale: Locale, today: LocalDate, choose: (LocalDate) -> Unit) {
    val zone = calendar.zone
    val weeks = remember(month, agenda, zone) { (agenda ?: Agenda(emptyList())).month(month, zone) }
    val create = stringResource(R.string.calendar_new)
    Column {
        Row(Modifier.fillMaxWidth()) { DayOfWeek.entries.forEach { Words(EuropeanFormats.weekday(it, locale), palette.muted, Modifier.weight(1f).padding(bottom = 4.dp), 11.sp, align = TextAlign.Center) } }
        weeks.forEach { week ->
            if (bands) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
            Row(Modifier.fillMaxWidth()) {
                week.days.forEachIndexed { index, day ->
                    if (day == null) Spacer(Modifier.weight(1f).height(48.dp)) else {
                        val count = if (bands) ", " + pluralStringResource(R.plurals.calendar_events, week.counts[index], week.counts[index]) else ""
                        val name = dayName(day, today, locale) + count
                        val make = { model.newEvent(day.atTime(9, 0)) }
                        Column(Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(role = Role.Button, onLongClick = if (model.canCreateEvent) make else null) { choose(day) }
                            .clearAndSetSemantics { contentDescription = name; selected = day == calendar.anchor; role = Role.Button; onClick { choose(day); true }
                                if (model.canCreateEvent) customActions = listOf(CustomAccessibilityAction(create) { make(); true }) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            DayNumber(day, day == calendar.anchor, day == today, palette)
                            if (bands && week.hidden[index] > 0) Words("+${week.hidden[index]}", palette.muted, size = 11.sp)
                        }
                    }
                }
            }
            week.rows.forEach { row -> BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp)) {
                val width = maxWidth / 7
                row.forEach { band ->
                    val days = band.event.days(zone); val title = model.calendarTitle(band.event); val time = eventTime(band.event, zone, locale)
                    val several = days.start != days.endInclusive
                    Column(Modifier.offset(x = width * band.columns.first).size(width * band.columns.count(), 48.dp)
                        .clickable(enabled = !model.busy, role = Role.Button) { model.openOccurrence(band.event) }
                        .clearAndSetSemantics { contentDescription = "$title, $time"; role = Role.Button; onClick { model.openOccurrence(band.event); true } }
                        .padding(1.dp).background(if (several || band.event.allDay) palette.accent.copy(alpha = .15f) else palette.raised, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 3.dp)) {
                        if (!several && !band.event.allDay) Words(EuropeanFormats.time(band.event.start.atZone(zone).toLocalTime()), palette.muted, size = 11.sp)
                        Words(title, palette.text, size = 11.sp, bold = true)
                    }
                }
            } }
        }
    }
}

@Composable private fun MonthPage(model: NativeViewsModel, calendar: CalendarModel, strip: StripState, page: Int, palette: NativePalette, locale: Locale, today: LocalDate, below: androidx.compose.ui.unit.Dp) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = below)) {
        MonthGrid(model, YearMonth.from(CalendarMode.MONTH.start(page)), calendar.month(YearMonth.from(CalendarMode.MONTH.start(page))), true, calendar, palette, locale, today) { showMode(calendar, strip, CalendarMode.DAY, today, near = it) }
    }

@Composable private fun YearPage(model: NativeViewsModel, calendar: CalendarModel, page: Int, palette: NativePalette, locale: Locale, today: LocalDate, below: androidx.compose.ui.unit.Dp) = Column(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
    val year = CalendarMode.YEAR.start(page).year
    val months = rememberLazyListState(if (calendar.anchor.year == year) calendar.anchor.monthValue - 1 else 0)
    LaunchedEffect(calendar.jump) { if (calendar.jump > 0 && calendar.anchor.year == year) months.scrollToItem(calendar.anchor.monthValue - 1) }
    LazyColumn(Modifier.weight(2f), months, contentPadding = PaddingValues(top = 8.dp, bottom = if (calendar.yearDay == null) below else 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items((1..12).toList()) { number -> val month = YearMonth.of(year, number)
            Column {
                Words(EuropeanFormats.monthTitle(month, locale), palette.text, Modifier.padding(vertical = 6.dp).semantics { heading() }, 16.sp, bold = true)
                MonthGrid(model, month, null, false, calendar, palette, locale, today) { calendar.openYearDay(it) }
            }
        }
    }
    val day = calendar.yearDay ?: return@Column
    Column(Modifier.weight(1f).fillMaxWidth().background(palette.raised).padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Words(EuropeanFormats.dayTitle(day, locale), palette.text, Modifier.weight(1f).semantics { heading() }, 16.sp, bold = true)
            Arrow("×", stringResource(R.string.calendar_close_day), palette) { calendar.openYearDay(null) }
        }
        val events = calendar.on(day)
        if (events?.isEmpty() == true) Label(stringResource(R.string.calendar_none), palette.muted)
        LazyColumn(contentPadding = PaddingValues(bottom = below)) { items(events.orEmpty(), key = { it.id }) { event ->
            Column(Modifier.fillMaxWidth().clickable(enabled = !model.busy, role = Role.Button) { model.openOccurrence(event) }.heightIn(min = 48.dp).padding(vertical = 4.dp)) {
                Label(model.calendarTitle(event), palette.text); Words(eventTime(event, calendar.zone, locale), palette.muted, size = 14.sp)
            }
        } }
    }
}
