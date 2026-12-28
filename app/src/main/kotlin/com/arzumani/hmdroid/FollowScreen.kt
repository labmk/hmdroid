package com.arzumani.hmdroid

import android.app.AlertDialog
import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arzumani.hmdroid.sdk.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal val CARD = RoundedCornerShape(12.dp)

@Composable internal fun Words(text: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 16.sp, bold: Boolean = false, lines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal), maxLines = lines, overflow = TextOverflow.Ellipsis)

/** A titled card of rows with hairlines between them. */
@Composable private fun Group(title: String?, palette: NativePalette, rows: List<@Composable () -> Unit>, note: String? = null) = Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
    if (title != null) Words(title, palette.muted, Modifier.padding(horizontal = 14.dp, vertical = 8.dp).semantics { heading() }, 14.sp, bold = true)
    Column(Modifier.fillMaxWidth().clip(CARD).background(palette.raised).border(1.dp, palette.border, CARD)) {
        rows.forEachIndexed { at, row -> if (at > 0) Box(Modifier.padding(start = 14.dp).fillMaxWidth().height(1.dp).background(palette.border)); row() }
    }
    if (note != null) Words(note, palette.muted, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), 13.sp)
}
@Composable internal fun Chevron(palette: NativePalette) = Words("›", palette.muted, Modifier.padding(start = 10.dp).clearAndSetSemantics {}, 20.sp)
@Composable private fun Line(title: String, detail: String?, palette: NativePalette, tag: String? = null, trailing: String? = null, open: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().then(if (tag == null) Modifier else Modifier.testTagId(tag)).then(if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open)).semantics(mergeDescendants = true) {}
        .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Words(title, palette.text); if (detail != null) Words(detail, palette.muted, size = 14.sp, lines = 3) }
        if (trailing != null) Words(trailing, palette.muted, Modifier.padding(start = 10.dp), 15.sp)
        if (open != null) Chevron(palette)
    }

// MARK: the list

internal fun followDays(resources: Resources, days: Int) = if (days == 1) resources.getString(R.string.follow_day) else resources.getQuantityString(R.plurals.follow_days, days, days)
/** What a thread or a rule is about, in one line. */
internal fun followLine(resources: Resources, entry: NewsEntry): String = buildList {
    fun without() { if (entry.none.isNotEmpty()) add(resources.getString(R.string.follow_without, NewsWords.join(entry.none))) }
    when (entry) {
        is NewsThread -> {
            if (entry.any.isNotEmpty()) add(NewsWords.join(entry.any)) else if (entry.feeds.isEmpty()) add(resources.getString(R.string.follow_everything))
            without(); if (entry.feeds.isNotEmpty()) add(entry.feeds)
            add(followDays(resources, entry.days))
        }
        is NewsRule -> {
            add(listOf(entry.alert to R.string.follow_alert, entry.mute to R.string.follow_mute, entry.feed to R.string.follow_feed).filter { it.first }.joinToString(", ") { resources.getString(it.second) })
            if (entry.about.isNotEmpty()) add(resources.getString(R.string.follow_about_line, entry.about))
            if (entry.any.isNotEmpty()) add(NewsWords.join(entry.any))
            if (entry.all.isNotEmpty()) add(resources.getString(R.string.follow_all_of, NewsWords.join(entry.all)))
            without(); if (entry.feeds.isNotEmpty()) add(entry.feeds)
            if (entry.heat > 0) add(resources.getString(R.string.follow_from_heat, NewsRule.number(entry.heat)))
            if (size == 1) add(resources.getString(R.string.follow_every_topic))
        }
    }
}.joinToString(" · ")

private fun askRemoval(model: NativeViewsModel, follow: FollowModel, entry: NewsEntry, context: Context, failed: (String) -> Unit) {
    val thread = entry is NewsThread
    model.showDialog(AlertDialog.Builder(context).setTitle(context.getString(R.string.follow_remove_question, entry.name))
        .setMessage(if (thread) R.string.follow_remove_thread_note else R.string.follow_remove_rule_note)
        .setPositiveButton(if (thread) R.string.follow_remove_thread else R.string.follow_remove_rule) { _, _ -> follow.remove(entry, failed) }
        .setNegativeButton(R.string.follow_keep, null).create())
}

