package com.arzumani.hmdroid

import android.app.AlertDialog
import android.content.Intent
import androidx.core.net.toUri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import java.util.Locale

@Composable internal fun NativeViewsScreen(model: NativeViewsModel, home: () -> Unit) {
    val base = LocalContext.current
    val current = LocalConfiguration.current
    val configuration = remember(current, model.document.language, model.document.document["theme"]) {
        android.content.res.Configuration(current).apply {
            setLocale(Locale.forLanguageTag(model.document.language))
            when ((model.document.document["theme"] as? JsonObject)?.word("scheme")) {
                "dark" -> uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_YES
                "light" -> uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_NO
            }
        }
    }
    val localized = remember(base, configuration) { android.view.ContextThemeWrapper(base, R.style.HmcTheme).apply { applyOverrideConfiguration(configuration) } }
    CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration, LocalResources provides localized.resources) {
        NativeViewsContent(model, home)
    }
}
@Composable private fun NativeViewsContent(model: NativeViewsModel, home: () -> Unit) {
    val palette = nativePalette(model); val context = LocalContext.current; val resources = LocalResources.current
    BackHandler { if (!model.busy && !model.goBack()) home() }
    DisposableEffect(model) { onDispose { model.dismissDialogs() } }
    if (model.carriedLocked) {
        Column { Label(model.carriedMessage, palette.text)
            NativeButton(stringResource(R.string.home), null, palette) { home() }
            NativeButton(stringResource(R.string.carried_sync), null, palette) { model.syncCarried() }
        }
        return
    }
    NativeDeleteConfirmation(model)
    DisposableEffect(model, context) { model.followContext = context; onDispose { model.followContext = null } }
    model.follow?.let { follow ->
        // Asked for from the tools or a topic, a form that does not open says so where the person is.
        LaunchedEffect(follow.refusal) { follow.refusal?.let { text -> follow.refusal = null; model.showDialog(android.app.AlertDialog.Builder(context).setMessage(text).setPositiveButton(android.R.string.ok, null).create()) } }
        follow.form?.let { FollowFormScreen(model, follow, it, palette); return } }
    model.archive?.let { archive -> archive.move?.let { ArchiveMoveScreen(model, archive, it, palette); return } }
    model.making?.let { MemeMaker(model, it, palette); return }
    val places = LocalBarPlaces.current
    if (places != null && model.photoFloats) {
        PhotoHome(model, palette, places)
        return
    }
    if (places != null && model.appFloats) { AppHome(model, palette, places); return }
    val time = model.calendar
    if (places != null && model.tripFloats) { TripHome(model, palette, places); return }
    if (places != null && time != null && model.timeFloats) { TimeHome(model, time, palette, places); return }
    val entity = model.entity; val page = model.page
    val layouts = entity.words("layouts").filter { it in setOf("list", "gallery", "timeline", "map") }
    val form = model.draft
    val treeTabs = listPageTreeTabs(model, form)
    val holder = rememberSaveableStateHolder()
    // What is only looked at now and then scrolls away with the content. Without room, the gallery's controls do too.
    val syncScrolls = !model.isAlbumPane && !(model.treeCanvas && form == null && model.extra == null) && !(model.isTrip && form == null && model.extra == null)
    val labels = mapOf("list" to stringResource(R.string.native_list), "gallery" to stringResource(R.string.native_gallery), "timeline" to stringResource(R.string.native_timeline), "map" to stringResource(R.string.native_map))
    Column(Modifier.fillMaxSize().background(palette.background), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (treeTabs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            treeTabs.forEach { layout ->
                val text = labels[layout] ?: stringResource(R.string.tree_tab)
                NativeButton(text, null, palette, !model.busy, active = page.layout == layout) { model.treeTab(layout) }
            }
        }
        val financeTabs = model.financeTabs; val cardTabs = model.cardTabs
        if (model.client.carried != null) {
            if (!syncScrolls || model.showPending) SyncRow(model, palette)
            if (model.queuedNotice) Label(stringResource(R.string.carried_queued), palette.text)
            if (model.pending.isNotEmpty() || model.showPending) NativeButton(stringResource(R.string.carried_pending) + " (${model.pending.size})", null, palette, !model.busy) { model.showPending = !model.showPending }
            if (model.showPending) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    NativeButton(stringResource(R.string.back), null, palette) { model.showPending = false }
                    model.pending.forEach { operation ->
                        val action = operation["action"]!!.jsonObject
                        Label((model.document.text(action["label"]) ?: operation.word("kind").orEmpty()) + ": " + operation.word("state"), palette.text)
                        val formValues = operation["form"]!!.jsonObject
                        val currentValues = operation["current"] as? JsonObject
                        formValues.forEach { (key, value) ->
                            val field = action.objects("form").firstOrNull { it.word("key") == key }
                            Label((field?.get("label") as? JsonPrimitive)?.contentOrNull ?: model.document.text(field?.get("label")) ?: key, palette.muted)
                            if (field?.word("type") in setOf("item", "items")) Label(stringResource(R.string.native_choose), palette.text)
                            else Label(nativePlain(value, field?.word("type")), palette.text)
                            if (currentValues?.containsKey(key) == true) {
                                Label(stringResource(R.string.carried_current), palette.muted)
                                Label(nativePlain(currentValues?.get(key) ?: JsonNull, field?.word("type")), palette.muted)
                            }
                        }
                        operation.objects("files").forEach { Label(it.word("name").orEmpty(), palette.text) }
                        operation.word("message")?.let { Label(it, palette.muted) }
                        if (model.canRecreate(operation)) NativeButton(stringResource(R.string.carried_recreate), null, palette) { model.recreatePending(operation) }
                        if (model.canRemovePending(operation)) NativeButton(stringResource(R.string.carried_discard), null, palette) { model.removePending(operation.word("id")!!) }
                    }
                }
                return@Column
            }
        }
        val listPage = page.item == null && form == null && model.extra == null && page.pane == "content"
        if (model.isAlbumPane) {
            NativeButton(stringResource(R.string.back), null, palette, !model.busy) { if (!model.goBack()) home() }
            if (model.busy) Label(stringResource(R.string.working), palette.muted)
            model.error?.let { Label(stringResource(it), palette.text) }
            AlbumsScreen(model, palette, Modifier.weight(1f))
            return@Column
        }
        val createActions = mutableListOf<Pair<String, () -> Unit>>()
        if (listPage && !model.selecting && !model.isTrip && !model.isCardScan) {
            entity.objects("actions").filter { supportsNativeForm(it) && "{id}" !in it.word("path").orEmpty() && !it.flag("many") }.forEach { action ->
                createActions += (model.document.text(action["label"]) ?: action.word("id").orEmpty()) to { model.chooseAction(action) }
            }
            entity["list"]!!.jsonObject.objects("filters").forEach { filter -> filter["create"]?.jsonObject?.let { create ->
                createActions += (model.document.text(create["label"]) ?: resources.getString(R.string.native_create)) to { model.createChoice(filter) }
            } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NativeButton(stringResource(R.string.back), null, palette, !model.busy) { if (!model.goBack()) home() }
            financeTabs.forEach { (tab, title) -> NativeButton(title, null, palette, !model.busy, active = tab == (if (model.isFinance) page.pane else page.kind)) { model.financeTab(tab) } }
            cardTabs.forEach { (child, name) -> NativeButton(name, null, palette, !model.busy, active = child == model.cardTab) { model.cardTab(child) } }
            if (page.pane == "ask") Label(stringResource(R.string.native_ask_title), palette.text)
            else if (model.isFinance) when (page.pane) {
                "fin-bookings" -> Label(page.parameters["title"].orEmpty(), palette.text)
                "fin-range" -> Label(com.arzumani.hmdroid.sdk.FinanceWord.RANGE.text(model.document.language), palette.text)
                "fin-form" -> model.finance?.form?.let { Label((if (it.trade) com.arzumani.hmdroid.sdk.FinanceWord.ADD_TRADE else com.arzumani.hmdroid.sdk.FinanceWord.ADD_PRICE).text(model.document.language), palette.text) }
            }
            else if (!model.isTrip && treeTabs.isEmpty() && financeTabs.isEmpty() && !model.hasCardTabs) NativeButton(model.title(), entity.word("icon") ?: "info", palette, !model.busy && form == null) {
                nativeChoice(model, context, resources.getString(R.string.native_entities), model.entities.map { model.title(it) }) { model.kind(model.entities[it].word("kind")!!) }
            }
            if (listPage && !model.isPhotoPlaces && !model.isTrip && !model.isCardScan && treeTabs.isEmpty()) NativeButton(labels[page.layout].orEmpty(), page.layout.takeIf { it in setOf("timeline", "map") }, palette, !model.busy) {
                nativeChoice(model, context, resources.getString(R.string.native_layout), layouts.map { labels[it].orEmpty() }) { model.layout(layouts[it]) }
            }
            if (createActions.isNotEmpty()) NativeIconButton(stringResource(R.string.native_create), "add", palette, !model.busy) {
                if (createActions.size == 1) createActions.first().second()
                else nativeChoice(model, context, resources.getString(R.string.native_create), createActions.map { it.first }) { createActions[it].second() }
            }
            if (treeTabs.isNotEmpty() && model.treeSettings.isNotEmpty()) {
                NativeIconButton(stringResource(R.string.tree_settings), "settings", palette, !model.busy) {
                    val settings = model.treeSettings
                    nativeChoice(model, context, resources.getString(R.string.tree_settings), settings.map { model.title(it) }) {
                        model.kind(settings[it].word("kind")!!, pushed = true)
                    }
                }
            }
            NativeIconButton(stringResource(R.string.native_menu), "more", palette, !model.busy && form == null) {
                val actions = mutableListOf<Pair<String, () -> Unit>>(
                    resources.getString(R.string.native_open_web) to { model.openWeb() }, resources.getString(R.string.native_reload) to { model.reload() })
                if (model.document.document["help"] != null) actions += resources.getString(R.string.native_help) to { model.showHelp() }
                actions += resources.getString(R.string.native_about) to { model.showAbout(resources.getString(R.string.native_about_body, BuildConfig.VERSION_NAME)) }
                if (model.document.document["ask"] != null && page.pane != "ask") actions += resources.getString(R.string.native_ask) to { model.showAsk() }
                // What has no tab of its own is still one step away.
                if (financeTabs.isNotEmpty()) model.entities.filter { e -> financeTabs.none { it.first == e.word("kind") } }.forEach { e -> actions += model.title(e) to { model.kind(e.word("kind")!!, pushed = true) } }
                if (listPage) {
                    val declaration = entity["list"]!!.jsonObject
                    if (page.layout == "gallery") actions += resources.getString(R.string.native_columns, model.columns()) to {
                        val columns = model.columnChoices(); nativeChoice(model, context, resources.getString(R.string.native_gallery), columns.map(Int::toString)) { model.columns(columns[it]) }
                    }
                    if (!model.isMemeGallery && declaration.flag("random")) actions += resources.getString(R.string.native_random) to { model.random() }
                    if (!model.isMemeGallery && declaration.flag("histogram")) actions += resources.getString(R.string.native_months) to { model.histogram() }
                    if (entity.objects("actions").any { it.flag("many") }) actions += resources.getString(if (model.selecting) R.string.cancel else R.string.native_select) to { model.select() }
                    actions += createActions
                }
                nativeChoice(model, context, resources.getString(R.string.native_menu), actions.map { it.first }) { actions[it].second() }
            }
        }
        if (model.busy) Column {
            Label(stringResource(R.string.working), palette.muted)
            androidx.compose.ui.viewinterop.AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } }, modifier = Modifier.fillMaxWidth().height(4.dp))
        }
        model.transfer?.let { TransferPanel(model, it, palette) }
        model.error?.let {
            Label(stringResource(it), palette.text)
            NativeButton(stringResource(if (model.canResumeGallery) R.string.gallery_load_more else R.string.retry_page), null, palette, !model.busy) { model.retry() }
        }
        if (model.treeCanvas && form == null && model.extra == null) {
            NativeListControls(model, palette)
            if (page.rows.isEmpty() && !model.busy && model.error == null) Label(stringResource(R.string.native_empty), palette.muted)
            else Box(Modifier.weight(1f)) { TreeCanvas(model, palette) }
            return@Column
        }
        val finance = model.finance
        if (finance != null && model.isFinance && form == null && model.extra == null) {
            // Back from a booking returns to its place; a list opened anew starts at the top.
            if (page.pane == "fin-bookings") holder.SaveableStateProvider("fin-bookings") { FinanceScreen(model, finance, palette, Modifier.weight(1f)) }
            else { FinanceScreen(model, finance, palette, Modifier.weight(1f)); LaunchedEffect(page.pane) { holder.removeState("fin-bookings") } }
            return@Column
        }
        val route = digest(listOf(page.kind, page.item?.word("id"), page.filters, page.parameters, form?.let { "form:" + it.creatingChoice.orEmpty() + ":" + it.declaration.word("id").orEmpty() }, if (model.extra != null) model.extraKey else "", page.pane).joinToString("|"))
        holder.SaveableStateProvider(route) {
            if (model.isTrip && form == null && model.extra == null) {
                Box(Modifier.weight(1f)) { when (page.pane) {
                    "trip-passes" -> TripPasses(model, palette)
                    "trip-map" -> Column(Modifier.verticalScroll(rememberScrollState())) { model.tripMapImage?.let { NativePicture(model, it, false, detail = true) } }
                    else -> Unit
                } }
                return@SaveableStateProvider
            }
            if (model.isCardScan && form == null && model.extra == null) {
                CardScan(model, palette, Modifier.weight(1f))
                return@SaveableStateProvider
            }
            val columns = if (page.item == null && form == null && model.extra == null && page.layout == "gallery" && page.pane == "content") galleryColumns(model) else 1
            val grid = rememberLazyStaggeredGridState()
            if (model.canPageGallery) {
                LaunchedEffect(model, grid) {
                    snapshotFlow {
                        val current = model.page
                        val visibleIds = grid.layoutInfo.visibleItemsInfo.mapNotNull { (it.key as? String)?.takeIf { key -> key.startsWith("item:") } }
                            .map { it.removePrefix("item:") }
                        val rows = model.galleryRows()
                        val lastVisible = visibleIds.maxOfOrNull(rows::position) ?: -1
                        current.next?.takeIf {
                            !model.busy && !model.galleryReading && model.error == null &&
                                current.rows.size < maxOf(150, (lastVisible / 50 + 3) * 50)
                        }
                    }.collect { cursor -> if (cursor != null) model.pageGallery() }
                }
            }
            LazyVerticalStaggeredGrid(state = grid, columns = StaggeredGridCells.Fixed(columns), modifier = Modifier.weight(1f).slideSelection(model, grid, page.layout == "gallery"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalItemSpacing = 12.dp, contentPadding = PaddingValues(bottom = 16.dp)) {
                if (form != null) item(span = StaggeredGridItemSpan.FullLine) { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { NativeForm(model, form, palette) } }
                else if (model.extra != null) item(span = StaggeredGridItemSpan.FullLine) { Label(model.extra!!, palette.text) }
                else if (page.pane == "ask") item(span = StaggeredGridItemSpan.FullLine) { NativeAskPanel(model, palette) }
                else if (page.item != null) {
                    val treePerson = model.document.app == "hmtree" && page.kind == "person"
                    val tree = model.document.app == "hmtree" && page.kind == "tree"
                    val edit = model.bookingEdit; val note = model.bookingNote
                    val actions = model.document.offered(page.kind, page.item).filter { action ->
                        supportsNativeForm(action) && action != edit && action != note &&
                            !(tree && action.word("id") == if (page.item.flag("archived")) "archive" else "unarchive")
                    }
                    if (model.client.carried != null) item(key = "sync", span = StaggeredGridItemSpan.FullLine) { SyncRow(model, palette) }
                    item(span = StaggeredGridItemSpan.FullLine) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(model.itemTitle(page.item), palette.text)
                            if (treePerson && actions.isNotEmpty()) {
                                val title = stringResource(R.string.tree_person_actions)
                                NativeButton(title, "more", palette, !model.busy) {
                                    val labels = actions.map { model.document.text(it["label"]) ?: it.word("id").orEmpty() }
                                    nativeChoice(model, context, title, labels) { model.chooseAction(actions[it]) }
                                }
                            }
                        }
                    }
                    val photoPreview = if (model.isPhotoGallery) entity["list"]!!.jsonObject.word("preview")
                        ?.takeIf { page.item.word(it) != null } ?: model.field("thumb") else null
                    photoPreview?.let { key -> page.item.word(key)?.let { path ->
                        item(span = StaggeredGridItemSpan.FullLine) { PhotoViewer(model, path) }
                    } }
                    // The title and the picture above are not repeated, whichever field also names them.
                    val shownPath = photoPreview?.let { page.item.word(it) }
                    // `list.preview` is the thumb's own picture, larger: with it, the thumb would be the same picture twice.
                    val smaller = (entity["list"] as? JsonObject)?.word("preview")?.takeIf { page.item.word(it) != null }?.let { model.field("thumb") }
                    val shownTitle = model.field("title").takeIf { page.item.word(it.orEmpty()) != null }
                    val editable = edit?.objects("form").orEmpty().mapNotNull { it.word("key") }
                    val filled = entity.objects("fields").filter { field ->
                        val value = page.item[field.word("key")]
                        value != null && !Repeats.saidAlready(field.word("key"), page.item) && !(model.isBooking && bookingRepeats(field.word("key"), page.item)) && value != JsonNull && field.word("key") != photoPreview && field.word("key") != shownTitle && field.word("key") != smaller &&
                            !(field.word("type") == "image" && shownPath != null && (value as? JsonPrimitive)?.contentOrNull == shownPath)
                    }
                    items(filled) { field ->
                        if (field.word("key") in editable) BookingField(model, field.word("key")!!, nativePlain(page.item[field.word("key")]!!, field.word("type")), palette)
                        else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(model.document.fieldLabel(page.kind, field.word("key")!!), palette.muted)
                            NativeValue(model, field, page.item[field.word("key")]!!, palette)
                        }
                    }
                    if (note != null) item { Tapped(model.document.text(note["label"]) ?: stringResource(R.string.booking_note), null, palette, !model.busy) { model.chooseAction(note) } }
                    val missing = editable - filled.mapNotNull { it.word("key") }.toSet()
                    if (missing.isNotEmpty()) {
                        item { Label(stringResource(R.string.booking_missing), palette.muted) }
                        items(missing) { key -> BookingField(model, key, null, palette) }
                    }
                    items(model.additionalPreviews(), key = { "preview:$it" }) { path -> NativePicture(model, path, false, detail = true, description = stringResource(R.string.carried_extra_preview)) }
                    item(span = StaggeredGridItemSpan.FullLine) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!treePerson) actions.forEach { action ->
                            NativeButton(model.document.text(action["label"]) ?: action.word("id").orEmpty(), if (action.word("method") == "DELETE") "del" else "edit", palette, !model.busy) { model.chooseAction(action) }
                        }
                        model.occurrenceActions().forEach { action ->
                            NativeButton(model.document.text(action["label"]) ?: action.word("id").orEmpty(), if (action.word("method") == "DELETE") "del" else "edit", palette, !model.busy) { model.eventAction(action) }
                        }
                        if (model.isNews) publisherAddress(page.item.word("source"))?.let { source ->
                            NativeButton(stringResource(R.string.news_open_source), null, palette, !model.busy) { model.openArticle(source) }
                        }
                        if (model.isNews && model.followConnected) model.follow?.let { follow -> page.item.word("id")?.let { id ->
                            NativeButton(stringResource(R.string.section_follow), null, palette, !model.busy && !follow.opening) { follow.open(id, mute = false) }
                            NativeButton(stringResource(R.string.follow_mute), null, palette, !model.busy && !follow.opening) { follow.open(id, mute = true) }
                        } }
                        model.entities.forEach { target ->
                            val ref = target.objects("fields").firstOrNull { it.word("type") == "ref" && it.word("of") == page.kind && target["list"]!!.jsonObject.objects("filters").any { filter -> filter.word("key") == it.word("key") } }
                            if (ref != null) NativeButton(model.title(target), null, palette, !model.busy) { model.kind(target.word("kind")!!, mapOf(ref.word("key")!! to page.item.word("id")!!), pushed = true) }
                        }
                    } }
                } else {
                    if (model.client.carried != null) item(key = "sync", span = StaggeredGridItemSpan.FullLine) { SyncRow(model, palette) }
                    item(span = StaggeredGridItemSpan.FullLine) { NativeListControls(model, palette) }
                    if (page.layout == "map" || model.isPhotoPlaces) item(span = StaggeredGridItemSpan.FullLine) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (model.isPhotoPlaces) NativeMap(model, model::openPlace) else NativeMap(model)
                        }
                    }
                    if (page.rows.isEmpty() && !model.busy && !model.galleryReading && model.error == null) item(span = StaggeredGridItemSpan.FullLine) { Label(stringResource(R.string.native_empty), palette.muted) }
                    val dateField = model.field("date")
                    run {
                        val rows = if (treeTabs.isNotEmpty() && page.layout == "timeline") {
                            page.rows.sortedWith(compareBy({ it.word(dateField.orEmpty()) ?: "9999" }, { model.itemTitle(it) }))
                        } else page.rows
                        items(rows, key = { "item:" + it.word("id") }) { if (model.isNews) NewsRow(model, it, palette) else NativeListItem(model, it, palette) }
                    }
                    if (model.canPageGallery && model.galleryReading) item(span = StaggeredGridItemSpan.FullLine) {
                        AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } },
                            modifier = Modifier.fillMaxWidth().height(4.dp))
                    }
                    if (page.next != null && !model.canPageGallery) item(span = StaggeredGridItemSpan.FullLine) {
                        NativeButton(stringResource(R.string.native_more), null, palette, !model.busy) { model.more() }
                    }
                }
            }
        }
    }
}

