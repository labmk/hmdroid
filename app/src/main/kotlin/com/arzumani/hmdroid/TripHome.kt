package com.arzumani.hmdroid

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round

/** What the options leave on the days and on the map. */
internal enum class TripShow(val title: Int) {
    ALL(R.string.trip_show_all), JOURNEYS(R.string.trip_show_journeys), STAYS(R.string.trip_show_stays), ACTIVITIES(R.string.trip_show_activities);
    fun has(record: JsonObject) = when (this) {
        ALL -> true
        JOURNEYS -> record.word("type") == "transport"
        STAYS -> record.word("type") == "lodging"
        ACTIVITIES -> record.word("type") !in setOf("transport", "lodging")
    }
}
internal enum class TripOrder(val title: Int) { DAY(R.string.trip_order_day), NEWEST(R.string.trip_order_newest), NAME(R.string.trip_order_name) }

@Composable private fun dayTitle(day: String?, locale: Locale) = if (day == null) stringResource(R.string.native_undated) else EuropeanFormats.dayTitle(LocalDate.parse(day), locale)

/** HMTrip: Timeline, Map and Documents of one trip under the shared bars, the other trips as tabs under the header. */
@Composable internal fun TripHome(model: NativeViewsModel, palette: NativePalette, places: BarPlaces) {
    val context = LocalContext.current
    val locale = Locale.forLanguageTag(model.document.language)
    val today = LocalDate.now().toString()
    val snapshot = model.tripSnapshot; val trip = snapshot?.trip; val declaration = model.tripDeclaration
    val section = model.tripSection
    val state = places.state(section)
    var show by rememberSaveable { mutableStateOf(TripShow.ALL) }
    var day by rememberSaveable(trip?.word("id")) { mutableStateOf<String?>(null) }
    var order by rememberSaveable { mutableStateOf(TripOrder.DAY) }
    var ignored by rememberSaveable { mutableStateOf(false) }
    var topDay by remember(trip?.word("id")) { mutableStateOf<String?>(null) }
    var todayAway by remember(trip?.word("id")) { mutableStateOf(false) }
    var jump by remember { mutableIntStateOf(0) }
    var fit by remember { mutableIntStateOf(0) }
    LaunchedEffect(trip?.word("id"), trip?.get("pass_cards")) { if (trip != null) model.prepareTripPasses(trip) }

    val query = model.tripQuery
    val searching = query != null
    LaunchedEffect(query, model.busy) { if (!query.isNullOrBlank() && !model.busy) { delay(400); model.findInTrip() } }

    val target = trip?.let { model.tripContract?.let { contract -> declaration.importTarget(contract, it) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty() && target != null) model.importBooking(uris, target) }
    val add: (() -> Unit)? = if (target == null) null else ({ picker.launch(model.tripContract!!["ingest"]!!.let { it as JsonObject }.words("accepts").ifEmpty { listOf("*/*") }.toTypedArray()) })

    fun name(t: JsonObject) = t.word("name") ?: t.word("id").orEmpty()
    val trips = model.page.rows
    val ordered = TripDays.order(trips, today)
    // A single trip has nothing to switch to, unless an archived one is open beside it.
    val tabs = ordered.size > 1 || ordered.isNotEmpty() && ordered.none { it.word("id") == trip?.word("id") }
    val away = trips.filter { it.flag("archived") }
    val days = remember(snapshot, show, ignored, today) {
        snapshot?.let { s -> TripDays.of(s.trip, s.records.filter(show::has), if (show == TripShow.ALL) s.gaps.filter { ignored || !it.flag("ignored") } else emptyList(), today) }.orEmpty()
    }
    val subtitle = when {
        // Only a read that came back can say there are none.
        trip == null -> if (model.busy || model.error != null) "" else stringResource(R.string.trip_none)
        section == "timeline" && !searching && topDay != null -> dayTitle(topDay!!.ifEmpty { null }, locale)
        else -> listOfNotNull(name(trip).takeIf { !tabs || trip.flag("archived") }, if (trip.flag("archived")) stringResource(R.string.trip_archived).lowercase(locale) else trip.word("when")).joinToString(", ").ifEmpty { name(trip) }
    }
    val options = buildList {
        if (trip != null) if (section == "documents") TripOrder.entries.forEach { o -> add(BarItem(stringResource(o.title), order == o) { order = o }) }
        else TripShow.entries.forEach { s -> add(BarItem(stringResource(s.title), show == s) { show = s }) }
        if (section == "map" && days.any { it.day != null }) {
            val dated = days.mapNotNull { it.day }; val names = dated.map { dayTitle(it, locale) }; val every = stringResource(R.string.trip_day_all)
            val head = stringResource(R.string.trip_day_pick, day?.let { names.getOrNull(dated.indexOf(it)) } ?: every)
            add(BarItem(head, divided = true) { nativeChoice(model, context, every, listOf(every) + names) { at -> day = if (at == 0) null else dated[at - 1] } })
        }
        if (section == "timeline" && snapshot?.gaps.orEmpty().any { it.flag("ignored") }) add(BarItem(stringResource(R.string.trip_ignored), ignored, divided = true) { ignored = !ignored })
        if (away.isNotEmpty()) {
            val head = stringResource(R.string.trip_archived_trips)
            add(BarItem(head, divided = true) { nativeChoice(model, context, head, away.map(::name)) { model.pickTrip(away[it].word("id")!!) } })
        }
    }
    val tools = buildList {
        if (add != null) add(BarItem(stringResource(R.string.trip_document_add), act = add))
        if (trip != null) {
            declaration.action(trip, "ai")?.let { ai -> add(BarItem(model.document.text(ai["label"]) ?: stringResource(R.string.trip_ai)) { model.tripAction(ai) }) }
            // By hand, apart from the files above: a document here is a passport's number, not its scan.
            val books = declaration.actions(trip).filter { it.word("id")?.startsWith("book-") == true }
            if (books.isNotEmpty()) { val head = stringResource(R.string.trip_by_hand); add(BarItem(head) { nativeChoice(model, context, head, books.map { model.document.text(it["label"]) ?: it.word("id")!! }) { model.tripAction(books[it]) } }) }
        }
        declaration.start?.let { start -> add(BarItem(model.document.text(start["label"]) ?: stringResource(R.string.trip_start)) { model.tripAction(start, item = null) }) }
        if (trip != null) {
            declaration.actions(trip).firstOrNull { it.word("id") == "edit" }?.let { edit -> add(BarItem(stringResource(R.string.trip_rename), divided = isNotEmpty()) {
                model.tripAction(JsonObject(edit + ("form" to kotlinx.serialization.json.JsonArray(edit.objects("form").filter { it.word("key") != "archived" })))) }) }
            if (declaration.archive(trip) != null) add(BarItem(stringResource(if (trip.flag("archived")) R.string.trip_unarchive else R.string.trip_archive)) { model.archiveTrip() })
        }
    }
    val todayName = stringResource(R.string.calendar_today)
    FloatingBars(palette, state, "HMTrip", subtitle,
        sections = listOf(BarSection("timeline", stringResource(R.string.trip_timeline)), BarSection("map", stringResource(R.string.trip_places)), BarSection("documents", stringResource(R.string.trip_documents))),
        section = section, open = { model.tripSearch(null); model.tripSection = it }, ruled = section != "map" || searching, options = options, enabled = !model.busy,
        filtered = if (section == "documents") order != TripOrder.DAY else show != TripShow.ALL || section == "map" && day != null || section == "timeline" && ignored,
        search = query?.let { BarSearch(it, stringResource(R.string.bar_search_in, stringResource(R.string.trip_this)), model::tripSearch) { model.tripSearch(null) } },
        openSearch = if (model.tripSearchable) ({ model.tripSearch("") }) else null,
        corner = {
            when {
                section == "map" -> BarButton(stringResource(R.string.trip_whole), palette, size = BAR_BOTTOM, action = { fit++ }) { WholeGlyph(it) }
                section == "documents" && add != null -> BarButton(stringResource(R.string.trip_document_add), palette, size = BAR_BOTTOM, enabled = !model.busy, action = add) { SharedIcon("add", it) }
                section == "timeline" -> ToolsButton(appTools(model, tools), palette, !model.busy)
            }
        },
        act = if (section == "timeline" && !searching && todayAway) ({ BarText(todayName, palette) { jump++ } }) else null,
        strip = if (tabs) ({ TripStrip(ordered, trip?.word("id"), palette, !model.busy, ::name) { model.pickTrip(it) } }) else null,
        notice = { FloatingNotices(model, palette) }
    ) { room ->
        val searched = searching && query!!.isNotBlank()
        Box(Modifier.fillMaxSize()) {
            if (snapshot == null) { if (!model.busy && model.error == null) Box(Modifier.padding(room).padding(24.dp)) { Label(stringResource(R.string.trip_none), palette.muted) } }
            else places.holder.SaveableStateProvider("trip:$section:" + snapshot.trip.word("id")) {
                val hidden = if (searched) Modifier.clearAndSetSemantics {} else Modifier
                Box(hidden.fillMaxSize()) {
                    when (section) {
                        "map" -> TripMap(model, snapshot.records.filter { show.has(it) && (day == null || TripDays.key(it.word("day")) == day) }, palette, room, fit)
                        "documents" -> TripDocuments(model, snapshot, palette, locale, room, state, order, add)
                        else -> TripTimeline(model, snapshot, days, show == TripShow.ALL, palette, locale, today, room, state, jump) { top, gone -> topDay = top; todayAway = gone }
                    }
                }
            }
            if (searched) TripFound(model, palette, room)
        }
    }
}

