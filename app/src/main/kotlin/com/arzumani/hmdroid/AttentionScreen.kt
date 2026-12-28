package com.arzumani.hmdroid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

private fun severityColor(severity: String, dark: Boolean): Color = when (severity) {
    "red" -> Color(if (dark) 0xffff7873 else 0xffbd211e)
    "yellow" -> Color(if (dark) 0xffffb75d else 0xff956000)
    "green" -> Color(if (dark) 0xff71d88d else 0xff21733c)
    else -> Color(if (dark) 0xffbdbdbd else 0xff606060)
}

@Composable internal fun HomeStatusLight(model: SessionModel, ink: Color, accent: Color, surface: Color, dark: Boolean) {
    var shown by remember { mutableStateOf(false) }
    val attention = model.attention
    val count = attention?.open?.size
    val severity = when {
        attention?.urgent == true -> "red"
        !model.connectionOk || (count ?: 0) > 0 -> "yellow"
        else -> "green"
    }
    val title = stringResource(R.string.attention_status_title)
    val attentionLabel = stringResource(R.string.attention_count, count?.toString() ?: stringResource(R.string.attention_unavailable))
    val connection = stringResource(if (model.connectionOk) R.string.attention_connection_ok else R.string.attention_connection_failed)
    val haptics = LocalHapticFeedback.current
    Box {
        // One mark: the dot, and beside it how many things wait.
        Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(role = Role.Button) { shown = true }
            .semantics { contentDescription = title; stateDescription = "$attentionLabel. $connection" }.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(severityColor(severity, dark), CircleShape))
            if ((count ?: 0) > 0) Box(Modifier.clearAndSetSemantics {}) { Label(count.toString(), ink) }
        }
        if (shown) {
            Popup(alignment = Alignment.BottomCenter, onDismissRequest = { shown = false },
                properties = PopupProperties(focusable = true)) {
                Column(Modifier.widthIn(max = 300.dp).background(surface, RoundedCornerShape(12.dp))
                    .border(1.dp, ink.copy(alpha = .25f), RoundedCornerShape(12.dp)).padding(12.dp)) {
                    AttentionTitle(title, ink)
                    StatusRow(attentionLabel, if ((count ?: 0) > 0) accent else ink,
                        onClick = if (count == null) null else { { shown = false; model.showAttention() } },
                        enabled = !model.busy)
                    StatusRow(connection, if (model.connectionOk) ink else accent,
                        onClick = if (model.connectionOk) null else {
                            { model.retryConnection { haptics.performHapticFeedback(HapticFeedbackType.Confirm) } }
                        }, enabled = !model.busy && !model.retryingConnection)
                }
            }
        }
    }
}

@Composable private fun StatusRow(text: String, ink: Color, onClick: (() -> Unit)?, enabled: Boolean) {
    val row = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    Box(row.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Label(text, ink)
    }
}

