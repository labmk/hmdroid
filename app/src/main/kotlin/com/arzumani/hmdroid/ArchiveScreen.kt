package com.arzumani.hmdroid

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import com.arzumani.hmdroid.sdk.*
import kotlinx.coroutines.delay

@Composable private fun documents(n: Int) = pluralStringResource(R.plurals.archive_documents, n, n)
private fun line(vararg parts: String) = parts.filter(String::isNotEmpty).joinToString(" · ")
private fun ArchiveDocument.line() = line(sender, if (date.isEmpty()) "" else EuropeanFormats.dateValue(date))

@Composable private fun FolderGlyph(color: Color) = Canvas(Modifier.size(24.dp)) {
    val w = size.width; val h = size.height
    drawPath(Path().apply { moveTo(w * .1f, h * .8f); lineTo(w * .1f, h * .22f); lineTo(w * .4f, h * .22f); lineTo(w * .5f, h * .34f); lineTo(w * .9f, h * .34f); lineTo(w * .9f, h * .8f); close() }, color, style = Stroke(1.8.dp.toPx()))
}
@Composable private fun DocumentGlyph(color: Color) = Canvas(Modifier.size(24.dp)) {
    val w = size.width; val h = size.height; val pen = 1.8.dp.toPx()
    drawRect(color, Offset(w * .2f, h * .1f), Size(w * .6f, h * .8f), style = Stroke(pen))
    listOf(.36f, .52f, .68f).forEach { y -> drawLine(color, Offset(w * .34f, h * y), Offset(w * .66f, h * y), pen) }
}

/** A row of a card: a folder, a document, or a place to move to. */
private class Entry(val key: String, val title: String, val line: String, val folder: Boolean, val picked: Boolean? = null, val leads: Boolean = true, val open: () -> Unit)

@Composable private fun EntryView(entry: Entry, palette: NativePalette) =
    Row(Modifier.fillMaxWidth().testTagId("archive-${entry.key}").clickable(role = if (entry.picked == null) Role.Button else Role.Checkbox, onClick = entry.open)
        .semantics(mergeDescendants = true) { if (entry.picked != null) selected = entry.picked }.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (entry.picked != null) Box(Modifier.size(24.dp).background(if (entry.picked) palette.accent else Color.Transparent, CircleShape).border(2.dp, if (entry.picked) palette.accent else palette.muted, CircleShape), contentAlignment = Alignment.Center) {
            if (entry.picked) Words("✓", palette.background, Modifier.clearAndSetSemantics {}, 14.sp, bold = true)
        }
        Box(Modifier.clearAndSetSemantics {}) { if (entry.folder) FolderGlyph(palette.accent) else DocumentGlyph(palette.muted) }
        Column(Modifier.weight(1f)) { Words(entry.title, palette.text, lines = 2); if (entry.line.isNotEmpty()) Words(entry.line, palette.muted, size = 14.sp, lines = 2) }
        if (entry.picked == null && entry.leads) Chevron(palette)
    }

/** Rows on one card, drawn one by one: a folder may hold hundreds. */
private fun LazyListScope.card(group: String, title: Int?, entries: List<Entry>, palette: NativePalette) {
    if (title != null) item(key = "$group:title") { Words(stringResource(title), palette.muted, Modifier.padding(start = 14.dp, top = 18.dp, bottom = 8.dp).semantics { heading() }, 14.sp, bold = true) }
    else item(key = "$group:gap") { Spacer(Modifier.height(14.dp)) }
    itemsIndexed(entries, key = { _, e -> "$group:${e.key}" }) { at, entry ->
        val top = if (at == 0) 12.dp else 0.dp; val bottom = if (at == entries.lastIndex) 12.dp else 0.dp
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(palette.raised)) {
            if (at > 0) Box(Modifier.padding(start = 50.dp).fillMaxWidth().height(1.dp).background(palette.border))
            EntryView(entry, palette)
        }
    }
}
private fun LazyListScope.said(key: String, text: String, palette: NativePalette, tag: String = "archive-said") = item(key = key) { Words(text, palette.muted, Modifier.padding(horizontal = 14.dp, vertical = 18.dp).testTagId(tag)) }

