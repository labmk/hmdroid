package com.arzumani.hmdroid

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/** When the bars step aside: past the top the title shrinks, a scroll down tucks the sections away until the next
 *  scroll up. A few points either way change nothing, so a resting finger does not make them flicker. In dp. */
internal data class ScrollTuck(val pastTop: Boolean = false, val tucked: Boolean = false, private val turn: Float = 0f) {
    fun settled(offset: Float) = ScrollTuck(offset > TOP, false, maxOf(offset, 0f))
    fun moved(offset: Float): ScrollTuck {
        if (offset <= TOP) return ScrollTuck(turn = maxOf(offset, 0f))
        return if (tucked) maxOf(turn, offset).let { far -> if (offset < far - UP) ScrollTuck(true, false, offset) else ScrollTuck(true, true, far) }
        else minOf(turn, offset).let { near -> if (offset > near + DOWN) ScrollTuck(true, true, offset) else ScrollTuck(true, false, near) }
    }
    private companion object { const val TOP = 40f; const val DOWN = 40f; const val UP = 60f }
}

/** The scroll's effect on the bars, read by the bars alone, so a scrolled row never redraws the page. */
@Stable internal class FloatingState(private val density: Float) : NestedScrollConnection {
    var tuck by mutableStateOf(ScrollTuck()); private set
    private var offset = 0f
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y == 0f && available.y > 0f) { offset = 0f; tuck = ScrollTuck() } // At the top, whatever was counted.
        else if (consumed.y != 0f) { offset = maxOf(0f, offset - consumed.y / density); tuck = tuck.moved(offset) }
        return Offset.Zero
    }
    /** A web page says how far it has scrolled, in dp. */
    fun at(y: Float) { offset = maxOf(0f, y); tuck = tuck.moved(offset) }
    fun atTop() { offset = 0f; tuck = ScrollTuck() }
    fun settle() { tuck = tuck.settled(offset) }
}