/** The trips, the next one first. The open one is in view. */
@Composable private fun TripStrip(trips: List<JsonObject>, current: String?, palette: NativePalette, enabled: Boolean, name: (JsonObject) -> String, pick: (String) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(current) { trips.indexOfFirst { it.word("id") == current }.takeIf { it >= 0 }?.let { list.animateScrollToItem(it) } }
    LazyRow(state = list, modifier = Modifier.fillMaxWidth().testTagId("trip-strip"), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(trips, key = { it.word("id")!! }) { trip ->
            val on = trip.word("id") == current
            Box(Modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (on) palette.text.copy(alpha = .16f) else palette.raised, CircleShape).border(1.dp, palette.border, CircleShape)
                .semantics { selected = on }.clickable(enabled = enabled, role = Role.Tab) { if (!on) pick(trip.word("id")!!) }.padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) { Label(name(trip), palette.text) }
        }
    }
}

private sealed interface TripRow { val key: String
    data class Check(val count: Int, val day: String?, val gap: String) : TripRow { override val key get() = "check" }
    data class Head(val day: String?, val route: String?) : TripRow { override val key get() = "day:$day" }
    data class Empty(val day: String?) : TripRow { override val key get() = "empty:$day" }
    data class Entry(val entry: TripEntry) : TripRow { override val key get() = entry.id }
}

