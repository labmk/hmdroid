package com.arzumani.hmdroid

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

internal data class PhotoFinding(val id: Long, val uri: String, val kind: String, val confidence: Double, val review: Boolean, val correctable: Boolean, val auto: Boolean)
internal data class PhotoFindings(val state: String, val rows: List<PhotoFinding>, val next: String?)

/** Proposed and accepted corrections of the person's photographs. Rejecting an accepted one takes it back. */
@Composable internal fun PhotoCorrectionScreen(model: SessionModel, ink: Color, muted: Color, accent: Color, apply: () -> Unit, close: () -> Unit) {
    var selected by remember { mutableStateOf<PhotoFinding?>(null) }
    var after by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    var threshold by remember { mutableIntStateOf(95) }
    var confirming by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    val back = { if (confirming) confirming = false else if (selected != null) selected = null else close() }
    BackHandler(onBack = back)
    LaunchedEffect(Unit) { model.loadPhotoFindings("proposed") }
    val current = selected
    LaunchedEffect(current?.id, after) {
        picture = null
        if (current != null) model.photoFindingPreview(current.id, after) { image -> if (selected?.id == current.id) { picture = image; if (after && image != null) seen = true } }
    }
    val found = model.photoFindings
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Action(stringResource(if (current == null) R.string.upload_title else R.string.photo_corrections), accent, action = back) }
        if (current != null) item {
            Label(kindName(current.kind) + " · " + stringResource(R.string.photo_correction_confidence, (current.confidence * 100).toInt()), ink)
            Label(eligibility(current), muted)
            Action(stringResource(R.string.photo_correction_before) + if (!after) " ✓" else "", accent) { after = false }
            if (current.correctable) Action(stringResource(R.string.photo_correction_after) + if (after) " ✓" else "", accent) { after = true }
            picture?.let { Image(it.asImageBitmap(), stringResource(if (after) R.string.photo_correction_after else R.string.photo_correction_before), Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp)) }
            // Nobody accepts a change they have not looked at.
            if (current.correctable && found?.state == "proposed") Action(stringResource(R.string.photo_correction_accept), if (seen) accent else muted, seen && !model.busy) { model.decidePhotoFinding(current.id, true) { selected = null } }
            Action(stringResource(if (found?.state == "accepted") R.string.photo_correction_undo else R.string.photo_correction_reject), accent, !model.busy) { model.decidePhotoFinding(current.id, false) { selected = null } }
        } else {
            item {
                Label(stringResource(R.string.photo_corrections), ink)
                for ((state, name) in listOf("proposed" to R.string.photo_correction_proposed, "accepted" to R.string.photo_correction_accepted))
                    Action(stringResource(name) + if (found?.state == state) " ✓" else "", accent, !model.busy) { confirming = false; model.loadPhotoFindings(state) }
                if (model.photoCorrectionsWaiting > 0) Action(stringResource(R.string.photo_correction_apply, model.photoCorrectionsWaiting), accent, !model.busy, apply)
                if (model.photoCorrectionMessage.isNotEmpty()) Label(model.photoCorrectionMessage, muted)
                if (found?.state == "proposed" && found.rows.any { it.auto }) {
                    if (confirming) {
                        Label(stringResource(R.string.photo_correction_bulk_question, threshold), ink)
                        Action(stringResource(R.string.photo_correction_bulk_confirm), accent, !model.busy) { confirming = false; model.acceptPhotoFindings(threshold) }
                        Action(stringResource(R.string.cancel), accent) { confirming = false }
                    } else {
                        Action(stringResource(R.string.photo_correction_threshold, threshold), accent) { val steps = listOf(95, 99, 80, 90); threshold = steps[(steps.indexOf(threshold) + 1) % steps.size] }
                        Action(stringResource(R.string.photo_correction_bulk, threshold), accent, !model.busy) { confirming = true }
                    }
                }
                if (found != null && found.rows.isEmpty()) Label(stringResource(R.string.photo_correction_none), muted)
            }
            items(found?.rows.orEmpty(), key = { it.id }) { row ->
                Column(Modifier.fillMaxWidth()) {
                    Action(kindName(row.kind) + " · " + row.uri.substringAfterLast('/') + " · " + (row.confidence * 100).toInt() + "%", ink, !model.busy) { selected = row; after = false; seen = false }
                    Label(eligibility(row), muted)
                }
            }
            if (found?.next != null) item { Action(stringResource(R.string.photo_correction_more), accent, !model.busy) { model.loadPhotoFindings(found.state, more = true) } }
        }
    }
}

@Composable private fun kindName(kind: String) = when (kind) {
    "dust" -> stringResource(R.string.photo_correction_dust)
    "scratch" -> stringResource(R.string.photo_correction_scratch)
    "glare" -> stringResource(R.string.photo_correction_glare)
    else -> kind
}
@Composable private fun eligibility(row: PhotoFinding) = stringResource(when {
    !row.correctable -> R.string.photo_correction_no_fix
    row.review -> R.string.photo_correction_individual
    row.auto -> R.string.photo_correction_eligible
    else -> R.string.photo_correction_single
})