/** A screen reader finds the bars by touch, so for it they never step aside. */
@Composable private fun readerOn(): Boolean {
    val manager = LocalContext.current.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    var on by remember { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener); onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** Where each section of an app stands. Kept above the pages, so an item opened and closed changes nothing. */
@Stable internal class BarPlaces(val holder: androidx.compose.runtime.saveable.SaveableStateHolder, private val density: Float) {
    private val states = mutableMapOf<String, FloatingState>()
    fun state(place: String) = states.getOrPut(place) { FloatingState(density) }
    val dates = mutableStateMapOf<String, String?>()
    val heading = mutableStateOf(PhotoHeading.Day)
}
internal val LocalBarPlaces = staticCompositionLocalOf<BarPlaces?> { null }
@Composable internal fun rememberBarPlaces(key: Any): BarPlaces {
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder(); val density = LocalDensity.current.density
    return remember(key) { BarPlaces(holder, density) }
}

/** [count]: what waits there for the person; nothing is drawn at 0. */
internal data class BarSection(val id: String, val title: String, val count: Int = 0) { val shown get() = if (count > 0) "$title $count" else title }
/** One row of a menu. `checked` is a setting; `divided` draws a line above it. */
internal data class BarItem(val title: String, val checked: Boolean? = null, val divided: Boolean = false, val enabled: Boolean = true, val act: () -> Unit)
/** Select mode as the bars draw it: the count is the title, the actions replace the sections. */
internal class BarSelection(val on: Boolean, val count: Int, val all: Boolean, val toggle: () -> Unit, val toggleAll: () -> Unit, val actions: @Composable () -> Unit)
internal class BarSearch(val text: String, val placeholder: String, val change: (String) -> Unit, val submit: () -> Unit = {}, val close: () -> Unit)

/** HMC's mark, the account's menu: what the bars show in every app. Null in a preview. */
internal class BarHost(val home: () -> Unit, /** Scans a paper into the app; null without a scanning app. */ val scan: ((String) -> Unit)? = null, val account: @Composable () -> Unit)
internal val LocalBarHost = staticCompositionLocalOf<BarHost?> { null }

internal val BAR_TOP = 44.dp
internal val BAR_BOTTOM = 50.dp
/** What the content leaves free at rest: the header above, the sections below. */
internal val BAR_HEADER = 62.dp
internal val BAR_FOOTER = 74.dp

@Composable private fun Modifier.barSurface(palette: NativePalette, shape: Shape) =
    background(palette.raised.copy(alpha = .94f), shape).border(1.dp, palette.border, shape).clip(shape)

@Composable internal fun BarButton(label: String, palette: NativePalette, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = BAR_TOP, enabled: Boolean = true,
    state: String? = null, action: () -> Unit, icon: @Composable (Color) -> Unit) {
    // The touch area is 48 dp, whatever is drawn.
    Box(modifier.size(size).barSurface(palette, CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = action)
        .semantics { contentDescription = label; if (state != null) stateDescription = state }, contentAlignment = Alignment.Center) {
        icon(if (enabled) palette.text else palette.muted)
    }
}

/** An action in words, floating. */
@Composable internal fun BarText(text: String, palette: NativePalette, modifier: Modifier = Modifier, enabled: Boolean = true, height: androidx.compose.ui.unit.Dp = BAR_BOTTOM, action: () -> Unit) {
    Box(modifier.heightIn(min = height).barSurface(palette, CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        BasicText(text, style = TextStyle(color = if (enabled) palette.text else palette.muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

/** Three lines, each shorter: the view options. */
@Composable internal fun OptionsGlyph(color: Color) = androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
    listOf(.15f to .2f, .28f to .5f, .4f to .8f).forEach { (inset, y) ->
        drawLine(color, Offset(size.width * inset, size.height * y), Offset(size.width * (1 - inset), size.height * y), 2.dp.toPx(), StrokeCap.Round)
    }
}

@Composable internal fun BackGlyph(color: Color) = androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
    val tip = Offset(size.width * .3f, size.height * .5f)
    listOf(.15f, .85f).forEach { y -> drawLine(color, tip, Offset(size.width * .65f, size.height * y), 2.5.dp.toPx(), StrokeCap.Round) }
}

/** A menu that opens where it was asked for. */
@Composable internal fun BarMenu(items: List<BarItem>, palette: NativePalette, above: Boolean = false, close: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val gap = with(LocalDensity.current) { 56.dp.roundToPx() }
    // As tall as the page allows between the header and the button it opens from.
    val tallest = with(LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() } - 260.dp
    Popup(alignment = if (above) Alignment.BottomEnd else Alignment.TopEnd, offset = IntOffset(0, if (above) -gap else gap), onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        Column(Modifier.widthIn(min = 200.dp, max = 300.dp).heightIn(max = maxOf(200.dp, tallest)).background(palette.raised, shape).border(1.dp, palette.border, shape).verticalScroll(rememberScrollState()).padding(6.dp)) {
            items.forEach { item ->
                if (item.divided) Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(palette.border))
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(if (item.checked == null) Modifier.clickable(enabled = item.enabled, role = Role.Button) { close(); item.act() }
                        else Modifier.semantics { selected = item.checked }.clickable(enabled = item.enabled, role = Role.Checkbox) { close(); item.act() })
                    .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Label(item.title, if (item.enabled) palette.text else palette.muted) }
                    if (item.checked == true) Box(Modifier.clearAndSetSemantics {}) { Label("✓", palette.accent) }
                }
            }
        }
    }
}

/**
 * The bars over a section, on one grid in every app (hmkit design/maui.md):
 *
 *     [HMC] HMFoto            [options] [Select] [account]
 *           date
 *                     [act]                     [corner]
 *     [ Photographs  Places  Albums ]           [Search]
 *
 * A section leaves out what it has no use for, and nothing else moves.
 */
@Composable internal fun FloatingBars(
    palette: NativePalette, state: FloatingState, title: String, subtitle: String, modifier: Modifier = Modifier,
    sections: List<BarSection> = emptyList(), section: String = "", open: (String) -> Unit = {},
    /** Paper with a hairline over text; a shade over pictures and maps. */
    ruled: Boolean = true,
    options: List<BarItem> = emptyList(), filtered: Boolean = false,
    selection: BarSelection? = null, search: BarSearch? = null, openSearch: (() -> Unit)? = null,
    corner: (@Composable () -> Unit)? = null, act: (@Composable () -> Unit)? = null, strip: (@Composable () -> Unit)? = null,
    /** Loading, a failure with its Retry: over the content under the header, so nothing below it moves. */
    notice: (@Composable () -> Unit)? = null,
    /** On a page below a section Back takes the mark's place. */
    back: (() -> Unit)? = null, enabled: Boolean = true, content: @Composable (PaddingValues) -> Unit
) {
    val host = LocalBarHost.current
    val selecting = selection?.on == true
    val tuck = state.tuck.let { if (readerOn()) it.copy(tucked = false) else it }
    val density = LocalDensity.current
    val homeName = if (back != null) stringResource(R.string.back) else "HMC home"
    var header by remember { mutableIntStateOf(0) }
    var footer by remember { mutableIntStateOf(0) }
    if (selecting) BackHandler { selection.toggle() } else if (search != null) BackHandler { search.close() }
    Box(modifier.fillMaxSize().background(palette.background)) {
        // At rest the first and the last row stand clear of the bars.
        val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val top = with(density) { header.toDp() }.coerceAtLeast(status + BAR_HEADER)
        val bottom = with(density) { footer.toDp() }.coerceAtLeast(BAR_FOOTER)
        content(PaddingValues(top = top, bottom = bottom))
        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).onSize { header = it }
            .background(if (ruled) SolidColor(palette.background) else Brush.verticalGradient(0f to palette.background.copy(alpha = .9f), .75f to palette.background.copy(alpha = .7f), 1f to Color.Transparent))
            .blocksTouch(ruled).statusBarsPadding().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.testTagId("bar-home").size(BAR_TOP).barSurface(palette, CircleShape).clickable(enabled = back != null || host != null, role = Role.Button) { if (back != null) back() else host?.home?.invoke() }
                    .semantics { contentDescription = homeName }, contentAlignment = Alignment.Center) {
                    if (back != null) BackGlyph(palette.text) else Image(painterResource(R.drawable.hmc_mark), null, Modifier.size(28.dp))
                }
                Column(Modifier.weight(1f)) {
                    val head = if (selecting) pluralStringResource(R.plurals.bar_selected, selection.count, selection.count) else title
                    if (selecting || ruled || !tuck.pastTop) BarTitle(head, palette)
                    // It grows with the text size, but never past the name above it.
                    BasicText(subtitle, style = TextStyle(color = palette.text, fontSize = with(density) { minOf(14.sp.toDp(), 16.dp).toSp() }, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTagId("bar-context"))
                }
                if (selecting) BarButton(stringResource(if (selection.all) R.string.bar_none else R.string.bar_all), palette, enabled = enabled, action = { selection.toggleAll() }) { SharedIcon("select", it) }
                else if (options.isNotEmpty()) {
                    var shown by remember { mutableStateOf(false) }
                    Box {
                        BarButton(stringResource(R.string.bar_options), palette, Modifier.testTagId("bar-options"), state = if (filtered) stringResource(R.string.bar_filtered) else null, enabled = enabled, action = { shown = true }) { OptionsGlyph(it) }
                        if (filtered) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(10.dp).background(palette.accent, CircleShape))
                        if (shown) BarMenu(options, palette) { shown = false }
                    }
                }
                val word = stringResource(if (selecting) R.string.bar_done else R.string.native_photo_select)
                if (selection != null && (selecting || selectFits(word))) BarText(word, palette, Modifier.testTagId("bar-select"), height = BAR_TOP, enabled = enabled) { selection.toggle() }
                else if (selection != null) BarButton(word, palette, Modifier.testTagId("bar-select"), enabled = enabled, action = { selection.toggle() }) { SharedIcon("check", it) }
                if (!selecting) Box(Modifier.testTagId("bar-account").size(BAR_TOP).barSurface(palette, CircleShape), contentAlignment = Alignment.Center) { host?.account?.invoke() }
            }
            strip?.invoke()
            if (ruled) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        }
        Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).navigationBarsPadding().imePadding().onSize { footer = it }
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            when {
                selecting -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { selection.actions() }
                search != null -> SearchField(search, palette)
                else -> Row(Modifier.fillMaxWidth().heightIn(min = BAR_BOTTOM), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        androidx.compose.animation.AnimatedVisibility(sections.size > 1 && !tuck.tucked, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                            Sections(sections, section, palette, enabled, open)
                        }
                    }
                    if (openSearch != null) BarButton(stringResource(R.string.native_search), palette, Modifier.padding(start = 10.dp).testTagId("bar-search"), size = BAR_BOTTOM, enabled = enabled, action = openSearch) { SharedIcon("search", it) }
                }
            }
        }
        if (notice != null) Box(Modifier.align(Alignment.TopCenter).padding(top = top).fillMaxWidth()) { notice() }
        // Over the content and not measured with the bar: the content does not leave room for them.
        if (!selecting && search == null) {
            val lift = Modifier.navigationBarsPadding().padding(bottom = 12.dp + BAR_BOTTOM + 10.dp)
            if (act != null) Box(Modifier.align(Alignment.BottomCenter).then(lift)) { act() }
            if (corner != null) Box(Modifier.align(Alignment.BottomEnd).then(lift).padding(end = 14.dp)) {
                AnimatedVisibility(!tuck.tucked, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) { corner() }
            }
        }
    }
}