/** Threads, rules and, for an administrator, the way to the feeds, under the app's own bars. */
@Composable internal fun FollowHome(model: NativeViewsModel, follow: FollowModel, palette: NativePalette, places: BarPlaces) {
    val resources = LocalResources.current; val state = places.state("hmnews:follow")
    LaunchedEffect(Unit) { follow.load() }
    LaunchedEffect(follow.supported) { if (follow.supported == false) model.openAppSection("follow") }
    val page = follow.page
    val feeds = page?.let { pluralStringResource(R.plurals.follow_feeds, it.feeds.size, it.feeds.size) }.orEmpty()
    val subtitle = when {
        !follow.loaded -> stringResource(R.string.section_follow)
        page == null -> stringResource(R.string.follow_offline)
        else -> listOfNotNull(pluralStringResource(R.plurals.follow_threads, follow.threads.size, follow.threads.size), pluralStringResource(R.plurals.follow_rules, follow.rules.size, follow.rules.size), feeds.takeIf { page.admin }).joinToString(", ")
    }
    FloatingBars(palette, state, model.appTitle, subtitle, sections = model.appSections, section = "follow", open = model::openAppSection, enabled = !model.busy,
        openSearch = { model.searchOnOpen = true; model.openAppSection("news") },
        corner = if (page == null) null else ({ FollowAdd(model, follow, page.admin, palette) }),
        notice = { if (follow.loading && !follow.loaded || follow.opening) ReadingLine() }
    ) { room ->
        val context = LocalContext.current
        Column(Modifier.fillMaxSize().nestedScroll(state).verticalScroll(rememberScrollState()).testTagId("follow-list")
            .padding(start = 16.dp, end = 16.dp, top = room.calculateTopPadding(), bottom = room.calculateBottomPadding() + 60.dp)) {
            follow.error?.let { Box(Modifier.padding(top = 18.dp)) { Label(it, palette.text) } }
            if (!follow.loaded) { if (follow.error != null) Box(Modifier.padding(top = 12.dp)) { NativeButton(stringResource(R.string.follow_again), null, palette) { follow.load() } }; return@Column }
            fun rows(entries: List<NewsEntry>, empty: Int): List<@Composable () -> Unit> =
                if (entries.isEmpty()) listOf({ Words(stringResource(empty), palette.muted, Modifier.padding(14.dp)) })
                else entries.map { e -> { key(e.kind, e.id) { EntryRow(e, followLine(resources, e), palette, { follow.open(e) }) { askRemoval(model, follow, e, context) { follow.error = it } } } } }
            Group(stringResource(R.string.follow_threads_title), palette, rows(follow.threads, R.string.follow_threads_empty))
            Group(stringResource(R.string.follow_rules_title), palette, rows(follow.rules, R.string.follow_rules_empty))
            if (page?.admin == true) {
                val quiet = page.feeds.count { it.trouble }
                Group(stringResource(R.string.follow_feeds_title), palette, listOf(
                    { Line(stringResource(R.string.follow_all_feeds), if (quiet == 0) feeds else feeds + ", " + pluralStringResource(R.plurals.follow_feeds_quiet, quiet, quiet), palette) { model.openPage("feeds") } },
                    { Line(stringResource(R.string.follow_routes), stringResource(R.string.follow_routes_note), palette) { model.openPage("rules/routes") } }))
            }
        }
    }
}