/** The chosen number of columns is for a phone held upright. A wider window repeats it, so a tile still fits its height. */
@Composable internal fun galleryColumns(model: NativeViewsModel): Int {
    val width = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    return model.columns() * with(androidx.compose.ui.platform.LocalDensity.current) { (width / density / 400).toInt() }.coerceAtLeast(1)
}

/** The page's heading is the title, and HMTrip sends the start again as a day and a time. */
private fun bookingRepeats(key: String?, item: JsonObject) = key in setOf("day", "clock") && !item.word("starts").isNullOrEmpty()

@Composable private fun BookingField(model: NativeViewsModel, key: String, value: String?, palette: NativePalette) {
    val label = model.entity.objects("fields").firstOrNull { it.word("key") == key }?.let { model.document.fieldLabel(model.page.kind, key) }
        ?: model.bookingEdit?.objects("form")?.firstOrNull { it.word("key") == key }?.word("label") ?: key
    Tapped(label, value, palette, !model.busy) { model.editField(key) }
}
/** A label with its value, or with Add. A tap edits, so holding copies. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun Tapped(label: String, value: String?, palette: NativePalette, enabled: Boolean, action: () -> Unit) {
    val context = LocalContext.current
    val copy = value?.let { { context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(label, it)) } }
    Column(Modifier.fillMaxWidth().combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.booking_edit),
        onLongClickLabel = copy?.let { stringResource(R.string.booking_copy) }, onLongClick = copy, onClick = action).heightIn(min = 48.dp).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(label, palette.muted)
        if (value != null) Label(value, palette.text) else Label(stringResource(R.string.booking_add), palette.accent)
    }
}

@Composable internal fun ReadingLine() = AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } },
    modifier = Modifier.fillMaxWidth().height(4.dp))

/** What is true now, above the content: a change that waits, a transfer, a failure with its Retry. */
@Composable internal fun FloatingNotices(model: NativeViewsModel, palette: NativePalette) = Column {
    if (model.busy) { val working = stringResource(R.string.working); Box(Modifier.semantics { contentDescription = working }) { ReadingLine() } }
    if (model.queuedNotice || model.transfer != null || model.error != null) Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth()
        .background(palette.raised, RoundedCornerShape(14.dp)).border(1.dp, palette.border, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (model.queuedNotice) Label(stringResource(R.string.carried_queued), palette.text)
        model.transfer?.let { TransferPanel(model, it, palette) }
        model.error?.let {
            Label(stringResource(it), palette.text)
            NativeButton(stringResource(if (model.canResumeGallery) R.string.gallery_load_more else R.string.retry_page), null, palette, !model.busy) { model.retry() }
        }
    }
}

