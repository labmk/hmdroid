package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale

/** The app's own operations, in the order every app has them: make or add, then Ask, the web, Help. */
@Composable internal fun appTools(model: NativeViewsModel, make: List<BarItem> = emptyList()): List<BarItem> {
    val rest = buildList {
        if (model.document.document["ask"] != null) add(BarItem(stringResource(R.string.native_ask)) { model.showAsk() })
        add(BarItem(stringResource(R.string.native_open_web)) { model.openWeb() })
        if (model.document.document["help"] != null) add(BarItem(stringResource(R.string.native_help)) { model.showHelp() })
    }
    return make + rest.mapIndexed { at, item -> if (at == 0 && make.isNotEmpty()) item.copy(divided = true) else item }
}

/** The wrench above Search. */
@Composable internal fun ToolsButton(items: List<BarItem>, palette: NativePalette, enabled: Boolean) {
    var shown by remember { mutableStateOf(false) }
    Box {
        BarButton(stringResource(R.string.bar_tools), palette, Modifier.testTagId("bar-tools"), size = BAR_BOTTOM, enabled = enabled, action = { shown = true }) { SharedIcon("tools", it) }
        if (shown) BarMenu(items, palette, above = true) { shown = false }
    }
}

/** What a declared list lets a person add. */
@Composable internal fun createItems(model: NativeViewsModel): List<BarItem> {
    val fallback = stringResource(R.string.native_create)
    return model.entity.objects("actions").filter { supportsNativeForm(it) && "{id}" !in it.word("path").orEmpty() && !it.flag("many") }
        .map { action -> BarItem(model.document.text(action["label"]) ?: action.word("id").orEmpty()) { model.chooseAction(action) } } +
        model.entity["list"]!!.jsonObject.objects("filters").mapNotNull { filter -> (filter["create"] as? JsonObject)?.let { create ->
            BarItem(model.document.text(create["label"]) ?: fallback) { model.createChoice(filter) }
        } }
}

