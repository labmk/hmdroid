package com.arzumani.hmdroid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import com.arzumani.hmdroid.sdk.ClientAddress

class MainActivity : ComponentActivity() {
    private val files = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) {
        stagePicked(it)
    }
    private val media = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) {
        stagePicked(it)
    }
    private var deviceDeleteReview: DeviceDeleteReview? = null
    private val requestDeviceDelete = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val review = deviceDeleteReview
        deviceDeleteReview = null
        if (review != null) { // A refusal is recorded too: those originals stay the person's.
            (application as HmcApplication).session.completeDeviceDeletes(review)
        }
    }

    private fun reviewDeviceDeletes(model: SessionModel) {
        if (deviceDeleteReview != null) return
        model.prepareDeviceDeletes { review ->
            if (isFinishing || isDestroyed) return@prepareDeviceDeletes
            try {
                val request = MediaStore.createTrashRequest(contentResolver, review.originals.map { it.media }.distinct(), true) // Restorable for 30 days.
                deviceDeleteReview = review
                requestDeviceDelete.launch(IntentSenderRequest.Builder(request).build())
            } catch (_: Exception) {
                deviceDeleteReview = null
                model.notice(R.string.upload_device_delete_unavailable)
            }
        }
    }

    private var correctionReview: PhotoCorrectionReview? = null
    private val requestCorrections = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val review = correctionReview; correctionReview = null
        if (result.resultCode == RESULT_OK && review != null) (application as HmcApplication).session.applyPhotoCorrections(review)
    }
    private fun applyPhotoCorrections(model: SessionModel) {
        if (correctionReview != null) return
        model.preparePhotoCorrections { review ->
            correctionReview = review
            try { requestCorrections.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(contentResolver, review.items.values.distinct())).build()) }
            catch (_: Exception) { correctionReview = null; model.notice(R.string.upload_device_delete_unavailable) }
        }
    }
    private var cleanup: PhotoCleanup? = null
    private val requestCleanup = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        cleanup?.let { (application as HmcApplication).session.completeCleanup(it) }; cleanup = null
    }
    private fun freeUpSpace(model: SessionModel) {
        if (cleanup != null) return
        model.prepareCleanup { found ->
            cleanup = found
            try { requestCleanup.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(contentResolver, found.media.map { it.media }, true)).build()) }
            catch (_: Exception) { cleanup = null; model.completeCleanup(found); model.notice(R.string.upload_device_delete_unavailable) }
        }
    }
    private var pendingFiles = emptyList<android.net.Uri>()
    private var mediaAction = ""
    private val mediaAccess = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        val model = (application as HmcApplication).session
        val action = mediaAction; mediaAction = ""
        val selected = pendingFiles; pendingFiles = emptyList()
        if (Uploads.mediaAllowed(this) && Uploads.originalAllowed(this)) {
            when (action) {
                "sync" -> model.beginMediaSync()
                "choose" -> media.launch(arrayOf("image/*", "video/*"))
                "files" -> model.stageFiles(selected)
            }
        } else model.uploadNotice(uploadOwner(model.origin.toASCIIString(), model.user), getString(
            if (Uploads.mediaAllowed(this)) R.string.upload_original_needed else R.string.upload_media_denied))
    }
    private fun stagePicked(uris: List<android.net.Uri>) {
        if (uris.any { Uploads.requiresMetadata(this, it) } && !Uploads.originalAllowed(this)) {
            pendingFiles = uris; mediaAction = "files"; mediaAccess.launch(Uploads.mediaPermissions())
        } else (application as HmcApplication).session.stageFiles(uris)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("mediaAction", mediaAction)
        outState.putParcelableArrayList("pendingFiles", ArrayList(pendingFiles))
        super.onSaveInstanceState(outState)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        mediaAction = savedInstanceState?.getString("mediaAction").orEmpty()
        pendingFiles = savedInstanceState?.getParcelableArrayList("pendingFiles", android.net.Uri::class.java).orEmpty()
        val model = (application as HmcApplication).session
        val fixture = if (BuildConfig.DEBUG) intent.getStringExtra("fixtureOrigin")?.let(ClientAddress::parse)
            ?.takeIf { it.host == "127.0.0.1" } else null
        model.start(fixture)
        if (savedInstanceState == null) follow(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            LaunchedEffect(Unit) { runCatching { HmcWidgets.offerPreviews(applicationContext) } }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            HmcScreen(model, dark,
            chooseFiles = { files.launch(arrayOf("*/*")) },
            chooseMedia = {
                if (Uploads.originalAllowed(this)) media.launch(arrayOf("image/*", "video/*"))
                else { mediaAction = "choose"; mediaAccess.launch(Uploads.mediaPermissions()) }
            },
            requestMedia = { mediaAction = "sync"; mediaAccess.launch(Uploads.mediaPermissions()) },
            reviewDeviceDeletes = { reviewDeviceDeletes(model) }, freeUpSpace = { freeUpSpace(model) }, applyCorrections = { applyPhotoCorrections(model) })
        }
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); follow(intent) }
    private fun follow(intent: android.content.Intent) {
        val address = intent.data?.takeIf { intent.action == "com.arzumani.hmdroid.WIDGET" && it.isHierarchical } ?: return
        (application as HmcApplication).session.openWidget(address.getQueryParameter("owner"), address.getQueryParameter("app"), address.getQueryParameter("uri"))
    }
    override fun onResume() { super.onResume(); (application as HmcApplication).session.setForeground(true) }
    override fun onPause() { (application as HmcApplication).session.setForeground(false); super.onPause() }
}