/** The days. During the trip it opens at today, the next journey unfolded. */
@Composable private fun TripTimeline(model: NativeViewsModel, snapshot: TripSnapshot, days: List<TripDay>, whole: Boolean, palette: NativePalette, locale: Locale, today: String, room: PaddingValues, state: FloatingState, jump: Int, report: (String?, Boolean) -> Unit) {
    val trip = snapshot.trip; val context = LocalContext.current; val scope = rememberCoroutineScope()
    val rows = remember(days) { buildList {
        val open = days.flatMap { day -> day.entries.filter { it.gap && !it.item.flag("ignored") }.map { day to it } }
        open.firstOrNull()?.let { (day, gap) -> add(TripRow.Check(open.size, day.day, gap.id)) }
        days.forEach { day ->
            add(TripRow.Head(day.day, day.entries.firstNotNullOfOrNull { it.item.word("route") }))
            if (day.entries.isEmpty()) add(TripRow.Empty(day.day)) else day.entries.forEach { add(TripRow.Entry(it)) }
        }
    } }
    val underway = whole && TripDays.underway(trip, today)
    val at = rows.indexOfFirst { it is TripRow.Head && it.day == today }
    // The first look is at today; a section come back to keeps its place.
    val list = rememberLazyListState(if (underway && at >= 0) at else 0)
    val next = remember(snapshot) { TripDays.nextJourney(trip, snapshot.records, LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm")))?.word("id") }
    var expanded by rememberSaveable { mutableStateOf(listOfNotNull(next)) }
    val passes = model.tripDeclaration.passIds(trip)
    LaunchedEffect(jump) { if (jump > 0 && at >= 0) list.animateScrollToItem(at) }
    LaunchedEffect(list, rows, underway) {
        snapshotFlow {
            val first = list.firstVisibleItemIndex
            val top = rows.take(first).lastOrNull { it is TripRow.Head } as TripRow.Head?
            val end = rows.withIndex().firstOrNull { (n, row) -> n > at && row is TripRow.Head }?.index ?: rows.size
            val seen = list.layoutInfo.visibleItemsInfo.any { it.index in at until end && it.offset + it.size > 0 && it.offset < list.layoutInfo.viewportEndOffset - list.layoutInfo.afterContentPadding }
            top?.let { it.day.orEmpty() } to (underway && at >= 0 && !seen && list.layoutInfo.totalItemsCount > 0)
        }.collect { (top, away) -> report(top, away) }
    }
    LazyColumn(Modifier.fillMaxSize().nestedScroll(state).testTagId("trip-days"), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 8.dp, bottom = room.calculateBottomPadding() + 16.dp)) {
        if (rows.isEmpty()) item(key = "empty") { Box(Modifier.fillMaxWidth().padding(vertical = 24.dp)) { Label(stringResource(R.string.trip_nothing), palette.muted) } }
        items(rows, key = { it.key }) { row -> when (row) {
            is TripRow.Check -> {
                val words = pluralStringResource(R.plurals.trip_check, row.count, row.count)
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(palette.raised).border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { scope.launch { list.animateScrollToItem((rows.indexOfFirst { it.key == row.gap } - 1).coerceAtLeast(0)) } }.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    WarningGlyph(); Column(Modifier.weight(1f)) { Label(words, palette.text); Label(dayTitle(row.day, locale), palette.muted) }
                }
            }
            is TripRow.Head -> Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp).semantics(mergeDescendants = true) { heading() }) {
                Label(dayTitle(row.day, locale), if (row.day == today) palette.accent else palette.text)
                row.route?.let { Label(it, palette.muted) }
            }
            is TripRow.Empty -> Box(Modifier.padding(start = 24.dp, bottom = 8.dp)) { Label(stringResource(R.string.trip_nothing), palette.muted) }
            is TripRow.Entry -> if (row.entry.gap) TripGap(model, snapshot, row.entry.item, palette) else {
                val record = row.entry.item; val id = record.word("id")!!
                val pass = if (record.word("type") == "transport") model.tripDeclaration.references(record, "documents", "document").firstOrNull(passes::contains) else null
                TripBookingCard(model, snapshot, record, id in expanded, palette, boardingPass = pass?.let { { model.showTripPasses(it) } }) { expanded = if (id in expanded) expanded - id else expanded + id }
            }
        } }
    }
}