/** The name of a new folder, asked where it will stand. */
private fun askName(model: NativeViewsModel, archive: ArchiveModel, context: Context, path: String, made: (ArchiveShelf) -> Unit) {
    val field = EditText(context).apply { hint = context.getString(R.string.archive_name); contentDescription = hint; isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
    val side = (20 * context.resources.displayMetrics.density).toInt()
    val room = android.widget.FrameLayout(context).apply { setPadding(side, side / 2, side, 0); addView(field) }
    val dialog = AlertDialog.Builder(context).setTitle(if (path.isEmpty()) context.getString(R.string.archive_new_folder) else context.getString(R.string.archive_new_folder_in, ArchivePath.words(path))).setView(room)
        .setPositiveButton(R.string.archive_make) { _, _ -> field.text.toString().trim().takeIf(String::isNotEmpty)?.let { name ->
            archive.newFolder(path, name, { why -> model.showDialog(AlertDialog.Builder(context).setTitle(R.string.archive_not_made).setMessage(why).setPositiveButton(android.R.string.ok, null).create()) }, made)
        } }.setNegativeButton(R.string.cancel, null).create()
    // Ready to type, and nothing to make without a name.
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    model.showDialog(dialog); field.requestFocus()
    val make = dialog.getButton(AlertDialog.BUTTON_POSITIVE); make.isEnabled = false
    field.doAfterTextChanged { make.isEnabled = !it.isNullOrBlank() }
}

// MARK: Folders

/** The Folders section, and one folder of it (hmkit design/maui.md; mock-up "HMArchive Folders and Review, native"). */
@Composable internal fun ArchiveFolders(model: NativeViewsModel, archive: ArchiveModel, palette: NativePalette, places: BarPlaces) {
    val context = LocalContext.current; val resources = LocalResources.current; val page = archive.page; val folder = page.folder; val top = page.path.isEmpty()
    val place = "hmarchivist:folder:" + page.path; val state = places.state(place)
    val prefs = remember(context) { context.getSharedPreferences("archive", Context.MODE_PRIVATE) }
    LaunchedEffect(page) { archive.look.copy(byDate = prefs.getBoolean("byDate", false)).let { archive.look(it) } }
    LaunchedEffect(archive.supported) { if (archive.supported == false) model.openAppSection("folders") }
    val query = page.query
    LaunchedEffect(page, query) { if (!query.isNullOrBlank()) delay(300); archive.find(page, query.orEmpty()) }
    LaunchedEffect(Unit) { if (model.searchOnOpen) { model.searchOnOpen = false; page.query = "" } }
    val above = ArchivePath.words(ArchivePath.parent(page.path))
    val subtitle = when {
        page.old -> stringResource(R.string.follow_offline)
        top -> stringResource(R.string.archive_all)
        // The number first: beside Select there is not always room for both.
        else -> line(folder?.let { documents(it.total) }.orEmpty(), above)
    }
    val unsorted = stringResource(R.string.archive_unsorted)
    fun open(path: String, name: String) = archive.enter(path, name)
    val options = if (folder == null || page.old) emptyList() else buildList {
        fun order(byDate: Boolean) { prefs.edit { putBoolean("byDate", byDate) }; archive.look(archive.look.copy(byDate = byDate)) }
        add(BarItem(stringResource(R.string.archive_by_name), !archive.look.byDate) { order(false) })
        add(BarItem(stringResource(R.string.archive_by_date), archive.look.byDate) { order(true) })
        @Composable fun narrow(all: Int, choices: List<String>, chosen: String, put: (String) -> Unit) {
            if (choices.isEmpty()) return
            add(BarItem(stringResource(all), chosen.isEmpty(), divided = true) { put("") })
            choices.forEach { c -> add(BarItem(c.replaceFirstChar(Char::uppercase), chosen == c) { put(c) }) }
        }
        narrow(R.string.archive_any_person, folder.persons, archive.look.person) { archive.look(archive.look.copy(person = it)) }
        narrow(R.string.archive_any_kind, folder.kinds, archive.look.kind) { archive.look(archive.look.copy(kind = it)) }
    }
    val all = folder != null && folder.documents.isNotEmpty() && page.picked.size == folder.documents.size
    val selection = if (top || page.old || folder == null || folder.documents.isEmpty() || query != null) null else BarSelection(page.selecting, page.picked.size, all,
        { if (page.selecting) page.leaveSelect() else page.selecting = true }, { page.picked = if (all) emptySet() else folder.documents.map { it.id }.toSet(); page.note = null }) { PickedActions(model, archive, page, palette, context) }
    val newFolder = BarItem(stringResource(R.string.archive_new_folder)) { askName(model, archive, context, page.path) { open(it.path, it.name) } }
    FloatingBars(palette, state, if (top) model.appTitle else page.name, subtitle, sections = if (top) model.appSections else emptyList(), section = "folders", open = model::openAppSection,
        options = options, filtered = archive.look.narrowed, selection = selection, enabled = !model.busy, back = if (top) null else ({ archive.leave() }),
        search = if (query == null) null else BarSearch(query, stringResource(R.string.archive_search), { page.query = it }) { page.query = null },
        openSearch = if (page.old || folder == null) null else ({ page.query = "" }),
        corner = if (page.old || folder == null) null else ({ ToolsButton(appTools(model, sectionTools(model, newFolder)), palette, !model.busy) }),
        notice = { if (page.reading && folder == null) ReadingLine() else FloatingNotices(model, palette) }
    ) { room ->
        places.holder.SaveableStateProvider(place) {
            LazyColumn(Modifier.fillMaxSize().nestedScroll(state).testTagId("archive-list"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding(), bottom = room.calculateBottomPadding() + 60.dp)) {
                fun shelf(f: ArchiveShelf, where: Boolean = false) = Entry("folder-" + f.path, f.name, line(if (where) ArchivePath.words(ArchivePath.parent(f.path)) else "", resources.getQuantityString(R.plurals.archive_documents, f.total, f.total)), true) { open(f.path, f.name) }
                fun document(d: ArchiveDocument, about: String = d.line()) = Entry("document-" + d.id, d.title, about, false, if (page.selecting) d.id in page.picked else null) {
                    if (page.selecting) { page.picked = if (d.id in page.picked) page.picked - d.id else page.picked + d.id; page.note = null } else model.openDocument(d.id, page.old)
                }
                if (!query.isNullOrBlank()) {
                    val found = page.found; val trouble = page.findError
                    if (trouble != null) said("trouble", trouble, palette)
                    else if (found != null) {
                        if (found.empty) said("none", resources.getString(R.string.archive_no_match, query.trim()), palette)
                        if (found.folders.isNotEmpty()) card("folders", R.string.section_folders, found.folders.map { shelf(it, true) }, palette)
                        if (found.names.isNotEmpty()) card("names", R.string.archive_names, found.names.map { document(it, line(it.sender, if (archive.unsorted(it.folder)) unsorted else ArchivePath.words(it.folder))) }, palette)
                        if (found.texts.isNotEmpty()) card("texts", R.string.archive_texts, found.texts.map { document(it, it.snippet) }, palette)
                    }
                    return@LazyColumn
                }
                if (folder == null) {
                    page.error?.let { why -> said("error", why, palette, "archive-error"); item(key = "again") { NativeButton(stringResource(R.string.follow_again), null, palette) { archive.load(page) } } }
                    return@LazyColumn
                }
                if (folder.about.isNotEmpty()) item(key = "about") { Words(folder.about, palette.muted, Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp).testTagId("archive-about"), 14.sp) }
                if (folder.folders.isNotEmpty() && !page.selecting) card("folders", null, folder.folders.map { shelf(it) }, palette)
                if (folder.documents.isNotEmpty()) {
                    card("documents", if (folder.folders.isEmpty() || page.selecting) null else R.string.archive_here, folder.documents.map { document(it) }, palette)
                    if (folder.next != null) item(key = "more") { LaunchedEffect(folder) { archive.more(page) }; Box(Modifier.padding(vertical = 20.dp)) { ReadingLine() } }
                } else if (!top) said("empty", resources.getString(if (archive.look.narrowed) R.string.archive_none_fits else R.string.archive_empty), palette)
                val lost = folder.lost
                if (top && lost != null) {
                    val count = resources.getQuantityString(R.plurals.archive_documents, lost.total, lost.total)
                    card("lost", R.string.archive_not_in_folder, listOf(Entry("lost", unsorted, if (lost.asks > 0) count + ", " + resources.getString(R.string.archive_answer_in_review) else count, true) { if (lost.asks > 0) model.openAppSection("review") else open(lost.path, unsorted) }), palette)
                }
                if (top && folder.folders.isEmpty() && lost == null && folder.documents.isEmpty()) said("first", resources.getString(R.string.archive_no_folders), palette)
            }
        }
    }
}

