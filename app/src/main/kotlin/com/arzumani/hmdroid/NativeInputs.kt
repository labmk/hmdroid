package com.arzumani.hmdroid

import android.app.AlertDialog
import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable internal fun NativeButton(label: String, icon: String?, palette: NativePalette, enabled: Boolean = true, active: Boolean? = null, description: String? = null, action: () -> Unit) {
    Row(Modifier.border(1.dp, palette.border, RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = action)
        .semantics { (description ?: label.takeIf { active != null })?.let { contentDescription = it }; if (active != null) selected = active }
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) SharedIcon(icon, if (enabled) palette.accent else palette.muted)
        Label(label + if (active == true) " ✓" else "", if (enabled) palette.accent else palette.muted)
    }
}
@Composable internal fun NativeIconButton(label: String, icon: String, palette: NativePalette, enabled: Boolean = true, active: Boolean? = null, state: String? = null, action: () -> Unit) {
    val on = active == true
    // The accent is at least 4.5:1 on the background, so the reversed icon is too. The bar is the cue without color.
    val fill = if (enabled) palette.accent else palette.muted
    Box(Modifier.size(48.dp).border(1.dp, if (on) fill else palette.border, RoundedCornerShape(8.dp))
        .background(if (on) fill else Color.Transparent, RoundedCornerShape(8.dp))
        .drawWithContent {
            drawContent()
            if (on) drawRoundRect(palette.background, androidx.compose.ui.geometry.Offset(size.width * .25f, size.height - 7.dp.toPx()),
                androidx.compose.ui.geometry.Size(size.width * .5f, 3.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()))
        }
        .clickable(enabled = enabled, role = Role.Button, onClick = action)
        .semantics { contentDescription = label; if (active != null) selected = active; if (state != null) stateDescription = state }.padding(12.dp)) {
        SharedIcon(icon, if (on) palette.background else fill)
    }
}
internal fun nativeChoice(model: NativeViewsModel, context: Context, title: String, labels: List<String>, choose: (Int) -> Unit) {
    model.showDialog(AlertDialog.Builder(context).setTitle(title).setItems(labels.toTypedArray()) { _, index -> choose(index) }
        .setNegativeButton(android.R.string.cancel, null).create())
}

internal fun nativeDate(model: NativeViewsModel, context: Context, resources: android.content.res.Resources, date: LocalDate, choose: (LocalDate) -> Unit) {
    val pickerConfiguration = Configuration(resources.configuration).apply { if (locales[0].language == "en") setLocale(Locale.UK) }
    model.showDialog(DatePickerDialog(context, { _, year, month, day -> choose(LocalDate.of(year, month + 1, day)) }, date.year, date.monthValue - 1, date.dayOfMonth).apply {
        // The calendar initializes its header using the process locale.
        datePicker.dispatchConfigurationChanged(pickerConfiguration)
        datePicker.firstDayOfWeek = EuropeanFormats.weekFields.firstDayOfWeek.value % 7 + 1
    })
}

@SuppressLint("AppCompatCustomView") // Platform hold-reveal button is manually themed; the host is a ComponentActivity.
@Composable internal fun NativeTextInput(label: String, value: String, type: String, palette: NativePalette, enabled: Boolean = true, change: (String) -> Unit) {
    val onChange by rememberUpdatedState(change)
    AndroidView(factory = { context ->
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            val input = EditText(context).apply {
                contentDescription = label; hint = label; textSize = 16f
                inputType = when (type) { "int" -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED; "url" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    "code" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    "secret" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
                // The number keyboard drops a comma in some languages; both signs are read.
                if (type == "decimal") { keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,"); setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) }
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                if (type == "secret") { transformationMethod = PasswordTransformationMethod.getInstance(); imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
                setText(value)
                addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {};
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { onChange(s?.toString().orEmpty()) }; override fun afterTextChanged(s: Editable?) {} })
            }
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (type == "secret") addView(object : Button(context) {
                override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); if (!hasWindowFocus) { input.transformationMethod = PasswordTransformationMethod.getInstance(); text = resources.getString(R.string.native_hold_show); contentDescription = text } }
                override fun onDetachedFromWindow() { input.transformationMethod = PasswordTransformationMethod.getInstance(); super.onDetachedFromWindow() }
            }.apply {
                text = resources.getString(R.string.native_hold_show)
                contentDescription = text
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { input.transformationMethod = null; text = resources.getString(R.string.native_release_hide) }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { input.transformationMethod = PasswordTransformationMethod.getInstance(); text = resources.getString(R.string.native_hold_show); if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick() }
                    }
                    contentDescription = text; input.setSelection(input.text.length); true
                }
            })
        }
    }, update = { root ->
        val input = root.getChildAt(0) as EditText
        input.contentDescription = label; input.hint = label
        input.isEnabled = enabled; input.setTextColor(palette.text.toArgb()); input.setHintTextColor(palette.muted.toArgb()); input.backgroundTintList = ColorStateList.valueOf(palette.accent.toArgb())
        if (input.text.toString() != value && !input.hasFocus()) input.setText(value)
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp))
}