/** A warning in its day, with the answer the app declares and the way to be rid of it. */
@Composable private fun TripGap(model: NativeViewsModel, snapshot: TripSnapshot, gap: JsonObject, palette: NativePalette) {
    val off = gap.flag("ignored"); val answer = model.gapAnswer(gap).takeIf { !off }
    val about = gap.words("records").lastOrNull()?.substringAfterLast('/')?.takeIf { id -> snapshot.records.any { it.word("id") == id } }
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, bottom = 8.dp).background(palette.raised, RoundedCornerShape(8.dp)).border(1.dp, palette.border, RoundedCornerShape(8.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WarningGlyph()
            Column(Modifier.weight(1f)) { Label(gap.word("message").orEmpty(), if (off) palette.muted else palette.text); gap.word("remedy")?.takeIf(String::isNotBlank)?.let { Label(it, palette.muted) } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (answer != null) NativeButton(model.document.text(answer["label"]) ?: answer.word("id")!!, null, palette, !model.busy) { model.tripAction(answer, "gap", gap) }
            else if (about != null && !off) NativeButton(stringResource(R.string.trip_details), null, palette, !model.busy) { model.reference("hm://${model.document.app}/record/$about") }
            if (model.canIgnore(gap)) NativeButton(stringResource(if (off) R.string.trip_unignore else R.string.trip_ignore), null, palette, !model.busy) { model.ignoreGap(gap) }
        }
    }
}