/** One size in every app and state (hmkit design/maui.md, P2): 20 dp, whatever stands beside it and whatever the text size. */
@Composable private fun BarTitle(text: String, palette: NativePalette) = BasicText(text, maxLines = 1, softWrap = false,
    modifier = Modifier.testTagId("bar-title").semantics { heading() }, overflow = TextOverflow.Ellipsis, style = TextStyle(color = palette.text, fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { 20.dp.toSp() }))

/** The word Select, where it leaves a name of nine characters its 114 dp; else its icon. */
@Composable private fun selectFits(word: String): Boolean {
    val density = LocalDensity.current; val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val wide = with(density) { measurer.measure(word, TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), maxLines = 1).size.width.toDp() } + 32.dp
    return with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() } - 28.dp - BAR_TOP * 3 - 32.dp - wide >= 114.dp
}

/** One size for all the words: what fits, 15 dp at most. A pill cannot grow with the text size and still leave room for Search. */
@Composable private fun Sections(sections: List<BarSection>, section: String, palette: NativePalette, enabled: Boolean, open: (String) -> Unit) = BoxWithConstraints {
    val name = stringResource(R.string.bar_sections); val density = LocalDensity.current
    val style = TextStyle(color = palette.text, fontWeight = FontWeight.SemiBold)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val side = if (sections.size > 2) 9.dp else 16.dp
    val size = with(density) {
        val words = sections.sumOf { measurer.measure(it.shown, style.copy(fontSize = 15.dp.toSp()), maxLines = 1, softWrap = false).size.width }
        val room = (maxWidth - 10.dp - side * 2 * sections.size).toPx()
        (15.dp * minOf(1f, room / words)).coerceAtLeast(9.dp).toSp()
    }
    Row(Modifier.testTagId("bar-sections").semantics { contentDescription = name; isTraversalGroup = true }.barSurface(palette, CircleShape).padding(4.dp)) {
        sections.forEach { s ->
            val on = s.id == section
            Box(Modifier.heightIn(min = 42.dp).background(if (on) palette.text.copy(alpha = .16f) else Color.Transparent, CircleShape).clip(CircleShape)
                .semantics { selected = on; contentDescription = s.title; if (s.count > 0) stateDescription = s.count.toString() }.clickable(enabled = enabled, role = Role.Tab) { if (!on) open(s.id) }
                .padding(horizontal = side), contentAlignment = Alignment.Center) {
                BasicText(androidx.compose.ui.text.buildAnnotatedString { append(s.title); if (s.count > 0) { pushStyle(androidx.compose.ui.text.SpanStyle(color = palette.accent)); append(" ${s.count}") } }, maxLines = 1, softWrap = false, style = style.copy(fontSize = size))
            }
        }
    }
}

