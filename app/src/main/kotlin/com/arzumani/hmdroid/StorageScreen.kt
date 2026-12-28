package com.arzumani.hmdroid

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class StorageReading(val apps: List<StoredApp>, val web: Long, val other: Long) {
    val copies get() = apps.sumOf { it.bytes }
    val cached get() = web + other
    val waiting get() = apps.sumOf { it.waiting }
}
internal class StorageColors(val ink: Color, val muted: Color, val accent: Color, val danger: Color, val surface: Color, val outline: Color)
private enum class StorageAsk { CLEAR, REMOVE_ALL, AGAIN, REMOVE }

/** What the apps keep on this phone, and dropping it for all at once or, one page down, for one app. */
@Composable internal fun StorageScreen(model: SessionModel, colors: StorageColors) {
    var reading by remember { mutableStateOf<StorageReading?>(null) }
    var ask by remember { mutableStateOf<StorageAsk?>(null) }
    // Read again when something here or a sync changed the files; the browser deletes its own a moment later.
    LaunchedEffect(model.busy, model.carriedStatus) {
        repeat(2) { turn ->
            if (turn > 0) delay(1_500)
            withContext(Dispatchers.IO) { runCatching(model::readStorage).getOrNull() }?.let { reading = it }
        }
    }
    val app = model.storageApp
    BackHandler { if (app != null) model.storageApp = null else model.home() }
    val shown = reading
    Column(Modifier.fillMaxSize().verticalScroll(key(app) { rememberScrollState() })) {
        Action(stringResource(R.string.back), colors.accent) { if (app != null) model.storageApp = null else model.home() }
        if (shown == null) Label(stringResource(R.string.working), colors.muted)
        else if (app == null) Overview(model, shown, colors) { ask = it }
        // Clearing everything can leave an app without a row; its page still says so.
        else AppStorage(model, shown.apps.firstOrNull { it.id == app } ?: StoredApp(app, model.apps.firstOrNull { it.id == app }?.name ?: app, 0, 0, false, null), colors) { ask = it }
    }
    val chosen = ask
    if (chosen != null && shown != null) Confirm(model, chosen, shown, shown.apps.firstOrNull { it.id == app }, colors, { ask = it })
}

@Composable private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable private fun Overview(model: SessionModel, shown: StorageReading, colors: StorageColors, ask: (StorageAsk) -> Unit) {
    Heading(stringResource(R.string.storage_title), colors)
    Line(stringResource(R.string.storage_total), size(shown.copies + shown.cached), colors)
    Caption(stringResource(R.string.storage_apps), colors)
    shown.apps.forEach { app ->
        val note = listOfNotNull(if (app.removed) stringResource(R.string.storage_online_only) else null,
            if (app.waiting > 0) pluralStringResource(R.plurals.storage_waiting, app.waiting, app.waiting) else null).joinToString(", ")
        Line(app.name, size(app.bytes), colors, note = note, enabled = !model.busy) { model.storageApp = app.id }
    }
    if (shown.other > 0) Line(stringResource(R.string.storage_other), size(shown.other), colors)
    Line(stringResource(R.string.storage_web), size(shown.web), colors)
    Caption(stringResource(R.string.storage_all), colors)
    Line(stringResource(R.string.storage_clear), size(shown.cached), colors, ink = colors.accent, enabled = !model.busy && shown.cached > 0) { ask(StorageAsk.CLEAR) }
    Line(stringResource(R.string.storage_remove_all), size(shown.copies), colors, ink = colors.danger, enabled = !model.busy && shown.copies > 0) { ask(StorageAsk.REMOVE_ALL) }
}

@Composable private fun AppStorage(model: SessionModel, app: StoredApp, colors: StorageColors, ask: (StorageAsk) -> Unit) {
    Heading(stringResource(R.string.storage_app_title, app.name), colors)
    // An app HMC no longer names has nothing to sync with.
    val known = model.apps.any { it.id == app.id }
    if (app.removed) Line(stringResource(R.string.storage_copy), stringResource(R.string.storage_off), colors)
    else {
        app.completed?.let { Line(stringResource(R.string.storage_synced), EuropeanFormats.completionTime(it), colors) }
        Line(stringResource(R.string.storage_copy), size(app.bytes), colors, note = model.carriedStatus[app.id].orEmpty().takeIf { app.completed == null }.orEmpty())
    }
    Line(stringResource(R.string.storage_changes), if (app.waiting == 0) stringResource(R.string.storage_none) else app.waiting.toString(), colors)
    if (app.removed) Line(stringResource(R.string.storage_keep), "", colors, ink = colors.accent, enabled = !model.busy) { model.keepCopy(app.id) }
    else {
        if (known) {
            Line(stringResource(R.string.carried_sync), "", colors, ink = colors.accent, enabled = !model.busy && model.connectionOk) { model.syncApp(app.id) }
            Line(stringResource(R.string.storage_again), "", colors, ink = colors.accent, enabled = !model.busy && model.connectionOk && app.bytes > 0) { ask(StorageAsk.AGAIN) }
        }
        Line(stringResource(R.string.storage_remove), "", colors, ink = colors.danger, enabled = !model.busy && app.bytes > 0) { ask(StorageAsk.REMOVE) }
    }
}