@Composable private fun WarningGlyph() = Canvas(Modifier.size(24.dp)) {
    val tone = Color(0xffd98200); val path = androidx.compose.ui.graphics.Path().apply { moveTo(size.width * .5f, size.height * .1f); lineTo(size.width * .95f, size.height * .88f); lineTo(size.width * .05f, size.height * .88f); close() }
    drawPath(path, tone); drawLine(Color.White, Offset(size.width * .5f, size.height * .38f), Offset(size.width * .5f, size.height * .62f), 2.dp.toPx()); drawCircle(Color.White, 1.3.dp.toPx(), Offset(size.width * .5f, size.height * .75f))
}

/** Four corners: everything in view. */
@Composable private fun WholeGlyph(color: Color) = Canvas(Modifier.size(20.dp)) {
    val near = size.width * .12f; val far = size.width * .88f; val arm = size.width * .26f; val w = 2.dp.toPx()
    listOf(near to 1f, far to -1f).forEach { (x, dx) -> listOf(near to 1f, far to -1f).forEach { (y, dy) -> drawLine(color, Offset(x, y), Offset(x + dx * arm, y), w); drawLine(color, Offset(x, y), Offset(x, y + dy * arm), w) } }
}

/** One numbered pin a place, joined in the order of the days, over the coastlines the app carries. */
@Composable private fun TripMap(model: NativeViewsModel, records: List<JsonObject>, palette: NativePalette, room: PaddingValues, fit: Int) {
    val geo = model.tripDeclaration.entity("record")?.objects("fields")?.firstOrNull { it.word("role") == "geo" }?.word("key").orEmpty()
    val stops = remember(records, geo) { TripDays.stops(records, geo) }
    val points = remember(stops) { stops.map { mapPoint(it.lon, it.lat) } }
    val context = LocalContext.current; val land = rememberLand(); val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    var x by rememberSaveable { mutableFloatStateOf(.5f) }; var y by rememberSaveable { mutableFloatStateOf(.5f) }
    /** Pixels for the whole world's width; zero until the pins were brought into view. */
    var scale by rememberSaveable { mutableFloatStateOf(0f) }
    var seen by rememberSaveable { mutableStateOf("") }
    val asked = "$fit/" + stops.joinToString { it.items.first().word("id").orEmpty() }
    LaunchedEffect(asked, size) {
        if (size == IntSize.Zero || asked == seen && scale > 0) return@LaunchedEffect
        val top = with(density) { room.calculateTopPadding().toPx() }; // Clear of the button above Search too: a pin under it cannot be tapped.
        val bottom = with(density) { (room.calculateBottomPadding() + 72.dp).toPx() }
        val left = points.minOfOrNull { it.x } ?: 0f; val right = points.maxOfOrNull { it.x } ?: 1f; val upper = points.minOfOrNull { it.y } ?: .2f; val lower = points.maxOfOrNull { it.y } ?: .7f
        val margin = with(density) { 48.dp.toPx() }
        scale = minOf((size.width - 2 * margin) / (right - left).coerceAtLeast(2e-4f), (size.height - top - bottom - 2 * margin) / (lower - upper).coerceAtLeast(2e-4f)).coerceIn(size.width * .8f, 2e6f)
        x = (left + right) / 2; y = (upper + lower) / 2 - (top - bottom) / 2 / scale
        seen = asked
    }
    fun place(p: Offset) = (p.x - x).let { dx -> Offset(size.width / 2f + (dx - round(dx)) * scale, size.height / 2f + (p.y - y) * scale) }
    val name = stringResource(R.string.native_map_overview)
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }.semantics { contentDescription = name }.pointerInput(Unit) { detectTransformGestures { centroid, pan, factor, _ ->
        val old = scale; if (old <= 0) return@detectTransformGestures
        scale = (old * factor).coerceIn(size.width * .8f, 4e6f)
        val local = centroid - Offset(size.width / 2f, size.height / 2f)
        x = ((x + local.x / old - (local.x + pan.x) / scale) % 1f + 1f) % 1f; y = (y + local.y / old - (local.y + pan.y) / scale).coerceIn(0f, 1f)
    } }) {
        if (scale > 0) Canvas(Modifier.fillMaxSize()) {
            for (world in -1..1) withTransform({ translate(size.width / 2f - (x - world) * scale, size.height / 2f - y * scale); scale(scale, scale, Offset.Zero) }) { drawPath(land, palette.border) }
            points.zipWithNext { a, b -> drawLine(palette.accent, place(a), place(b), 2.dp.toPx(), alpha = .6f) }
        }
        if (scale > 0) stops.forEachIndexed { n, stop ->
            val title = stop.items.joinToString(", ") { it.word("title") ?: it.word("id")!! }
            val half = with(density) { 24.dp.roundToPx() }
            Box(Modifier.offset { place(points[n]).let { IntOffset(it.x.toInt() - half, it.y.toInt() - half) } }.size(48.dp).semantics { contentDescription = "${stop.number}. $title" }
                .clickable(enabled = !model.busy, role = Role.Button) { openStop(model, context, stop) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(32.dp).background(palette.accent, CircleShape).border(2.dp, palette.raised, CircleShape), contentAlignment = Alignment.Center) { Box(Modifier.clearAndSetSemantics {}) { Label("${stop.number}", palette.background) } }
            }
        }
        if (stops.isEmpty()) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(stringResource(R.string.trip_no_places), palette.muted)
            if (model.tripPicture != null) NativeButton(stringResource(R.string.trip_map), "map", palette, !model.busy) { model.showTripPicture() }
        }
        else Box(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = room.calculateBottomPadding() + 16.dp)) { Label(stringResource(R.string.native_map_credit), palette.muted) }
    }
}
private fun openStop(model: NativeViewsModel, context: Context, stop: TripStop) {
    fun open(record: JsonObject) = model.reference("hm://${model.document.app}/record/${record.word("id")}")
    if (stop.items.size == 1) open(stop.items[0]) else nativeChoice(model, context, "${stop.number}", stop.items.map { it.word("title") ?: it.word("id")!! }) { open(stop.items[it]) }
}

