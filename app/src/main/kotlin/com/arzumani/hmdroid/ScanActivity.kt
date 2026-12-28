package com.arzumani.hmdroid

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.mlkit.vision.documentscanner.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.serialization.json.*

/** The scanner owns capture; the shared session/queue owns credentials and delivery. */
class ScanActivity : ComponentActivity() {
    private var request by mutableStateOf<ScanSession?>(null)
    private var pdf by mutableStateOf<Uri?>(null)
    private var pages by mutableIntStateOf(0)
    private var filename by mutableStateOf(ScanNames.suggested())
    private var destination by mutableStateOf("")
    private var rowId by mutableStateOf<String?>(null)
    private var active by mutableStateOf(false)
    private var message by mutableStateOf<Int?>(null)
    private var preparing by mutableStateOf(false)
    private var undone by mutableStateOf(false)
    private var opened = false
    private var source = "android-scan:" + java.util.UUID.randomUUID()
    private val scanner = registerForActivityResult(StartIntentSenderForResult()) { result ->
        if (result.resultCode != RESULT_OK) { finish(); return@registerForActivityResult }
        val scanned = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf
        if (scanned == null || scanned.pageCount < 1) { message = R.string.scan_failed; return@registerForActivityResult }
        captured(scanned.uri, scanned.pageCount)
    }
    private fun captured(uri: Uri, count: Int) { pdf = uri; pages = count; message = null }
    override fun onStart() { super.onStart(); active = true }
    override fun onStop() { active = false; super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pdf", pdf?.toString()); outState.putInt("pages", pages)
        outState.putString("filename", filename); outState.putString("destination", destination)
        outState.putString("rowId", rowId); outState.putString("source", source); outState.putBoolean("undone", undone)
        super.onSaveInstanceState(outState)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        pdf = savedInstanceState?.getString("pdf")?.let(Uri::parse); pages = savedInstanceState?.getInt("pages") ?: 0
        filename = savedInstanceState?.getString("filename") ?: filename
        destination = savedInstanceState?.getString("destination").orEmpty()
        rowId = savedInstanceState?.getString("rowId"); source = savedInstanceState?.getString("source") ?: source
        undone = savedInstanceState?.getBoolean("undone") ?: false
        val model = (application as HmcApplication).session
        model.start()
        setContent {
            val dark = isSystemInDarkTheme()
            val text = Color(if (dark) 0xffe8e8e8 else 0xff191919)
            val muted = Color(if (dark) 0xffbdbdbd else 0xff4d4d4d)
            val accent = Color(if (dark) 0xffff6a4d else 0xffc43417)
            val held = request
            LaunchedEffect(model.user, model.busy, model.screen) {
                if (!opened && !model.busy && model.screen != Screen.STARTING) {
                    opened = true
                    model.openScan(intent.getStringExtra("origin"), intent.getStringExtra("account")) { available ->
                        request = available
                        if (available == null) message = R.string.scan_unavailable
                        else {
                            androidx.core.content.pm.ShortcutManagerCompat.reportShortcutUsed(this@ScanActivity, ScanShortcuts.ID)
                            intent.getStringExtra("destination")?.takeIf { asked -> destination.isBlank() && available.apps.any { it.id == asked } }?.let { destination = it }
                            if (destination.isBlank() && available.apps.size == 1) destination = available.apps.single().id
                            if (pdf == null && rowId == null) beginCapture()
                        }
                    }
                }
            }
            val authorized = held != null && model.user == held.account && model.origin.toASCIIString() == held.origin
            val row = model.uploadRows.firstOrNull { it.id == rowId && it.source == source }
            val receipt = row?.scanReceipt()
            val delivery = receipt?.word("result")
            val waiting = authorized && active && !undone && row?.state in listOf("sent", "confirming") && (delivery == null || delivery == "pending")
            LaunchedEffect(held, row?.id, waiting, receipt?.word("id")) {
                if (!waiting) return@LaunchedEffect
                var interval = 1500L
                while (true) {
                    delay(interval)
                    // A stopped window may not draw again, so this effect would outlive `waiting`.
                    snapshotFlow { active }.first { it }
                    val found = suspendCancellableCoroutine<Boolean> { continuation ->
                        model.refreshScanReceipt(held, requireNotNull(row), { continuation.isActive }) { ok ->
                            if (continuation.isActive) continuation.resume(ok)
                        }
                    }
                    interval = if (found) minOf(8_000L, interval + 1_000L) else minOf(15_000L, interval * 2)
                }
            }
            Column(Modifier.fillMaxSize().background(Color(if (dark) 0xff141414 else 0xfff7f8f9)).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(stringResource(if (pdf != null && rowId == null) R.string.scan_review else R.string.scan_title), text)
                if (held != null && !authorized) Label(stringResource(R.string.scan_unavailable), text)
                else {
                    message?.let { Label(stringResource(it), text) }
                    if (held == null && message == null) Label(stringResource(R.string.working), muted)
                    if (held != null && pdf == null && rowId == null && message == null) Label(stringResource(R.string.scan_preparing), muted)
                    if (preparing && rowId == null) {
                        Label(stringResource(R.string.scan_preparing), muted)
                        ScanProgress()
                    }
                    if (held != null && rowId == null && pdf != null) {
                        Label(stringResource(R.string.scan_pages, pages), text)
                        Label(stringResource(R.string.scan_destination), muted)
                        AndroidView(factory = { context -> Spinner(context).apply {
                            contentDescription = context.getString(R.string.scan_destination)
                            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
                                listOf(context.getString(R.string.scan_choose)) + held.apps.map { it.name })
                            // Restore before attaching the listener: its initial callback must not erase the held selection.
                            setSelection(held.apps.indexOfFirst { it.id == destination } + 1, false)
                            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                                    destination = held.apps.getOrNull(position - 1)?.id.orEmpty()
                                }
                            }
                        } }, modifier = Modifier.fillMaxWidth(), update = {
                            it.isEnabled = !preparing
                            (it.selectedView as? android.widget.TextView)?.setTextColor(text.toArgb())
                            val selected = held.apps.indexOfFirst { app -> app.id == destination } + 1
                            if (it.selectedItemPosition != selected) it.setSelection(selected)
                        })
                        Label(stringResource(R.string.scan_name), muted)
                        AndroidView(factory = { context -> EditText(context).apply {
                            contentDescription = context.getString(R.string.scan_name); isSingleLine = true
                            setText(filename)
                            addTextChangedListener(object : TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filename = s.toString() }
                                override fun afterTextChanged(s: Editable?) = Unit
                            })
                        } }, modifier = Modifier.fillMaxWidth(), update = {
                            it.isEnabled = !preparing; it.setTextColor(text.toArgb())
                            if (it.text.toString() != filename) it.setText(filename)
                        })
                        for (suggestion in listOf(R.string.scan_invoice, R.string.scan_receipt, R.string.scan_statement)) {
                            val name = stringResource(suggestion)
                            Action(name, accent, !preparing) { filename = ScanNames.suggested(name) }
                        }
                        Action(stringResource(R.string.scan_add), accent, !preparing && destination.isNotBlank() && ScanNames.normalize(filename) != null) {
                            preparing = true; message = null
                            model.sendScan(held, requireNotNull(pdf), requireNotNull(ScanNames.normalize(filename)), destination, source) { id ->
                                preparing = false
                                if (id == null) message = R.string.scan_failed else { rowId = id; pdf = null }
                            }
                        }
                    }
                    if (rowId != null) {
                        Label(ScanNames.normalize(filename) ?: filename, text)
                        Label(held?.apps?.firstOrNull { it.id == destination }?.name.orEmpty(), muted)
                        val result = delivery
                        Label(when {
                            undone || result == "undone" -> stringResource(R.string.scan_undone)
                            result == "delivered" -> stringResource(R.string.scan_delivered)
                            result == "pending" || row?.state in listOf("sent", "confirming") && result == null -> stringResource(R.string.scan_accepted)
                            result != null -> result
                            row?.state == "failed" -> stringResource(R.string.scan_failed)
                            row?.state == "sending" && row.progress >= row.bytes -> stringResource(R.string.scan_confirming)
                            row?.state == "sending" -> stringResource(R.string.upload_progress, row.progress, row.bytes)
                            else -> stringResource(R.string.upload_queued)
                        }, text)
                        if (!undone && (result == "pending" || result == null && row?.state != "failed")) {
                            val fraction = row?.takeIf { it.state == "sending" && it.progress < it.bytes && it.bytes > 0 }
                                ?.let { it.progress.toDouble() / it.bytes }
                            ScanProgress(fraction)
                        }
                        if (held != null && result == "delivered" && !undone) Action(stringResource(R.string.scan_undo), accent, !preparing) {
                            preparing = true
                            model.undoScan(held, requireNotNull(rowId), requireNotNull(receipt)["id"]!!.jsonPrimitive.long) { success ->
                                preparing = false; undone = success; if (!success) message = R.string.scan_failed
                            }
                        }
                    }
                }
                Action(stringResource(if (rowId == null) R.string.scan_cancel else R.string.scan_done), accent, !preparing) { finish() }
            }
        }
    }
    private fun beginCapture() {
        // The emulator supplies the invented PDF at the exact scanner result boundary.
        val fixture = if (BuildConfig.DEBUG) intent.getParcelableExtra("fixtureScanPdf", Uri::class.java)
            ?.takeIf { it.authority == "com.arzumani.hmdroid.probe.fixtures" && it.scheme == "content" } else null
        if (fixture != null) { captured(fixture, 2); return }
        val options = GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(false)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { if (!isFinishing) scanner.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { message = R.string.scan_failed }
    }
}

@Composable private fun ScanProgress(fraction: Double? = null) {
    AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 } },
        update = { bar ->
            bar.isIndeterminate = fraction == null
            if (fraction != null) bar.progress = (fraction.coerceIn(0.0, 1.0) * bar.max).toInt()
        }, modifier = Modifier.fillMaxWidth().height(4.dp))
}

internal fun UploadRow.scanApp(): String? =
    (targets?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonArray)
        ?.singleOrNull()?.let { (it as? JsonObject)?.word("app") }

internal fun UploadRow.matchesScanReceipt(value: JsonObject): Boolean =
    scanApp()?.let { it == value.word("app") } == true && value.word("source") == source &&
        value.word("sha256") == sha && (value["id"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true

internal fun UploadRow.scanReceipt(): JsonObject? = receipt?.let {
    (runCatching { Json.parseToJsonElement(it) }.getOrNull() as? JsonObject)?.takeIf(::matchesScanReceipt)
}
