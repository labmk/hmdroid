package com.arzumani.hmdroid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URI

internal data class ReceiptFilters(val app: String? = null, val via: String? = null, val result: String? = null, val filename: String = "")

internal fun liveReceiptUri(row: JsonObject): String? {
    if (row.word("result") !in setOf("delivered", "duplicate")) return null
    val address = row.word("uri") ?: return null
    val item = runCatching { URI(address) }.getOrNull() ?: return null
    if (item.scheme != "hm" || item.rawAuthority != row.word("app") || item.host == null ||
        item.rawQuery != null || item.rawFragment != null || item.rawPath.isNullOrBlank()) return null
    return address
}

@Composable internal fun ReceiptHistoryScreen(model: SessionModel, ink: Color, muted: Color, accent: Color) {
    var draft by remember(model.receiptFilters) { mutableStateOf(model.receiptFilters) }
    val detail = model.receiptDetail
    var undo by remember { mutableStateOf<JsonObject?>(null) }
    BackHandler { if (undo != null) undo = null else model.backFromReceipts() }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Action(stringResource(if (detail == null) R.string.upload_title else R.string.upload_receipts), accent, !model.busy) {
                model.backFromReceipts()
            }
        }
        if (detail != null) {
            item {
                Label(receiptTitle(detail), ink)
                ReceiptSummary(detail, muted)
                if (model.receiptItemUnavailable) Label(stringResource(R.string.receipt_item_unavailable), muted)
                detail.word("detail")?.takeIf(String::isNotBlank)?.let { Label(it, ink) }
            }
        } else {
            item {
                Label(stringResource(R.string.upload_receipts), ink)
                Action(stringResource(R.string.routing_activity), accent, !model.busy) { model.openRoutingActivity() }
                ReceiptPicker(stringResource(R.string.receipt_app), draft.app, stringResource(R.string.receipt_all_apps),
                    model.apps.map { it.id to it.name }, accent, !model.busy) { draft = draft.copy(app = it) }
                ReceiptPicker(stringResource(R.string.receipt_method), draft.via, stringResource(R.string.receipt_all_methods),
                    listOf("upload" to stringResource(R.string.receipt_upload), "auto" to stringResource(R.string.receipt_auto),
                        "ui" to stringResource(R.string.receipt_in_app), "bot" to stringResource(R.string.receipt_bot),
                        "mail" to stringResource(R.string.receipt_mail), "ingest" to stringResource(R.string.receipt_ingest)),
                    accent, !model.busy) { draft = draft.copy(via = it) }
                if (model.receiptSearchSupported) {
                    ReceiptPicker(stringResource(R.string.receipt_status), draft.result, stringResource(R.string.receipt_all_statuses),
                        listOf("failed,refused", "failed", "refused", "pending", "delivered", "duplicate", "undone")
                            .map { it to receiptStatus(it) }, accent, !model.busy) { draft = draft.copy(result = it) }
                    val hint = stringResource(R.string.receipt_filename)
                    BasicTextField(draft.filename, { draft = draft.copy(filename = it.take(200)) },
                        enabled = !model.busy, singleLine = true,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint }.border(1.dp, muted).padding(10.dp),
                        textStyle = TextStyle(color = ink, fontSize = 16.sp), cursorBrush = SolidColor(accent),
                        decorationBox = { field -> Box { if (draft.filename.isEmpty()) Label(hint, muted); field() } })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(stringResource(R.string.receipt_apply), accent, !model.busy && (draft != model.receiptFilters || model.error != null)) {
                        model.loadReceipts(draft)
                    }
                    if (model.receiptFilters != ReceiptFilters() || draft != ReceiptFilters()) {
                        Action(stringResource(R.string.receipt_clear), accent, !model.busy) {
                            draft = ReceiptFilters()
                            if (model.receiptFilters != draft) model.loadReceipts(draft)
                        }
                    }
                }
            }
            items(model.uploadReceipts) { row ->
                Column {
                    Action(receiptTitle(row), ink, !model.busy) { model.openReceipt(row) }
                    ReceiptSummary(row, muted)
                    if (row.word("result") == "delivered") {
                        if (undo == row) {
                            Action(stringResource(R.string.receipt_confirm_undo), accent, !model.busy) {
                                undo = null
                                model.undoReceipt(row)
                            }
                            Action(stringResource(R.string.receipt_cancel_undo), ink, !model.busy) { undo = null }
                        } else {
                            Action(stringResource(R.string.receipt_undo), accent, !model.busy) { undo = row }
                        }
                    }
                }
            }
            if (model.receiptCursor != null) item {
                Action(stringResource(R.string.receipt_older), accent, !model.busy) {
                    model.loadReceipts(model.receiptFilters, older = true)
                }
            }
            if (model.uploadReceipts.isEmpty() && !model.busy && model.error == null) item {
                Label(stringResource(R.string.receipt_empty), muted)
            }
        }
    }
}

@Composable private fun ReceiptPicker(label: String, selected: String?, all: String,
    options: List<Pair<String, String>>, accent: Color, enabled: Boolean, pick: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Action("$label · ${options.firstOrNull { it.first == selected }?.second ?: all}", accent, enabled) {
        expanded = !expanded
    }
    if (expanded) Column(Modifier.padding(start = 16.dp)) {
        Action(all, accent, enabled) { pick(null); expanded = false }
        options.forEach { (key, name) ->
            Action(name, accent, enabled) { pick(key); expanded = false }
        }
    }
}

@Composable private fun ReceiptSummary(row: JsonObject, muted: Color) {
    val result = row.word("result")?.let { receiptStatus(it) }
    val date = row["at"]?.jsonPrimitive?.longOrNull?.let(EuropeanFormats::receiptTime)
    Label(listOfNotNull(row.word("app"), result, date).joinToString(" · "), muted)
}

@Composable private fun receiptTitle(row: JsonObject) =
    row.word("filename")?.takeIf(String::isNotBlank) ?: row.word("label")?.takeIf(String::isNotBlank)
    ?: stringResource(R.string.receipt_item)

@Composable private fun receiptStatus(result: String): String = when (result) {
    "failed,refused" -> stringResource(R.string.receipt_not_delivered)
    "failed" -> stringResource(R.string.upload_failed)
    "refused" -> stringResource(R.string.receipt_refused)
    "pending" -> stringResource(R.string.receipt_pending)
    "delivered" -> stringResource(R.string.receipt_delivered)
    "duplicate" -> stringResource(R.string.receipt_duplicate)
    "undone" -> stringResource(R.string.receipt_undone)
    else -> result
}
