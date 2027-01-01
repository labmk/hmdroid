package com.arzumani.hmdroid

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.io.File
import java.util.Locale
import kotlin.math.max

/** The photo HMCards reads: upright, bounded and a JPEG, without the original's place and time. */
internal object CardPhoto {
    const val EDGE = 2600
    fun scaled(width: Int, height: Int): Pair<Int, Int> {
        val long = max(width, height)
        return if (long <= EDGE) width to height
        else max(1, (width.toLong() * EDGE / long).toInt()) to max(1, (height.toLong() * EDGE / long).toInt())
    }
    fun write(resolver: ContentResolver, photo: Uri, target: File) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo)) { decoder, info, _ ->
            val (width, height) = scaled(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
    }
}

/** What the module draws first: a scan's state decides it, and an unknown one is shown as a plain message. */
internal enum class CardStep { AGAIN, PICK, RESULT, MESSAGE }
internal fun cardStep(state: String?) = when (state) {
    "retake" -> CardStep.AGAIN
    "matches", "unsure", "none" -> CardStep.PICK
    "confirmed", "saved" -> CardStep.RESULT
    else -> CardStep.MESSAGE
}

private val cardLocales = mapOf("English" to "en", "German" to "de", "Italian" to "it", "French" to "fr",
    "Spanish" to "es", "Portuguese" to "pt", "Japanese" to "ja")
/** The declared choices are English words; a language has its own name in every locale. */
internal fun cardLanguage(word: String, shown: Locale): String = cardLocales[word]?.let {
    Locale.forLanguageTag(it).getDisplayLanguage(shown).replaceFirstChar { first -> first.titlecase(shown) } } ?: word

/** The page speaks the language of the person's account, which need not be the phone's. */
private val NativeViewsModel.shownLocale: Locale get() = Locale.forLanguageTag(document.language)

@Composable private fun cardVariant(word: String) = when (word) {
    "normal" -> stringResource(R.string.cards_normal)
    "holo" -> stringResource(R.string.cards_holo)
    "reverse holo" -> stringResource(R.string.cards_reverse)
    "first edition" -> stringResource(R.string.cards_first)
    else -> word
}

@Composable internal fun CardScan(model: NativeViewsModel, palette: NativePalette, modifier: Modifier, room: PaddingValues = PaddingValues(bottom = 24.dp), /** The camera is in the corner; the large squares are for the first scan. */ corner: Boolean = false) {
    val scan = model.page.item
    val photo = model.page.pane == "card-photo"
    val unsure = stringResource(R.string.cards_unsure)
    // The values of a photo's last cards may come after its answer, so the list is read until they are there.
    if (photo) LaunchedEffect(model.page.parameters) {
        repeat(15) { if (model.page.rows.none(::cardLate)) return@LaunchedEffect; delay(2000); model.refreshPhoto() }
    }
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = room) {
        when {
            model.page.pane == "card-match" -> model.cardMatch?.let { match -> item { CardConfirm(model, match, palette) } }
            photo -> {
                item { Heading(pluralStringResource(R.plurals.cards_count, model.page.rows.size, model.page.rows.size), palette) }
                items(model.page.rows, key = { "card:" + it.word("id") }) { row -> CardRow(model, row, cardBrief(row, unsure), palette, 56) { model.detail(row) } }
            }
            scan == null -> {
                if (!corner || model.page.rows.isEmpty()) item { CardCapture(model, palette, stringResource(R.string.cards_lead), squares = true) }
                if (model.page.rows.isNotEmpty()) item {
                    Column { Heading(stringResource(R.string.cards_recent), palette); Label(stringResource(R.string.cards_recent_note), palette.muted) }
                }
                items(model.page.rows, key = { "scan:" + it.word("id") }) { row ->
                    CardRow(model, row, listOfNotNull(row.word("message"), row.word("value").takeIf { cardStep(row.word("state")) == CardStep.RESULT }), palette) { model.detail(row) }
                }
            }
            else -> when (if (model.page.pane == "card-others") CardStep.PICK else cardStep(scan.word("state"))) {
                CardStep.AGAIN -> {
                    item { CardCapture(model, palette, scan.word("message").orEmpty()) }
                    item { CardEnd(model, palette) }
                }
                CardStep.PICK -> {
                    item { Column {
                        Heading(stringResource(if (model.cardMatches.isEmpty()) R.string.cards_none else R.string.cards_which), palette)
                        scan.word("message")?.takeIf { model.page.pane != "card-others" }?.let { Label(it, palette.muted) }
                    } }
                    items(model.cardMatches, key = { "match:" + it.word("id") }) { match ->
                        CardRow(model, match, listOfNotNull(match.word("line"), match.word("alongside")), palette) { model.chooseCard(match) }
                    }
                    item { CardSearch(model, palette) }
                    item { CardCapture(model, palette, stringResource(R.string.cards_again)) }
                    if (model.page.pane != "card-others") item { CardEnd(model, palette) }
                }
                CardStep.RESULT -> item { CardResult(model, scan, palette) }
                CardStep.MESSAGE -> item { Label(scan.word("message").orEmpty(), palette.text) }
            }
        }
    }
}

