package com.arzumani.hmdroid

import android.graphics.Bitmap
import android.widget.ProgressBar
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@Composable internal fun FailedMediaReview(model: SessionModel, ink: Color, muted: Color, accent: Color, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<UploadRow?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    val back = {
        if (selected == null) close()
        else { selected = null; preview = null; unavailable = false }
    }
    BackHandler(onBack = back)
    val rows = model.uploadRows
    val current = selected
    val label = stringResource(R.string.upload_failure_filename)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Action(stringResource(if (current == null) R.string.upload_title else R.string.upload_review_failed_media), accent, action = back) }
        if (current == null) {
            item {
                Label(stringResource(R.string.upload_review_failed_media), ink)
                BasicTextField(query, { query = it.take(200) }, modifier = Modifier.fillMaxWidth()
                    .semantics { contentDescription = label }.border(1.dp, muted).padding(10.dp),
                    textStyle = TextStyle(color = ink, fontSize = 16.sp), cursorBrush = SolidColor(accent), singleLine = true,
                    decorationBox = { field -> Box { if (query.isEmpty()) Label(label, muted); field() } })
            }
            val failures = rows.filter { it.canReviewMedia && it.name.contains(query.trim(), ignoreCase = true) }
            if (failures.isEmpty()) item { Label(stringResource(R.string.upload_failed_media_empty), muted) }
            items(failures, key = { it.id }) { row ->
                Action(row.name, ink, !model.busy) { selected = row; preview = null; unavailable = false }
            }
        } else {
            item {
                Label(current.name, ink)
                val attempt = rows.firstOrNull { it.compatibleParent == current.id }
                val root = rows.firstOrNull { it.id == current.id && it.canReviewMedia }
                if (root == null && attempt?.state == "sent") {
                    Label(stringResource(R.string.upload_compatible_delivered), muted)
                } else if (root != null) {
                    val waiting = current.id in model.compatibleWaitingRoots || rows.any { it.compatibleParent == current.id && it.state in setOf("queued", "sending", "confirming") }
                    if (waiting) {
                        Label(stringResource(R.string.upload_compatible_sending), muted)
                        val progress = attempt?.takeIf { it.state == "sending" && it.bytes > 0 }
                            ?.let { (100.0 * it.progress / it.bytes).toInt().coerceIn(0, 100) }
                        CopyProgress(progress)
                    } else if (attempt?.state == "failed") Label(stringResource(R.string.upload_compatible_failed), muted)
                    if (model.busy && !waiting) CopyProgress(null)
                    Action(stringResource(R.string.upload_preview_original), accent, !model.busy) {
                        model.previewFailedMedia(current.id) { image ->
                            if (selected?.id == current.id) { preview = image; unavailable = image == null }
                            else image?.recycle()
                        }
                    }
                    preview?.let { image ->
                        Image(image.asImageBitmap(), stringResource(R.string.upload_exact_preview),
                            Modifier.fillMaxWidth().heightIn(max = 320.dp))
                    }
                    if (unavailable) Label(stringResource(R.string.upload_original_missing), muted)
                    Action(stringResource(R.string.upload_retry), accent, !model.busy && !waiting) { model.retryUploads(current.id) }
                    if (root.canConvertMedia) {
                        Action(stringResource(R.string.upload_send_compatible), accent, !model.busy && !waiting) { model.sendCompatibleCopy(current.id) }
                    }
                }
            }
        }
    }
}

@Composable private fun CopyProgress(percent: Int?) {
    AndroidView(factory = { ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal) },
        modifier = Modifier.fillMaxWidth().height(8.dp),
        update = { bar ->
            bar.isIndeterminate = percent == null
            if (percent != null) bar.progress = percent
        })
}
