package com.arzumani.hmdroid

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.serialization.json.JsonObject

private data class TreeDrawing(val cards: List<JsonObject>, val points: Map<String, Offset>,
    val descent: List<Pair<String, String>>, val partners: List<Pair<String, String>>)

private fun placePeople(cards: List<JsonObject>): TreeDrawing {
    val people = cards.associateBy { it.word("id")!! }
    fun refs(person: JsonObject, key: String) = person.words(key)
        .filter { it.startsWith("hm://hmtree/person/") }
        .map { it.removePrefix("hm://hmtree/person/") }.filter { it in people && it != person.word("id") }
    val descent = cards.flatMap { person ->
        val id = person.word("id")!!
        refs(person, "parents").map { it to id } + refs(person, "children").map { id to it }
    }.distinct()
    val partners = cards.flatMap { person ->
        val id = person.word("id")!!
        refs(person, "partners").map { if (it < id) it to id else id to it }
    }.distinct()
    val edges = mutableMapOf<String, MutableList<Pair<String, Int>>>()
    fun link(left: String, right: String, delta: Int) {
        edges.getOrPut(left, ::mutableListOf).add(right to delta)
        edges.getOrPut(right, ::mutableListOf).add(left to -delta)
    }
    descent.forEach { (parent, child) -> link(parent, child, 1) }
    partners.forEach { (left, right) -> link(left, right, 0) }
    val level = mutableMapOf<String, Int>()
    for (id in people.keys) {
        if (id in level) continue
        val queue = ArrayDeque<String>()
        level[id] = 0
        queue.add(id)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            edges[current].orEmpty().forEach { (related, delta) ->
                if (related !in level) {
                    level[related] = level.getValue(current) + delta
                    queue.add(related)
                }
            }
        }
    }
    val start = level.values.minOrNull() ?: 0
    val points = level.entries.groupBy { it.value }.flatMap { (row, ids) ->
        ids.mapIndexed { column, entry -> entry.key to Offset(12f + column * 152f, 12f + (row - start) * 116f) }
    }.toMap()
    return TreeDrawing(cards, points, descent, partners)
}

/**
 * The nearest place to [wanted] where half of a person's card can still be seen. The whole tree's outline is not
 * enough: between two branches it is empty. [points] and [card] are pixels at scale 1.
 */
internal fun keepInSight(wanted: Offset, scale: Float, points: Collection<Offset>, card: Size, view: Size): Offset {
    if (points.isEmpty() || view.width <= 0f || view.height <= 0f) return wanted
    fun shift(start: Float, extent: Float, room: Float): Float {
        val seen = minOf(extent, room) / 2f
        return start.coerceIn(seen - extent, room - seen) - start
    }
    return wanted + points.map { point ->
        val at = wanted + point * scale
        Offset(shift(at.x, card.width * scale, view.width), shift(at.y, card.height * scale, view.height))
    }.minBy { it.getDistanceSquared() }
}

@Composable internal fun TreeCanvas(model: NativeViewsModel, palette: NativePalette, rows: List<JsonObject> = model.page.rows, dates: Boolean = true) {
    val drawing = remember(rows) { placePeople(rows) }
    val selectedTree = model.page.filters["tree"]
    var scale by remember(selectedTree) { mutableFloatStateOf(1f) }
    var translation by remember(selectedTree) { mutableStateOf(Offset.Zero) }
    var view by remember { mutableStateOf(Size.Zero) }
    val density = LocalDensity.current.density
    val corners = remember(drawing, density) { drawing.points.values.map { it * density } }
    // Also where it is drawn: a search or a rotation can take away the card that was in sight.
    fun inSight(wanted: Offset) = keepInSight(wanted, scale, corners, Size(138f, 74f) * density, view)
    val transform = rememberTransformableState { centroid, zoom, pan, _ ->
        val next = (scale * zoom).coerceIn(.35f, 3f)
        var wanted = inSight(translation)
        if (centroid.isSpecified) wanted = centroid + (wanted - centroid) * (next / scale)
        scale = next
        translation = inSight(wanted + pan)
    }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { view = it.toSize() }.transformable(transform)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = scale
            scaleY = scale
            val at = inSight(translation)
            translationX = at.x
            translationY = at.y
        }) {
            Canvas(Modifier.fillMaxSize()) {
                for ((parent, child) in drawing.descent) {
                    val from = (drawing.points.getValue(parent) + Offset(69f, 74f)) * density
                    val to = (drawing.points.getValue(child) + Offset(69f, 0f)) * density
                    val mid = (from.y + to.y) / 2f
                    drawLine(palette.muted, from, Offset(from.x, mid), 2.dp.toPx())
                    drawLine(palette.muted, Offset(from.x, mid), Offset(to.x, mid), 2.dp.toPx())
                    drawLine(palette.muted, Offset(to.x, mid), to, 2.dp.toPx())
                }
                for ((left, right) in drawing.partners) {
                    val a = drawing.points.getValue(left)
                    val b = drawing.points.getValue(right)
                    val (l,r) = if (a.x <= b.x) a to b else b to a
                    drawLine(palette.accent, (l + Offset(138f, 37f)) * density, (r + Offset(0f, 37f)) * density, 2.dp.toPx())
                }
            }
            drawing.cards.forEach { card ->
                val id = card.word("id")!!
                val title = model.itemTitle(card)
                val point = drawing.points.getValue(id)
                val shape = RoundedCornerShape(8.dp)
                Column(Modifier.offset(point.x.dp, point.y.dp).requiredSize(138.dp, 74.dp)
                    .background(palette.raised, shape).border(1.dp, palette.border, shape)
                    .clickable(role = Role.Button, enabled = !model.busy) { model.detail(card) }
                    .semantics(mergeDescendants = true) { contentDescription = title }.padding(8.dp)) {
                    AppName(title, palette.text)
                    if (dates) card.word("born")?.let { AppName(EuropeanFormats.dateValue(it), palette.muted) }
                }
            }
        }
    }
}