/** The camera in the corner, over the tools; choosing a photo is one of them. */
@Composable internal fun CardCorner(model: NativeViewsModel, palette: NativePalette) = CardCapture(model, palette, "", corner = true)

@Composable private fun Heading(text: String, palette: NativePalette) =
    BasicText(text, style = TextStyle(color = palette.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold))

/** Take a photo with the phone's camera app, or choose one the phone holds. */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun CardCapture(model: NativeViewsModel, palette: NativePalette, lead: String, squares: Boolean = false, corner: Boolean = false) {
    val context = LocalContext.current
    var taken by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val uri = taken?.toUri(); taken = null
        if (uri != null) if (saved) model.scanCard(uri, own = true) else { CardPlace.stop(); model.discardPhoto(uri) }
    }
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> model.scanCard(uri) } }
    fun shoot() {
        val directory = context.cacheDir.resolve("cards").apply { mkdirs() }
        val file = File.createTempFile("photo-", ".jpg", directory)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        taken = uri.toString()
        if (model.takesPlace) CardPlace.look(context)
        try { camera.launch(uri) } catch (_: android.content.ActivityNotFoundException) { file.delete(); taken = null; CardPlace.stop(); model.noCamera() }
    }
    // Whatever the answer is, the camera opens: a scan needs no place.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { shoot() }
    val photograph = { if (model.takesPlace && CardPlace.mustAsk(context)) { CardPlace.markAsked(context); permission.launch(CardPlace.PERMISSIONS) } else shoot() }
    val choose = { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    if (corner) { Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BarButton(stringResource(R.string.cards_photo), palette, Modifier.testTagId("bar-camera"), size = BAR_BOTTOM, enabled = !model.busy, action = { photograph() }) {
            Image(painterResource(R.drawable.cards_camera), null, Modifier.size(24.dp), colorFilter = ColorFilter.tint(it))
        }
        ToolsButton(appTools(model, listOf(BarItem(stringResource(R.string.cards_library)) { choose() })), palette, !model.busy)
    }; return }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (lead.isNotEmpty()) Label(lead, palette.text)
        if (squares) Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CardSquare(stringResource(R.string.cards_photo), R.drawable.cards_camera, palette.accent, palette.background, null, !model.busy, Modifier.weight(1f), photograph)
            CardSquare(stringResource(R.string.cards_library), R.drawable.cards_library, palette.raised, palette.text, palette.border, !model.busy, Modifier.weight(1f), choose)
        }
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NativeButton(stringResource(R.string.cards_photo), "art", palette, !model.busy) { photograph() }
            NativeButton(stringResource(R.string.cards_library), "select", palette, !model.busy) { choose() }
        }
    }
}

@Composable private fun CardSquare(text: String, icon: Int, fill: Color, ink: Color, edge: Color?, enabled: Boolean, modifier: Modifier, action: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.aspectRatio(1f).background(fill, shape).then(if (edge != null) Modifier.border(1.dp, edge, shape) else Modifier)
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Image(painterResource(icon), null, Modifier.fillMaxWidth(.4f).aspectRatio(1f), colorFilter = ColorFilter.tint(ink))
        BasicText(text, style = TextStyle(color = ink, fontWeight = FontWeight.SemiBold), maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 18.sp))
    }
}

/** Opens the phone's own map at a place; without a map app the coordinates stay readable. */
@Composable internal fun PlaceButton(place: JsonObject, palette: NativePalette) {
    val context = LocalContext.current; val at = "${place.word("lat")},${place.word("lon")}"
    NativeButton(stringResource(R.string.cards_map), "map", palette) {
        try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, "geo:$at?q=$at".toUri())) } catch (_: android.content.ActivityNotFoundException) { }
    }
}

