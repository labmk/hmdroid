package com.arzumani.hmdroid

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal enum class PhotoHeading(val label: Int) {
    Day(R.string.native_by_day), Month(R.string.native_by_month), None(R.string.native_no_headings);

    fun key(date: String?): String? = date?.take(if (this == Month) 7 else 10)

    fun title(key: String, locale: Locale): String = runCatching {
        when (key.length) {
            10 -> EuropeanFormats.longDate(LocalDate.parse(key), locale)
            7 -> YearMonth.parse(key).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            else -> key
        }
    }.getOrDefault(key)
}

@Composable
internal fun PhotoViewer(model: NativeViewsModel, path: String) {
    val siblings = model.photoSiblings
    val id = model.page.item?.word("id")
    val index = siblings.indexOfFirst { it.word("id") == id }
    val previous = stringResource(R.string.native_previous_photo)
    val next = stringResource(R.string.native_next_photo)
    val preview = stringResource(R.string.native_photo_preview)
    val actions = buildList {
        if (index > 0) add(CustomAccessibilityAction(previous) { model.stepPhoto(-1); true })
        if (index >= 0 && index + 1 < siblings.size) add(CustomAccessibilityAction(next) { model.stepPhoto(1); true })
    }
    Box(Modifier.fillMaxWidth().semantics { contentDescription = preview; customActions = actions }
        .pointerInput(id) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragEnd = { if (abs(distance) > 48.dp.toPx()) model.stepPhoto(if (distance < 0) 1 else -1) }
            ) { _, amount -> distance += amount }
        }) {
        key(id, path) { NativePicture(model, path, false, detail = true) }
    }
}

@Composable
internal fun MemeDraw(model: NativeViewsModel, palette: NativePalette, modifier: Modifier) {
    val item = model.drawnMeme
    val thumb = model.field("thumb")?.let { item?.word(it) }
    val preview = model.entity["list"]?.jsonObject?.word("preview")?.let { item?.word(it) }
    val picture = preview ?: thumb
    val details = stringResource(R.string.attention_details)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item != null && picture != null) {
                val title = model.itemTitle(item)
                val id = item.word("id")
                Label(title, palette.text)
                key(id, picture) {
                    NativePicture(model, picture, square = false, detail = true, modifier = Modifier
                        .clickable(enabled = !model.busy, role = Role.Button, onClickLabel = details) { model.detail(item) }
                        .semantics { contentDescription = title }
                        .pointerInput(id) {
                            var distance = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { distance = 0f },
                                onDragEnd = {
                                    if (distance < -48.dp.toPx()) model.drawMeme()
                                    if (distance > 48.dp.toPx()) model.previousMeme()
                                }
                            ) { _, amount -> distance += amount }
                        })
                }
            } else if (!model.busy && model.error == null) {
                Label(stringResource(R.string.native_nothing_to_draw), palette.muted)
            }
        }
    }
}