@Composable private fun PickedActions(model: NativeViewsModel, archive: ArchiveModel, page: ArchivePage, palette: NativePalette, context: Context) {
    val some = page.picked.size; val ready = some > 0 && !page.working; val folder = page.folder ?: return; val dim = Modifier.alpha(if (ready) 1f else .5f)
    page.note?.let { Words(it, palette.accent, Modifier.fillMaxWidth().background(palette.raised, RoundedCornerShape(14.dp)).border(1.dp, palette.border, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 8.dp).testTagId("archive-note"), 14.sp) }
    val name = folder.documents.singleOrNull { it.id in page.picked }?.title ?: documents(some)
    BarText(stringResource(R.string.archive_move), palette, dim.testTagId("archive-move"), ready) { archive.moveSome(page, name) }
    if (folder.send && some == 1) BarText(stringResource(R.string.archive_send), palette, dim.testTagId("archive-send"), ready) { model.openPage("/_hmc/send/new?uri=" + Uri.encode("hm://hmarchivist/item/" + page.picked.first())) }
    val question = if (some == 1) stringResource(R.string.archive_delete_one) else pluralStringResource(R.plurals.archive_delete_some, some, some)
    BarButton(stringResource(R.string.archive_delete), palette, dim.testTagId("archive-delete"), BAR_BOTTOM, ready, action = {
        model.showDialog(AlertDialog.Builder(context).setTitle(question).setMessage(R.string.archive_delete_note).setPositiveButton(R.string.archive_delete) { _, _ -> archive.trash(page) }.setNegativeButton(R.string.cancel, null).create())
    }) { SharedIcon("del", it) }
}