@SuppressLint("UseSwitchCompatOrMaterialCode") // Existing platform switch is explicitly tinted; ML Kit's AppCompat dependency does not change the host theme.
@Composable internal fun NativeForm(model: NativeViewsModel, form: NativeDraft, palette: NativePalette) {
    val context = LocalContext.current; val resources = LocalResources.current
    if (model.document.app == "hmtree" && model.page.kind == "person") {
        model.document.text(form.declaration["label"])?.let { Label(it, palette.text) }
    }
    form.fields.filter { Repeats.asked(it.word("key"), form) }.forEach { field ->
        key(field.word("key")) {
            val key = field.word("key")!!; val type = field.word("type").orEmpty()
            val label = if (field.word("label") != null) model.document.inputLabel(field)
                else model.document.text(field["label"]) ?: key
            val value = form.values[key].orEmpty()
            Label(label, palette.text)
            when (type) {
                "file" -> {
                    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                        model.pickFiles(form, field, uris)
                    }
                    NativeButton(stringResource(R.string.upload_choose_files) + form.owned[key].orEmpty().joinToString(prefix = " ") { it.word("name").orEmpty() } + form.files[key].orEmpty().takeIf { it.isNotEmpty() }?.joinToString(prefix = ": ") { it.lastPathSegment.orEmpty() }.orEmpty(), "doc", palette, !model.busy) { picker.launch(field.words("accepts").ifEmpty { listOf("*/*") }.toTypedArray()) }
                    if (!form.files[key].isNullOrEmpty() || !form.owned[key].isNullOrEmpty()) NativeButton(stringResource(R.string.cancel), "close", palette, !model.busy) { form.files.remove(key); form.owned.remove(key); form.stages.remove(key) }
                }
                "item" if key == "person" && form.treePerson != null -> TreePersonInput(model, form, label, palette)
                "item", "items" -> {
                    var query by remember { mutableStateOf("") }
                    NativeTextInput(label, query, "string", palette, !model.busy) { query = it }
                    NativeButton(stringResource(R.string.native_choose), null, palette, !model.busy) {
                        model.itemOptions(field, query) { rows ->
                            val entity = model.document.entity(field.word("of")!!)
                            val title = entity.objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")
                            nativeChoice(model, context, label, rows.map { it.word(title.orEmpty()) ?: resources.getString(R.string.carried_queued) }) { index ->
                                val id = rows[index].word("id")!!
                                form.values[key] = if (type == "item") id else (value.lines().filter { it.isNotBlank() } + id).distinct().joinToString("\n")
                            }
                        }
                    }
                    if (value.isNotBlank()) Label(value.lines().size.toString() + " ✓", palette.muted)
                }
                "bool" -> AndroidView(factory = { c -> Switch(c).apply {
                    contentDescription = resources.getString(R.string.native_input, label); textSize = 16f; minHeight = (48 * resources.displayMetrics.density).toInt()
                    setOnCheckedChangeListener { _, selected -> form.values[key] = selected.toString() }
                } }, update = { control ->
                    control.contentDescription = resources.getString(R.string.native_input, label)
                    control.isEnabled = !model.busy; control.isChecked = value == "true"; control.text = if (control.isChecked) resources.getString(R.string.native_yes) else resources.getString(R.string.native_no)
                    control.setTextColor(palette.text.toArgb()); control.thumbTintList = ColorStateList.valueOf(palette.accent.toArgb())
                }, modifier = Modifier.fillMaxWidth())
                "enum" -> {
                    fun choiceLabel(choice: String): String = if ("choices_texts" in field)
                        model.document.inputChoiceLabel(field, choice) else Repeats.word(resources, key, choice)
                    val current = if (value.isEmpty()) stringResource(R.string.native_choose) else choiceLabel(value)
                    val relatives = form.treePerson?.relatives?.takeIf { key == "rel" }
                    val choices = field.words("choices").filter { relatives == null || !relatives[it].isNullOrEmpty() }
                    NativeButton("$label: $current", null, palette, !model.busy && (relatives == null || choices.isNotEmpty())) {
                        nativeChoice(model, context, label, choices.map(::choiceLabel)) { index ->
                            if (relatives != null && choices[index] != value) form.values["person"] = ""
                            form.values[key] = choices[index]
                        }
                    }
                }
                "date", "datetime" -> NativeButton(label + ": " + if (value.isEmpty()) stringResource(R.string.native_choose_date) else nativePlain(JsonPrimitive(value), type), null, palette, !model.busy) {
                    val date = runCatching { LocalDate.parse(value.take(10)) }.getOrDefault(LocalDate.now())
                    nativeDate(model, context, resources, date) { selected ->
                        if (type == "date") form.values[key] = selected.toString()
                        else {
                            val time = runCatching { OffsetDateTime.parse(value).toLocalTime() }.getOrDefault(LocalTime.NOON)
                            model.showDialog(TimePickerDialog(context, { _, hour, minute -> form.values[key] = selected.atTime(hour, minute).atZone(ZoneId.systemDefault()).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) }, time.hour, time.minute, EuropeanFormats.use24HourClock))
                        }
                    }
                }
                "string" if key == "skipped" -> {
                    Repeats.days(value).forEach { day -> NativeButton(stringResource(R.string.repeat_unskip, Repeats.title(day)), "close", palette, !model.busy) { form.values[key] = Repeats.without(value, day) } }
                    NativeButton(stringResource(R.string.repeat_skip), null, palette, !model.busy) { nativeDate(model, context, resources, LocalDate.now()) { form.values[key] = Repeats.with(form.values[key], it) } }
                }
                else -> NativeTextInput(resources.getString(R.string.native_input, label), value, type, palette, !model.busy) { form.values[key] = it }
            }
            model.document.inputHelp(field)?.let { Label(it, palette.muted) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NativeButton(stringResource(R.string.cancel), "close", palette, !model.busy) { model.cancelDraft() }
        NativeButton(stringResource(R.string.native_save), "edit", palette, !model.busy && form.body() != null) { model.save() }
    }
}