/** HMFoto and HMeme: pictures to the edges under the shared bars. */
@Composable internal fun PhotoHome(model: NativeViewsModel, palette: NativePalette, places: BarPlaces) {
    var heading by places.heading
    val section = model.photoSection
    val pushed = model.photoPushed
    val place = section + if (pushed) ":" + digest(listOf(model.page.filters, model.page.album).toString()) else ""
    val state = places.state(place)
    val dates = places.dates
    val page = model.page; val entity = model.entity
    val list = entity["list"]!!.jsonObject
    val pictures = model.isPhotoGallery && page.pane == "content"
    val draw = model.isMemeDraw
    val filters = list.objects("filters").mapNotNull { it.word("key") }
    val fields = entity.objects("fields")
    val canFavorite = pictures && "favorite" in filters && fields.any { it.word("key") == "favorite" && it.word("type") == "bool" }
    val labels = if (pictures && "label" in filters) fields.firstOrNull { it.word("key") == "label" && it.word("type") == "enum" }?.words("choices").orEmpty() else emptyList()
    val canSelect = pictures && entity.objects("actions").any { it.flag("many") && supportsNativeForm(it) }
    val searched = page.parameters["q"].orEmpty()
    var searching by rememberSaveable(place) { mutableStateOf(searched.isNotEmpty()) }
    var query by rememberSaveable(place) { mutableStateOf(searched) }
    val name = section.let { id -> model.photoSections.firstOrNull { it.id == id }?.title } ?: model.title()

    // Typing searches; the keyboard's own key only puts the keyboard away.
    LaunchedEffect(place, query, searching) {
        if (!searching || query.trim() == searched) return@LaunchedEffect
        delay(400); while (model.busy) delay(50)
        if (query.trim() != model.page.parameters["q"].orEmpty()) model.search(query.trim())
    }
    val options = buildList {
        if (canFavorite) add(BarItem(stringResource(R.string.bar_favorites), page.filters["favorite"] == "true") { model.filter("favorite", if (page.filters["favorite"] == "true") null else "true") })
        listOf("art" to R.string.native_art, "food" to R.string.native_food).filter { it.first in labels }.forEach { (key, text) ->
            add(BarItem(stringResource(text), page.filters["label"] == key) { model.filter("label", if (page.filters["label"] == key) null else key) })
        }
        if (pictures && model.field("date") != null) PhotoHeading.entries.forEachIndexed { at, h -> add(BarItem(stringResource(h.label), heading == h, divided = at == 0 && isNotEmpty()) { heading = h }) }
        if (pictures) model.columnChoices().sorted().forEachIndexed { at, n -> add(BarItem(LocalResources.current.getQuantityString(R.plurals.bar_columns, n, n), model.columns() == n, divided = at == 0 && isNotEmpty()) { model.columns(n) }) }
        if (pictures && list.flag("histogram") && !model.isMemeGallery) add(BarItem(stringResource(R.string.native_months), divided = true) { model.histogram() })
    }
    val filtered = page.filters["favorite"] == "true" || page.filters["label"] != null && pictures
    val all = page.rows.isNotEmpty() && model.selection.size == page.rows.size
    val make = (if (model.makesMemes) listOf(BarItem(stringResource(R.string.meme_make), act = model::makeMeme)) else emptyList()) + if (pictures) createItems(model) else emptyList()
    val another = stringResource(R.string.native_another_draw)
    FloatingBars(palette, state, model.photoTitle, if (pushed) model.photoContext else dates[place]?.takeIf { pictures && state.tuck.pastTop } ?: name,
        sections = if (pushed) emptyList() else model.photoSections, section = section, open = model::openPhotoSection, back = if (pushed) ({ model.goBack() }) else null,
        ruled = !pictures, options = options, filtered = filtered, enabled = !model.busy,
        selection = if (canSelect || model.selecting) BarSelection(model.selecting, model.selection.size, all, model::select, { model.selectAll(!all) }) { FloatingSelectionActions(model, palette) } else null,
        search = if (searching && !model.selecting) BarSearch(query, stringResource(R.string.bar_search_in, name.lowercase(Locale.forLanguageTag(model.document.language))), { query = it }) {
            searching = false; query = ""; if (model.page.parameters["q"].orEmpty().isNotEmpty()) model.search("")
        } else null,
        openSearch = when {
            list.flag("search") && (pictures || model.isPhotoPlaces) -> ({ searching = true })
            // Search asked for on Random, which has no list: Memes opens with its field.
            draw && list.flag("search") -> ({ model.memeTab(false) })
            else -> null
        },
        corner = { ToolsButton(appTools(model, make), palette, !model.busy) },
        // The dice in the exact middle: two buttons of one size on each side of it, Tools the last of them.
        act = if (draw) ({ Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            BarButton(stringResource(R.string.native_previous_draw), palette, size = BAR_BOTTOM, enabled = !model.busy && model.hasPreviousMeme, action = { model.previousMeme() }) { BackGlyph(it) }
            val loved = (model.drawnMeme?.get("favorite") as? JsonPrimitive)?.booleanOrNull == true
            if (model.heart != null) BarButton(stringResource(R.string.meme_favorite), palette, size = BAR_BOTTOM, enabled = !model.busy, state = stringResource(if (loved) R.string.meme_on else R.string.meme_off), action = model::flipHeart) { SharedIcon("favorite", if (loved) palette.accent else it) }
            else Spacer(Modifier.size(BAR_BOTTOM))
            BarButton(another, palette, size = 68.dp, enabled = !model.busy, action = { model.drawMeme() }) { SharedIcon("random", palette.accent) }
            BarButton(stringResource(R.string.meme_share_drawn), palette, size = BAR_BOTTOM, enabled = !model.busy && model.drawnMeme != null, action = model::shareDrawn) { SharedIcon("share", it) }
            Spacer(Modifier.size(BAR_BOTTOM))
        } }) else null,
        notice = { FloatingNotices(model, palette) }
    ) { room ->
        places.holder.SaveableStateProvider(place) {
            when {
                draw -> Column(Modifier.fillMaxSize().padding(room).padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 76.dp)) { MemeDraw(model, palette, Modifier.weight(1f)) }
                model.isAlbumPane -> Column(Modifier.fillMaxSize()) { AlbumsScreen(model, palette, Modifier.weight(1f).nestedScroll(state), room, floating = true) }
                else -> PhotoGrid(model, palette, heading, room, state, { dates[place] = it })
            }
        }
    }
}

@Composable private fun FloatingSelectionActions(model: NativeViewsModel, palette: NativePalette) =
    model.entity.objects("actions").filter { supportsNativeForm(it) && it.flag("many") }.forEach { action ->
        BarText(model.document.text(action["label"]) ?: action.word("id").orEmpty(), palette, enabled = !model.busy && model.selection.isNotEmpty()) { model.chooseAction(action) }
    }

