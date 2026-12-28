package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import com.arzumani.hmdroid.sdk.*
import kotlin.math.floor
import kotlin.math.roundToInt

// The charts of HMFin's Accounts and Investments (docs/architecture.md). `Finance` holds the figures and
// labels; this file draws them and answers a finger.

private val NativePalette.dark get() = background.luminance() < .5f
/** HMFin's tokens `--tone-a` to `--tone-e`. */
internal fun NativePalette.tone(index: Int): Color = Color((if (dark) listOf(0xff7fb0f0, 0xffe0a76a, 0xffc0a0ee, 0xff7fceaa, 0xff9aa3b0) else listOf(0xff1a5fb4, 0xffa6570f, 0xff6b3fa0, 0xff337a5b, 0xff5a6270))[index])
internal val NativePalette.good get() = tone(3)
internal val NativePalette.bad get() = Color(if (dark) 0xffff6b5e else 0xffc0281f)
private const val IN = 3
private const val OUT = 0

@Composable internal fun Figure(text: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 16.sp, bold: Boolean = false, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, struck: Boolean = false, underlined: Boolean = false) =
    BasicText(text, modifier, TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align, fontFeatureSettings = "tnum",
        textDecoration = if (struck) TextDecoration.LineThrough else if (underlined) TextDecoration.Underline else null), maxLines = lines, overflow = TextOverflow.Ellipsis)

/** Where a chart's axes leave room, shared by its drawing and its box. */
private class Plot(val left: Float, val top: Float, private val bottom: Float, private val palette: NativePalette, private val measurer: TextMeasurer, private val density: Float) {
    private val style = TextStyle(color = palette.muted, fontSize = 11.sp)
    fun wide(size: Size) = maxOf(size.width - left, 1f)
    fun floor(size: Size) = size.height - bottom
    fun y(size: Size, value: Long, lo: Long, hi: Long) = floor(size) - (floor(size) - top) * (value - lo) / maxOf(hi - lo, 1L)
    fun DrawScope.grid(ticks: List<Long>, lo: Long, hi: Long) = ticks.forEach { tick ->
        val y = y(size, tick, lo, hi)
        drawLine(if (tick == 0L) palette.muted else palette.border, Offset(left, y), Offset(size.width, y), density)
        val text = measurer.measure(Finance.axis(tick), style)
        drawText(text, topLeft = Offset(left - 6 * density - text.size.width, y - text.size.height / 2f))
    }
    /** The words under the axis; one that would touch the word before it is left out. */
    fun DrawScope.axis(words: List<Pair<Float, String>>, centred: Boolean) {
        var end = Float.NEGATIVE_INFINITY
        words.filter { it.second.isNotEmpty() }.forEach { (x, word) ->
            val text = measurer.measure(word, style); val start = if (centred) x - text.size.width / 2f else x
            if (start > end + 3 * density && start + text.size.width <= size.width + density) {
                drawText(text, topLeft = Offset(start, size.height - text.size.height)); end = start + text.size.width
            }
        }
    }
}
@Composable private fun plot(ticks: List<Long>, palette: NativePalette): Plot {
    val measurer = rememberTextMeasurer(); val density = LocalDensity.current
    return remember(ticks, palette, density, measurer) { with(density) {
        val widest = ticks.maxOfOrNull { measurer.measure(Finance.axis(it), TextStyle(fontSize = 11.sp)).size.width } ?: 0
        Plot(widest + 8.dp.toPx(), 10.dp.toPx(), 11.sp.toPx() * 1.4f + 6.dp.toPx(), palette, measurer, density.density)
    } }
}
/** A tap, or a finger sliding sideways, gives its place. A finger moving up or down scrolls the page. */
private fun Modifier.chartTouch(key: Any, at: (Float, Float) -> Unit) = pointerInput(key) { detectTapGestures { at(it.x, size.width.toFloat()) } }
    .pointerInput(key) { detectHorizontalDragGestures(onDragStart = { at(it.x, size.width.toFloat()) }) { change, _ -> change.consume(); at(change.position.x, size.width.toFloat()) } }