@Composable private fun TreePersonInput(model: NativeViewsModel, form: NativeDraft, label: String, palette: NativePalette) {
    val context = LocalContext.current
    val relatives = form.treePerson?.relatives
    val relation = form.values["rel"]
    if (relatives != null && relation.isNullOrEmpty()) {
        Label(stringResource(if (relatives.values.all { it.isEmpty() }) R.string.tree_no_relatives else R.string.tree_choose_relation), palette.muted)
        return
    }
    var query by remember(form) { mutableStateOf("") }
    var selected by remember(form, relation) { mutableStateOf<TreePersonChoice?>(null) }
    if (relatives == null && (model.entity["list"] as? JsonObject)?.flag("search") == true) {
        NativeTextInput(stringResource(R.string.native_search), query, "string", palette, !model.busy) { query = it }
    }
    NativeButton(stringResource(R.string.native_choose), null, palette, !model.busy) {
        model.treePersonOptions(form, query) { choices ->
            if (choices.isEmpty()) model.showDialog(AlertDialog.Builder(context).setTitle(label)
                .setMessage(R.string.native_empty).setPositiveButton(android.R.string.ok, null).create())
            else nativeChoice(model, context, label, choices.map { it.label }) { index ->
                selected = choices[index]
                form.values["person"] = choices[index].id
            }
        }
    }
    if (!form.values["person"].isNullOrEmpty()) {
        selected?.let { Label(it.label, palette.muted) }
        NativeButton(stringResource(R.string.tree_clear_selection), null, palette, !model.busy) {
            selected = null
            form.values["person"] = ""
        }
    }
}

@Composable internal fun NativeDeleteConfirmation(model: NativeViewsModel) {
    val action = model.confirmation ?: return
    val context = LocalContext.current; val resources = LocalResources.current
    DisposableEffect(action) {
        var resolved = false
        val skip = model.skipsDate
        val dialog = AlertDialog.Builder(context).setTitle(model.document.text(action["label"]))
            .setMessage(if (skip) R.string.repeat_delete_which else if (model.deletesSeries) R.string.calendar_delete_series else R.string.native_confirm_delete)
            .apply { if (skip) setNeutralButton(R.string.repeat_only_this) { _, _ -> resolved = true; model.skipDate() } }.setNegativeButton(R.string.cancel) { _, _ -> resolved = true; model.confirmDelete(false) }
            .setPositiveButton(R.string.native_delete) { _, _ -> resolved = true; model.confirmDelete(true) }
            .setOnDismissListener { if (!resolved) model.confirmDelete(false) }.create()
        dialog.show()
        onDispose { resolved = true; dialog.dismiss() }
    }
}
