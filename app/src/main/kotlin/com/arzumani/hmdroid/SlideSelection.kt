package com.arzumani.hmdroid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What is picked when a slide that began at [anchor] has reached [end]: the run between them over what was picked before. */
internal fun slideRun(order: List<String>, before: Set<String>, anchor: String, end: String): Set<String> {
    val from = order.indexOf(anchor); val to = order.indexOf(end)
    if (from < 0 || to < 0) return before
    val run = order.subList(minOf(from, to), maxOf(from, to) + 1)
    return if (anchor in before) before - run.toSet() else before + run
}

/** In select mode one finger picks every item it passes: sideways from a tile, or down from the left edge of a list. */
@Composable internal fun Modifier.slideSelection(model: NativeViewsModel, grid: LazyStaggeredGridState, gallery: Boolean): Modifier {
    if (!model.selecting) return this
    val scope = rememberCoroutineScope(); val haptics = LocalHapticFeedback.current
    return pointerInput(model, grid, gallery) {
        fun hit(point: Offset): String? {
            val y = point.y + grid.layoutInfo.viewportStartOffset
            return grid.layoutInfo.visibleItemsInfo.firstOrNull { item -> (item.key as? String)?.startsWith("item:") == true &&
                point.x >= item.offset.x && point.x < item.offset.x + item.size.width && y >= item.offset.y && y < item.offset.y + item.size.height
            }?.let { (it.key as String).removePrefix("item:") }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val anchor = hit(down.position) ?: return@awaitEachGesture
            if (!gallery && down.position.x > 56.dp.toPx()) return@awaitEachGesture
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull()?.takeIf { it.pressed } ?: return@awaitEachGesture
                val moved = change.position - down.position
                val along = abs(if (gallery) moved.x else moved.y); val across = abs(if (gallery) moved.y else moved.x)
                if (across > viewConfiguration.touchSlop && across >= along) return@awaitEachGesture // A scroll, or the back swipe.
                if (along > viewConfiguration.touchSlop) { change.consume(); break }
            }
            val before = model.selection
            var point = down.position; var end: String? = null
            fun update() { hit(point)?.takeIf { it != end }?.let { id ->
                end = id; model.pick(slideRun(model.page.rows.mapNotNull { it.word("id") }, before, anchor, id))
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            } }
            update()
            val edge = scope.launch { while (isActive) {
                val near = 72.dp.toPx(); val height = size.height
                val step = when { point.y < near -> point.y - near; point.y > height - near -> point.y - (height - near); else -> 0f }
                if (step != 0f && grid.scrollBy((step / 4).coerceIn(-near / 4, near / 4)) != 0f) update()
                delay(16)
            } }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed || event.changes.size > 1) { event.changes.forEach { it.consume() }; break }
                    change.consume(); point = change.position; update()
                }
            } finally { edge.cancel() }
        }
    }
}