@Composable private fun FollowAdd(model: NativeViewsModel, follow: FollowModel, admin: Boolean, palette: NativePalette) {
    var shown by remember { mutableStateOf(false) }
    val items = listOf(BarItem(stringResource(R.string.news_new_thread)) { follow.open(NewsThread()) }, BarItem(stringResource(R.string.news_new_rule)) { follow.open(NewsRule(alert = true)) }) +
        if (!admin) emptyList() else listOf(BarItem(stringResource(R.string.follow_add_feed), divided = true) { model.openPage("feeds/new") }, BarItem(stringResource(R.string.follow_opml)) { model.openPage("feeds/opml") })
    Box {
        BarButton(stringResource(R.string.follow_add), palette, Modifier.testTagId("bar-create"), size = BAR_BOTTOM, enabled = !follow.opening, action = { shown = true }) { SharedIcon("add", it) }
        if (shown) BarMenu(items, palette, above = true) { shown = false }
    }
}

/** A row that a finger drags aside to find Remove; TalkBack has it as an action. What cannot be changed is only read. */
@Composable private fun EntryRow(entry: NewsEntry, line: String, palette: NativePalette, open: () -> Unit, remove: () -> Unit) {
    val word = stringResource(R.string.follow_remove); val household = stringResource(R.string.follow_household_chip)
    var shift by remember { mutableFloatStateOf(0f) }
    val room = with(androidx.compose.ui.platform.LocalDensity.current) { 110.dp.toPx() }
    Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        if (shift < 0) Box(Modifier.align(Alignment.CenterEnd).width(110.dp).fillMaxHeight().background(palette.accent).clickable(role = Role.Button) { shift = 0f; remove() }, contentAlignment = Alignment.Center) { Words(word, palette.background, bold = true) }
        Row(Modifier.fillMaxWidth().offset { IntOffset(shift.roundToInt(), 0) }.background(palette.raised).testTagId("follow-${entry.kind}-${entry.id}")
            .then(if (!entry.editable) Modifier.semantics(mergeDescendants = true) {} else Modifier
                .pointerInput(entry.id) { detectHorizontalDragGestures(onDragEnd = { shift = if (shift < -room / 2) -room else 0f }, onDragCancel = { shift = 0f }) { change, by -> change.consume(); shift = (shift + by).coerceIn(-room, 0f) } }
                .clickable(role = Role.Button) { if (shift < 0) shift = 0f else open() }
                .semantics(mergeDescendants = true) { customActions = listOf(CustomAccessibilityAction(word) { remove(); true }) })
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Words(entry.name, palette.text); Words(line, palette.muted, size = 14.sp, lines = 3) }
            if (entry.household) Words(household, palette.muted, Modifier.padding(start = 10.dp).border(1.dp, palette.border, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp), 12.sp, bold = true)
            if (entry.editable) Chevron(palette)
        }
    }
}

// MARK: the forms

@Composable internal fun FollowFormScreen(model: NativeViewsModel, follow: FollowModel, form: FollowForm, palette: NativePalette) {
    val context = LocalContext.current; val entry = form.whole; val rule = entry is NewsRule; val fresh = form.start.id.isEmpty()
    // A person who types is not asked for after every letter.
    LaunchedEffect(form, entry.look) { if (form.tried != null || form.trouble != null) delay(600); follow.attempt(form) }
    form.failed?.let { text ->
        LaunchedEffect(text) { form.failed = null; model.showDialog(AlertDialog.Builder(context).setTitle(R.string.follow_not_saved).setMessage(text).setPositiveButton(android.R.string.ok, null).create()) }
    }
    val title = when (form.pane) {
        "words" -> R.string.follow_words; "feeds" -> R.string.follow_feeds_title
        else -> if (rule) (if (!fresh) R.string.follow_edit_rule else if ((form.start as NewsRule).mute) R.string.follow_mute else R.string.news_new_rule) else if (fresh) R.string.news_new_thread else R.string.follow_edit_thread
    }
    Column(Modifier.fillMaxSize().background(palette.background).safeDrawingPadding().testTagId("follow-form")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val leave = stringResource(if (form.pane.isEmpty()) R.string.cancel else R.string.back)
            Box(Modifier.size(48.dp).clickable(role = Role.Button) { model.goBack() }.semantics { contentDescription = leave }, contentAlignment = Alignment.Center) { if (form.pane.isEmpty()) SharedIcon("close", palette.text) else BackGlyph(palette.text) }
            BasicText(stringResource(title), Modifier.weight(1f).semantics { heading() }, TextStyle(color = palette.text, fontSize = 17.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (form.pane.isEmpty()) {
                val ready = entry.valid && !form.saving
                Box(Modifier.testTagId("follow-save").clip(CircleShape).background(if (ready) palette.accent else palette.border).clickable(enabled = ready, role = Role.Button) { follow.save(form) }.heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Words(stringResource(R.string.follow_save), if (ready) palette.background else palette.muted, bold = true)
                }
            } else Spacer(Modifier.width(48.dp))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        key(form.pane) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
                when (form.pane) {
                    "words" -> { WordGroup(form, "any", palette); WordGroup(form, "all", palette); WordGroup(form, "none", palette) }
                    "feeds" -> FeedChoice(form, follow.page?.feeds.orEmpty(), palette)
                    else -> FormBody(model, follow, form, palette)
                }
            }
        }
        if (form.pane != "feeds") Tray(form, rule, palette)
    }
}