@Composable internal fun AttentionScreen(model: SessionModel, ink: Color, muted: Color, accent: Color, surface: Color, dark: Boolean) {
    val snapshot = model.attention ?: return
    val detail = model.attentionDetail
    val listState = rememberLazyListState()
    var confirmation by remember { mutableStateOf<AttentionItem?>(null) }
    var reasonRequest by remember { mutableStateOf<Pair<AttentionItem, Boolean>?>(null) }
    fun decide(item: AttentionItem, dismiss: Boolean) {
        if (item.needsReason) reasonRequest = item to dismiss
        else model.decideAttention(item, "", dismiss)
    }
    fun back() { if (detail != null) model.showAttentionDetail(null) else if (!model.busy) model.home() }
    BackHandler { back() }

    Column {
        Action(stringResource(R.string.back), accent) { back() }
        AttentionTitle(stringResource(if (detail == null) R.string.attention_title else R.string.attention_item), ink)
        if (detail == null) {
            LazyColumn(Modifier.fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 10.dp)) {
                if (snapshot.items.isEmpty()) {
                    item { Label(stringResource(R.string.attention_empty), muted) }
                }
                items(snapshot.items.filter { it.ack == null }, key = { it.key }) { item ->
                    AttentionCard(item, model, ink, muted, accent, surface, dark,
                        onUpdate = { confirmation = item },
                        onDecision = { dismiss -> decide(item, dismiss) })
                }
                if (snapshot.history.isNotEmpty()) {
                    item { AttentionTitle(stringResource(R.string.attention_acknowledged), ink) }
                    items(snapshot.history, key = { it.key }) { item ->
                        AttentionCard(item, model, ink, muted, accent, surface, dark, onUpdate = {}, onDecision = { dismiss -> decide(item, dismiss) })
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AttentionHeader(detail, ink, muted, dark)
                AttentionTitle(stringResource(R.string.attention_reported), ink)
                Label(detail.text, ink)
                detail.facts.forEach { fact ->
                    Label(stringResource(R.string.attention_fact, fact.word("label").orEmpty(), fact.word("value").orEmpty()), ink)
                }
                detail.ack?.word("at")?.takeIf(String::isNotBlank)?.let {
                    Label(stringResource(R.string.attention_acknowledged_at, EuropeanFormats.dateTimeValue(it)), muted)
                }
            }
        }
    }

    confirmation?.let { item ->
        AttentionDialog(stringResource(R.string.attention_confirm_update, item.tag.orEmpty()), ink, accent, surface,
            confirmLabel = stringResource(R.string.attention_update), enabled = !model.busy,
            onCancel = { confirmation = null }, onConfirm = { confirmation = null; model.updateAttention(item) }) {
            Label(item.subject ?: item.text, ink)
        }
    }
    reasonRequest?.let { (item, dismiss) ->
        val reason = rememberTextFieldState()
        AttentionDialog(stringResource(if (dismiss) R.string.attention_dismiss_red else R.string.attention_ack_red),
            ink, accent, surface, confirmLabel = stringResource(if (dismiss) R.string.attention_dismiss else R.string.attention_ack),
            enabled = !model.busy && item.allowsAttentionReason(reason.text.toString()),
            onCancel = { reasonRequest = null },
            onConfirm = { reasonRequest = null; model.decideAttention(item, reason.text.toString(), dismiss) }) {
            Label(item.text, ink)
            val hint = stringResource(R.string.attention_reason)
            Label(hint, muted)
            BasicTextField(reason, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .border(1.dp, muted, RoundedCornerShape(6.dp)).padding(8.dp)
                .semantics { contentDescription = hint },
                textStyle = TextStyle(color = ink, fontSize = 16.sp), cursorBrush = SolidColor(accent))
        }
    }
}

@Composable private fun AttentionCard(
    item: AttentionItem, model: SessionModel, ink: Color, muted: Color, accent: Color,
    surface: Color, dark: Boolean, onUpdate: () -> Unit, onDecision: (Boolean) -> Unit
) {
    val requested = item.key in model.requestedUpdates
    val update = stringResource(R.string.attention_update)
    val open = stringResource(R.string.attention_open)
    val details = stringResource(R.string.attention_details)
    val ack = stringResource(R.string.attention_ack)
    val dismiss = stringResource(R.string.attention_dismiss)
    val showDismiss = model.canDismissAttention && (item.isOpen || item.ack != null)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun weight(label: String, primary: Boolean = false): Float {
        val width = textMeasurer.measure(label, attentionButtonStyle(primary), maxLines = 1).size.width
        return with(density) { maxOf(48.dp.toPx(), width + 8.dp.toPx()) }
    }

    Column(Modifier.fillMaxWidth().background(surface, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AttentionHeader(item, ink, muted, dark)
        if (requested) Label(stringResource(R.string.attention_requested), muted)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val primaryWidth = maxOf(weight(update, true), weight(open, true))
            val detailsWidth = weight(details)
            val ackWidth = if (item.isOpen) weight(ack) else 0f
            val dismissWidth = if (showDismiss) weight(dismiss) else 0f
            val buttonCount = 2 + (if (item.isOpen) 1 else 0) + (if (showDismiss) 1 else 0)
            val rowWidth = with(density) { maxWidth.toPx() - (6.dp * (buttonCount - 1)).toPx() }
            // Keep the primary actions together at maximum text sizes.
            val below = showDismiss && rowWidth < primaryWidth + detailsWidth + ackWidth + dismissWidth
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AttentionButton(if (item.canUpdate) update else open, accent,
                        Modifier.weight(primaryWidth).fillMaxHeight(), primary = true,
                        enabled = !model.busy && (!item.canUpdate || (!item.updateBusy && !requested))) {
                        if (item.canUpdate) onUpdate() else model.openAttentionPage(item)
                    }
                    AttentionButton(details, accent, Modifier.weight(detailsWidth).fillMaxHeight()) { model.showAttentionDetail(item) }
                    if (item.isOpen) AttentionButton(ack, accent, Modifier.weight(ackWidth).fillMaxHeight(),
                        enabled = !model.busy) { onDecision(false) }
                    if (showDismiss && !below) AttentionButton(dismiss, muted, Modifier.weight(dismissWidth).fillMaxHeight(),
                        enabled = !model.busy) { onDecision(true) }
                }
                if (below) AttentionButton(dismiss, muted, Modifier.align(Alignment.End), enabled = !model.busy) { onDecision(true) }
            }
        }
    }
}