/** What comes with the trip, the files by their booking, then its photographs and notes. */
@Composable private fun TripDocuments(model: NativeViewsModel, snapshot: TripSnapshot, palette: NativePalette, locale: Locale, room: PaddingValues, state: FloatingState, order: TripOrder, add: (() -> Unit)?) {
    val trip = snapshot.trip; val declaration = model.tripDeclaration; val app = model.document.app; val context = LocalContext.current
    val opening = stringResource(R.string.open_file)
    fun files(key: String) { val all = declaration.files(trip, key); if (all.size == 1) model.openFile(all[0]) else nativeChoice(model, context, opening, all.map { it.word("name").orEmpty() }) { model.openFile(all[it]) } }
    fun has(key: String) = declaration.files(trip, key).isNotEmpty()
    fun title(kind: String, item: JsonObject) = declaration.entity(kind)?.objects("fields")?.firstOrNull { it.word("role") == "title" }?.word("key")?.let(item::word) ?: item.word("name") ?: item.word("id")!!
    val filed = snapshot.records.flatMap { r -> declaration.references(r, "documents", "document").mapNotNull { id -> snapshot.documents.firstOrNull { it.word("id") == id }?.let { it to r } } }.distinctBy { it.first.word("id") }
    val loose = snapshot.documents.filter { d -> filed.none { it.first.word("id") == d.word("id") } }
    val passes = declaration.passIds(trip)
    LazyColumn(Modifier.fillMaxSize().nestedScroll(state).testTagId("trip-documents"), rememberLazyListState(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding() + 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fun head(id: String, text: @Composable () -> String) = item(key = "head:$id") { Box(Modifier.padding(top = 16.dp).semantics { heading() }) { Label(text(), palette.text) } }
        fun open(document: JsonObject, record: JsonObject?) = item(key = "document:" + document.word("id")) { TripLine(title("document", document), record?.let { title("record", it) }, palette, !model.busy) { model.reference("hm://$app/document/${document.word("id")}") } }
        if (passes.isNotEmpty()) item(key = "passes") { TripLine(stringResource(R.string.trip_boardings), "${passes.size}", palette, !model.busy) { model.showTripPasses() } }
        else if (has("passes")) item(key = "passes") { TripLine(stringResource(R.string.trip_passes), null, palette, !model.busy) { files("passes") } }
        if (has("kit")) item(key = "kit") { TripLine(stringResource(R.string.trip_kit), null, palette, !model.busy) { files("kit") } }
        if (model.tripPicture != null) item(key = "picture") { TripLine(stringResource(R.string.trip_map), null, palette, !model.busy) { model.showTripPicture() } }
        if (has("calendar")) item(key = "calendar") { TripLine(stringResource(R.string.trip_calendar_file), null, palette, !model.busy) { files("calendar") } }
        if (has("offline")) item(key = "offline") { TripLine(stringResource(R.string.trip_originals), null, palette, !model.busy) { files("offline") } }
        when (order) {
            TripOrder.DAY -> filed.groupBy { TripDays.key(it.second.word("day")) }.toSortedMap(compareBy<String?> { it == null }.thenBy { it }).forEach { (day, rows) ->
                head("day:$day") { dayTitle(day, locale) }; rows.forEach { open(it.first, it.second) } }
            else -> if (filed.isNotEmpty()) {
                head("files") { stringResource(R.string.trip_files) }
                (if (order == TripOrder.NAME) filed.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { title("document", it.first) }) else filed.sortedByDescending { it.first.word("added").orEmpty() }).forEach { open(it.first, it.second) }
            }
        }
        if (loose.isNotEmpty()) { head("loose") { stringResource(R.string.trip_unread) }; loose.forEach { open(it, null) } }
        if (snapshot.documents.isEmpty() && declaration.entity("document") != null) item(key = "none") { Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(stringResource(R.string.trip_no_files), palette.muted); if (add != null) NativeButton(stringResource(R.string.trip_document_add), "upload", palette, !model.busy, action = add) } }
        if (declaration.filtered("photo") && snapshot.photos.isNotEmpty()) {
            item(key = "photos") { Box(Modifier.padding(top = 16.dp)) { TripLine(stringResource(R.string.trip_photos), null, palette, !model.busy) { model.kind("photo", mapOf("trip" to trip.word("id")!!), pushed = true) } } }
            item(key = "photo-row") { Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val thumb = declaration.entity("photo")?.objects("fields")?.firstOrNull { it.word("role") == "thumb" }?.word("key")
                snapshot.photos.forEach { photo -> val label = title("photo", photo)
                    Box(Modifier.size(88.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = !model.busy, role = Role.Button) { model.reference("hm://$app/photo/${photo.word("id")}") }.semantics { contentDescription = label }) { thumb?.let(photo::word)?.let { NativePicture(model, it, true) } } }
            } }
        }
        val note = declaration.action(trip, "note")
        if (declaration.filtered("note") || note != null) {
            head("notes") { stringResource(R.string.trip_notes) }
            snapshot.notes.forEach { n -> item(key = "note:" + n.word("id")) { TripLine(n.word("body") ?: n.word("text") ?: n.word("id")!!, null, palette, !model.busy) { model.reference("hm://$app/note/${n.word("id")}") } } }
            if (note != null) item(key = "note-add") { NativeButton(model.document.text(note["label"]) ?: stringResource(R.string.trip_note_add), "add", palette, !model.busy) { model.tripAction(note) } }
        }
    }
}