@Composable private fun SearchField(search: BarSearch, palette: NativePalette) {
    val focus = remember { FocusRequester() }; val manager = LocalFocusManager.current; val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() }; keyboard?.show() }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = BAR_BOTTOM).barSurface(palette, CircleShape).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp).clearAndSetSemantics {}) { SharedIcon("search", palette.muted) }
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (search.text.isEmpty()) BasicText(search.placeholder, style = TextStyle(color = palette.muted, fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
                BasicTextField(search.text, search.change, singleLine = true, textStyle = TextStyle(color = palette.text, fontSize = 16.sp), cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { manager.clearFocus(); keyboard?.hide(); search.submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTagId("bar-search-field").semantics { contentDescription = search.placeholder })
            }
            if (search.text.isNotEmpty()) {
                val clear = stringResource(R.string.native_clear_search)
                Box(Modifier.size(48.dp).clickable(role = Role.Button) { search.change("") }.semantics { contentDescription = clear }, contentAlignment = Alignment.Center) { SharedIcon("close", palette.muted) }
            }
        }
        BarButton(stringResource(R.string.bar_close_search), palette, Modifier.testTagId("bar-search-close"), size = BAR_BOTTOM, action = { manager.clearFocus(); keyboard?.hide(); search.close() }) { SharedIcon("close", it) }
    }
}

private fun Modifier.onSize(report: (Int) -> Unit) = onSizeChanged { report(it.height) }
/** A place the emulator checks find by name, whatever the language. */
internal fun Modifier.testTagId(id: String) = semantics { testTag = id }
/** Paper over a list takes the touches on it; a shade over pictures lets them through. */
private fun Modifier.blocksTouch(on: Boolean) = if (on) pointerInput(Unit) { detectTapGestures {} } else this