@Composable internal fun SyncRow(model: NativeViewsModel, palette: NativePalette) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Label(model.carriedMessage, palette.muted) }
        NativeButton(stringResource(R.string.carried_sync), null, palette, !model.busy) { model.syncCarried() }
    }

@Composable private fun TransferPanel(model: NativeViewsModel, transfer: NativeViewsModel.Transfer, palette: NativePalette) =
    Column(Modifier.fillMaxWidth().border(1.dp, palette.border, RoundedCornerShape(8.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val context = LocalContext.current
        fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)
        Label(transfer.name, palette.text)
        if (transfer.failed) Label(stringResource(R.string.transfer_failed), palette.text)
        else {
            Label(transfer.total?.let { stringResource(R.string.transfer_progress, size(transfer.done), size(it)) } ?: size(transfer.done), palette.muted)
            AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 } }, modifier = Modifier.fillMaxWidth().height(4.dp),
                update = { bar -> val total = transfer.total; bar.isIndeterminate = total == null || total == 0L || transfer.done == 0L
                    if (total != null && total > 0) bar.progress = (transfer.done * 1000 / total).toInt() })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (transfer.failed) NativeButton(stringResource(R.string.transfer_retry), null, palette) { model.retryTransfer() }
            NativeButton(stringResource(if (transfer.failed) R.string.transfer_close else R.string.cancel), null, palette) { model.cancelTransfer() }
        }
    }

