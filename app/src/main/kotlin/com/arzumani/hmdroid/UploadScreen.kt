package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable internal fun UploadScreen(model: SessionModel, chooseFiles: () -> Unit, chooseMedia: () -> Unit,
    requestMedia: () -> Unit, finish: (() -> Unit)? = null, reviewDeviceDeletes: () -> Unit = {}, freeUpSpace: () -> Unit = {}, applyCorrections: () -> Unit = {}) {
    val dark = isSystemInDarkTheme()
    val text = Color(if (dark) 0xffe8e8e8 else 0xff191919)
    val muted = Color(if (dark) 0xffbdbdbd else 0xff4d4d4d)
    val accent = Color(if (dark) 0xffff6a4d else 0xffc43417)
    if (model.user.isEmpty()) {
        Label(stringResource(R.string.upload_connect), muted)
        return
    }
    val rows = model.uploadRows.filterNot { it.state == "recovered" }
    val count = rows.count { it.state == "failed" }
    LaunchedEffect(model) { while (true) { model.refreshUploads(); delay(500) } }
    LaunchedEffect(model, finish == null) {
        if (finish == null) while (true) {
            model.refreshUploadDelivery()
            model.refreshDeviceDeletes()
            delay(15_000)
        }
    }
    if (finish == null && model.photoSetup) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(stringResource(R.string.photo_setup_title), text)
            Label(stringResource(R.string.photo_setup_explanation), muted)
            Action(stringResource(R.string.photo_setup_upload_only), accent, !model.busy) { model.beginMediaSync(uploadOnly = true) }
            Action(stringResource(R.string.photo_setup_review), accent, !model.busy) { model.cancelPhotoSetup(); model.openPhotoSync() }
            Action(stringResource(R.string.cancel), accent, !model.busy) { model.cancelPhotoSetup() }
        }
        return
    }
    var reviewFailures by remember { mutableStateOf(false) }
    if (reviewFailures) {
        FailedMediaReview(model, text, muted, accent) { reviewFailures = false }
        return
    }
    var reviewCorrections by remember { mutableStateOf(false) }
    if (reviewCorrections) {
        PhotoCorrectionScreen(model, text, muted, accent, applyCorrections) { reviewCorrections = false }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.upload_title), text)
        Label("${model.user} · ${model.origin.host}", muted)
        Label(if (model.uploadSync) stringResource(R.string.media_sync_on) else stringResource(R.string.uploads_off), muted)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // What failed waits for the person, so it stands before everything else.
            if (count > 0 && finish == null) {
                item(key = "failed") { Column {
                    Action(stringResource(R.string.upload_resend, count), accent, !model.busy) { model.retryUploads() }
                    if (rows.any(UploadRow::canReviewMedia)) Action(stringResource(R.string.upload_review_failed_media), accent, !model.busy) {
                        reviewFailures = true
                    }
                    Action(stringResource(R.string.upload_remove_failed), accent, !model.busy) { model.removeFailedUploads() }
                } }
                items(rows.filter { it.state == "failed" }, key = { it.id }) { UploadLine(model, it, text, muted, accent, true) }
            }
            item {
                Label(stringResource(R.string.upload_explanation), muted)
                if (model.uploadMessage.isNotEmpty()) Label(model.uploadMessage, muted)
                if (model.resendUnavailable.isNotEmpty()) {
                    Label(stringResource(R.string.upload_resend_unavailable, model.resendUnavailable.joinToString("\n")), muted)
                }
                if (rows.any { it.state == "review" }) {
                    Action(stringResource(R.string.upload_send_reviewed), accent, !model.busy) { model.sendReviewed(); finish?.invoke() }
                    Action(stringResource(R.string.upload_discard_reviewed), accent, !model.busy) { model.discardReviewed(); finish?.invoke() }
                }
                if (finish == null) {
                if (model.deviceDeleteCount > 0) {
                    Action(stringResource(R.string.upload_review_device_deletes, model.deviceDeleteCount), accent, !model.busy, reviewDeviceDeletes)
                }
                if (model.uploadSync && !model.uploadOriginalAccess) Action(stringResource(R.string.upload_original_request), accent, !model.busy, requestMedia)
                Action(stringResource(R.string.upload_choose_files), accent, !model.busy, chooseFiles)
                Action(stringResource(R.string.upload_choose_media), accent, !model.busy, chooseMedia)
                if (model.uploadSync) Action(stringResource(R.string.upload_sync_off), accent, !model.busy) { model.enableSync(false) }
                else Action(stringResource(R.string.upload_sync_enable), accent, !model.busy, requestMedia)
                Label(stringResource(R.string.upload_sync_explanation), muted)
                Action(stringResource(R.string.photo_sync_settings), accent, !model.busy) { model.openPhotoSync() }
                if (model.photoDeleteReview > 0) {
                    Label(pluralStringResource(R.plurals.photo_deletes_question, model.photoDeleteReview, model.photoDeleteReview), text)
                    Action(stringResource(R.string.photo_deletes_send), accent, !model.busy) { model.decidePhotoDeletes(true) }
                    Action(stringResource(R.string.photo_deletes_keep), accent, !model.busy) { model.decidePhotoDeletes(false) }
                }
                if (model.uploadSync) {
                    Action(stringResource(R.string.photo_force), accent, !model.busy && !model.photoRunning) { model.runPhotoSync(PhotoRunKind.FORCE) }
                    Action(stringResource(R.string.photo_check), accent, !model.busy && !model.photoRunning) { model.runPhotoSync(PhotoRunKind.CHECK) }
                }
                if (model.photoSyncAvailable) Action(stringResource(R.string.photo_cleanup), accent, !model.busy, freeUpSpace)
                Action(stringResource(R.string.storage_title), accent, !model.busy) { model.showStorage() }
                if (model.photoCorrectionsAvailable) Action(if (model.photoCorrectionsWaiting > 0) stringResource(R.string.photo_corrections_waiting, model.photoCorrectionsWaiting) else stringResource(R.string.photo_corrections), accent, !model.busy) { reviewCorrections = true }
                Action(stringResource(R.string.upload_receipts), accent, !model.busy) { model.refreshUploadReceipts() }
                if (rows.any { it.state == "queued" }) Action(stringResource(R.string.upload_retry_waiting), accent, !model.busy) { model.retryWaitingUploads() }
                }
                if (finish != null) Action(stringResource(R.string.share_cancel), accent, !model.busy) { model.discardReviewed(); finish() }
            }
            items(rows.filterNot { it.state == "failed" && finish == null }, key = { it.id }) { UploadLine(model, it, text, muted, accent, finish == null) }
        }
    }
}

@Composable private fun UploadLine(model: SessionModel, row: UploadRow, text: Color, muted: Color, accent: Color, retry: Boolean) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Label(row.name, text)
        row.destination?.let { Label(it, muted) }
        Label(when (row.state) {
            "review" -> stringResource(R.string.upload_review)
            "queued" -> stringResource(R.string.upload_queued)
            "sending" -> stringResource(R.string.upload_progress, row.progress, row.bytes)
            "confirming" -> stringResource(R.string.scan_accepted)
            "sent" -> stringResource(R.string.upload_sent)
            "known" -> stringResource(R.string.upload_known)
            else -> stringResource(R.string.upload_failed)
        }, muted)
        if (row.state == "failed" && retry) {
            Action(stringResource(R.string.upload_retry), accent, !model.busy) { model.retryUploads(row.id) }
        }
    }
}
