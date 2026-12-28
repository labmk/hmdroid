package com.arzumani.hmdroid

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The default app process stages bytes; this activity never holds or refreshes credentials. */
class ShareActivity : ComponentActivity() {
    private var originals by mutableStateOf(false)
    private val originalAccess = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { originals = Uploads.originalAllowed(this) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val model = (application as HmcApplication).session
        val extraFiles = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        val clips = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
        val files = (extraFiles + clips).distinct()
        // A selected passage has no file. With a file, the text beside it is only its caption.
        val passage = intent.takeIf { files.isEmpty() && it.action == Intent.ACTION_SEND }?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() && it.length <= 1_000_000 }
        model.start()
        originals = Uploads.originalAllowed(this)
        val needsOriginal = files.any { Uploads.requiresMetadata(this, it) }
        setContent {
            val dark = isSystemInDarkTheme()
            val text = Color(if (dark) 0xffe8e8e8 else 0xff191919)
            val accent = Color(if (dark) 0xffff6a4d else 0xffc43417)
            var staged by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(savedInstanceState != null) }
            Column(Modifier.fillMaxSize().background(Color(if (dark) 0xff141414 else 0xfff7f8f9)).safeDrawingPadding().padding(16.dp)) {
                Label(stringResource(R.string.share_title), text)
                if (model.screen == Screen.STARTING) Label(stringResource(R.string.connecting), text)
                else if (model.screen == Screen.SIGN_IN || model.user.isEmpty()) {
                    Label(stringResource(if (model.screen == Screen.SIGN_IN) R.string.share_signed_out else R.string.upload_connect), text)
                    Action(stringResource(R.string.open_hmc), accent) { startActivity(Intent(this@ShareActivity, MainActivity::class.java)); finish() }
                    Action(stringResource(R.string.share_cancel), accent) { finish() }
                } else if (passage == null && files.isEmpty() || files.size > 100 || files.any { it.scheme != "content" }) {
                    Label(stringResource(R.string.share_limit), text)
                    Action(stringResource(R.string.share_cancel), accent) { finish() }
                } else if (files.any(Uploads::isPicker)) {
                    Label(stringResource(R.string.upload_original_unavailable), text)
                    Action(stringResource(R.string.open_hmc), accent) { startActivity(Intent(this@ShareActivity, MainActivity::class.java)); finish() }
                    Action(stringResource(R.string.share_cancel), accent) { finish() }
                } else if (needsOriginal && !originals) {
                    Label(stringResource(R.string.upload_original_needed), text)
                    Action(stringResource(R.string.upload_original_request), accent) { originalAccess.launch(Uploads.mediaPermissions()) }
                    Action(stringResource(R.string.share_cancel), accent) { finish() }
                } else {
                    LaunchedEffect(model.busy, model.screen) { if (!staged && !model.busy) { staged = true; if (passage != null) model.stageText(passage) else model.stageFiles(files) } }
                    if (model.busy) Label(stringResource(R.string.share_copying), text)
                    UploadScreen(model, {}, {}, {}, finish = { finish() })
                }
            }
        }
    }
}