private fun listPageTreeTabs(model: NativeViewsModel, form: NativeDraft?) =
    if (form == null && model.extra == null) model.treeTabs else emptyList()

/** A headline: a tap reads the article, a long press or the control beside it shows the topic and its sources. */
@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun NewsRow(model: NativeViewsModel, topic: JsonObject, palette: NativePalette) {
    val title = model.itemTitle(topic); val read = topic.flag("read")
    val state = stringResource(if (read) R.string.news_read else R.string.news_unread); val sources = stringResource(R.string.news_sources, title)
    Row(Modifier.fillMaxWidth().border(1.dp, palette.border, RoundedCornerShape(8.dp)).background(palette.raised, RoundedCornerShape(8.dp)), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f).combinedClickable(enabled = !model.busy, role = Role.Button, onLongClickLabel = sources, onLongClick = { model.detail(topic) }) { model.openTopic(topic) }
            .semantics(mergeDescendants = true) { contentDescription = title; stateDescription = state }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label((if (read) "" else "● ") + title, if (read) palette.muted else palette.text)
            model.field("subtitle")?.let { key -> topic[key]?.takeUnless { it == JsonNull }?.let { Label(nativePlain(it, model.entity.objects("fields").first { f -> f.word("key") == key }.word("type")), palette.muted) } }
        }
        Box(Modifier.padding(end = 8.dp)) { NativeIconButton(sources, "more", palette, !model.busy) { model.detail(topic) } }
    }
}

