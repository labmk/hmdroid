package com.arzumani.hmdroid

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arzumani.hmdroid.sdk.*
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Make a meme, as HMeme's web and the iPhone have it: a picture, then the words. It outlives a rotation, and going back
 * to choose another picture keeps the words.
 */
internal class MemeMaking(private val context: Context, app: AppClient, private val read: (String) -> ByteArray, private val files: PrivateFiles.Lease,
    private val failure: (Exception) -> Unit, private val done: (Boolean) -> Unit) {
    enum class Source { SEARCH, SAVED, COLOR }
    private val client = MemeMakerClient(app)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var closed = false
    private var asked = 0
    var source by mutableStateOf(Source.SEARCH); private set
    var words by mutableStateOf(""); private set
    var found by mutableStateOf(emptyList<MemeBackground>()); private set
    var looking by mutableStateOf(true); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var picture by mutableStateOf<Bitmap?>(null); private set
    var lines by mutableStateOf(MemeLine.START)
    var chosen by mutableIntStateOf(0)
    var duplicate by mutableStateOf(false); private set
    val blank get() = lines.all { it.empty }
    val line get() = lines[chosen.coerceIn(lines.indices)]
    fun change(at: Int = chosen.coerceIn(lines.indices), edit: (MemeLine) -> MemeLine) { lines = lines.mapIndexed { n, l -> if (n == at) edit(l) else l } }

    /** Other sites' thumbnails, asked for with nothing of ours attached. */
    val thumbs = PictureLoader<Bitmap>(24L * 1024 * 1024, 3, { it.allocationByteCount.toLong() }) { key ->
        val connection = java.net.URL(key.path).openConnection() as javax.net.ssl.HttpsURLConnection
        connection.connectTimeout = 10_000; connection.readTimeout = 10_000
        try { connection.inputStream.use { decodeNativePicture(it.readNBytes(4 * 1024 * 1024), key.edge) } } finally { connection.disconnect() }
    }

    fun search(text: String) { words = text.take(100); source = if (text.isEmpty()) source else Source.SEARCH }
    fun choose(next: Source) { source = if (source == next) Source.SEARCH else next }
    fun look() {
        val stamp = ++asked; error = null
        if (source == Source.COLOR) return
        looking = true; found = emptyList()
        val saved = source == Source.SAVED; val text = words
        executor.execute {
            val answer = runCatching { if (stamp == asked) if (saved) client.templates() else client.backgrounds(text) else emptyList() }
            main.post { if (!closed && stamp == asked) { looking = false; answer.onSuccess { found = it }.onFailure(::fail) } }
        }
    }
    private fun fail(problem: Throwable) {
        (problem as? Exception)?.let(failure)
        if (!closed) error = if (problem is java.io.IOException || problem is HttpException) R.string.native_request_error else R.string.meme_unreadable
    }
    private fun <T> work(run: () -> T, then: (T) -> Unit) {
        if (busy) return
        busy = true; error = null
        executor.execute { val answer = runCatching(run); main.post { if (!closed) { busy = false; answer.onSuccess(then).onFailure(::fail) } } }
    }
    private fun open(run: () -> ByteArray) = work({ decodeNativePicture(run(), 2400) }) { picture = it }
    fun take(background: MemeBackground) = open { background.file?.let(read) ?: client.picture(background.url!!) }
    fun link(address: String) { if (address.isNotBlank()) open { client.picture(address.trim()) } }
    fun photo(uri: Uri) = open { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
    fun plain(color: Long) { picture = MemeDrawing.plain(color) }
    fun repick() { if (!busy) picture = null }
    fun save() {
        val on = picture ?: return; val words = lines
        work({ client.save(MemeDrawing.png(on, words), words.filter { !it.empty }.joinToString("\n") { it.text.trim() }) }) { if (it.duplicate) duplicate = true else finish() }
    }
    fun finish() = done(true)
    fun leave() { if (!busy) done(false) }
    fun share() {
        val on = picture ?: return; val words = lines
        work({ files.write("downloads", "meme.png") { it.writeBytes(MemeDrawing.png(on, words)) } }) { sharePicture(context, files, it, "image/png") }
    }
    fun close() { closed = true; executor.shutdownNow(); thumbs.close() }
}

@Composable internal fun MemeMaker(model: NativeViewsModel, making: MemeMaking, palette: NativePalette) {
    var leaving by remember { mutableStateOf(false) }
    val picture = making.picture
    fun back() { if (picture != null) making.repick() else if (making.blank) making.leave() else leaving = true }
    BackHandler(onBack = ::back)
    Column(Modifier.fillMaxSize().background(palette.background).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(stringResource(if (picture != null) R.string.back else R.string.cancel), palette, enabled = !making.busy, action = ::back) { if (picture != null) BackGlyph(it) else SharedIcon("close", it) }
            BasicText(stringResource(R.string.meme_make), Modifier.weight(1f).semantics { heading() }, style = TextStyle(color = palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold))
            if (picture != null) BarText(stringResource(if (making.busy) R.string.working else R.string.native_save), palette, Modifier.testTagId("meme-save"), enabled = !making.blank && !making.busy, height = BAR_TOP, action = making::save)
        }
        if (leaving) Notice(stringResource(R.string.meme_discard_ask), palette, stringResource(R.string.meme_discard) to making::leave, stringResource(R.string.cancel) to { leaving = false })
        if (making.duplicate) Notice(stringResource(R.string.meme_duplicate), palette, stringResource(R.string.ok) to making::finish)
        making.error?.let { Box(Modifier.padding(horizontal = 14.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) { Label(stringResource(it), palette.accent) } }
        if (picture == null) MemePictures(model, making, palette) else MemeWords(making, picture, palette)
    }
}

@Composable private fun Notice(text: String, palette: NativePalette, vararg answers: Pair<String, () -> Unit>) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).background(palette.raised, RoundedCornerShape(14.dp)).border(1.dp, palette.border, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(text, palette.text); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { answers.forEach { (name, act) -> NativeButton(name, null, palette, action = act) } }
    }