@Composable private fun CardRow(model: NativeViewsModel, row: JsonObject, lines: List<String>, palette: NativePalette, width: Int = 80, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = !model.busy, role = Role.Button, onClick = open).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(width.dp)) { row.word("thumb")?.let { NativePicture(model, it, false, description = row.word("title")) } ?: SharedIcon("art", palette.muted) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label(row.word("title").orEmpty(), palette.text)
            lines.filter(String::isNotBlank).forEach { Label(it, palette.muted) }
        }
    }
}

@Composable private fun CardSearch(model: NativeViewsModel, palette: NativePalette) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.cards_search_lead), palette.text)
        NativeTextInput(stringResource(R.string.cards_search_hint), query, "string", palette, !model.busy) { query = it }
        NativeButton(stringResource(R.string.cards_search), "search", palette, !model.busy) { model.findCard(query) }
    }
}

@Composable private fun CardChoice(label: String, words: List<String>, chosen: String?, palette: NativePalette, enabled: Boolean, shown: @Composable (String) -> String, choose: (String) -> Unit) {
    Label(label, palette.muted)
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        words.forEach { word -> NativeButton(shown(word), null, palette, enabled, active = word == chosen) { choose(word) } }
    }
}

/** What the app took, with what else it could be behind it. The price follows the choice. */
@Composable private fun CardMenu(model: NativeViewsModel, key: String, now: String?, words: List<String>, palette: NativePalette, shown: @Composable (String) -> String) {
    var open by remember { mutableStateOf(false) }
    Box {
        val name = model.document.fieldLabel("scan", key); val text = shown(now.orEmpty())
        NativeButton("$text ⌄", null, palette, !model.busy, description = "$name: $text") { open = true }
        if (open) BarMenu(words.map { word -> BarItem(shown(word), checked = word == now) { if (word != now) model.changeCard(key, word) } }, palette) { open = false }
    }
}

/** The variants the card was printed in, as the server lists them, with the chosen one; else all the form knows. */
internal fun cardVariants(scan: JsonObject, known: List<String>): List<String> {
    return (scan.words("variants").ifEmpty { known } + listOfNotNull(scan.word("variant"))).distinct()
}

/** An HMCards before 0.08.0: nothing has a value until the person says which card, language and variant it is. */
@Composable private fun CardConfirm(model: NativeViewsModel, match: JsonObject, palette: NativePalette) {
    val action = model.document.action("match", "confirm")
    fun words(key: String) = action.objects("form").firstOrNull { it.word("key") == key }?.get("choices")?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    var language by rememberSaveable(match.word("id")) { mutableStateOf(match.word("language")) }
    var variant by rememberSaveable(match.word("id")) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CardPicture(model, match)
        Heading(match.word("title").orEmpty(), palette)
        listOfNotNull(match.word("line"), match.word("alongside")).forEach { Label(it, palette.muted) }
        CardChoice(model.document.fieldLabel("match", "language"), words("language"), language, palette, !model.busy, { cardLanguage(it, model.shownLocale) }) { language = it }
        CardChoice(model.document.fieldLabel("scan", "variant"), words("variant"), variant, palette, !model.busy, { cardVariant(it) }) { variant = it }
        Label(stringResource(R.string.cards_variant_help), palette.muted)
        NativeButton(model.document.text(action["label"]).orEmpty(), "check", palette, !model.busy && language != null && variant != null) {
            model.confirmCard(language!!, variant!!)
        }
    }
}

@Composable private fun CardPicture(model: NativeViewsModel, card: JsonObject) {
    (card.word("picture") ?: card.word("thumb"))?.let {
        Box(Modifier.widthIn(max = 320.dp)) { NativePicture(model, it, false, detail = true, description = card.word("title")) }
    }
}