// MARK: Review

/** One card for each document without a folder, and for the text of each new folder. */
@Composable internal fun ArchiveReviewHome(model: NativeViewsModel, archive: ArchiveModel, palette: NativePalette, places: BarPlaces) {
    val state = places.state("hmarchivist:review"); val offline = archive.reviewOffline
    LaunchedEffect(Unit) { archive.review() }
    LaunchedEffect(archive.supported) { if (archive.supported == false) model.openAppSection("review") }
    val subtitle = when { offline -> stringResource(R.string.archive_offline_word); archive.asks > 0 -> pluralStringResource(R.plurals.archive_to_answer, archive.asks, archive.asks)
        archive.reviewed -> stringResource(R.string.archive_nothing); else -> stringResource(R.string.calendar_review) }
    FloatingBars(palette, state, model.appTitle, subtitle, sections = model.appSections, section = "review", open = model::openAppSection, enabled = !model.busy,
        openSearch = { archive.top(); model.searchOnOpen = true; model.openAppSection("folders") },
        corner = if (offline) null else ({ ToolsButton(appTools(model, sectionTools(model)), palette, !model.busy) }),
        notice = { if (!archive.reviewed && !offline && archive.reviewError == null) ReadingLine() else FloatingNotices(model, palette) }
    ) { room ->
        LazyColumn(Modifier.fillMaxSize().nestedScroll(state).testTagId("archive-review"), rememberLazyListState(), verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = room.calculateTopPadding() + 14.dp, bottom = room.calculateBottomPadding() + 60.dp)) {
            fun note(key: String, title: Int, text: String, again: Boolean) = item(key = key) {
                Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    Words(stringResource(title), palette.text, size = 18.sp, bold = true); Words(text, palette.muted)
                    if (again) NativeButton(stringResource(R.string.follow_again), null, palette) { archive.review() }
                }
            }
            val error = archive.reviewError
            when {
                offline -> item(key = "offline") { Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    Words(stringResource(R.string.archive_waits), palette.text, size = 18.sp, bold = true); Words(stringResource(R.string.archive_waits_note), palette.muted)
                    NativeButton(stringResource(R.string.follow_again), null, palette) { archive.review() } } }
                error != null && archive.cards.isEmpty() -> note("error", R.string.archive_unavailable, error, true)
                archive.reviewed && archive.cards.isEmpty() -> item(key = "nothing") { Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    Words(stringResource(R.string.archive_nothing), palette.text, size = 18.sp, bold = true); Words(stringResource(R.string.archive_nothing_note), palette.muted) } }
                else -> items(archive.cards, key = { it.id }) { card -> Box(Modifier.animateItem()) { if (card.answer != null) Answered(archive, card, palette) else Question(model, archive, card, palette) } }
            }
        }
    }
}