@Composable private fun MemePictures(model: NativeViewsModel, making: MemeMaking, palette: NativePalette) {
    var linking by remember { mutableStateOf(false) }; var link by remember { mutableStateOf("") }
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(making::photo) }
    val focus = LocalFocusManager.current
    LaunchedEffect(making, making.source, making.words) {
        // A search asks other sites too, so not for every letter.
        if (making.words.isNotEmpty() && making.source == MemeMaking.Source.SEARCH) delay(500)
        making.look()
    }
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().testTagId("meme-pictures"), contentPadding = PaddingValues(14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        fun wide(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.padding(bottom = 8.dp)) { content() } }
        wide("sources") {
            // Wraps at the largest text size.
            @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NativeButton(stringResource(R.string.meme_photos), null, palette, !making.busy) { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                NativeButton(stringResource(R.string.meme_saved), null, palette, !making.busy, making.source == MemeMaking.Source.SAVED) { making.choose(MemeMaking.Source.SAVED) }
                NativeButton(stringResource(R.string.meme_link), null, palette, !making.busy, linking) { linking = !linking }
                NativeButton(stringResource(R.string.meme_color), null, palette, !making.busy, making.source == MemeMaking.Source.COLOR) { making.choose(MemeMaking.Source.COLOR) }
            }
        }
        if (linking) wide("link") { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(link, { link = it.take(2000) }, stringResource(R.string.meme_link_hint), palette, Modifier.weight(1f), KeyboardType.Uri) { focus.clearFocus(); making.link(link) }
            NativeButton(stringResource(R.string.meme_link_get), null, palette, !making.busy && link.isNotBlank()) { focus.clearFocus(); making.link(link) }
        } }
        wide("search") { Field(making.words, making::search, stringResource(R.string.meme_search), palette, Modifier.fillMaxWidth()) { focus.clearFocus() } }
        when {
            making.busy -> wide("busy") { Label(stringResource(R.string.working), palette.muted) }
            making.source == MemeMaking.Source.COLOR -> items(MemeLine.COLORS, key = { it.first }) { (name, color) ->
                val label = stringResource(name)
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color(color)).border(1.dp, palette.border, RoundedCornerShape(10.dp)).clickable(role = Role.Button) { making.plain(color) }.semantics { contentDescription = label })
            }
            making.looking -> wide("looking") { Label(stringResource(R.string.working), palette.muted) }
            making.error != null && making.found.isEmpty() -> wide("retry") { NativeButton(stringResource(R.string.upload_retry), null, palette, action = making::look) }
            making.found.isEmpty() -> wide("none") { Label(stringResource(if (making.source == MemeMaking.Source.SAVED) R.string.meme_none_saved else R.string.meme_none), palette.muted) }
            else -> items(making.found, key = { it.id }) { background ->
                val label = listOfNotNull(background.name.ifEmpty { null }, background.credit).joinToString(", ")
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(palette.raised).clickable(role = Role.Button) { making.take(background) }.semantics(mergeDescendants = true) { contentDescription = label }) {
                    background.file?.let { NativePicture(model, it, true, edge = 400) } ?: Thumb(making, background, palette)
                    background.credit?.let { BasicText(it, Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color(0x99000000), CircleShape).padding(horizontal = 6.dp, vertical = 3.dp), style = TextStyle(color = Color.White, fontSize = 10.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

@Composable private fun Thumb(making: MemeMaking, background: MemeBackground, palette: NativePalette) {
    val key = PictureLoader.Key("", background.thumb ?: background.url!!, 400)
    var bitmap by remember(key) { mutableStateOf(making.thumbs.held(key)) }; var failed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) { if (bitmap == null) try { bitmap = making.thumbs.get(key) } catch (stopped: kotlinx.coroutines.CancellationException) { throw stopped } catch (_: Exception) { failed = true } }
    bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        ?: if (failed) Box(Modifier.fillMaxSize().padding(6.dp), Alignment.Center) { BasicText(background.name, style = TextStyle(color = palette.muted, fontSize = 13.sp)) } else Unit
}

@Composable private fun Field(value: String, change: (String) -> Unit, hint: String, palette: NativePalette, modifier: Modifier, type: KeyboardType = KeyboardType.Text, marked: Boolean = false, submit: () -> Unit) =
    // The hint stands beside the field, not in it: a field with a child is read as two things.
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        BasicTextField(value, change, Modifier.fillMaxWidth().heightIn(min = 48.dp).background(palette.raised, RoundedCornerShape(14.dp)).border(if (marked) 2.dp else 1.dp, if (marked) palette.accent else palette.border, RoundedCornerShape(14.dp)).padding(14.dp).semantics { contentDescription = hint },
            singleLine = true, textStyle = TextStyle(color = palette.text, fontSize = 16.sp), cursorBrush = SolidColor(palette.accent), keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { submit() })
        if (value.isEmpty()) Box(Modifier.padding(horizontal = 14.dp).clearAndSetSemantics {}) { Label(hint, palette.muted) }
    }

/** The words on the picture: dragged where they go, sized and turned with two fingers or by the sliders. */
@Composable private fun MemeWords(making: MemeMaking, picture: Bitmap, palette: NativePalette) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val height = MemeDrawing.height(picture); val focus = LocalFocusManager.current
    val image = remember(picture) { picture.asImageBitmap() }
    var boxed by remember { mutableStateOf(false) }
    val name = stringResource(R.string.meme_stage); val said = making.lines.filter { !it.empty }.joinToString(", ") { it.text }
    val tall = minOf(maxHeight * .52f, (maxWidth - 28.dp) * (height / MemeDrawing.WIDTH))
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(tall).padding(horizontal = 14.dp), Alignment.Center) {
            Canvas(Modifier.aspectRatio(MemeDrawing.WIDTH / height).clip(RoundedCornerShape(14.dp)).testTagId("meme-stage").semantics { contentDescription = name; stateDescription = said }
                .pointerInput(picture) { awaitEachGesture {
                    val down = awaitFirstDown(); focus.clearFocus()
                    val scale = size.width / MemeDrawing.WIDTH
                    val at = MemeDrawing.hit(making.lines, down.position.x / scale, down.position.y / scale, height)
                    if (at != null) { making.chosen = at; boxed = true } else boxed = false
                    var two = false; var turn = making.line.turn
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } > 1) {
                            if (!two) { two = true; boxed = true; turn = making.line.turn }
                            turn += event.calculateRotation(); val zoom = event.calculateZoom()
                            making.change { it.copy(size = (it.size * zoom).coerceIn(MemeLine.SIZES), turn = MemeLine.snapped(turn)) }
                        // Two fingers size and turn it; its place holds still from then on.
                        } else if (!two && at != null) { val move = event.calculatePan()
                            making.change { it.copy(x = (it.x + move.x / scale / MemeDrawing.WIDTH).coerceIn(0f, 1f), y = (it.y + move.y / scale / height).coerceIn(0f, 1f)) } }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                } }) {
                val scale = size.width / MemeDrawing.WIDTH; val lines = making.lines
                drawImage(image, dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), size.height.roundToInt()))
                drawIntoCanvas { it.nativeCanvas.save(); it.nativeCanvas.scale(scale, scale); MemeDrawing.draw(lines, it.nativeCanvas, height); it.nativeCanvas.restore() }
                val line = making.line
                if (boxed && !line.empty) { val (w, h) = MemeDrawing.box(line)
                    withTransform({ translate(line.x * size.width, line.y * size.height); rotate(line.turn, Offset.Zero) }) {
                        drawRoundRect(palette.accent, Offset(-w * scale / 2, -h * scale / 2), Size(w * scale, h * scale), CornerRadius(6.dp.toPx()), Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))) } }
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).testTagId("meme-controls").padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            making.lines.forEachIndexed { at, line -> key(line.key) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(line.text, { text -> making.change(at) { it.copy(text = text.take(200)) } }, stringResource(R.string.meme_line, at + 1), palette, Modifier.weight(1f).onFocusChanged { if (it.isFocused) { making.chosen = at; boxed = true } }, marked = at == making.chosen) { focus.clearFocus() }
                if (making.lines.size > 1) BarButton(stringResource(R.string.meme_line_remove, at + 1), palette, action = { focus.clearFocus(); making.lines = making.lines - line; making.chosen = making.chosen.coerceIn(making.lines.indices) }) { SharedIcon("close", it) }
            } } }
            Slide(stringResource(R.string.meme_size), making.line.size, MemeLine.SIZES, null, palette) { v -> boxed = true; making.change { it.copy(size = v) } }
            Slide(stringResource(R.string.meme_turn), making.line.turn.let { ((it + 180).mod(360f)) - 180 }, -180f..180f, "%d°", palette) { v -> boxed = true; making.change { it.copy(turn = MemeLine.snapped(v)) } }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) { MemeLine.COLORS.forEachIndexed { at, (word, color) ->
                val label = stringResource(word); val on = making.line.color == at
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { boxed = true; making.change { it.copy(color = at) } }.semantics { contentDescription = label; selected = on }
                    .border(3.dp, if (on) palette.accent else Color.Transparent, CircleShape).padding(7.dp).background(Color(color), CircleShape).border(1.dp, palette.border, CircleShape))
            } }
            if (making.lines.size < MemeLine.MOST) NativeButton(stringResource(R.string.meme_line_add), "add", palette) { making.lines += MemeLine(making.lines.maxOf { it.key } + 1); making.chosen = making.lines.lastIndex }
            NativeButton(stringResource(R.string.meme_share), "share", palette, !making.blank && !making.busy, action = making::share)
        }
    }
}

