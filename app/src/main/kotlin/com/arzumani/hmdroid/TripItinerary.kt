package com.arzumani.hmdroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withScale
import com.caverock.androidsvg.SVG
import kotlinx.serialization.json.*

/** A booking on its day. Unfolded it shows what is known, its papers and, for a journey, the boarding pass. */
@Composable internal fun TripBookingCard(model: NativeViewsModel, snapshot: TripSnapshot, record: JsonObject, expanded: Boolean, palette: NativePalette, boardingPass: (() -> Unit)? = null, toggle: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val category = record.word("type") ?: "wish"
    val tone = Color(when (category) { "transport" -> if (dark) 0xff7fb0f0 else 0xff1a5fb4; "lodging" -> if (dark) 0xffe0a76a else 0xffa6570f
        "activity" -> if (dark) 0xffc0a0ee else 0xff6b3fa0; "docref" -> if (dark) 0xff7fceaa else 0xff337a5b; else -> if (dark) 0xff9aa3b0 else 0xff5a6270 })
    val title = record.word("title") ?: record.word("id")!!
    val disclosure = stringResource(if (expanded) R.string.trip_expanded else R.string.trip_collapsed)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(24.dp).fillMaxHeight()) {
            Box(Modifier.padding(start = 4.dp).width(2.dp).fillMaxHeight().background(palette.border))
            Box(Modifier.padding(top = 18.dp).size(10.dp).background(tone, androidx.compose.foundation.shape.CircleShape))
        }
        Column(Modifier.weight(1f).padding(bottom = 8.dp).clip(RoundedCornerShape(8.dp)).background(palette.raised)
            .drawBehind { drawRect(tone, size = Size(4.dp.toPx(), size.height)) }.border(1.dp, palette.border, RoundedCornerShape(8.dp))) {
            Row {
                Column(Modifier.weight(1f).clickable(enabled = !model.busy, role = Role.Button, onClick = toggle).semantics(mergeDescendants = true) {
                    contentDescription = title; stateDescription = disclosure
                }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TripIcon(if (category == "transport") record.word("mode") ?: "transfer" else category, tone)
                        Label(listOfNotNull(record.word("clock"), record.word("duration"), record.word("ref")).joinToString(" · "), tone)
                    }
                    Label(title, palette.text)
                }
            }
            if (expanded) Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (boardingPass != null) NativeButton(stringResource(R.string.trip_boarding), null, palette, !model.busy, action = boardingPass)
                val presented = setOf("title", "clock", "day", "type", "mode", "duration", "trip", "documents", "ref", "route", "where")
                model.tripDeclaration.entity("record")?.objects("fields")?.filter { it.word("key") !in presented && record[it.word("key")]?.let { value -> value != JsonNull } == true }?.forEach { field ->
                    Label(model.document.fieldLabel("record", field.word("key")!!), palette.muted)
                    NativeValue(model, field, record[field.word("key")]!!, palette)
                }
                val ids = model.tripDeclaration.references(record, "documents", "document")
                snapshot.documents.filter { it.word("id") in ids }.forEach { document ->
                    Column(Modifier.border(1.dp, palette.border, RoundedCornerShape(8.dp)).padding(8.dp)) {
                        document.word("page")?.let { NativePicture(model, it, false) }
                        NativeButton(document.word("name") ?: document.word("id")!!, "download", palette, !model.busy) { model.reference("hm://${model.document.app}/document/${document.word("id")}") }
                    }
                }
                NativeButton(stringResource(R.string.trip_details), "info", palette, !model.busy) { model.reference("hm://${model.document.app}/record/${record.word("id")}") }
            }
        }
    }
}
@Composable private fun TripIcon(name: String, tone: Color) {
    val context = LocalContext.current
    val picture = remember(name) { val path = "trip-icons/" + name + ".svg"; runCatching { context.assets.open(path).use { SVG.getFromInputStream(it).renderToPicture(24,24) } }.getOrElse { context.assets.open("trip-icons/transfer.svg").use { SVG.getFromInputStream(it).renderToPicture(24,24) } } }
    Canvas(Modifier.size(24.dp)) {
        val paint = android.graphics.Paint().apply { colorFilter = android.graphics.PorterDuffColorFilter(android.graphics.Color.rgb((tone.red*255).toInt(), (tone.green*255).toInt(), (tone.blue*255).toInt()), android.graphics.PorterDuff.Mode.SRC_IN) }
        drawContext.canvas.nativeCanvas.let { canvas -> val layer = canvas.saveLayer(null, paint); canvas.withScale(size.width/24, size.height/24) { drawPicture(picture) }; canvas.restoreToCount(layer) }
    }
}

@Composable internal fun TripPasses(model: NativeViewsModel, palette: NativePalette) {
    val deck = model.passDeck ?: return
    key(deck.trip, deck.ids) {
        val pager = rememberPagerState(initialPage = deck.selected) { deck.ids.size }
        val scope = rememberCoroutineScope()
        LaunchedEffect(pager, deck) {
            snapshotFlow { pager.settledPage }.collect { deck.selected = it }
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                NativeButton(stringResource(R.string.trip_previous), null, palette, pager.currentPage > 0) {
                    scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                }
                Label(stringResource(R.string.trip_pass_position, pager.currentPage + 1, deck.ids.size), palette.muted)
                NativeButton(stringResource(R.string.trip_next), null, palette, pager.currentPage + 1 < deck.ids.size) {
                    scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1, key = { deck.ids[it] }) { index ->
                val id = deck.ids[index]
                val card = deck.cards[id]
                LaunchedEffect(deck, id) { deck.load(id) }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (card == null) item {
                        if (id in deck.errors) NativeButton(stringResource(R.string.retry_page), null, palette) { deck.load(id, retry = true) }
                        else Label(stringResource(R.string.working), palette.muted)
                    }
                    else {
                        item { AppName(card.word("title").orEmpty(), palette.text) }
                        item { Label(card.word("who").orEmpty(), palette.text) }
                        card.word("ref")?.takeIf { it.isNotBlank() }?.let { text -> item { Label(text, palette.muted) } }
                        card.word("symbol")?.let { symbol -> item {
                            val barcode = deck.images[symbol]
                            when {
                                barcode != null -> Image(barcode.asImageBitmap(), stringResource(R.string.trip_barcode),
                                    Modifier.fillMaxWidth().heightIn(max = 310.dp).aspectRatio(barcode.width.toFloat() / barcode.height),
                                    contentScale = ContentScale.Fit)
                                symbol in deck.errors -> {
                                    Label(stringResource(R.string.trip_barcode_unavailable), palette.muted)
                                    NativeButton(stringResource(R.string.retry_page), null, palette) { deck.load(id, retry = true) }
                                }
                                else -> Label(stringResource(R.string.working), palette.muted)
                            }
                        } }
                        card.word("message")?.takeIf { it.isNotBlank() }?.let { message -> item { Label(message, palette.muted) } }
                        for (n in 1..4) {
                            val label = card.word("field${n}_label") ?: continue
                            val value = card.word("field${n}_value") ?: continue
                            item { Label(label, palette.muted); Label(value, palette.text) }
                        }
                        (card["original"] as? JsonObject)?.takeIf { it.word("mime") == "application/vnd.apple.pkpass" }?.let { file ->
                            item { NativeButton(stringResource(R.string.trip_open_pass), null, palette, !model.busy) { model.openFile(file) } }
                        }
                    }
                }
            }
        }
    }
}