@Composable private fun PhotoGrid(model: NativeViewsModel, palette: NativePalette, heading: PhotoHeading, room: PaddingValues, state: FloatingState, top: (String?) -> Unit) {
    val page = model.page; val pictures = model.isPhotoGallery
    val locale = Locale.forLanguageTag(model.document.language)
    val columns = if (pictures) galleryColumns(model) else 1
    val grid = rememberLazyStaggeredGridState()
    val undated = stringResource(R.string.native_undated)
    val dateField = model.field("date")
    if (model.canPageGallery) LaunchedEffect(model, grid) {
        snapshotFlow {
            val current = model.page; val rows = model.galleryRows()
            val last = grid.layoutInfo.visibleItemsInfo.maxOfOrNull { (it.key as? String)?.takeIf { key -> key.startsWith("item:") }?.removePrefix("item:")?.let(rows::position) ?: -1 } ?: -1
            current.next?.takeIf { !model.busy && !model.galleryReading && model.error == null && current.rows.size < maxOf(150, (last / 50 + 3) * 50) }
        }.collect { cursor -> if (cursor != null) model.pageGallery() }
    }
    // The header's second line is the date of the first row in sight.
    LaunchedEffect(model, grid, heading) {
        snapshotFlow {
            val first = grid.layoutInfo.visibleItemsInfo.filter { (it.key as? String)?.startsWith("item:") == true && it.offset.y + it.size.height > 0 }.minByOrNull { it.index }
            (first?.key as? String)?.removePrefix("item:")?.let { id -> model.galleryRows().let { rows -> rows.rows.getOrNull(rows.position(id)) } }
        }.collect { row -> top(row?.let { r -> dateField?.let { r.word(it) }?.let { PhotoHeading.Day.title(it.take(10), locale) } ?: undated.takeIf { dateField != null } }) }
    }
    val runs = remember(page.rows, heading, page.kind) {
        if (pictures && heading != PhotoHeading.None && dateField != null) {
            val keys = HashMap<String?, String?>() // Many photographs share a date; each is parsed once.
            headingRuns(page.rows) { row -> row.word(dateField).let { date -> keys.getOrPut(date) { heading.key(date) } } }
        } else emptyList()
    }
    val gap = if (pictures) 2.dp else 12.dp; val side = if (pictures) 0.dp else 16.dp
    LazyVerticalStaggeredGrid(state = grid, columns = StaggeredGridCells.Fixed(columns), modifier = Modifier.fillMaxSize().nestedScroll(state).slideSelection(model, grid, pictures),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalItemSpacing = gap, contentPadding = PaddingValues(start = side, end = side, top = room.calculateTopPadding() + if (pictures) 0.dp else 12.dp, bottom = room.calculateBottomPadding())) {
        val searched = page.parameters["q"].orEmpty()
        if (searched.isNotEmpty() && page.rows.isEmpty() && !model.busy && model.entity["list"]!!.jsonObject.flag("picture"))
            item(key = "picture", span = StaggeredGridItemSpan.FullLine) { Box(Modifier.padding(16.dp)) { NativeButton(stringResource(R.string.native_picture_search), "search", palette) { model.search(searched, picture = true) } } }
        items(model.months, key = { "month:" + it.word("key") }, span = { StaggeredGridItemSpan.FullLine }) { month ->
            NativeButton("${EuropeanFormats.dateValue(month.word("key").orEmpty())} · ${month.word("count")}", null, palette, !model.busy) { model.month(month.word("key")!!) }
        }
        if (model.isPhotoPlaces) item(key = "map", span = StaggeredGridItemSpan.FullLine) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { NativeMap(model, model::openPlace) } }
        if (page.rows.isEmpty() && !model.busy && !model.galleryReading && model.error == null) item(key = "empty", span = StaggeredGridItemSpan.FullLine) { Box(Modifier.padding(16.dp)) { Label(stringResource(R.string.native_empty), palette.muted) } }
        if (runs.isNotEmpty()) runs.forEach { run ->
            item(key = "heading:" + page.rows[run.start].word("id"), span = StaggeredGridItemSpan.FullLine) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() }) { Label(run.key?.let { heading.title(it, locale) } ?: undated, palette.text) }
            }
            items(run.end - run.start, key = { "item:" + page.rows[run.start + it].word("id") }, contentType = { "photo" }) { PhotoTile(model, page.rows[run.start + it], palette, columns) }
        } else if (pictures) items(page.rows, key = { "item:" + it.word("id") }, contentType = { "photo" }) { PhotoTile(model, it, palette, columns) }
        else items(page.rows, key = { "item:" + it.word("id") }) { NativeListItem(model, it, palette) }
        if (model.canPageGallery && model.galleryReading) item(key = "reading", span = StaggeredGridItemSpan.FullLine) { ReadingLine() }
        if (page.next != null && !model.canPageGallery) item(key = "more", span = StaggeredGridItemSpan.FullLine) { NativeButton(stringResource(R.string.native_more), null, palette, !model.busy) { model.more() } }
    }
}

/** A picture alone: its title is what a screen reader says, and what its page shows. */
@Composable private fun PhotoTile(model: NativeViewsModel, item: JsonObject, palette: NativePalette, columns: Int) {
    val title = model.itemTitle(item); val picked = item.word("id") in model.selection
    val state = if (model.selecting) stringResource(if (picked) R.string.native_selected else R.string.native_not_selected) else null
    Box(Modifier.fillMaxWidth().clickable(enabled = !model.busy, role = Role.Button) { model.detail(item) }
        .semantics(mergeDescendants = true) { contentDescription = title; if (state != null) stateDescription = state; if (model.selecting) selected = picked }) {
        val path = model.field("thumb")?.let { item.word(it) }
        if (path != null) NativePicture(model, path, (model.entity["gallery"] as? JsonObject)?.word("tile") == "square", modifier = Modifier.fillMaxWidth(),
            edge = when (columns) { 1 -> 1080; 2 -> 640; 3 -> 448; else -> 320 }, corner = 0.dp)
        else Box(Modifier.fillMaxWidth().background(palette.raised).padding(12.dp)) { Label(title, palette.text) }
        if (model.selecting) Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).size(26.dp).background(if (picked) palette.accent else palette.background.copy(alpha = .6f), CircleShape)
            .border(2.dp, if (picked) palette.background else palette.text, CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            if (picked) Label("✓", palette.background)
        }
    }
}