@Composable internal fun NativeListItem(model: NativeViewsModel, item: JsonObject, palette: NativePalette) {
    val title = model.itemTitle(item)
    val entity = model.entity
    val layout = model.page.layout
    val treeCount = if (model.document.app == "hmtree" && model.page.kind == "tree") item.word("people")?.toIntOrNull() else null
    val treeSummary = treeCount?.let { count ->
        val people = LocalResources.current.getQuantityString(R.plurals.tree_people_count, count, count)
        if (item.flag("archived")) stringResource(R.string.tree_archived_count, people) else people
    }
    Column(Modifier.fillMaxWidth().border(1.dp, palette.border, RoundedCornerShape(8.dp))
        .background(palette.raised, RoundedCornerShape(8.dp)).clickable(enabled = !model.busy, role = Role.Button) {
            if (model.isPhotoPlaces) model.openPlace(item) else model.detail(item)
        }.semantics(mergeDescendants = true) { contentDescription = title }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (model.selecting) Label(if (item.word("id") in model.selection) stringResource(R.string.native_selected) else stringResource(R.string.native_not_selected), palette.muted)
        if (layout == "timeline") item[model.field("date")]?.let { Label(nativePlain(it, entity.objects("fields").firstOrNull { f -> f.word("role") == "date" }?.word("type")), palette.muted) }
        model.field("thumb")?.let { key -> item.word(key)?.let { path -> NativePicture(model, path, (entity["gallery"] as? JsonObject)?.word("tile") == "square", modifier = if (layout == "gallery") Modifier else Modifier.width(64.dp),
            edge = if (layout != "gallery") 256 else when (galleryColumns(model)) { 1 -> 1080; 2 -> 640; 3 -> 448; else -> 320 }) } }
        Label(title, palette.text)
        if (treeSummary != null) Label(treeSummary, palette.muted)
        else model.field("subtitle")?.let { key -> item[key]?.takeUnless { it == JsonNull }?.let { Label(nativePlain(it, entity.objects("fields").first { it.word("key") == key }.word("type")), palette.muted) } }
    }
}