@Composable private fun Slide(name: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String?, palette: NativePalette, change: (Float) -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    val now by rememberUpdatedState(change)
    val span = range.endInclusive - range.start
    BasicText(name, Modifier.widthIn(min = 56.dp).clearAndSetSemantics {}, style = TextStyle(color = palette.text, fontSize = 16.sp))
    Canvas(Modifier.weight(1f).height(48.dp).semantics {
        contentDescription = name; if (unit != null) stateDescription = unit.format(value.roundToInt()); progressBarRangeInfo = ProgressBarRangeInfo(value, range); setProgress { now(it.coerceIn(range)); true }
    }.pointerInput(range) { fun at(x: Float) = now((range.start + span * ((x - 12.dp.toPx()) / (size.width - 24.dp.toPx())).coerceIn(0f, 1f)))
        awaitEachGesture { val down = awaitFirstDown(); if (awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume(); at(c.position.x) } != null) horizontalDrag(down.id) { it.consume(); at(it.position.x) } else if (currentEvent.changes.none { it.pressed || it.isConsumed }) at(down.position.x) } }) {
        val inset = 12.dp.toPx(); val x = inset + (size.width - 2 * inset) * ((value - range.start) / span); val y = size.height / 2
        drawLine(palette.border, Offset(inset, y), Offset(size.width - inset, y), 4.dp.toPx(), StrokeCap.Round)
        drawLine(palette.accent, Offset(inset, y), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
        drawCircle(palette.accent, 11.dp.toPx(), Offset(x, y))
    }
}
