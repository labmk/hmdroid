package com.arzumani.hmdroid

import android.app.AlertDialog
import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Home and the bar are paper (hmkit design/style.md): the same tiles as the web, no box or colour round a control.
private val TILE = RoundedCornerShape(12.dp)
private val TILE_WORD_SEPARATOR = Regex("[\\p{Z}\\s]+")

@Composable internal fun TileName(text: String, ink: Color) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthPx = constraints.maxWidth
        val (fontSize, maxLines) = remember(measurer, text, widthPx) {
            val words = text.split(TILE_WORD_SEPARATOR).filter(String::isNotEmpty)
            fun wordsFit(size: TextUnit) = words.all { word ->
                measurer.measure(word, style = TextStyle(fontSize = size, fontWeight = FontWeight.SemiBold),
                    softWrap = false, maxLines = 1).size.width <= widthPx
            }
            // Only shrink when a word itself would split. Keep the system's font scale at every size.
            val fitted = (28 downTo 21).asSequence().map { (it * .5f).sp }.firstOrNull(::wordsFit)
            (fitted ?: 10.5.sp) to if (words.size <= 1 || fitted == null) 1 else 2
        }
        BasicText(text, modifier = Modifier.fillMaxWidth(), maxLines = maxLines, overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = ink, fontSize = fontSize, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, hyphens = Hyphens.None, lineBreak = LineBreak.Heading))
    }
}

/** The app's own artwork, or its first letter while there is none. The count sits on the corner. */
@Composable internal fun AppTile(model: SessionModel, app: LauncherApp, raised: Color, ink: Color, count: @Composable () -> Unit) {
    // The kept picture is read in the first frame: asked of HMC first, every start showed letters for a second.
    val picture by produceState<Bitmap?>(remember(app.icon) { model.heldTileIcon(app) }, app.icon) {
        model.heldTileIcon(app)?.let { value = it }
        // The old picture stays until the new one is read, when the person's icon style changes.
        withContext(Dispatchers.IO) { model.tileIcon(app) }?.let { value = it }
    }
    Box(Modifier.size(64.dp)) {
        Box(Modifier.fillMaxSize().shadow(2.dp, TILE).background(raised, TILE).clip(TILE), contentAlignment = Alignment.Center) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                ?: BasicText(app.name.take(1), modifier = Modifier.clearAndSetSemantics {}, style = TextStyle(color = ink, fontSize = 26.sp, fontWeight = FontWeight.SemiBold))
        }
        Box(Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-6).dp)) { count() }
    }
}

@Composable internal fun AddTile(outline: Color) = Box(Modifier.size(64.dp).drawBehind {
    drawRoundRect(outline, cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
        style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
}, contentAlignment = Alignment.Center) { BasicText("+", style = TextStyle(color = outline, fontSize = 26.sp), modifier = Modifier.clearAndSetSemantics {}) }

@Composable internal fun BarIcon(label: String, icon: String, ink: Color, enabled: Boolean, action: () -> Unit) =
    Box(Modifier.size(48.dp).clickable(enabled = enabled, role = Role.Button, onClick = action).semantics { contentDescription = label }, contentAlignment = Alignment.Center) { SharedIcon(icon, ink) }

/** The same in every app; inside one, also what keeps its content fresh. */
@Composable internal fun AccountMenu(model: SessionModel, ink: Color, muted: Color, raised: Color, outline: Color, app: NativeViewsModel? = null) {
    var shown by remember { mutableStateOf(false) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    val label = stringResource(R.string.account_menu); val context = androidx.compose.ui.platform.LocalContext.current
    Box {
        Box(Modifier.size(48.dp).clickable(enabled = !model.busy, role = Role.Button) { shown = true }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(30.dp).border(1.dp, outline, CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                BasicText(model.user.take(1).uppercase(), style = TextStyle(color = muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
            }
        }
        if (shown) Popup(alignment = Alignment.TopEnd, onDismissRequest = { shown = false }, properties = PopupProperties(focusable = true)) {
            Column(Modifier.widthIn(min = 180.dp, max = 260.dp).background(raised, TILE).border(1.dp, outline, TILE).verticalScroll(rememberScrollState()).padding(8.dp)) {
                Box(Modifier.padding(8.dp)) { Label(model.user, muted) }
                if (app != null) {
                    Action(stringResource(R.string.native_reload), ink, !app.busy) { shown = false; app.reload() }
                    if (app.client.carried != null) {
                        Box(Modifier.padding(horizontal = 8.dp)) { Label(app.carriedMessage, muted) }
                        Action(stringResource(R.string.carried_sync), ink, !app.busy) { shown = false; app.syncCarried() }
                        if (app.pending.isNotEmpty()) Action(stringResource(R.string.carried_pending) + " (${app.pending.size})", ink, !app.busy) { shown = false; app.showPending = true }
                    }
                    val about = stringResource(R.string.native_about_body, BuildConfig.VERSION_NAME)
                    Action(stringResource(R.string.native_about), ink, !app.busy) { shown = false; app.showAbout(about) }
                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(outline))
                }
                Action(stringResource(R.string.account_page), ink, !model.busy) { shown = false; model.openAccountPage() }
                Action(stringResource(R.string.web_home), ink, !model.busy) { shown = false; model.openWebHome() }
                Action(stringResource(R.string.wallpaper_title), ink, !model.busy) { shown = false; context.startActivity(android.content.Intent(context, WallpaperActivity::class.java)) }
                Action(stringResource(R.string.storage_title), ink, !model.busy) { shown = false; model.showStorage() }
                model.iconStyle?.let { chosen ->
                    Box(Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp)) { Label(stringResource(R.string.style_title), muted) }
                    (listOf("sketchy", "brushy") + chosen).distinct().forEach { style ->
                        StyleChoice(when (style) { "sketchy" -> stringResource(R.string.style_sketchy); "brushy" -> stringResource(R.string.style_brushy); else -> style },
                            style == chosen, ink, !model.busy) { shown = false; model.chooseStyle(style) }
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(outline))
                }
                Action(stringResource(R.string.sign_out), ink, !model.busy) {
                    shown = false
                    confirmingSignOut = true
                }
            }
        }
    }
    if (confirmingSignOut) DisposableEffect(context) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.sign_out_question)
            .setMessage(R.string.sign_out_note)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.sign_out) { _, _ -> model.signOut() }
            .create()
        dialog.setOnDismissListener { confirmingSignOut = false }
        dialog.show()
        onDispose {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}

/** A word with its tick in front; without one it stands at the same place. */
@Composable private fun StyleChoice(text: String, chosen: Boolean, ink: Color, enabled: Boolean, choose: () -> Unit) =
    Row(Modifier.fillMaxWidth().selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = choose)
        .heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp).clearAndSetSemantics {}) { if (chosen) Label("✓", ink) }
        Label(text, ink)
    }