@Composable private fun CardResult(model: NativeViewsModel, scan: JsonObject, palette: NativePalette) {
    val language = scan.word("language")?.let { cardLanguage(it, model.shownLocale) }
    val variant = scan.word("variant")?.let { cardVariant(it) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val change = model.cardChange?.takeIf { scan.word("state") == "confirmed" }
        fun words(key: String) = change!!.objects("form").firstOrNull { it.word("key") == key }?.get("choices")?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        CardPicture(model, scan)
        Heading(scan.word("title").orEmpty(), palette)
        Label((listOfNotNull(scan.word("set"), scan.word("number")) + if (change == null) listOfNotNull(language, variant) else emptyList()).joinToString(" · "), palette.muted)
        listOfNotNull(scan.word("alongside"), scan.word("shown_as")).forEach { Label(it, palette.muted) }
        if (change != null) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CardMenu(model, "language", scan.word("language"), words("language"), palette) { cardLanguage(it, model.shownLocale) }
                CardMenu(model, "variant", scan.word("variant"), cardVariants(scan, words("variant")), palette) { cardVariant(it) }
            }
        }
        scan.word("value")?.let { Heading(it, palette) }
        scan.word("value_note")?.let { Label(it, palette.muted) }
        if (cardFolded(scan)) CardFold(scan.word("id") + "-about", stringResource(R.string.cards_about), palette) { CardFacts(model, scan, palette) }
        else CardFacts(model, scan, palette)
        (scan["place"] as? JsonObject)?.let {
            Label(model.document.fieldLabel("scan", "place") + ": ${it.word("lat")} · ${it.word("lon")}", palette.text)
            PlaceButton(it, palette)
        }
        val saved = scan.word("card")
        if (saved != null) NativeButton(stringResource(R.string.cards_open), "archive", palette, !model.busy) { model.openCollected(saved) }
        else if (scan.word("state") == "confirmed") CardCollect(model, palette)
        if (change != null) NativeButton(stringResource(R.string.cards_other), "search", palette, !model.busy) { model.otherCards() }
        CardEnd(model, palette)
    }
}

/** What the scans of one photo share; null for a photo of one card, and from an HMCards before 0.09.0. */
internal fun cardPhoto(scan: JsonObject) = scan.word("together")
/** The scans of one photo among the last ones, in the order the cards lay. */
internal fun cardsOf(scans: List<JsonObject>, together: String) = scans.filter { cardPhoto(it) == together }
/** A certain card whose value is still being asked for. */
internal fun cardLate(scan: JsonObject) = scan.word("state") == "matches"
/** What stands under the name in a list of many: the value, and what the person should know of it. */
internal fun cardBrief(scan: JsonObject, unsure: String) = when (scan.word("state")) {
    "unsure" -> listOf(unsure)
    "saved" -> listOfNotNull(scan.word("value"), scan.word("message"))
    else -> listOfNotNull(scan.word("value"))
}

/** A card's facts wait in a fold under its price. A Pokémon that is no card has no value, and all it has is shown. */
internal fun cardFolded(scan: JsonObject) = scan.word("value") != null

@Composable private fun CardFacts(model: NativeViewsModel, scan: JsonObject, palette: NativePalette) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    scan.word("description")?.let { Label(it, palette.text) }
    for (key in listOf("types", "height", "weight", "evolution")) scan.word(key)?.let {
        Label(model.document.fieldLabel("scan", key) + ": " + it, palette.text)
    }
}

@Composable private fun CardFold(id: String, title: String, palette: NativePalette, content: @Composable () -> Unit) {
    var open by rememberSaveable(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }
            .semantics(mergeDescendants = true) { if (open) collapse { open = false; true } else expand { open = true; true } }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(if (open) "⌄" else "›", Modifier.width(16.dp).clearAndSetSemantics {}, TextStyle(color = palette.muted, fontSize = 18.sp))
            BasicText(title, Modifier.weight(1f), TextStyle(color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
        }
        if (open) content()
    }
}

@Composable private fun CardCollect(model: NativeViewsModel, palette: NativePalette) {
    val label = model.document.text(model.document.action("scan", "collect")["label"]).orEmpty()
    val rows = model.cardChildren
    if (rows == null) { NativeButton(label, "add", palette, !model.busy) { model.readCollections() }; return }
    // One child to choose from is no question, for a parent and a child alike.
    rows.singleOrNull()?.let { own -> NativeButton(stringResource(R.string.cards_mine), "add", palette, !model.busy) { model.collectCard(own.word("id")!!) }; return }
    Heading(label, palette)
    if (rows.isEmpty()) Label(stringResource(R.string.cards_nobody), palette.muted)
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row -> NativeButton(row.word("title").orEmpty(), null, palette, !model.busy) { model.collectCard(row.word("id")!!) } }
    }
}

/** A saved scan has nothing left to end; its card stays in the collection either way. */
@Composable private fun CardEnd(model: NativeViewsModel, palette: NativePalette) {
    if (model.page.item?.word("state") == "saved") return
    val action = model.document.action("scan", "delete")
    NativeButton(model.document.text(action["label"]).orEmpty(), "close", palette, !model.busy) { model.chooseAction(action) }
}