@Composable private fun FormBody(model: NativeViewsModel, follow: FollowModel, form: FollowForm, palette: NativePalette) {
    val context = LocalContext.current; val resources = LocalResources.current; val draft = form.draft; val admin = follow.page?.admin == true
    fun name(text: String) { form.draft = when (val d = form.draft) { is NewsThread -> d.copy(name = text.take(40)); is NewsRule -> d.copy(name = text.take(80)) } }
    val household: List<@Composable () -> Unit> = if (!admin) emptyList() else listOf({ Toggle(stringResource(R.string.follow_household), null, draft.household, palette) { on ->
        form.draft = when (val d = form.draft) { is NewsThread -> d.copy(household = on); is NewsRule -> d.copy(household = on) } } })
    val chosen: @Composable () -> Unit = { Line(stringResource(R.string.follow_feeds_title), null, palette, "follow-feeds", if (draft.feedIds.isEmpty()) stringResource(R.string.follow_every_feed) else pluralStringResource(R.plurals.follow_chosen, draft.feedIds.size, draft.feedIds.size)) { form.pane = "feeds" } }
    Group(null, palette, listOf({ Typed(draft.name, stringResource(R.string.follow_name), palette, "follow-name", change = ::name) }))
    if (draft is NewsThread) {
        WordGroup(form, "any", palette); WordGroup(form, "none", palette)
        Words(stringResource(R.string.follow_looks_back), palette.muted, Modifier.padding(start = 14.dp, top = 26.dp, bottom = 8.dp).semantics { heading() }, 14.sp, bold = true)
        FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            follow.page?.days.orEmpty().forEach { n ->
                val on = n == draft.days
                Box(Modifier.clip(CircleShape).background(if (on) palette.text else palette.raised).border(1.dp, if (on) palette.text else palette.border, CircleShape)
                    .clickable(role = Role.RadioButton) { (form.draft as? NewsThread)?.let { form.draft = it.copy(days = n) } }.semantics { selected = on }.heightIn(min = 48.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Words(followDays(resources, n), if (on) palette.background else palette.text, size = 15.sp, bold = on)
                }
            }
        }
        Group(null, palette, listOf(chosen) + household, if (admin) stringResource(R.string.follow_household_thread) else null)
    } else if (draft is NewsRule) {
        fun rule(change: NewsRule.() -> NewsRule) { (form.draft as? NewsRule)?.let { form.draft = it.change() } }
        Group(stringResource(R.string.follow_does), palette, listOf(
            { Toggle(stringResource(R.string.follow_alert), stringResource(R.string.follow_alert_note), draft.alert, palette) { on -> rule { copy(alert = on) } } },
            { Toggle(stringResource(R.string.follow_mute), stringResource(R.string.follow_mute_note), draft.mute, palette) { on -> rule { copy(mute = on) } } },
            { Toggle(stringResource(R.string.follow_feed), stringResource(R.string.follow_feed_note), draft.feed, palette) { on -> rule { copy(feed = on) } } }))
        val words = form.whole.let { it.any.size + it.none.size + (it as NewsRule).all.size }
        Group(stringResource(R.string.follow_matches), palette, listOf(
            { Column { Words(stringResource(R.string.follow_about), palette.text, Modifier.padding(start = 14.dp, top = 10.dp)); Typed(draft.about, stringResource(R.string.follow_about_hint), palette, "follow-about", single = false) { text -> rule { copy(about = text.take(300)) } } } },
            { Line(stringResource(R.string.follow_words), null, palette, "follow-words", if (words == 0) stringResource(R.string.follow_no_words) else words.toString()) { form.pane = "words" } },
            chosen,
            { Heat(draft.heat, palette) { rule { copy(heat = it) } } }), stringResource(R.string.follow_all_fit))
        if (admin) Group(null, palette, household, stringResource(R.string.follow_household_rule))
    }
    if (form.start.id.isNotEmpty()) Group(null, palette, listOf({
        Box(Modifier.fillMaxWidth().clickable(role = Role.Button) { askRemoval(model, follow, form.start, context) { form.failed = it } }.heightIn(min = 56.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
            Words(stringResource(if (draft is NewsThread) R.string.follow_remove_thread else R.string.follow_remove_rule), palette.accent)
        }
    }))
}

@Composable private fun Heat(heat: Double, palette: NativePalette, change: (Double) -> Unit) {
    val less = stringResource(R.string.follow_less); val more = stringResource(R.string.follow_more)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(stringResource(R.string.follow_heat), palette.text, Modifier.weight(1f))
        @Composable fun step(sign: String, name: String, to: Double) = Box(Modifier.size(48.dp).clickable(enabled = to in 0.0..100.0, role = Role.Button) { change(to) }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
            Words(sign, if (to in 0.0..100.0) palette.accent else palette.muted, Modifier.clearAndSetSemantics {}, 24.sp)
        }
        step("−", less, heat - .5); Words(NewsRule.number(heat), palette.text); step("+", more, heat + .5)
    }
}