@Composable private fun AttentionHeader(item: AttentionItem, ink: Color, muted: Color, dark: Boolean) {
    val severity = when (item.severity) {
        "red" -> stringResource(R.string.attention_red)
        "yellow" -> stringResource(R.string.attention_yellow)
        else -> item.severity
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(top = 5.dp).size(10.dp).background(severityColor(item.severity, dark), CircleShape)
            .semantics { contentDescription = severity })
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (item.subject.isNullOrBlank()) Label(item.text, ink)
            else {
                AttentionTitle(item.subject, ink)
                item.status?.takeIf(String::isNotBlank)?.let { Label(it, ink) }
                val tag = item.tag
                if (!tag.isNullOrBlank()) Label(
                    if (item.running.isNullOrBlank()) stringResource(R.string.attention_available, tag)
                    else stringResource(R.string.attention_versions, tag, item.running), ink
                ) else item.reason?.takeIf(String::isNotBlank)?.let { Label(it, ink) }
            }
            item.ack?.let { ack ->
                val by = ack.word("by").orEmpty()
                Label(stringResource(R.string.attention_ack_by, by), muted)
                ack.word("reason")?.takeIf(String::isNotBlank)?.let { Label(it, muted) }
            }
        }
    }
}

@Composable private fun AttentionTitle(text: String, ink: Color) {
    BasicText(text, Modifier.semantics { heading() }, style = TextStyle(color = ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
}

@Composable private fun AttentionButton(
    text: String, ink: Color, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false, action: () -> Unit
) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(enabled, role = Role.Button, onClick = action)
        .background(ink.copy(alpha = if (primary) .19f else .08f), shape)
        .border(1.dp, ink.copy(alpha = if (enabled) .48f else .22f), shape).padding(horizontal = 3.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        BasicText(text, style = attentionButtonStyle(primary).copy(color = if (enabled) ink else ink.copy(alpha = .55f)))
    }
}

private fun attentionButtonStyle(primary: Boolean) = TextStyle(
    fontSize = 14.sp,
    fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
    textAlign = TextAlign.Center
)

@Composable private fun AttentionDialog(
    title: String, ink: Color, accent: Color, surface: Color, confirmLabel: String, enabled: Boolean,
    onCancel: () -> Unit, onConfirm: () -> Unit, content: @Composable () -> Unit
) {
    Dialog(onDismissRequest = onCancel) {
        Column(Modifier.background(surface, RoundedCornerShape(12.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AttentionTitle(title, ink)
            content()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AttentionButton(stringResource(R.string.cancel), accent, Modifier.weight(1f), action = onCancel)
                AttentionButton(confirmLabel, accent, Modifier.weight(1.4f), enabled, primary = true, action = onConfirm)
            }
        }
    }
}
