package com.arzumani.hmdroid

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What a width in days settles at: 1, 3 or 7. Past a week there is no number of days, but a month. */
internal fun settledSpan(span: Float): Int? = when { span > 7.9f -> null; span < 1.75f -> 1; span < 4.6f -> 3; else -> 7 }

/**
 * One strip of days. [left] is the first visible day, counted from [base], and [span] how many are visible; both are
 * fractions while a finger moves them. Reading [left] only where the days are placed keeps a swipe free of recomposition.
 */
@Stable internal class StripState(start: LocalDate, days: Int, private val scope: CoroutineScope, private val rest: (LocalDate, Int?) -> Unit) {
    private val base = start.toEpochDay()
    private val leftValue = Animatable(0f)
    private val spanValue = Animatable(days.toFloat())
    var width by mutableIntStateOf(1) // Of the days alone, without the hours beside them.
    val left get() = leftValue.value
    val span get() = spanValue.value
    private var running: Job? = null
    val moving get() = running?.isActive == true

    /** The days to draw: those in sight and one beside them on each side. */
    val range by derivedStateOf { (base + floor(left).toLong() - 1)..(base + ceil(left + span).toLong()) }
    /** The days in sight once the strip comes to rest here. */
    val visible: LongRange by derivedStateOf { val from = base + Math.round(left).toLong(); from..(from + maxOf(1, Math.round(span)) - 1) }
    val first: LocalDate get() = LocalDate.ofEpochDay(visible.first)
    fun offset(day: Long, columnWidth: Float) = (day - base - left) * columnWidth
    fun day(x: Float): LocalDate = LocalDate.ofEpochDay(base + floor(left + x / (width / span)).toLong())

    fun drag(pixels: Float) { running?.cancel(); running = scope.launch { leftValue.snapTo(left - pixels / (width / span)) } }
    /** Runs on as a list does, and comes to rest at the start of a day. */
    fun fling(velocity: Float, decay: DecayAnimationSpec<Float>) = move {
        val speed = -velocity / (width / span)
        val target = decay.calculateTargetValue(left, speed).coerceIn(left - 2.5f * span, left + 2.5f * span).roundToInt().toFloat()
        leftValue.animateTo(target, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy), speed)
        rest(first, span.roundToInt())
    }
    fun go(day: LocalDate, days: Int, jump: Boolean = false) = move {
        val to = (day.toEpochDay() - base).toFloat()
        // Far away there is nothing to see on the way there.
        if (jump || abs(to - left) > 40) { spanValue.snapTo(days.toFloat()); leftValue.snapTo(to) }
        else { launch { spanValue.animateTo(days.toFloat(), tween(280)) }; leftValue.animateTo(to, tween(280)) }
    }
    /** The day under the fingers stays under them while the width changes. */
    fun zoom(factor: Float, x: Float) {
        val next = (span / factor).coerceIn(.8f, 9f); val at = (x / width).coerceIn(0f, 1f)
        val to = left + at * (span - next)
        running?.cancel(); running = scope.launch { spanValue.snapTo(next); leftValue.snapTo(to) }
    }
    fun settle(x: Float) = move {
        val days = settledSpan(span)
        if (days == null) { rest(day(x), null); return@move }
        val at = (x / width).coerceIn(0f, 1f); val to = (left + at * (span - days)).roundToInt().toFloat()
        launch { spanValue.animateTo(days.toFloat(), tween(220)) }
        leftValue.animateTo(to, tween(220))
        rest(LocalDate.ofEpochDay(base + to.toLong()), days)
    }
    private fun move(work: suspend CoroutineScope.() -> Unit) { running?.cancel(); running = scope.launch(block = work) }
}

/** One finger moves the days, two change how many there are. The second finger ends every other gesture on the strip. */
@Composable internal fun Modifier.stripGestures(state: StripState, inset: Float): Modifier {
    val decay = androidx.compose.animation.rememberSplineBasedDecay<Float>()
    return pointerInput(state, inset) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var pinching = false; var center = 0f
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) { pinching = true; center = event.calculateCentroid().x - inset; state.zoom(event.calculateZoom(), center) }
                if (pinching) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (pinching) state.settle(center)
        }
    }.draggable(rememberDraggableState(state::drag), Orientation.Horizontal, onDragStopped = { state.fling(it, decay) })
}

/** The strip's days side by side; the dates, the whole days and the hours are three of these on one state. */
@Composable internal fun DayRow(state: StripState, modifier: Modifier = Modifier, cell: @Composable (LocalDate) -> Unit) {
    val range = state.range
    Layout(content = { range.forEach { day -> key(day) { Box { cell(LocalDate.ofEpochDay(day)) } } } }, modifier = modifier.fillMaxWidth().clipToBounds()) { days, limits ->
        state.width = limits.maxWidth.coerceAtLeast(1)
        val column = limits.maxWidth / state.span
        val placed = days.map { it.measure(Constraints(minWidth = column.roundToInt(), maxWidth = column.roundToInt(), minHeight = limits.minHeight, maxHeight = limits.maxHeight)) }
        layout(limits.maxWidth, (placed.maxOfOrNull { it.height } ?: 0).coerceAtLeast(limits.minHeight)) {
            placed.forEachIndexed { at, it -> it.place(state.offset(range.first + at, column).roundToInt(), 0) }
        }
    }
}