@Composable private fun NativeListControls(model: NativeViewsModel, palette: NativePalette) {
    val context = LocalContext.current; val resources = LocalResources.current; val entity = model.entity; val list = entity["list"]!!.jsonObject
    var query by remember(model.page.parameters) { mutableStateOf(model.page.parameters["q"].orEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val searched = model.page.parameters["q"].orEmpty()
        var newsSearch by androidx.compose.runtime.saveable.rememberSaveable(model.isNews) { mutableStateOf(false) }
        if (model.isNews && list.flag("search") && !newsSearch && searched.isEmpty())
            NativeIconButton(stringResource(R.string.native_search), "search", palette, !model.busy) { newsSearch = true }
        if (model.isNews && searched.isNotEmpty()) {
            if (model.fromCopy) Label(stringResource(R.string.news_downloaded), palette.muted)
            if (model.page.filters.isNotEmpty()) NativeButton(stringResource(R.string.news_everywhere), null, palette, !model.busy) { model.searchEverywhere() }
        }
        if (list.flag("search") && (!model.isNews || newsSearch || searched.isNotEmpty())) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { NativeTextInput(stringResource(R.string.native_search_input), query, "string", palette, !model.busy) { query = it } }
                NativeIconButton(stringResource(R.string.native_search), "search", palette, !model.busy) { model.search(query) }
                if (model.page.parameters.isNotEmpty()) NativeIconButton(stringResource(R.string.native_all), "close", palette, !model.busy) { model.search("") }
            }
            if (list.flag("picture") && model.page.rows.isEmpty() && model.page.parameters["q"].orEmpty().isNotEmpty()) NativeButton(stringResource(R.string.native_picture_search), "search", palette, !model.busy) { model.search(query, true) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            list.objects("filters").forEach { filter ->
                val key = filter.word("key")!!; val field = entity.objects("fields").firstOrNull { it.word("key") == key }
                if (key == "child" && model.cardTabs.isNotEmpty()) return@forEach
                val choices = model.choices[key]
                val label = model.document.text(filter["label"]) ?: model.document.fieldLabel(model.page.kind, key)
                if (choices?.size == 1) Label(label + ": " + choices.single().word("title").orEmpty(), palette.muted)
                else if (choices != null && choices.size > 1) NativeButton(label + (model.page.filters[key]?.let { selected -> ": " + choices.firstOrNull { it.word("id") == selected }?.word("title") } ?: ""), null, palette, !model.busy) {
                    nativeChoice(model, context, label, (listOf<String?>(null) + choices.map { it.word("id") }).map { id ->
                        val name = if (id == null) model.document.text(filter["default_label"]) ?: resources.getString(R.string.native_all) else choices.first { it.word("id") == id }.word("title").orEmpty()
                        model.unread[key]?.get(id)?.let { resources.getQuantityString(R.plurals.choice_unread, it, name, it) } ?: name
                    }) { model.filter(key, if (it == 0) null else choices[it - 1].word("id")) }
                }
                else if (field?.word("type") == "bool") NativeButton(label + if (key in model.page.filters) " ✓" else "", "favorite", palette, !model.busy) { model.filter(key, if (key in model.page.filters) null else "true") }
                else if (field?.word("type") == "enum") NativeButton(label, null, palette, !model.busy) {
                    nativeChoice(model, context, label, listOf(resources.getString(R.string.native_all)) + field.words("choices")) { model.filter(key, if (it == 0) null else field.words("choices")[it - 1]) }
                }
            }
            if (model.selecting) {
                NativeButton(stringResource(R.string.cancel), "close", palette, !model.busy) { model.select() }
                NativeSelectionActions(model, palette)
            }
        }
        model.months.forEach { month -> NativeButton("${EuropeanFormats.dateValue(month.word("key").orEmpty())} · ${month.word("count")}", null, palette, !model.busy) { model.month(month.word("key")!!) } }
    }
}
@Composable internal fun NativeSelectionActions(model: NativeViewsModel, palette: NativePalette, floating: Boolean = false) {
    val context = LocalContext.current
    val hasSelection = model.selection.isNotEmpty()
    model.entity.objects("actions").filter { supportsNativeForm(it) && it.flag("many") }.forEach { action ->
        val label = model.document.text(action["label"]) ?: action.word("id").orEmpty()
        val newAlbum = model.isHmFoto && action.word("id") == "album-new"
        val enabled = !model.busy && (hasSelection || newAlbum)
        val choose: () -> Unit = {
            if (newAlbum && model.selection.isEmpty()) {
                model.showDialog(AlertDialog.Builder(context).setTitle(label)
                    .setMessage(R.string.albums_choose_photo).setPositiveButton(R.string.ok, null).create())
            } else model.chooseAction(action)
        }
        if (floating) BarText(label, palette, enabled = enabled, action = choose)
        else NativeButton(label, "edit", palette, enabled, action = choose)
    }
}
@Composable private fun NativeAskPanel(model: NativeViewsModel, palette: NativePalette) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NativeTextInput(stringResource(R.string.native_question), model.question, "string", palette, !model.busy) { model.question = it }
        NativeButton(stringResource(R.string.native_ask), "ai", palette, !model.busy && model.question.isNotBlank()) { model.ask(model.question) }
        model.answer?.let { response ->
            Label(response.word("answer").orEmpty(), palette.text)
            response.words("refs").forEach { uri -> NativeReference(model, uri, palette) }
        }
    }
}