@Composable private fun HmcScreen(model: SessionModel, dark: Boolean, chooseFiles: () -> Unit, chooseMedia: () -> Unit,
    requestMedia: () -> Unit, reviewDeviceDeletes: () -> Unit, freeUpSpace: () -> Unit, applyCorrections: () -> Unit) {
    val background = Color(if (dark) 0xff141414 else 0xfff7f8f9)
    val foreground = Color(if (dark) 0xffe8e8e8 else 0xff191919)
    val muted = Color(if (dark) 0xffbdbdbd else 0xff4d4d4d)
    val accent = Color(if (dark) 0xffff6a4d else 0xffc43417)
    val raised = Color(if (dark) 0xff1c1c1c else 0xffffffff)
    val outline = Color(if (dark) 0xff3c3c3c else 0xffb9c0c6)
    val places = rememberBarPlaces(model.native ?: model) // Above both shapes of the page, so an item opened and closed keeps the place.
    val floating = model.native?.takeIf { model.screen == Screen.NATIVE && (it.floats || it.follow?.form != null || it.archive?.move != null) }
    if (floating != null) {
        // Under the shared bars the page has the whole screen; they stand where HMC's own header does elsewhere.
        val context = androidx.compose.ui.platform.LocalContext.current
        val host = remember(model, dark) { BarHost(model::home, { app: String -> context.startActivity(ScanShortcuts.intent(context, model.origin.toASCIIString(), model.user).putExtra("destination", app)) }.takeIf { model.selected?.scan != null }) { AccountMenu(model, foreground, muted, raised, outline, model.native) } }
        CompositionLocalProvider(LocalBarHost provides host, LocalBarPlaces provides places) { NativeViewsScreen(floating, model::home) }
        return
    }
    val reviewed = model.native?.takeIf { model.screen == Screen.WEB && it.reviewing && it.calendar != null }
    if (reviewed != null) {
        val host = remember(model, dark) { BarHost(model::home) { AccountMenu(model, foreground, muted, raised, outline, model.native) } }
        CompositionLocalProvider(LocalBarHost provides host) {
            TimeHome(reviewed, reviewed.calendar!!, nativePalette(reviewed), places, review = { room -> WebScreen(model, accent, dark, Modifier.fillMaxSize().padding(room), bare = true) }) { id ->
                if (id != "review") { model.backFromWeb(); reviewed.reviewing = false; reviewed.openTimeSection(id); reviewed.calendar.refresh() }
            }
        }
        return
    }
    val section = model.native?.takeIf { model.screen == Screen.WEB && it.webSection != null }
    if (section != null) {
        val host = remember(model, dark) { BarHost(model::home) { AccountMenu(model, foreground, muted, raised, outline, model.native) } }
        CompositionLocalProvider(LocalBarHost provides host) { AppWebHome(model, section, accent, dark) }
        return
    }
    // A page that draws the shared bars has the whole screen; every other page keeps HMC's header.
    val density = LocalDensity.current.density
    val pageBars = remember(model.screen == Screen.WEB, model.webDestination, model.selected) { WebBars(hides = false, density) }
    val bare = model.screen == Screen.WEB && pageBars.page != null && model.error == null
    val photoGallery = model.screen == Screen.NATIVE && model.native?.let {
        it.isPhotoGallery && it.page.item == null && it.draft == null && it.extra == null && it.page.pane == "content"
    } == true
    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()
        .then(if (bare) Modifier else Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (photoGallery) 0.dp else 16.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!bare) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(R.drawable.hmc_mark), contentDescription = "HMC home", modifier = Modifier.size(48.dp)
                    .clickable(enabled = model.screen in listOf(Screen.HOME, Screen.WEB, Screen.UPLOADS, Screen.NATIVE, Screen.ATTENTION, Screen.SETTINGS, Screen.RECEIPTS, Screen.STORAGE), role = Role.Button) { model.home() }.padding(4.dp))
                if (model.screen == Screen.NATIVE) Box(Modifier.padding(top = 12.dp)) { AppName(model.selected?.name.orEmpty(), foreground) }
                else BasicText("HMC", style = TextStyle(color = foreground, fontSize = 20.sp, fontFamily = FontFamily.Monospace), modifier = Modifier.padding(top = 10.dp))
            }
            if (model.screen in listOf(Screen.HOME, Screen.WEB, Screen.UPLOADS, Screen.ATTENTION, Screen.SETTINGS, Screen.RECEIPTS, Screen.STORAGE)) Row {
                if (model.screen in listOf(Screen.HOME, Screen.SETTINGS)) {
                    HomeStatusLight(model, foreground, accent, raised, dark)
                    BarIcon(stringResource(if (model.uploadSync) R.string.uploads_on else R.string.uploads_off), "upload", muted, !model.busy) { model.showUploads() }
                    if (model.admin) HmcSettingsMenu(model, foreground, muted, raised)
                }
                AccountMenu(model, foreground, muted, raised, outline)
            }
        }
        if (model.screen in listOf(Screen.HOME, Screen.SETTINGS)) Box(Modifier.fillMaxWidth().height(1.dp).background(outline))
        if (model.busy && !model.retryingConnection && !bare) Label(stringResource(R.string.working), muted)
        model.error?.let { Label(stringResource(it), Color(if (dark) 0xffff6b5e else 0xffc0281f)) }
        when (model.screen) {
            Screen.STARTING -> Label(stringResource(R.string.connecting), muted)
            Screen.SIGN_IN -> {
                AndroidView(factory = { SignInFields(it, model.origin.toString(), model::signIn) }, modifier = Modifier.fillMaxWidth(),
                    update = { it.enabled(!model.busy, foreground.toArgb(), muted.toArgb(), accent.toArgb(), raised.toArgb()) })
                Label(stringResource(R.string.https_default), muted)
                if (model.error == R.string.storage_error) Action(stringResource(R.string.forget_session), accent, !model.busy) { model.forgetUnreadableSession() }
            }
            Screen.HOME, Screen.SETTINGS -> {
                HomeUploads(model, muted, Color(if (dark) 0xffff6b5e else 0xffc0281f))
                model.badgeSnapshot?.let { counted ->
                    val total = counted.word("total")!!
                    val current = model.badgesCurrent && counted.flag("complete")
                    if (!current || total != "0") Label(stringResource(if (current) R.string.home_waiting else R.string.home_waiting_stale, total), muted)
                }
                val refreshing = stringResource(R.string.home_refreshing)
                Box(Modifier.fillMaxWidth()) {
                    Action(stringResource(R.string.refresh_apps), muted, !model.busy) { model.reload() }
                    if (model.showingHomeRefresh) {
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).clearAndSetSemantics {
                            contentDescription = refreshing
                            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                        }) {
                            AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } },
                                modifier = Modifier.fillMaxSize())
                        }
                    }
                }
                if (model.apps.isEmpty() && !model.busy && model.error == null) Label(stringResource(R.string.no_apps), muted)
                val threshold = with(LocalDensity.current) { 72.dp.toPx() }
                val pull = remember(model, threshold) {
                    object : NestedScrollConnection {
                        private var distance = 0f
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            if (available.y < 0f) distance = 0f
                            return Offset.Zero
                        }
                        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                            if (source == NestedScrollSource.UserInput && available.y > 0f && consumed.y == 0f) distance += available.y
                            return Offset.Zero
                        }
                        override suspend fun onPreFling(available: Velocity): Velocity {
                            if (distance >= threshold) model.reload()
                            distance = 0f
                            return Velocity.Zero
                        }
                    }
                }
                val snapshot = model.badgeSnapshot
                val counts = snapshot?.objects("apps").orEmpty().associateBy { it.word("app") }
                LazyVerticalGrid(columns = GridCells.Adaptive(112.dp), modifier = Modifier.weight(1f).nestedScroll(pull), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(model.apps, key = { it.id }) { app ->
                        Column(Modifier.fillMaxWidth().clickable(enabled = !model.busy, role = Role.Button) { model.open(app) }
                            .semantics(mergeDescendants = true) { contentDescription = app.name }.padding(horizontal = 4.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppTile(model, app, raised, foreground) { counts[app.id]?.let { HomeCount(it.word("count")!!, model.badgesCurrent && it.word("state") == "ok", dark) } }
                            TileName(app.name, foreground)
                            model.carriedStatus[app.id]?.takeIf { it.isNotBlank() }?.let { BasicText(it, style = TextStyle(color = muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)) }
                        }
                    }
                    if (model.admin) item(key = "add-app") {
                        Column(Modifier.fillMaxWidth().clickable(enabled = !model.busy, role = Role.Button) {
                            model.openAppStore()
                        }.padding(horizontal = 4.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AddTile(muted)
                            TileName(stringResource(R.string.add_app), foreground)
                        }
                    }
                }
            }
            Screen.RECEIPTS -> Box(Modifier.weight(1f)) {
                ReceiptHistoryScreen(model, foreground, muted, accent)
            }
            Screen.STORAGE -> Box(Modifier.weight(1f)) {
                StorageScreen(model, StorageColors(foreground, muted, accent, Color(if (dark) 0xffff6b5e else 0xffc0281f), raised, outline))
            }
            Screen.ATTENTION -> Box(Modifier.weight(1f)) {
                AttentionScreen(model, foreground, muted, accent, raised, dark)
            }
            Screen.UPLOADS -> {
                BackHandler { model.home() }
                Action(stringResource(R.string.home), accent) { model.home() }
                Box(Modifier.weight(1f)) { UploadScreen(model, chooseFiles, chooseMedia, requestMedia, reviewDeviceDeletes = reviewDeviceDeletes, freeUpSpace = freeUpSpace, applyCorrections = applyCorrections) }
            }
            Screen.NATIVE -> {
                model.native?.let { content -> Box(Modifier.weight(1f)) { NativeViewsScreen(content, model::home) } }
            }
            Screen.WEB -> {
                if (!bare) Label(model.webTitle ?: model.selected?.name.orEmpty(), foreground)
                key(pageBars) { WebScreen(model, accent, dark, Modifier.weight(1f), bare = bare, bars = pageBars) }
            }
        }
        if (model.screen != Screen.NATIVE && !bare) Label(stringResource(R.string.version_label, BuildConfig.VERSION_NAME), muted)
    }
}
internal data class UploadSummary(val failed: Int = 0, val waiting: Int = 0, val review: Int = 0)
/** Uploads can fail or wait whether media sync is on or off, so this never hides behind the switch above it. */
@Composable private fun HomeUploads(model: SessionModel, muted: Color, problem: Color) {
    val summary by produceState(UploadSummary(), model.user) {
        while (true) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching(model::uploadSummary).getOrDefault(value) }
            kotlinx.coroutines.delay(2_000)
        }
    }
    // An app may refuse a file after HMC took it; Home says so without a visit to Uploads.
    val waiting = summary.waiting > 0 && model.connectionOk
    LaunchedEffect(model.user, waiting) { while (waiting) { model.refreshUploadDelivery(); kotlinx.coroutines.delay(15_000) } }
    if (summary.failed > 0) Label("! " + pluralStringResource(R.plurals.home_uploads_failed, summary.failed, summary.failed), problem)
    if (summary.review > 0) Label(pluralStringResource(R.plurals.home_uploads_review, summary.review, summary.review), muted)
    if (summary.waiting > 0) Label(pluralStringResource(R.plurals.home_uploads_waiting, summary.waiting, summary.waiting) +
        if (model.connectionOk) "" else " · " + stringResource(R.string.home_uploads_paused), muted)
}
@Composable internal fun AppName(text: String, color: Color) = BasicText(text, style = TextStyle(color = color, fontSize = 16.sp, fontFamily = FontFamily.Monospace), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
@Composable internal fun Label(text: String, color: Color) = BasicText(text, style = TextStyle(color = color, fontSize = 16.sp))
@Composable internal fun Action(text: String, color: Color, enabled: Boolean = true, action: () -> Unit) {
    Box(Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 8.dp).heightIn(min = 48.dp).padding(vertical = 12.dp)) { Label(text, color) }
}

@Composable private fun HomeCount(count: String, current: Boolean, dark: Boolean) {
    if (current && count == "0") return
    val accessibility = stringResource(if (current) R.string.home_waiting else R.string.home_waiting_stale, count)
    BasicText(if (current) count else if (count == "0") "?" else "$count*",
        modifier = Modifier.clearAndSetSemantics { contentDescription = accessibility }
            .background(Color(if (dark) 0xffff6b5e else 0xffc0281f), androidx.compose.foundation.shape.CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
        style = TextStyle(color = Color(if (dark) 0xff141414 else 0xffffffff), fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), maxLines = 1)
}