@Composable private fun Pill(text: String, palette: NativePalette, main: Boolean, tag: String, enabled: Boolean = true, act: () -> Unit) =
    Box(Modifier.testTagId(tag).clip(CircleShape).background(if (!main) palette.background else if (enabled) palette.accent else palette.border).then(if (main) Modifier else Modifier.border(1.dp, palette.border, CircleShape))
        .clickable(enabled = enabled, role = Role.Button, onClick = act).heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Words(text, if (!main) palette.text else if (enabled) palette.background else palette.muted, lines = 2, bold = true)
    }

@Composable private fun Question(model: NativeViewsModel, archive: ArchiveModel, card: ArchiveCard, palette: NativePalette) {
    val free = archive.busy == null; val d = card.document; val f = card.folder
    Column(Modifier.fillMaxWidth().alpha(if (archive.busy == card.id) .5f else 1f).clip(CARD).background(palette.raised).border(1.dp, palette.border, CARD).padding(14.dp), Arrangement.spacedBy(12.dp)) {
        if (d != null) {
            Row(Modifier.fillMaxWidth().testTagId("archive-ask-" + d.id).clickable(role = Role.Button) { model.openDocument(d.id, false) }.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Thumb(model, d, palette)
                Column(Modifier.weight(1f)) {
                    Words(d.title, palette.text, lines = 3, bold = true)
                    Words(if (d.unread) d.problem.ifEmpty { stringResource(R.string.archive_not_read) } else d.sender.ifEmpty { stringResource(R.string.archive_no_sender) }, palette.muted, size = 14.sp, lines = 3)
                    if (d.date.isNotEmpty()) Words(EuropeanFormats.dateValue(d.date), palette.muted, size = 14.sp)
                }
                Chevron(palette)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (d.unread) {
                    Pill(stringResource(R.string.archive_read_again), palette, true, "archive-again-" + d.id, free) { archive.again(card) }
                    Pill(stringResource(R.string.archive_open), palette, false, "archive-open-" + d.id) { model.openDocument(d.id, false) }
                } else if (d.likely.isNotEmpty()) {
                    Pill(stringResource(R.string.archive_into, ArchivePath.words(d.likely)), palette, true, "archive-into-" + d.id, free) { archive.into(card, d.likely) }
                    Pill(stringResource(R.string.archive_other), palette, false, "archive-other-" + d.id, free) { archive.choose(card) }
                } else Pill(stringResource(R.string.archive_choose), palette, true, "archive-other-" + d.id, free) { archive.choose(card) }
            }
        } else if (f != null) {
            val which = stringResource(R.string.archive_which)
            Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Box(Modifier.clearAndSetSemantics {}) { FolderGlyph(palette.accent) }
                Column { Words(stringResource(R.string.archive_new_named, ArchivePath.words(f.path)), palette.text, bold = true); Words(which, palette.muted, size = 14.sp) }
            }
            Box(Modifier.fillMaxWidth().background(palette.background, RoundedCornerShape(10.dp)).border(1.dp, palette.border, RoundedCornerShape(10.dp)).padding(12.dp)) {
                if (card.text.isEmpty()) Words(stringResource(R.string.archive_example), palette.muted, Modifier.clearAndSetSemantics {})
                BasicTextField(card.text, { card.text = it }, Modifier.fillMaxWidth().testTagId("archive-text").semantics { contentDescription = which }, textStyle = TextStyle(color = palette.text, fontSize = 16.sp), cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), minLines = 2, maxLines = 6)
            }
            Row { Pill(stringResource(R.string.archive_use), palette, true, "archive-use", free && card.text.isNotBlank()) { archive.use(card) } }
        }
        card.note?.let { Words(it, palette.accent, Modifier.testTagId("archive-note"), 14.sp) }
    }
}