@Composable private fun TripLine(title: String, detail: String?, palette: NativePalette, enabled: Boolean, open: () -> Unit) =
    Column(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(palette.raised).border(1.dp, palette.border, RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = open).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
        Label(title, palette.text); if (!detail.isNullOrBlank()) Label(detail, palette.muted)
    }

/** The answer lies over the section, which keeps its place under it. */
@Composable private fun TripFound(model: NativeViewsModel, palette: NativePalette, room: PaddingValues) = LazyColumn(Modifier.fillMaxSize().background(palette.background).testTagId("trip-found"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding() + 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val groups = model.tripResults.groupBy { it.kind }
    listOf("record" to R.string.trip_bookings, "document" to R.string.trip_documents, "note" to R.string.trip_notes).forEach { (kind, name) ->
        val rows = groups[kind].orEmpty(); if (rows.isEmpty()) return@forEach
        item(key = "head:$kind") { Box(Modifier.padding(top = 8.dp).semantics { heading() }) { Label(stringResource(name), palette.text) } }
        items(rows, key = { it.kind + ":" + it.item.word("id") }) { row ->
            val title = model.document.entity(kind).objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")?.let(row.item::word) ?: row.item.word("body") ?: row.item.word("id")!!
            TripLine(title, row.item.word("route"), palette, !model.busy) { model.openTripResult(row) }
        }
    }
    if (model.tripResults.isEmpty() && !model.busy && model.tripAnswered.isNotEmpty()) item { Label(stringResource(R.string.native_empty), palette.muted) }
}