@Composable private fun Confirm(model: SessionModel, ask: StorageAsk, shown: StorageReading, app: StoredApp?, colors: StorageColors, next: (StorageAsk?) -> Unit) {
    if (app == null && ask in setOf(StorageAsk.AGAIN, StorageAsk.REMOVE)) return
    val apps = app?.let(::listOf) ?: shown.apps
    val waiting = if (ask == StorageAsk.CLEAR) 0 else apps.sumOf { it.waiting }
    val title: String; val text: String; val confirm: String
    when (ask) {
        StorageAsk.CLEAR -> { title = stringResource(R.string.storage_clear_question); text = stringResource(R.string.storage_clear_text, size(shown.cached)); confirm = stringResource(R.string.storage_clear) }
        StorageAsk.REMOVE_ALL -> { title = stringResource(R.string.storage_remove_all_question); text = stringResource(R.string.storage_remove_all_text, size(shown.copies)); confirm = stringResource(R.string.storage_remove_all) }
        StorageAsk.AGAIN -> { title = stringResource(R.string.storage_again_question); text = stringResource(R.string.storage_again_text, size(app!!.bytes)); confirm = stringResource(R.string.storage_again_confirm) }
        StorageAsk.REMOVE -> { title = stringResource(R.string.storage_remove_question); text = stringResource(R.string.storage_remove_text, size(app!!.bytes), app.name); confirm = stringResource(R.string.storage_remove) }
    }
    Dialog(onDismissRequest = { next(null) }) {
        val shape = RoundedCornerShape(12.dp)
        Column(Modifier.background(colors.surface, shape).border(1.dp, colors.outline, shape).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading(title, colors)
            Box(Modifier.padding(horizontal = 8.dp)) { Label(text, colors.ink) }
            if (waiting > 0) Box(Modifier.padding(horizontal = 8.dp)) { Label(pluralStringResource(R.plurals.storage_waiting_stay, waiting, waiting), colors.ink) }
            if (waiting > 0 && model.connectionOk) Action(stringResource(R.string.storage_send_first), colors.accent) {
                next(null)
                model.sendWaiting(apps.filter { it.waiting > 0 }.map { it.id }) { next(ask) }
            }
            Action(confirm, if (ask in setOf(StorageAsk.REMOVE, StorageAsk.REMOVE_ALL)) colors.danger else colors.accent) {
                next(null)
                if (ask == StorageAsk.CLEAR) model.clearCachedData()
                else model.removeCopies(apps.filter { it.bytes > 0 }.map { it.id }, again = ask == StorageAsk.AGAIN)
            }
            Action(stringResource(R.string.cancel), colors.ink) { next(null) }
        }
    }
}

@Composable private fun Heading(text: String, colors: StorageColors) =
    BasicText(text, modifier = Modifier.semantics { heading() }.padding(horizontal = 8.dp, vertical = 4.dp), style = TextStyle(color = colors.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold))
@Composable private fun Caption(text: String, colors: StorageColors) =
    BasicText(text, modifier = Modifier.semantics { heading() }.padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 4.dp), style = TextStyle(color = colors.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))

@Composable private fun Line(name: String, value: String, colors: StorageColors, note: String = "", ink: Color = colors.ink, enabled: Boolean = true, open: (() -> Unit)? = null) {
    Row((if (open == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = open)).fillMaxWidth()
        .semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Label(name, if (enabled) ink else colors.muted)
            if (note.isNotEmpty()) BasicText(note, style = TextStyle(color = colors.muted, fontSize = 14.sp))
        }
        if (value.isNotEmpty()) Label(value, colors.muted)
    }
}