@Composable private fun Toggle(title: String, note: String?, on: Boolean, palette: NativePalette, change: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { Words(title, palette.text); if (note != null) Words(note, palette.muted, size = 14.sp) }
        Box(Modifier.size(50.dp, 30.dp).background(if (on) palette.accent else palette.background, CircleShape).border(2.dp, if (on) palette.accent else palette.muted, CircleShape).padding(5.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(20.dp).background(if (on) palette.background else palette.muted, CircleShape))
        }
    }

@Composable private fun Typed(value: String, hint: String, palette: NativePalette, tag: String, single: Boolean = true, words: Boolean = false, left: () -> Unit = {}, done: (() -> Unit)? = null, change: (String) -> Unit) =
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) Words(hint, palette.muted, Modifier.clearAndSetSemantics {})
        BasicTextField(value, change, singleLine = single, textStyle = TextStyle(color = palette.text, fontSize = 16.sp), cursorBrush = SolidColor(palette.accent),
            keyboardOptions = KeyboardOptions(capitalization = if (words) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, autoCorrectEnabled = !words, imeAction = if (single) ImeAction.Done else ImeAction.Default),
            keyboardActions = if (done == null) KeyboardActions.Default else KeyboardActions(onDone = { done() }),
            modifier = Modifier.fillMaxWidth().testTagId(tag).onFocusChanged { if (!it.isFocused) left() }.semantics { contentDescription = hint })
    }