/** Balances or depot values as step lines, dotted where no statement covers the days. */
@Composable internal fun FinanceLines(chart: Finance.StepChart, what: String, board: FinanceBoard, lang: String, palette: NativePalette) {
    val plot = plot(chart.ticks, palette)
    val at = board.cross?.takeIf { !it.bars }?.at?.coerceIn(0, chart.days)
    fun put(day: Int) { board.cross = FinanceCross(false, day.coerceIn(0, chart.days)) }
    val spoken = (at ?: chart.days).let { day -> (listOf(Finance.text(chart.from.plusDays(day.toLong()))) + chart.lines.mapNotNull { line ->
        line.value(day)?.let { line.name + " " + Finance.money(it) + if (line.open(day)) ", " + FinanceWord.NO_STATEMENT.text(lang) else "" }
    }).joinToString(", ") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(230.dp).zIndex(1f)) {
            val width = maxWidth
            Canvas(Modifier.fillMaxSize().chartTouch(chart) { x, wide -> put(((x - plot.left) / maxOf(wide - plot.left, 1f) * chart.days).roundToInt()) }
                .semantics {
                    contentDescription = what; stateDescription = spoken
                    progressBarRangeInfo = ProgressBarRangeInfo((at ?: chart.days).toFloat(), 0f..chart.days.toFloat())
                    setProgress { put(it.roundToInt()); true }
                }) {
                with(plot) {
                    fun x(day: Int) = left + wide(size) * day / chart.days
                    grid(chart.ticks, chart.lo, chart.hi)
                    chart.years.forEach { drawLine(palette.border, Offset(x(it), top), Offset(x(it), floor(size)), density) }
                    axis(chart.marks.map { x(it.first) to it.second }, centred = false)
                    chart.lines.forEach { line -> line.runs(chart.days).forEach { run ->
                        val path = Path().apply { run.points.forEachIndexed { i, p -> val y = y(size, p.cents, chart.lo, chart.hi); if (i == 0) moveTo(x(p.day), y) else lineTo(x(p.day), y) } }
                        drawPath(path, palette.tone(line.tone), style = Stroke((if (chart.days > 1100) 1 else 2) * density, cap = StrokeCap.Round, join = StrokeJoin.Round,
                            pathEffect = if (run.dotted) PathEffect.dashPathEffect(floatArrayOf(density, 5 * density)) else null))
                    } }
                    if (at != null) {
                        drawLine(palette.muted, Offset(x(at), top), Offset(x(at), floor(size)), density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * density, 3 * density)))
                        chart.lines.forEach { line -> line.value(at)?.let { value ->
                            val dot = Offset(x(at), y(size, value, chart.lo, chart.hi))
                            drawCircle(palette.background, 5.5f * density, dot); drawCircle(palette.tone(line.tone), 4 * density, dot)
                        } }
                    }
                }
            }
            if (at != null) {
                val left = with(LocalDensity.current) { plot.left.toDp() }
                FinanceBox(left + (width - left) * (at.toFloat() / chart.days), width, Finance.text(chart.from.plusDays(at.toLong())), palette) {
                    chart.lines.forEach { line -> line.value(at)?.let { value ->
                        BoxRow(line.tone, line.name, Finance.money(value), palette, note = if (line.open(at)) FinanceWord.NO_STATEMENT.text(lang) else null)
                    } }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            chart.lines.forEach { line -> Legend(line.tone, line.name, Finance.money(line.last), palette) }
            if (chart.dotted) Figure(FinanceWord.DOTTED.text(lang), palette.muted, size = 13.sp)
        }
    }
}

/** Money in and out as pairs of bars, out drawn upward too: heights are compared, not signs. */
@Composable internal fun FinanceBars(chart: Finance.FlowChart, board: FinanceBoard, lang: String, palette: NativePalette, bookings: (Finance.Bar, String) -> Unit) {
    fun word(word: FinanceWord) = word.text(lang)
    val plot = plot(chart.ticks, palette); val count = chart.bars.size
    val at = board.cross?.takeIf { it.bars }?.at?.coerceIn(0, count - 1)
    fun put(index: Int) { board.cross = FinanceCross(true, index.coerceIn(0, count - 1)) }
    val spoken = chart.bars[at ?: (count - 1)].let { "${it.name}, ${word(FinanceWord.MONEY_IN)} ${Finance.money(it.moneyIn)}, ${word(FinanceWord.MONEY_OUT)} ${Finance.money(it.moneyOut)}, ${word(FinanceWord.LEFT)} ${Finance.money(it.left)}" }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(230.dp).zIndex(1f)) {
            val width = maxWidth
            Canvas(Modifier.fillMaxSize().chartTouch(chart) { x, wide -> put(floor((x - plot.left) / (maxOf(wide - plot.left, 1f) / count)).toInt()) }
                .semantics {
                    contentDescription = word(FinanceWord.IN_AND_OUT); stateDescription = spoken
                    progressBarRangeInfo = ProgressBarRangeInfo((at ?: (count - 1)).toFloat(), 0f..maxOf(count - 1, 1).toFloat())
                    setProgress { put(it.roundToInt()); true }
                }) {
                with(plot) {
                    val slot = wide(size) / count
                    if (at != null) drawRect(palette.text.copy(alpha = .07f), Offset(left + at * slot, top), Size(slot, floor(size) - top))
                    grid(chart.ticks, 0, chart.top)
                    chart.bars.forEachIndexed { i, bar -> listOf(bar.moneyIn to IN, bar.moneyOut to OUT).forEachIndexed { j, (value, tone) ->
                        if (value > 0) { val y = y(size, value, 0, chart.top); drawRect(palette.tone(tone), Offset(left + i * slot + slot * (.12f + .38f * j), y), Size(slot * .36f, floor(size) - y)) }
                    } }
                    axis(chart.bars.mapIndexed { i, bar -> left + (i + .5f) * slot to bar.axis }, centred = true)
                }
            }
            if (at != null) {
                val left = with(LocalDensity.current) { plot.left.toDp() }; val bar = chart.bars[at]
                FinanceBox(left + (width - left) * ((at + .5f) / count), width, bar.name, palette) {
                    BoxRow(IN, word(FinanceWord.MONEY_IN), Finance.money(bar.moneyIn), palette, open = if (bar.moneyIn != 0L) ({ bookings(bar, "in") }) else null)
                    BoxRow(OUT, word(FinanceWord.MONEY_OUT), Finance.money(bar.moneyOut), palette, open = if (bar.moneyOut != 0L) ({ bookings(bar, "out") }) else null)
                    BoxRow(null, word(FinanceWord.LEFT), Finance.money(bar.left), palette)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Legend(IN, word(FinanceWord.MONEY_IN), null, palette); Legend(OUT, word(FinanceWord.MONEY_OUT), null, palette)
            if (chart.grain == Finance.Grain.QUARTER) Figure(word(FinanceWord.PER_QUARTER), palette.muted, size = 13.sp)
            if (chart.grain == Finance.Grain.YEAR) Figure(word(FinanceWord.PER_YEAR_BARS), palette.muted, size = 13.sp)
        }
        FinanceFold("figures", word(FinanceWord.FIGURES), null, board, palette) {
            chart.bars.forEach { bar ->
                Figure(bar.name, palette.text, Modifier.padding(top = 8.dp), 15.sp, bold = true)
                FigureRow(word(FinanceWord.MONEY_IN), Finance.money(bar.moneyIn), palette, if (bar.moneyIn != 0L) ({ bookings(bar, "in") }) else null)
                FigureRow(word(FinanceWord.MONEY_OUT), Finance.money(bar.moneyOut), palette, if (bar.moneyOut != 0L) ({ bookings(bar, "out") }) else null)
                FigureRow(word(FinanceWord.LEFT), Finance.money(bar.left, plus = true), palette)
            }
        }
    }
}

