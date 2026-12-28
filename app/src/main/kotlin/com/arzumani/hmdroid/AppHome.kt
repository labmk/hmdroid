package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.arzumani.hmdroid.sdk.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/** One of the things a section is about: a thread, a child, a tree. An empty id is everything. */
internal data class Subject(val id: String, val title: String, val unread: Int = 0)

/** The subjects under the header, in a row that scrolls sideways. */
@Composable private fun SubjectStrip(subjects: List<Subject>, current: String, palette: NativePalette, enabled: Boolean, pick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().testTagId("bar-subjects").horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp).semantics { isTraversalGroup = true }) {
        subjects.forEach { s ->
            val on = s.id == current
            val spoken = if (s.unread > 0) pluralStringResource(R.plurals.choice_unread, s.unread, s.title, s.unread) else s.title
            Row(Modifier.heightIn(min = 44.dp).clickable(enabled = enabled, role = Role.Tab) { if (!on) pick(s.id) }.clearAndSetSemantics { contentDescription = spoken; selected = on; role = Role.Tab; onClick { if (!on) pick(s.id); true } }
                .drawBehind { if (on) drawRect(palette.accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(s.title, maxLines = 1, style = TextStyle(color = if (on) palette.accent else palette.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                if (s.unread > 0) BasicText(s.unread.toString(), maxLines = 1, style = TextStyle(color = palette.muted, fontSize = 12.sp))
            }
        }
    }
}

/** What the app itself can do, above what every app has. */
@Composable internal fun sectionTools(model: NativeViewsModel, newFolder: BarItem? = null): List<BarItem> = when (model.document.app) {
    "hmnews" -> listOf(BarItem(stringResource(R.string.news_new_thread)) { model.follow?.open(NewsThread()) }, BarItem(stringResource(R.string.news_new_rule)) { model.follow?.open(NewsRule(alert = true)) },
        BarItem(stringResource(R.string.news_dashboard)) { model.openPage("dashboard") })
    "hmtree" -> createItems(model) + BarItem(stringResource(R.string.tree_check)) { model.openPage("?review") } +
        model.treeSettings.map { e -> BarItem(model.title(e)) { model.kind(e.word("kind")!!, pushed = true) } }
    "hmarchivist" -> createItems(model) + listOfNotNull(LocalBarHost.current?.scan?.let { scan -> BarItem(stringResource(R.string.scan_title)) { scan("hmarchivist") } }, newFolder) + model.entities.filter { it.word("kind") == "rule" }.map { e -> BarItem(model.title(e)) { model.kind("rule", pushed = true) } } +
        BarItem(stringResource(R.string.archive_operations)) { model.openPage("ops") }
    else -> createItems(model)
}

/** A list's filters that are not in the strip, each asked in its own dialog; and the way it is laid out. */
@Composable private fun filterItems(model: NativeViewsModel, strip: String?): List<BarItem> {
    val context = LocalContext.current; val resources = LocalResources.current; val page = model.page
    return buildList {
        model.entity["list"]!!.jsonObject.objects("filters").filter { it.word("key") != strip }.forEach { filter ->
            val key = filter.word("key")!!; val field = model.entity.objects("fields").firstOrNull { it.word("key") == key }
            val label = model.document.text(filter["label"]) ?: model.document.fieldLabel(page.kind, key)
            val choices = model.choices[key]?.map { it.word("id")!! to it.word("title").orEmpty() } ?: field?.takeIf { it.word("type") == "enum" }?.words("choices")?.map { it to it }
            if (field?.word("type") == "bool") add(BarItem(label, page.filters[key] == "true") { model.filter(key, if (key in page.filters) null else "true") })
            else if (choices != null && choices.size > 1) add(BarItem(label + (page.filters[key]?.let { on -> ": " + (choices.firstOrNull { it.first == on }?.second ?: on) } ?: "")) {
                nativeChoice(model, context, label, listOf(model.document.text(filter["default_label"]) ?: resources.getString(R.string.native_all)) + choices.map { it.second }) { model.filter(key, if (it == 0) null else choices[it - 1].first) }
            })
        }
        val layouts = model.entity.words("layouts").filter { it in setOf("list", "gallery") }
        if (layouts.size > 1 && model.document.app != "hmtree") layouts.forEachIndexed { at, l -> add(BarItem(resources.getString(if (l == "list") R.string.native_list else R.string.native_gallery), page.layout == l, divided = at == 0 && isNotEmpty()) { model.layout(l) }) }
    }
}

/** A person without a recorded death, and not older than anyone gets. */
internal fun isLiving(person: JsonObject, year: Int = LocalDate.now().year): Boolean =
    person.word("died").isNullOrBlank() && (Regex("\\d{4}").find(person.word("born").orEmpty())?.value?.toInt()?.let { year - it <= 110 } ?: true)

/** HMNews, HMCards, HMFin, HMArchive and HMTree: the sections drawn here. Their web sections are [AppWebHome]. */
@Composable internal fun AppHome(model: NativeViewsModel, palette: NativePalette, places: BarPlaces) {
    model.follow?.takeIf { model.page.pane == "follow" }?.let { FollowHome(model, it, palette, places); return }
    model.archive?.let { if (model.page.pane == "folders") { ArchiveFolders(model, it, palette, places); return } else if (model.page.pane == "review") { ArchiveReviewHome(model, it, palette, places); return } }
    val app = model.document.app; val page = model.page; val section = model.appSection
    val locale = Locale.forLanguageTag(model.document.language)
    val stripKey = model.stripFilter
    val subject = stripKey?.let { page.filters[it] }
    val place = "$app:$section:${subject.orEmpty()}"
    val state = places.state(place)
    val list = model.entity["list"]!!.jsonObject
    val finance = model.finance?.takeIf { model.isFinance }
    val searched = page.parameters["q"].orEmpty()
    var searching by rememberSaveable(app, section) { mutableStateOf(searched.isNotEmpty() || model.searchOnOpen) }
    var query by rememberSaveable(app, section) { mutableStateOf(searched) }
    LaunchedEffect(section) { model.searchOnOpen = false }
    LaunchedEffect(section, query, searching) {
        if (!searching || query.trim() == searched) return@LaunchedEffect
        delay(400); while (model.busy) delay(50)
        if (query.trim() != model.page.parameters["q"].orEmpty()) model.search(query.trim())
    }
    val prefs = LocalContext.current.getSharedPreferences("tree", android.content.Context.MODE_PRIVATE)
    var living by remember { mutableStateOf(prefs.getBoolean("living", false)) }
    var dates by remember { mutableStateOf(prefs.getBoolean("dates", true)) }
    val tree = app == "hmtree"
    val rows = remember(page.rows, living, tree) { if (tree && living) page.rows.filter { isLiving(it) } else page.rows }
    val name = model.appSections.first { it.id == section }.title
    val choices = stripKey?.let { model.stripChoices }.orEmpty()
    val subjects = if (choices.size > 1 || subject != null && choices.isNotEmpty())
        (if (app == "hmcards") emptyList() else listOf(Subject("", model.stripAll, model.unread[stripKey]?.get(null) ?: 0))) +
            choices.map { Subject(it.word("id")!!, it.word("title").orEmpty(), model.unread[stripKey]?.get(it.word("id")) ?: 0) }
    else emptyList()
    val board = finance?.let { model.financeBoard }
    val subtitle = when {
        board != null -> board.range.label(finance.lang)
        tree && page.layout == "map" -> stringResource(R.string.tree_lived)
        tree -> pluralStringResource(R.plurals.tree_people, rows.size, rows.size)
        subject != null -> choices.firstOrNull { it.word("id") == subject }?.word("title") ?: name
        app == "hmnews" -> EuropeanFormats.dateValue(LocalDate.now().toString())
        else -> name
    }
    val options = when {
        board != null -> buildList {
            fun word(w: FinanceWord): String { return w.text(finance.lang) }
            val now = YearMonth.now()
            add(BarItem(word(FinanceWord.EARLIER)) { finance.range(board, board.range.moved(-1, now)) })
            add(BarItem(word(FinanceWord.LATER)) { finance.range(board, board.range.moved(1, now)) })
            Finance.Preset.entries.forEachIndexed { at, preset -> add(BarItem(word(preset.word), board.range.preset == preset, divided = at == 0) { finance.range(board, Finance.Range.of(preset, now)) }) }
            add(BarItem(word(FinanceWord.FROM) + ", " + word(FinanceWord.TO) + "…", divided = true) { model.financePush("fin-range") })
        }
        tree -> listOf(BarItem(stringResource(R.string.tree_living), living) { living = !living; prefs.edit { putBoolean("living", living) } }) +
            if (model.treeCanvas) listOf(BarItem(stringResource(R.string.tree_dates), dates) { dates = !dates; prefs.edit { putBoolean("dates", dates) } }) else emptyList()
        else -> filterItems(model, stripKey)
    }
    val filtered = tree && living || board != null && board.offered.any { !it.shown } || board == null && page.filters.keys.any { it != stripKey }
    FloatingBars(palette, state, model.appTitle, subtitle, sections = model.appSections, section = section, open = model::openAppSection, options = options, filtered = filtered, enabled = !model.busy,
        ruled = true,
        search = if (searching && board == null) BarSearch(query, stringResource(R.string.bar_search_in, name.lowercase(locale)), { query = it }) {
            searching = false; query = ""; if (searched.isNotEmpty()) model.search("")
        } else null,
        openSearch = if (app == "hmfin") ({ model.openPage("search") }) else if (list.flag("search") && !model.isCardScan) ({ searching = true }) else null,
        corner = { if (app == "hmcards") CardCorner(model, palette) else ToolsButton(appTools(model, sectionTools(model)), palette, !model.busy) },
        strip = if (subjects.isEmpty()) null else ({ SubjectStrip(subjects, subject.orEmpty(), palette, !model.busy) { id -> model.pickSubject(id.ifEmpty { null }) } }),
        notice = { FloatingNotices(model, palette) }
    ) { room ->
        places.holder.SaveableStateProvider(place) {
            when {
                finance != null -> FinanceScreen(model, finance, palette, Modifier.fillMaxSize().nestedScroll(state), room)
                model.isCardScan -> CardScan(model, palette, Modifier.fillMaxSize().nestedScroll(state), PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding() + 60.dp), corner = true)
                model.treeCanvas -> if (rows.isEmpty() && !model.busy && model.error == null) Box(Modifier.padding(room).padding(16.dp)) { Label(stringResource(R.string.native_empty), palette.muted) }
                    else Box(Modifier.padding(top = room.calculateTopPadding())) { TreeCanvas(model, palette, rows, dates) }
                else -> SectionList(model, palette, rows, room, state)
            }
        }
    }
    if (board != null) LaunchedEffect(board.unreached, board.drawn) { if (board.unreached && !board.drawn) model.financeCopy() }
}

@Composable private fun SectionList(model: NativeViewsModel, palette: NativePalette, rows: List<JsonObject>, room: PaddingValues, state: FloatingState) {
    val page = model.page; val gallery = page.layout == "gallery"; val searched = page.parameters["q"].orEmpty()
    val date = model.field("date")
    val shown = remember(rows, page.layout, date) { if (model.document.app == "hmtree" && page.layout == "timeline") rows.sortedWith(compareBy({ it.word(date.orEmpty()) ?: "9999" }, { model.itemTitle(it) })) else rows }
    LazyVerticalStaggeredGrid(state = rememberLazyStaggeredGridState(), columns = StaggeredGridCells.Fixed(if (gallery) galleryColumns(model) else 1), modifier = Modifier.fillMaxSize().nestedScroll(state),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalItemSpacing = 12.dp,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding() + 60.dp)) {
        fun line(key: String, content: @Composable () -> Unit) = item(key = key, span = StaggeredGridItemSpan.FullLine) { content() }
        if (model.isNews && searched.isNotEmpty()) {
            if (model.fromCopy) line("copy") { Label(stringResource(R.string.news_downloaded), palette.muted) }
            if (page.filters.isNotEmpty()) line("everywhere") { NativeButton(stringResource(R.string.news_everywhere), null, palette, !model.busy) { model.searchEverywhere() } }
        }
        if (page.layout == "map") line("map") { NativeMap(model) }
        if (rows.isEmpty() && !model.busy && !model.galleryReading && model.error == null) line("empty") { Label(stringResource(R.string.native_empty), palette.muted) }
        items(shown, key = { "item:" + it.word("id") }) { if (model.isNews) NewsRow(model, it, palette) else NativeListItem(model, it, palette) }
        if (model.galleryReading) line("reading") { ReadingLine() }
        if (page.next != null) line("more") { NativeButton(stringResource(R.string.native_more), null, palette, !model.busy && !model.galleryReading) { if (model.canPageGallery) model.pageGallery() else model.more() } }
    }
}

/** A section that is the web's own page, under the same bars. The page's own bars are hidden and their contents drawn here. */
@Composable internal fun AppWebHome(session: SessionModel, model: NativeViewsModel, accent: Color, dark: Boolean) {
    val palette = nativePalette(model); val section = model.webSection ?: return
    val density = LocalDensity.current.density
    val bars = remember(session.webDestination) { WebBars(hides = true, density) }
    val page = bars.page; val name = model.appSections.first { it.id == section }.title
    /** Everything but the page itself is asked of the native side, which has to be back first. */
    fun native(act: () -> Unit) { session.backFromWeb(); model.webSection = null; act() }
    fun rows(menu: String, rows: List<WebBars.Row>) = rows.mapIndexed { at, r -> BarItem(r.text, if (r.on) true else null, divided = r.rule && at > 0) { bars.press(menu, at) } }
    FloatingBars(palette, bars.state, model.appTitle, page?.context?.ifEmpty { null } ?: name, sections = model.appSections, section = section,
        open = { id -> if (model.isWebSection(id)) model.openAppSection(id) else native { model.openAppSection(id, returning = true) } },
        options = rows("options", page?.options.orEmpty()), filtered = page?.dot == true, back = if (page?.back == true) bars::back else null,
        openSearch = when (model.document.app) {
            "hmfin" -> ({ native { model.openPage("search") } })
            "hmarchivist" -> ({ native { model.searchOnOpen = true; model.openAppSection("newest", returning = true) } })
            else -> null
        },
        corner = {
            val own = page?.corner.orEmpty()
            if (own.size == 1) BarButton(page?.label?.ifEmpty { null } ?: own[0].text, palette, Modifier.testTagId("bar-create"), size = BAR_BOTTOM, action = { bars.press("corner", 0) }) { SharedIcon("add", it) }
            else ToolsButton((if (own.isEmpty()) sectionTools(model).map { it.copy(act = { native(it.act) }) } else rows("corner", own)).let { first ->
                first + appTools(model).mapIndexed { at, item -> item.copy(divided = at == 0 && first.isNotEmpty(), act = { native(item.act) }) }
            }, palette, true)
        },
        notice = { if (session.error != null) Box(Modifier.padding(14.dp)) { Label(stringResource(session.error!!), palette.text) } }
    ) { room ->
        key(bars) { WebScreen(session, accent, dark, Modifier.fillMaxSize().padding(top = room.calculateTopPadding()).imePadding(), bare = true, bars = bars) { session.home() } }
    }
}