/** Words one by one: a tap takes one away; Done or a comma adds the one being typed. */
@Composable private fun WordGroup(form: FollowForm, which: String, palette: NativePalette) {
    val draft = form.draft
    val words = when (which) { "any" -> draft.any; "none" -> draft.none; else -> (draft as? NewsRule)?.all.orEmpty() }
    val title = when (which) { "any" -> R.string.follow_any; "none" -> R.string.follow_none; else -> R.string.follow_all }
    fun put(list: List<String>) { form.draft = when (val d = form.draft) {
        is NewsThread -> if (which == "any") d.copy(any = list) else d.copy(none = list)
        is NewsRule -> when (which) { "any" -> d.copy(any = list); "none" -> d.copy(none = list); else -> d.copy(all = list) } } }
    fun add() { val typed = form.typing.remove(which).orEmpty(); if (typed.isNotBlank()) put(NewsWords.adding(typed, words)) }
    Group(stringResource(title), palette, listOf({
        Column {
            if (words.isNotEmpty()) FlowRow(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                words.forEach { w ->
                    val remove = stringResource(R.string.follow_remove_word, w)
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).background(palette.background).border(1.dp, palette.border, RoundedCornerShape(8.dp)).clickable(role = Role.Button) { put(words - w) }.clearAndSetSemantics { contentDescription = remove; role = Role.Button; onClick { put(words - w); true } }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Words(w, palette.text, lines = 1, bold = true); Words("×", palette.muted, size = 18.sp) }
                }
            }
            Typed(form.typing[which].orEmpty(), stringResource(R.string.follow_add_word), palette, "follow-words-$which", words = true, left = ::add, done = ::add) { text -> form.typing[which] = text; if (',' in text) add() }
        }
    }))
}

@Composable private fun FeedChoice(form: FollowForm, feeds: List<NewsFeed>, palette: NativePalette) {
    val chosen = form.draft.feedIds
    // By number, as HMNews answers it: put back as it was is no change.
    fun put(ids: List<String>) { val sorted = ids.sortedBy { it.toLongOrNull() ?: 0 }; form.draft = when (val d = form.draft) { is NewsThread -> d.copy(feedIds = sorted); is NewsRule -> d.copy(feedIds = sorted) } }
    @Composable fun choice(title: String, on: Boolean, tap: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox, onClick = tap).semantics(mergeDescendants = true) { selected = on }.heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, palette.text, Modifier.weight(1f)); if (on) Words("✓", palette.accent, Modifier.clearAndSetSemantics {}, bold = true)
    }
    Group(null, palette, listOf({ choice(stringResource(R.string.follow_every_feed), chosen.isEmpty()) { put(emptyList()) } }))
    if (feeds.isNotEmpty()) Group(null, palette, feeds.map { f -> { choice(f.title, f.id in chosen) { put(if (f.id in chosen) chosen - f.id else chosen + f.id) } } })
}

/** What the form matches now, at the lower edge. Two lines whatever there is to say, so the form does not jump while a person types. */
@Composable private fun Tray(form: FollowForm, rule: Boolean, palette: NativePalette) = Column(Modifier.fillMaxWidth().background(palette.background)) {
    val tried = form.tried; val trouble = form.trouble
    val head = when {
        trouble != null -> stringResource(R.string.follow_no_matches)
        tried == null -> stringResource(R.string.follow_looking)
        tried.waiting -> stringResource(R.string.follow_waiting)
        rule -> pluralStringResource(R.plurals.follow_day_matches, tried.count, tried.count)
        else -> pluralStringResource(R.plurals.follow_now_matches, tried.count, tried.count)
    }
    val lines = when {
        trouble != null -> listOf(trouble); tried == null -> emptyList(); tried.waiting -> listOf(stringResource(R.string.follow_waiting_note))
        tried.titles.isEmpty() -> listOf(stringResource(R.string.follow_nothing)); else -> tried.titles.take(2)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
    Column(Modifier.fillMaxWidth().testTagId("follow-tray").padding(horizontal = 30.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row { Words(head, palette.text, Modifier.weight(1f), bold = true); if (trouble == null && tried != null && tried.left > 0) Words(pluralStringResource(R.plurals.follow_left_out, tried.left, tried.left), palette.muted, size = 15.sp) }
        repeat(2) { Words(lines.getOrElse(it) { " " }, palette.muted, size = 14.sp, lines = 1) }
    }
}