/** A name and its figure on one line, or under each other when the text is too large for that. */
@Composable internal fun FigureRow(name: String, value: String, palette: NativePalette, open: (() -> Unit)? = null) = FlowRow(
    (if (open != null) Modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp) else Modifier.heightIn(min = 30.dp)).fillMaxWidth().semantics(mergeDescendants = true) {},
    horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
    Figure(name, palette.muted, Modifier.padding(end = 8.dp), 15.sp); Figure(value, palette.text, size = 15.sp, underlined = open != null)
}
@Composable internal fun FinanceFold(id: String, title: String, count: String?, board: FinanceBoard, palette: NativePalette, attention: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val open = board.folds[id] == true; fun turn() { board.folds[id] = !open }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = ::turn).semantics(mergeDescendants = true) { if (open) collapse { turn(); true } else expand { turn(); true } }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Figure(if (open) "⌄" else "›", palette.muted, Modifier.width(16.dp).clearAndSetSemantics {}, 18.sp, align = TextAlign.Center)
            Figure(title, palette.text, Modifier.weight(1f), bold = true)
            if (attention != null) Box(Modifier.size(10.dp).background(palette.bad, RoundedCornerShape(5.dp)).semantics { contentDescription = attention })
            if (count != null) Figure(count, if (attention == null) palette.muted else palette.bad)
        }
        if (open) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
    }
}

@Composable private fun Swatch(tone: Int?, palette: NativePalette) = Box(Modifier.size(10.dp).background(if (tone == null) Color.Transparent else palette.tone(tone), RoundedCornerShape(2.dp)))
@Composable private fun Legend(tone: Int, name: String, value: String?, palette: NativePalette) = Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
    Swatch(tone, palette); Figure(name, palette.muted, size = 13.sp); if (value != null) Figure(value, palette.text, size = 13.sp)
}

/** The values beside the line, on the side with more room. */
@Composable private fun FinanceBox(x: Dp, width: Dp, title: String, palette: NativePalette, rows: @Composable ColumnScope.() -> Unit) {
    val before = x > width / 2
    Box(Modifier.offset(x = if (before) 0.dp else x + 12.dp).width(maxOf((if (before) x else width - x) - 12.dp, 0.dp)).wrapContentHeight(Alignment.Top, unbounded = true), contentAlignment = if (before) Alignment.TopEnd else Alignment.TopStart) {
        Column(Modifier.background(palette.raised, RoundedCornerShape(8.dp)).border(1.dp, palette.muted, RoundedCornerShape(8.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Figure(title, palette.text, size = 13.sp, bold = true); rows()
        }
    }
}
@Composable private fun BoxRow(tone: Int?, name: String, value: String, palette: NativePalette, note: String? = null, open: (() -> Unit)? = null) {
    val large = LocalConfiguration.current.fontScale > 1.3f
    Column((if (open != null) Modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp) else Modifier).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Swatch(tone, palette); Figure(name, palette.muted, Modifier.weight(1f, fill = false), 13.sp, lines = 1)
            if (!large) Figure(value, palette.text, size = 13.sp, lines = 1, underlined = open != null)
        }
        if (large) Figure(value, palette.text, size = 13.sp, underlined = open != null)
        if (note != null) Figure(note, palette.muted, Modifier.padding(start = 16.dp), 13.sp)
    }
}