internal fun supportsNativeForm(action: JsonObject): Boolean = (action["form"] as? JsonArray).orEmpty().all {
    it.jsonObject.word("type") in setOf("string", "int", "bool", "enum", "url", "secret", "date", "datetime", "item", "items", "lines", "file")
}

@Composable internal fun NativeValue(model: NativeViewsModel, field: JsonObject, value: JsonElement, palette: NativePalette) {
    val context = LocalContext.current; val resources = LocalResources.current
    if (value is JsonArray) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { value.filter { it != JsonNull }.forEach { NativeValue(model, field, it, palette) } }; return }
    val text = (value as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (field.word("key") == "skipped") { Label(Repeats.days(text).joinToString("\n") { Repeats.title(it) }, palette.text); return }
    when (field.word("type")) {
        "enum" -> Label(Repeats.word(resources, field.word("key"), text), palette.text)
        "file" -> (value as? JsonObject)?.let { file -> NativeButton(file.word("name").orEmpty(), "download", palette, !model.busy) { model.openFile(file) } }
        "image" -> NativePicture(model, text, false, detail = true)
        "ref" -> NativeReference(model, text, palette)
        "uri" -> if (text.startsWith("hm://")) NativeReference(model, text, palette) else NativeButton(text, "share", palette, !model.busy) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, text.toUri())) }
        }
        "video" -> NativeButton(stringResource(R.string.native_open_video), "play", palette, !model.busy) { model.openWeb() }
        "bool" -> Label(stringResource(if (text == "true") R.string.native_yes else R.string.native_no), palette.text)
        "geo" -> (value as? JsonObject)?.let { place ->
            Label("${place.word("lat")} · ${place.word("lon")}", palette.text)
            if (model.document.app == "hmcards") PlaceButton(place, palette)
        }
        else -> Label(nativePlain(value, field.word("type")), palette.text)
    }
}
@Composable private fun NativeReference(model: NativeViewsModel, uri: String, palette: NativePalette) {
    LaunchedEffect(model, uri, model.carriedGeneration) { model.nameReference(uri) }
    NativeButton(model.referenceTitle(uri), null, palette, !model.busy) { model.reference(uri) }
}
internal fun nativePlain(value: JsonElement, type: String?): String {
    val text = (value as? JsonPrimitive)?.contentOrNull.orEmpty()
    return runCatching { when (type) {
        "date" -> EuropeanFormats.dateValue(text)
        "datetime" -> EuropeanFormats.dateTimeValue(text)
        "number" -> java.text.NumberFormat.getNumberInstance(Locale.getDefault()).format(text.toDouble())
        else -> text
    } }.getOrDefault(text)
}