/** The first page, small; a drawn sheet for a file that has none. */
@Composable private fun Thumb(model: NativeViewsModel, d: ArchiveDocument, palette: NativePalette) {
    val key = PictureLoader.Key(model.carriedGeneration, d.picture + "?size=200", 200)
    var bitmap by remember(key) { mutableStateOf(if (d.picture.isEmpty()) null else model.pictures.held(key)) }
    LaunchedEffect(key) { if (bitmap == null && d.picture.isNotEmpty()) bitmap = try { model.pictures.get(key) } catch (stopped: kotlinx.coroutines.CancellationException) { throw stopped } catch (_: Exception) { null } }
    val shape = RoundedCornerShape(6.dp)
    Box(Modifier.size(52.dp, 68.dp).clip(shape).background(palette.background).border(1.dp, palette.border, shape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) } ?: DocumentGlyph(palette.muted)
    }
}

/** An answered card keeps one line, and a way back. */
@Composable private fun Answered(archive: ArchiveModel, card: ArchiveCard, palette: NativePalette) = Row(Modifier.fillMaxWidth().border(1.dp, palette.border, CARD).padding(14.dp), Arrangement.spacedBy(12.dp)) {
    val answer = card.answer; val moved = answer as? ArchiveCard.Answer.Moved
    Words("✓", palette.muted, Modifier.clearAndSetSemantics {}, bold = true)
    Column(Modifier.weight(1f).testTagId("archive-done").semantics(mergeDescendants = true) {}) {
        Words(card.document?.title ?: ArchivePath.words(card.folder!!.path), palette.text, lines = 2, bold = true)
        Words(when {
            moved == null -> stringResource(if (answer == ArchiveCard.Answer.Again) R.string.archive_reading else R.string.archive_text_used)
            moved.rule -> stringResource(R.string.archive_now_in, ArchivePath.words(moved.folder)) + " " + stringResource(R.string.archive_next_one, card.document!!.sender)
            else -> stringResource(R.string.archive_now_in, ArchivePath.words(moved.folder))
        }, palette.muted, size = 14.sp)
    }
    if (moved != null) Box(Modifier.testTagId("archive-change").clickable(role = Role.Button) { archive.choose(card) }.heightIn(min = 48.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) { Words(stringResource(R.string.archive_change), palette.accent, bold = true) }
}

// MARK: choosing a folder

/** Every folder to tap through, instead of a path to type: the likely one and those used last stand first. */
@Composable internal fun ArchiveMoveScreen(model: NativeViewsModel, archive: ArchiveModel, move: ArchiveMove, palette: NativePalette) {
    val context = LocalContext.current; val resources = LocalResources.current; val close = stringResource(R.string.cancel); val hint = stringResource(R.string.archive_find)
    val target = move.target; val choices = move.choices
    Column(Modifier.fillMaxSize().background(palette.background).safeDrawingPadding().testTagId("archive-move-page")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clickable(role = Role.Button) { archive.closeMove() }.semantics { contentDescription = close }, contentAlignment = Alignment.Center) { SharedIcon("close", palette.text) }
            Column(Modifier.weight(1f).padding(start = 6.dp)) { Words(stringResource(R.string.archive_move_to), palette.text, Modifier.semantics { heading() }, 20.sp, bold = true); Words(move.name, palette.muted, size = 14.sp, lines = 1) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).background(palette.raised, CircleShape).border(1.dp, palette.border, CircleShape).padding(start = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp).clearAndSetSemantics {}) { SharedIcon("search", palette.muted) }
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (move.query.isEmpty()) Words(hint, palette.muted, Modifier.clearAndSetSemantics {}, lines = 1)
                BasicTextField(move.query, { move.query = it }, Modifier.fillMaxWidth().testTagId("archive-find").semantics { contentDescription = hint }, singleLine = true, textStyle = TextStyle(color = palette.text, fontSize = 16.sp), cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search))
            }
            if (move.query.isNotEmpty()) { val clear = stringResource(R.string.native_clear_search); Box(Modifier.size(48.dp).clickable(role = Role.Button) { move.query = "" }.semantics { contentDescription = clear }, contentAlignment = Alignment.Center) { SharedIcon("close", palette.muted) } }
        }
        key(move.path, move.query.isBlank()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
                if (choices == null) {
                    val why = move.error
                    if (why == null) item(key = "reading") { ReadingLine() }
                    else { said("error", why, palette, "archive-error"); item(key = "again") { NativeButton(stringResource(R.string.follow_again), null, palette) { archive.readChoices(move) } } }
                    return@LazyColumn
                }
                fun shelf(f: ArchiveShelf) = Entry("to-" + f.path, f.name, resources.getQuantityString(R.plurals.archive_documents, f.total, f.total), true) { move.pick(f.path) }
                fun place(path: String, about: String = ArchivePath.words(ArchivePath.parent(path)).ifEmpty { resources.getString(R.string.archive_top_folder) }) = Entry("to-$path", ArchivePath.name(path), about, true, leads = false) { move.pick(path) }
                fun tapped(key: String, sign: String, text: String, tag: String, act: () -> Unit) = item(key = key) { Row(Modifier.padding(top = 6.dp).testTagId(tag).clickable(role = Role.Button, onClick = act).heightIn(min = 48.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Words(sign, palette.accent, Modifier.clearAndSetSemantics {}, 20.sp); Words(text, palette.accent, bold = true) } }
                fun create(text: Int) = tapped("create", "+", resources.getString(text), "archive-new-here") { askName(model, archive, context, move.path) { shelf -> move.choices = move.choices?.let { it.copy(folders = it.folders + shelf) }; move.pick(shelf.path) } }
                if (move.query.isNotBlank()) {
                    val hits = choices.named(move.query)
                    if (hits.isEmpty()) said("none", resources.getString(R.string.archive_no_name), palette) else card("hits", null, hits.take(60).map { place(it.path) }, palette)
                } else if (move.path.isEmpty()) {
                    val near = choices.likely?.takeIf { it != move.from }
                    if (near != null) card("likely", R.string.archive_likely, listOf(place(near, line(ArchivePath.words(ArchivePath.parent(near)), if (move.sender.isEmpty()) "" else resources.getString(R.string.archive_like_others, move.sender)))), palette)
                    val recent = choices.recent.filter { it != near && it != move.from }.distinct()
                    if (recent.isNotEmpty()) card("recent", R.string.archive_used_last, recent.map { place(it) }, palette)
                    card("all", R.string.archive_all, choices.inside("").map(::shelf), palette); create(R.string.archive_new_folder)
                } else {
                    tapped("up", "‹", ArchivePath.words(ArchivePath.parent(move.path)).ifEmpty { resources.getString(R.string.archive_all) }, "archive-up") { move.pick(ArchivePath.parent(move.path)) }
                    val inside = choices.inside(move.path)
                    if (inside.isEmpty()) said("bare", resources.getString(R.string.archive_none_inside), palette) else card("inside", null, inside.map(::shelf), palette)
                    create(R.string.archive_new_here)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
            move.note?.let { Words(it, palette.accent, Modifier.testTagId("archive-move-note"), 14.sp) }
            val ready = target != null && !move.working
            Box(Modifier.fillMaxWidth().testTagId("archive-go").clip(CircleShape).background(if (ready) palette.accent else palette.border).clickable(enabled = ready, role = Role.Button) { archive.go(move) }.heightIn(min = 50.dp).padding(horizontal = 18.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Words(if (target != null) stringResource(R.string.archive_move_into, ArchivePath.words(target)) else stringResource(if (move.path.isEmpty()) R.string.archive_choose else R.string.archive_is_here), if (ready) palette.background else palette.muted, lines = 2, bold = true)
            }
        }
    }
}
