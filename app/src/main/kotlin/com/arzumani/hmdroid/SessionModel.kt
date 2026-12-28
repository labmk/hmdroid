package com.arzumani.hmdroid

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.core.content.edit
import androidx.compose.runtime.*
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.net.URI
import java.util.concurrent.Executors

class HmcApplication : Application() { val session by lazy { SessionModel(this) } }
internal fun supportedNativeModules(app: String?): Set<String> = when (app) {
    "hmtrip" -> setOf("hmtrip.itinerary")
    "hmtree" -> setOf("hmtree.canvas")
    "hmcards" -> setOf("hmcards.scan")
    "hmbi" -> setOf(com.arzumani.hmdroid.sdk.Agenda.MODULE)
    else -> emptySet()
}
enum class Screen { STARTING, SIGN_IN, HOME, WEB, UPLOADS, NATIVE, ATTENTION, SETTINGS, RECEIPTS, STORAGE }
data class LauncherApp(val id: String, val name: String, val base: String, val scan: ScanDeclaration? = null, val icon: String? = null)
internal fun JsonObject.launcherApps(client: HmcClient): List<LauncherApp> {
    val rows = (this["apps"] as? JsonArray ?: throw ProtocolException("Missing apps")).map { value ->
        val item = value.jsonObject
        val id = item.word("app") ?: throw ProtocolException("Missing app")
        if (!id.matches(Regex("[a-z][a-z0-9]{1,23}"))) throw ProtocolException("Invalid app id")
        val base = item.word("base_path") ?: throw ProtocolException("Missing app mount")
        client.app(base)
        LauncherApp(id, item.word("name") ?: id, base, ScanDeclaration.from(item), item.word("icon"))
    }
    if (rows.map { it.id }.distinct().size != rows.size) throw ProtocolException("Duplicate app id")
    return rows
}
internal data class ScanSession(val owner: String, val origin: String, val account: String, val apps: List<LauncherApp>)

/** One foreground process, one worker, one SDK session. No passwords in saved state. */
class SessionModel(private val context: Context) {
    var screen by mutableStateOf(Screen.STARTING); private set
    var origin by mutableStateOf(URI("https://hmc.example.com/")); private set
    var user by mutableStateOf(""); private set
    var apps by mutableStateOf(emptyList<LauncherApp>()); private set
    internal var attention by mutableStateOf<AttentionSnapshot?>(null); private set
    internal var connectionOk by mutableStateOf(false); private set
    private var refreshingHome = false
    private var syncAfterHomeRefresh = false
    internal var showingHomeRefresh by mutableStateOf(false); private set
    internal var badgeSnapshot by mutableStateOf<JsonObject?>(null); private set
    internal var badgesCurrent by mutableStateOf(false); private set
    internal var retryingConnection by mutableStateOf(false); private set
    internal var attentionDetail by mutableStateOf<AttentionItem?>(null); private set
    internal var requestedUpdates by mutableStateOf(emptySet<String>()); private set
    internal var admin by mutableStateOf(false); private set
    /** The person's icon style, as HMC names it; null on an HMC without the choice. */
    internal var iconStyle by mutableStateOf<String?>(null); private set
    internal var canDismissAttention by mutableStateOf(false); private set
    private var webReturn: Screen? = null
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var selected by mutableStateOf<LauncherApp?>(null); private set
    internal var native by mutableStateOf<NativeViewsModel?>(null); private set
    var webDestination by mutableStateOf<URI?>(null); private set
    var webTitle by mutableStateOf<String?>(null); private set
    var webGrant by mutableStateOf<AccessGrant?>(null); private set
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "hmc-session") }
    /** Opens apps beside a running sync, which may wait long for an app that does not answer. */
    private val opener = Executors.newCachedThreadPool { runnable -> Thread(runnable, "hmc-open") }
    /** Jobs under way that change the account or its copies. Until they end, an app opens behind them on [worker]. UI thread only. */
    private var ordered = 0
    private val preferences = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    @Volatile private var client: HmcClient? = null // Created by the session executor; SDK store serializes renewal.
    internal val uploads = Uploads(context)
    @Volatile private var uploadAccount: String? = null
    @Volatile private var uploadsPaused = false
    internal var uploadRows by mutableStateOf(emptyList<UploadRow>()); private set
    var uploadMessage by mutableStateOf(""); private set
    var resendUnavailable by mutableStateOf(emptyList<String>()); private set
    internal var deviceDeleteCount by mutableStateOf(0); private set
    internal var compatibleWaitingRoots by mutableStateOf(emptySet<String>()); private set
    private var checkingDeviceDeletes = false
    private var nextDeviceDeleteCheck = 0L
    private var lastDeviceDeleteOwner: String? = null
    private var checkingUploadDelivery = false
    var uploadSync by mutableStateOf(false); private set
    var uploadOriginalAccess by mutableStateOf(false); private set
    internal var uploadReceipts by mutableStateOf(emptyList<JsonObject>()); private set
    internal var receiptFilters by mutableStateOf(ReceiptFilters()); private set
    internal var receiptCursor by mutableStateOf<Long?>(null); private set
    internal var receiptDetail by mutableStateOf<JsonObject?>(null); private set
    internal var receiptItemUnavailable by mutableStateOf(false); private set
    internal var receiptSearchSupported by mutableStateOf(false); private set
    private var started = false
    private var generation = 0L
    private var ending = false
    private var renewalPending = false
    private var browserOwner: String? = null
    @Volatile private var carried: CarriedLibrary? = null
    internal var carriedStatus by mutableStateOf<Map<String, String>>(emptyMap()); private set
    private val syncRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private val syncRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val syncAll = java.util.concurrent.atomic.AtomicBoolean(false)
    private val syncApps: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val clearWaits = java.util.concurrent.atomic.AtomicBoolean(false)
    private val files = PrivateFiles(context.cacheDir.resolve("private"),
        listOf(context.cacheDir.resolve("downloads"), context.cacheDir.resolve("trip-staging"))) { file ->
        context.revokeUriPermission(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file),
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    /** Durable writes a screen must not wait for. */
    private val storage = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "hmc-storage") }
    private val progress = java.util.concurrent.atomic.AtomicReference<Pair<CarriedLibrary, Map<String, String>>?>(null)
    /** Called from the sync threads for every page and file. The screen gets the newest state once per frame at most. */
    private fun carriedProgress() {
        val library = carried ?: return
        val state = library to runCatching { library.statuses() }.getOrDefault(emptyMap())
        if (progress.getAndSet(state) == null) main.postDelayed({
            progress.getAndSet(null)?.let { (source, statuses) -> if (carried === source) { carriedStatus = statuses; native?.updateCarriedStatus() } }
        }, 100)
    }
    private val wake = Runnable { if (foreground) requestCarriedSync() }
    /** A change whose send failed is tried again when its wait ends, not when the app is next opened. */
    private fun wakeForWaiting(library: CarriedLibrary) {
        val at = library.nextAttempt()
        main.post { main.removeCallbacks(wake); if (at != null && carried === library) main.postDelayed(wake, (at - System.currentTimeMillis()).coerceIn(1_000L, 3_600_000L)) }
    }
    private fun requestWaitingSync() { clearWaits.set(true); requestCarriedSync() }
    var foreground = false; private set
    var browserVisibility: ((Boolean) -> Unit)? = null
    fun setForeground(value: Boolean) {
        foreground = value
        browserVisibility?.invoke(value)
        if (value) refreshAfterConnectionChange()
    }

    private fun refreshAfterConnectionChange() {
        if (screen == Screen.HOME) reload(showProgress = false)
        else if (screen != Screen.STARTING && screen != Screen.SIGN_IN) requestCarriedSync()
    }

    init {
        if (BuildConfig.DEBUG) CarriedAccount.diskRead = { file ->
            if (Looper.myLooper() == Looper.getMainLooper()) android.util.Log.e("hmc-main-io", file.name) else android.util.Log.d("hmc-parse", file.name)
        }
        storage.execute { files.purge() }
        context.getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { clearWaits.set(true); main.post { if (foreground) refreshAfterConnectionChange() } }
        })
    }
    internal fun requestCarriedSync(verifiedLauncher: JsonObject? = null, app: String? = null) {
        if (ending || carried == null) return
        if (app == null) syncAll.set(true) else syncApps += app
        syncRequested.set(true)
        if (!syncRunning.compareAndSet(false, true)) return
        worker.execute {
            var launcher = verifiedLauncher
            try {
                while (syncRequested.getAndSet(false)) {
                    val library = carried ?: break
                    val lease = client ?: break
                    if (ending || !lease.session.signedIn) break
                    val verified = launcher?.takeIf { it == library.launcher() }.also { launcher = null }
                    val asked = syncApps.toSet().also { syncApps.removeAll(it) }
                    val only = if (syncAll.getAndSet(false)) null else asked
                    try { library.synchronize(lease, verified, only, clearWaits.getAndSet(false)) { ending || carried !== library || client !== lease } }
                    catch (_: Exception) {
                        main.post { if (client === lease) { connectionOk = false; badgesCurrent = false; nativeSessionRefused(lease) } }
                    }
                    val statuses = runCatching { library.statuses() }.getOrDefault(emptyMap())
                    native?.client?.carried?.publicationWarm()
                    wakeForWaiting(library)
                    main.post { if (carried === library) { carriedStatus = statuses; updateCarriedLauncher(library); native?.publicationChanged() } }
                }
            } finally {
                syncRunning.set(false)
                if (syncRequested.get()) main.post { requestCarriedSync() }
            }
        }
    }
    private fun updateCarriedLauncher(library: CarriedLibrary) {
        val rows = library.launcher()?.objects("apps")?.map { LauncherApp(it.word("app")!!, it.word("name") ?: it.word("app")!!, it.word("base_path")!!, ScanDeclaration.from(it), it.word("icon")) } ?: return
        apps = rows
        ScanShortcuts.replace(context, origin.toASCIIString(), user, rows)
        if (selected != null && rows.none { it.id == selected?.id }) { native?.close(); native = null; selected = null; screen = Screen.HOME }
    }
    private class WidgetTap(val owner: String?, val app: String?, val uri: String?)
    private var widgetTap: WidgetTap? = null
    /** Opens what a widget showed. It waits for the session, and another account opens nothing of it. */
    internal fun openWidget(owner: String?, app: String?, uri: String?) { widgetTap = WidgetTap(owner, app, uri); followWidget() }
    private fun followWidget() {
        val tap = widgetTap ?: return
        if (busy || ending || screen == Screen.STARTING || screen == Screen.SIGN_IN || uploadAccount == null) return
        widgetTap = null
        val app = apps.firstOrNull { it.id == tap.app }.takeIf { tap.owner == uploadAccount }
        if (app == null) { if (screen != Screen.HOME) home() } else open(app, tap.uri?.takeIf { it.startsWith("hm://${app.id}/") })
    }
    /** A signed-in client for work without a screen, on the session's own thread. Null: nobody is signed in. */
    private fun <T> background(work: (HmcClient, String) -> T): T? = worker.submit<T?> {
        if (ending) return@submit null
        if (carried == null) {
            val target = preferences.getString("origin", null)?.let(ClientAddress::parse) ?: return@submit null
            val token = RefreshVault(context, target).read() ?: return@submit null
            homeResult(client ?: connection(target, token).also { client = it })
        }
        val lease = client ?: return@submit null; val owner = uploadAccount ?: return@submit null
        try { work(lease, owner) } catch (failure: Exception) { main.post { nativeSessionRefused(lease) }; throw failure }
    }.get()
    /** Reads the feed when the shortest-lived card on screen has run out; answers when to come back. */
    internal fun refreshWidgetsBlocking(stopped: () -> Boolean): java.time.Duration? {
        val placed = HmcWidgets.placed(context); if (placed.isEmpty()) return null
        val store = WidgetStore(context)
        return background { c, owner ->
            store.adopt(owner)
            fun shown(feed: WidgetFeed) = placed.flatMap { (kind, widgets) -> when (kind) {
                WidgetKind.TODAY, WidgetKind.TRIP -> feed.cards.filter { it.role == "agenda" && kind == WidgetKind.TODAY || it.role == "trip" }
                else -> widgets.mapNotNull { HmcWidgets.card(kind, feed, store.source(it)) }
            } }
            fun until(reading: WidgetStore.Reading) = reading.readAt.plusSeconds(shown(reading.feed).minOfOrNull { it.refresh } ?: 900)
            var reading = store.reading()?.takeIf { it.owner == owner }
            val due = reading == null || until(reading) <= java.time.Instant.now()
            if (due && !stopped()) { store.keep(owner, c.widgets(), java.time.Instant.now()); reading = store.reading() }
            val feed = requireNotNull(reading).feed
            placed[WidgetKind.PHOTO].orEmpty().forEach { widget -> if ((due || store.picture(widget) == null) && !stopped()) runCatching {
                val source = store.source(widget)
                if (source?.album == true) c.wallpaper(720, 720, WallpaperSource(source.app, source.id, source.title))
                else HmcWidgets.card(WidgetKind.PHOTO, feed, source)?.let { card ->
                    val base = c.apps().launcherApps(c).first { it.id == card.app }.base
                    val address = c.origin.resolve(base.trimEnd('/') + "/").resolve(card.data.word("image")!!)
                    c.resource(URI(address.toASCIIString() + (if (address.rawQuery == null) "?" else "&") + "w=720&h=720"))
                }
            }.getOrNull()?.let { store.keepPicture(widget, it) } }
            val now = java.time.Instant.now(); val changes = WidgetSchedule(feed, reading.readAt, java.time.ZoneId.systemDefault()).nextChange(now)
            val next = if (WidgetKind.TODAY in placed || WidgetKind.TRIP in placed) minOf(until(reading), changes) else until(reading)
            java.time.Duration.between(now, next).coerceAtLeast(java.time.Duration.ofMinutes(1))
        }
    }
    /** The sources a widget can show; for the wallpaper only the albums. */
    internal fun widgetSourcesBlocking(kind: WidgetKind?): List<WidgetSource> = background { c, owner ->
        WidgetStore(context).adopt(owner)
        val language = java.util.Locale.getDefault().language
        val cards = if (kind == null) emptyList() else kind.offers(c.widgets()).map { WidgetSource(it.app!!, it.id, it.title(language), false) }
        cards + if (kind == WidgetKind.NEWS) emptyList() else c.wallpaperSources(language).map { WidgetSource(it.app, it.id, it.title, true) }
    }.orEmpty()
    internal fun rotateWallpaperBlocking(stopped: () -> Boolean) {
        background { c, owner ->
            val store = WidgetStore(context); store.adopt(owner)
            val source = store.wallpaper ?: return@background
            val size = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            val picture = c.wallpaper(size.width(), size.height(), WallpaperSource(source.app, source.id, source.title))
            // The home screen only: a lock screen shows its picture to anyone who holds the phone.
            if (!stopped() && store.wallpaper == source) android.app.WallpaperManager.getInstance(context).setStream(picture.inputStream(), null, false, android.app.WallpaperManager.FLAG_SYSTEM)
        }
    }

    internal fun syncCarriedBlocking(owner: String, stopped: () -> Boolean) {
        worker.submit {
            if (ending || stopped()) return@submit
            if (carried == null) {
                val target = preferences.getString("origin", null)?.let(ClientAddress::parse) ?: return@submit
                val token = RefreshVault(context, target).read() ?: return@submit
                val c = client ?: connection(target, token).also { client = it }
                homeResult(c) // Verify identity and declarations on this same session executor.
            }
            val library = carried ?: return@submit
            val lease = client ?: return@submit
            if (owner != library.owner) return@submit
            try { library.synchronize(lease, clearWaits = true) { stopped() || ending || carried !== library || client !== lease } }
            catch (failure: Exception) { main.post { nativeSessionRefused(lease) }; throw failure }
            val statuses = library.statuses()
            native?.client?.carried?.publicationWarm()
            main.post { if (carried === library) { carriedStatus = statuses; updateCarriedLauncher(library); native?.publicationChanged() } }
        }.get()
    }

    fun start(fixture: URI? = null) {
        if (started) return
        started = true
        val target = preferences.getString("origin", null)?.let(ClientAddress::parse) ?: fixture ?: origin
        origin = target
        job {
            val vault = RefreshVault(context, target)
            val saved = vault.read()
            if (client == null) client = connection(target, saved)
            if (saved == null) ({ origin = target; screen = Screen.SIGN_IN })
            else try { homeResult(client!!) } catch (failure: Exception) {
                if (failure is java.io.IOException || failure is HttpException && (failure.status >= 500 || failure.status == 429)) cachedHome(client!!) else throw failure
            }
        }
    }
    @SuppressLint("UseKtx") // Observe synchronous commit failure before publishing a rotated grant.
    private fun connection(target: URI, saved: String? = null): HmcClient {
        val vault = RefreshVault(context, target)
        val store = SessionStore(saved) { token ->
            vault.save(token)
            if (token == null) {
                val me = preferences.getString("verified-account-${digest(target.toASCIIString())}", null)
                if (me != null && context.noBackupFilesDir.resolve("carried").resolve(uploadOwner(CarriedAccount.canonicalOrigin(target).toASCIIString(), me)).isDirectory) {
                    CarriedLibrary(context, target, me) {}.account.lockReaders()
                }
            }
            if (token != null && !preferences.edit().putString("origin", target.toASCIIString()).commit()) throw VaultException()
        }
        return HmcClient(target, session = store)
    }
    fun signIn(address: String, username: String, password: String) {
        val target = ClientAddress.parse(address)
        if (target == null) { error = R.string.invalid_address; return }
        if (username.isBlank() || password.isEmpty()) return
        ScanShortcuts.clear(context)
        files.retire()
        clearAttention()
        native?.close(); native = null; carried = null; carriedStatus = emptyMap(); apps = emptyList(); user = ""; selected = null
        uploadsPaused = true
        uploadAccount?.let { uploads.enable(it, false); Uploads.cancel(context, it) }
        job(changes = true) {
            val c = connection(target); client = c
            c.login(username.trim(), password)
            homeResult(c)
        }
    }
    @SuppressLint("UseKtx") // A verified identity is published only after synchronous preference persistence succeeds.
    private fun homeResult(c: HmcClient): () -> Unit {
        val me = c.me()["sub"]?.jsonPrimitive?.content ?: throw ProtocolException("Missing account")
        val response = c.apps()
        val rows = response.launcherApps(c)
        val library = carried?.takeIf { it.origin == c.origin && it.identity == me }
            ?: CarriedLibrary(context, c.origin, me, ::carriedProgress) { id -> main.post { requestCarriedSync(app = id) } }.also { carried = it }
        library.remember(response)
        check(preferences.edit().putString("verified-account-${digest(c.origin.toASCIIString())}", me).commit())
        library.schedule()
        val owner = uploadOwner(c.origin.toASCIIString(), me)
        if (uploadAccount != owner) {
            try { c.sources() }
            catch (failure: Exception) {
                if (failure is HttpException && failure.status == 401) throw failure
                uploads.notice(owner, context.getString(R.string.upload_index_unavailable))
            }
        }
        val adminValue = try {
            (response["me"] as? JsonObject)?.get("is_admin")?.jsonPrimitive?.booleanOrNull
                ?: c.personApi().account().flag("is_admin")
        } catch (failure: Exception) {
            if (!c.session.signedIn) throw failure
            null
        }
        val status = readHomeStatus(c, response)
        val previousUploadAccount = uploadAccount
        uploadAccount = owner
        uploadsPaused = false
        return {
            if (previousUploadAccount != owner) resendUnavailable = emptyList()
            origin = c.origin; user = me; apps = rows; selected = null; webGrant = null; screen = Screen.HOME
            ScanShortcuts.replace(context, c.origin.toASCIIString(), me, rows)
            if (adminValue != null) admin = adminValue
            canDismissAttention = true
            applyHomeStatus(status)
            uploadReceipts = emptyList(); refreshUploads()
            uploadAccount?.let { if (uploads.enabled(it)) Uploads.schedule(context, it, true) }
            requestCarriedSync(response)
            // Placed before the sign-in, or run out while the phone was off. Nothing is read that is still current.
            WidgetWorker.schedule(context)
        }
    }
    private fun cachedHome(c: HmcClient): () -> Unit {
        check(c.session.signedIn)
        val me = preferences.getString("verified-account-${digest(c.origin.toASCIIString())}", null) ?: throw ProtocolException("No verified carried identity")
        val library = CarriedLibrary(context, c.origin, me, ::carriedProgress) { id -> main.post { requestCarriedSync(app = id) } }
        check(library.account.readable())
        val cached = library.launcher() ?: throw ProtocolException("No carried launcher")
        val rows = cached.objects("apps").map { item ->
            val id = item.word("app")!!; val base = item.word("base_path")!!
            c.app(base); LauncherApp(id, item.word("name") ?: id, base, icon = item.word("icon"))
        }
        carried = library
        val statuses = library.statuses()
        return { origin = c.origin; user = me; apps = rows; selected = null; webGrant = null; screen = Screen.HOME
            connectionOk = false; carriedStatus = statuses; library.schedule() }
    }
    private data class HomeStatus(
        val connectionOk: Boolean,
        val attention: AttentionSnapshot?,
        val badges: JsonObject?,
        val style: Result<String?>
    )

    private fun readHomeStatus(c: HmcClient, launcher: JsonObject): HomeStatus {
        val attention = runCatching { readAttention(c) }
        if (!c.session.signedIn) attention.getOrThrow()
        val badges = runCatching { c.badges(launcher) }
        if (!c.session.signedIn) badges.getOrThrow()
        val style = runCatching { c.personApi().account().word("style") }
        if (!c.session.signedIn) style.getOrThrow()
        return HomeStatus(attention.isSuccess, attention.getOrNull(), badges.getOrNull(), style)
    }

    private fun applyHomeStatus(status: HomeStatus) {
        connectionOk = status.connectionOk
        if (status.connectionOk) {
            attention = status.attention
            requestedUpdates = requestedUpdates.intersect(status.attention?.open.orEmpty().map { it.key }.toSet())
        }
        applyBadges(status.badges)
        status.style.onSuccess { iconStyle = it }
    }

    /** The choice in the account menu. The tiles follow at once; a refusal keeps the tick. */
    internal fun chooseStyle(style: String) {
        if (style == iconStyle || busy || screen != Screen.HOME) return
        val library = carried ?: return
        job(failed = { if (error != R.string.sign_in_error) error = R.string.style_unchanged }) {
            val c = requireNotNull(client)
            val saved = c.personApi().setStyle(style).word("style")
            val read = runCatching { library.verifyLauncher(c) }
            if (!c.session.signedIn) read.getOrThrow()
            ({ iconStyle = saved; if (carried === library) updateCarriedLauncher(library) })
        }
    }

    private fun applyBadges(snapshot: JsonObject?) {
        badgesCurrent = snapshot != null
        if (snapshot != null) badgeSnapshot = snapshot.takeIf { it.flag("available") }
    }

    fun reload(showProgress: Boolean = true, syncCarried: Boolean = true) {
        if (ending || busy || screen !in setOf(Screen.HOME, Screen.SETTINGS)) return
        if (refreshingHome) {
            syncAfterHomeRefresh = syncAfterHomeRefresh || syncCarried
            if (showProgress) showingHomeRefresh = true
            return
        }
        val lease = client ?: return
        val library = carried ?: return
        refreshingHome = true
        syncAfterHomeRefresh = syncCarried
        showingHomeRefresh = showProgress
        worker.execute {
            val result = runCatching {
                val launcher = library.verifyLauncher(lease)
                launcher to readHomeStatus(lease, launcher)
            }
            main.post {
                refreshingHome = false
                showingHomeRefresh = false
                retryingConnection = false
                if (client !== lease || carried !== library || ending) return@post
                result.onSuccess { (launcher, status) ->
                    updateCarriedLauncher(library)
                    applyHomeStatus(status)
                    error = null
                    if (syncAfterHomeRefresh) requestCarriedSync(launcher)
                }.onFailure {
                    connectionOk = false
                    badgesCurrent = false
                    nativeSessionRefused(lease)
                }
            }
        }
    }

    private fun readAttention(c: HmcClient): AttentionSnapshot? = try {
        AttentionSnapshot.from(c.personApi().attention())
    } catch (failure: HttpException) {
        if (failure.status in listOf(403, 404)) null else throw failure
    }

    internal fun retryConnection(onStart: () -> Unit) {
        if (busy || connectionOk || retryingConnection || screen != Screen.HOME) return
        retryingConnection = true
        onStart()
        reload()
        if (!refreshingHome) retryingConnection = false
    }

    internal fun showAttention() {
        if (!busy && attention != null) { attentionDetail = null; screen = Screen.ATTENTION }
    }

    internal fun showAttentionDetail(item: AttentionItem?) { attentionDetail = item }

    internal fun showSettings() {
        if (admin && !busy && screen == Screen.HOME) screen = Screen.SETTINGS
    }

    /** Pages of HMC that any signed-in person has. */
    internal fun openAccountPage() { if (!busy) openHmcPage(origin.resolve("/_hmc/account"), R.string.account_page, Screen.HOME) }
    internal fun openWebHome() { if (!busy) openHmcPage(origin.resolve("/"), R.string.web_home, Screen.HOME) }
    internal fun openRoutingActivity() { if (screen == Screen.RECEIPTS && !busy) openHmcPage(origin.resolve("/_hmc/routing/activity"), R.string.routing_activity, Screen.RECEIPTS) }
    internal fun openSettingsPage(page: HmcSettingsPage) {
        if (!admin || busy || screen != Screen.SETTINGS) return
        openHmcPage(origin.resolve(page.path), page.title, Screen.SETTINGS)
    }

    /** "Add an app" on Home: HMC's App Store, its own web page as every settings page is. */
    internal fun openAppStore() {
        if (admin && !busy && screen == Screen.HOME) openHmcPage(origin.resolve("/_hmc/registry/catalogue"), R.string.app_store, Screen.HOME)
    }

    internal fun openAttentionPage(item: AttentionItem) {
        val destination = item.destination(origin)
        if (destination == null) { attentionDetail = item; notice(R.string.attention_page_unavailable); return }
        openHmcPage(destination, R.string.attention_title, Screen.ATTENTION)
    }

    private fun openHmcPage(destination: URI, title: Int, returnTo: Screen) { job {
        require(BrowserPolicy(origin).allows(destination))
        val grant = requireNotNull(client).accessGrant()
        ({
            webReturn = returnTo
            webDestination = destination
            webTitle = context.getString(title)
            webGrant = grant
            screen = Screen.WEB
        })
    } }

    internal fun decideAttention(item: AttentionItem, reason: String, dismiss: Boolean) {
        if (!item.allowsAttentionReason(reason) || (dismiss && !canDismissAttention)) return
        job {
            val updated = requireNotNull(client).personApi().acknowledge(item.key, reason.trim(), dismiss)
            val snapshot = AttentionSnapshot.from(updated)
            val c = requireNotNull(client)
            val launcher = carried?.launcher()
            val badges = launcher?.let { runCatching { c.badges(it) }.apply {
                if (!c.session.signedIn) getOrThrow()
            }.getOrNull() }
            ({ attention = snapshot; applyBadges(badges); requestedUpdates = requestedUpdates.intersect(snapshot.open.map { it.key }.toSet()) })
        }
    }

    internal fun updateAttention(item: AttentionItem) {
        if (item.key in requestedUpdates || item.updateBusy) return
        job {
            val c = requireNotNull(client)
            val snapshot = readAttention(c)
            val current = snapshot?.open?.firstOrNull { it.key == item.key }
            if (current == null || !item.matchesOffer(current)) {
                // Present the fresh item so the user must confirm any changed tag or action.
                ({ attention = snapshot; error = R.string.attention_offer_changed
                    if (snapshot == null) screen = Screen.HOME })
            } else {
                current.startUpdate(c.personApi())
                ({ attention = snapshot; requestedUpdates = requestedUpdates + item.key })
            }
        }
    }

    fun open(app: LauncherApp, item: String? = null) { val beside = ordered == 0; job(on = if (beside) opener else worker) {
        val c = requireNotNull(client)
        val cached = carried?.content(c, app)
        val language = if (cached != null) cached.views.language else runCatching { c.personApi().account().word("language") }.getOrNull()?.takeIf { it.matches(Regex("[a-z]{2}")) }
            ?: java.util.Locale.getDefault().language.takeIf { it.matches(Regex("[a-z]{2}")) } ?: "en"
        val content = cached ?: try {
            val target = c.app(app.base)
            val declaration = target.contract()
            if (declaration.document["views"] == null) null else {
                val live = target.views(language)
                val library = carried
                val native = if (library != null && declaration.document["sync"] != null) {
                    val store = library.account.app(app.id)
                    val metadata = buildJsonObject { put("contract", declaration.document); put("views", live.views.document) }
                    // Written in turn with the sync, a sign-out and a removal, never beside them.
                    if (!beside) store.metadata(metadata)
                    else worker.submit { if (carried === library && client === c) store.metadata(metadata) }.get()
                    ViewsClient(target.withCarriedContract(declaration), live.views, CarriedReader(store, live.views) { main.post { requestCarriedSync(app = app.id) } }.also { it.publicationWarm() })
                } else live
                native.takeIf { it.views.home != null && it.views.layout(it.views.home!!, supportedNativeModules(it.views.app)) != "web" }
            }
        } catch (failure: Exception) { if (!c.session.signedIn) throw failure else null }
        val grant = if (content == null) c.accessGrant() else null
        val page = item?.takeIf { content == null }?.let { uri -> runCatching { c.origin.resolve(c.resolve(uri).word("url")!!) }.getOrNull()?.takeIf(BrowserPolicy(c.origin)::allows) }
        ({ native?.close(); selected = app; webDestination = null; webTitle = null
            if (content != null) {
                native = NativeViewsModel(context, content, { url ->
                    val path = content.app.base.relativize(url).toASCIIString()
                    content.carried?.store?.resource(path) ?: try { c.resource(url) } catch (failure: Exception) { main.post { nativeSessionRefused(c) }; throw failure }
                }, { nativeSessionRefused(c) }, { uris, targets -> stageFiles(uris, targets) }, { url, title -> openNativeWeb(app, url, title) },
                    files.lease(uploadOwner(c.origin.toASCIIString(), user)), ::requestWaitingSync) { url, target, bytes, control, progress ->
                    try { c.downloadFile(url, target, bytes, Uploads.MAX_BYTES, control, progress) }
                    catch (failure: Exception) { main.post { nativeSessionRefused(c) }; throw failure }
                }
                webGrant = null; screen = Screen.NATIVE; native!!.start(item)
            } else { native = null; webGrant = grant; webDestination = page; screen = Screen.WEB }
        })
    } }
    private fun nativeSessionRefused(lease: HmcClient) {
        if (client !== lease || lease.session.signedIn) return
        ScanShortcuts.clear(context)
        files.retire()
        carried?.account?.let { account -> account.refuseReaders(); storage.execute { runCatching { account.lockReaders() } } }
        generation++; busy = false; ending = false; uploadsPaused = true
        WidgetStore(context).lock(); WidgetWorker.schedule(context)
        uploadAccount?.let { Uploads.cancel(context, it) }
        native?.close(); native = null; webDestination = null; webTitle = null
        user = ""; apps = emptyList(); selected = null; webGrant = null; clearAttention()
        error = R.string.sign_in_error; screen = Screen.SIGN_IN; resetBrowser()
    }
    private fun openNativeWeb(app: LauncherApp, url: URI?, title: String?) { job {
        val target = url?.let { origin.resolve(it) }
        require(target == null || BrowserPolicy(origin).allows(target))
        val grant = requireNotNull(client).accessGrant()
        ({ selected = app; webDestination = target; webTitle = title; webGrant = grant; screen = Screen.WEB })
    } }
    fun backFromWeb() {
        when {
            webReturn != null -> {
                screen = requireNotNull(webReturn)
                webReturn = null; webGrant = null; webDestination = null; webTitle = null
            }
            native != null -> { webGrant = null; webDestination = null; webTitle = null; screen = Screen.NATIVE }
            else -> home()
        }
    }
    fun renewWeb(force: Boolean = false, complete: () -> Unit = {}) {
        if (busy || renewalPending || screen != Screen.WEB) return
        renewalPending = true
        job(quiet = !force, finished = { renewalPending = false }) {
            val c = requireNotNull(client)
            if (force) c.refresh()
            val grant = c.accessGrant()
            ({ webGrant = grant; if (error == R.string.connection_error) error = null; complete() })
        }
    }
    private val tileIcons = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    private fun iconAddress(app: LauncherApp): URI? = app.icon?.let { icon -> runCatching {
        // A path belongs to the server, a bare name to the app, as in a page under the app's own address.
        origin.resolve(app.base.trimEnd('/') + "/").resolve(icon).takeIf { BrowserPolicy(origin).allows(it) }
    }.getOrNull() }
    private val freshIcons = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun iconFile(key: String) = context.cacheDir.resolve("icons").resolve(digest(key))
    /** From memory, else the disk: a few kilobytes, read where it is drawn so that no frame goes without. */
    internal fun heldTileIcon(app: LauncherApp): android.graphics.Bitmap? {
        val key = iconAddress(app)?.toASCIIString() ?: return null
        return tileIcons[key] ?: runCatching { iconFile(key).takeIf { it.isFile }?.readBytes()?.let { decodeNativePicture(it, 256) } }.getOrNull()?.also { tileIcons[key] = it }
    }
    /** Kept on disk, so Home looks the same without a connection; read again once per start. */
    internal fun tileIcon(app: LauncherApp): android.graphics.Bitmap? {
        val address = iconAddress(app) ?: return null
        val key = address.toASCIIString(); val file = iconFile(key).also { it.parentFile?.mkdirs() }
        if (key in freshIcons) tileIcons[key]?.let { return it }
        val fresh = client?.let { c -> runCatching { c.resource(address).also { require(it.size <= 2 * 1024 * 1024) } }.getOrNull() }
        if (fresh == null || file.isFile && file.readBytes().contentEquals(fresh)) heldTileIcon(app)?.let { if (fresh != null) freshIcons += key; return it }
        val image = fresh?.let { runCatching { decodeNativePicture(it, 256) }.getOrNull() } ?: return null
        runCatching { val part = java.io.File.createTempFile("icon", null, file.parentFile); part.writeBytes(fresh); part.renameTo(file) }
        tileIcons[key] = image; freshIcons += key
        return image
    }

    /** One app's page in Storage; null shows them all. */
    internal var storageApp by mutableStateOf<String?>(null)
    internal fun showStorage() {
        if (ending || busy || carried == null) return
        selected = null; webGrant = null; storageApp = null; error = null; screen = Screen.STORAGE
    }
    /** What the system browser keeps of the web pages. Its cookies and what a page stored are elsewhere and stay. */
    private fun webBytes(): Long = context.dataDir.resolve("app_webview/Default").let { page ->
        listOf(context.cacheDir.resolve("WebView/Default/HTTP Cache"), page.resolve("GPUCache"), page.resolve("Code Cache"))
            // An empty cache still has its index; counting it would never let the row reach zero.
            .sumOf { folder -> folder.walk().filter { it.isFile && it.name != "index" && it.name != "the-real-index" }.sumOf { it.length() } }
    }
    private val pictureFiles get() = listOf(context.cacheDir.resolve("icons"), context.cacheDir.resolve("cards"))
    private fun bytes(folders: List<java.io.File>) = folders.sumOf { folder -> folder.walk().filter { it.isFile }.sumOf { it.length() } }
    /** Walks the folders: never on the UI thread. */
    internal fun readStorage(): StorageReading? = carried?.let { StorageReading(it.storage(), webBytes(), bytes(pictureFiles) + files.bytes()) }
    internal fun clearCachedData() { if (busy) return
        android.webkit.WebView(context).apply { clearCache(true); destroy() }
        job(changes = true) {
            files.clear(); pictureFiles.forEach { it.deleteRecursively() }; tileIcons.clear(); freshIcons.clear()
            ({})
        }
    }
    /** Runs on the sync's own thread, so the sync has ended before anything is erased, and starts again after it. */
    private fun storageJob(library: CarriedLibrary, work: () -> (() -> Unit)) {
        library.halt()
        job(changes = true, finished = { requestCarriedSync() }) { library.resume(); work() }
    }
    /** One copy that cannot be removed does not keep the others. */
    internal fun removeCopies(ids: List<String>, again: Boolean = false) {
        val library = carried ?: return
        if (busy) return
        storageJob(library) {
            val failed = ids.count { id -> runCatching { library.account.app(id).apply { removeCopy(); if (again) keepCopy() } }.isFailure }
            val statuses = runCatching { library.statuses() }.getOrDefault(emptyMap())
            ({ carriedStatus = statuses; if (failed > 0) error = R.string.storage_failed })
        }
    }
    internal fun keepCopy(id: String) {
        val library = carried ?: return
        job(changes = true, finished = { requestCarriedSync(app = id) }) {
            library.account.app(id).keepCopy()
            val statuses = runCatching { library.statuses() }.getOrDefault(emptyMap())
            ({ carriedStatus = statuses })
        }
    }
    internal fun syncApp(id: String) { clearWaits.set(true); requestCarriedSync(app = id) }
    /** [sent] once nothing waits any more; else the page says so and removes nothing. */
    internal fun sendWaiting(ids: List<String>, sent: () -> Unit) {
        val library = carried ?: return
        job {
            val c = requireNotNull(client)
            val left = ids.sumOf { id -> library.send(c, id) }
            if (!c.session.signedIn) throw HttpException(401, ByteArray(0))
            ({ if (left == 0) sent() else error = R.string.storage_unsent })
        }
    }

    /** A file from a page, kept for this session only and handed to the app the person picks. */
    internal fun download(url: URI, name: String, open: (java.io.File) -> Unit) { job {
        val c = requireNotNull(client)
        val lease = files.lease(uploadOwner(c.origin.toASCIIString(), user))
        val file = lease.write("downloads", name) { it.writeBytes(c.resource(url)) }
        val grant = c.accessGrant()
        ({ webGrant = grant; lease.handOver(file) { open(file) } })
    } }
    fun home() {
        if (ending || (screen == Screen.ATTENTION && busy)) return
        val cameBack = screen != Screen.HOME
        webReturn = null; attentionDetail = null; native?.close(); native = null; webDestination = null; webTitle = null
        generation++; busy = false; error = null; selected = null; webGrant = null; screen = Screen.HOME
        if (cameBack) reload(showProgress = false, syncCarried = false)
    }
    fun signOut() { if (busy) return; files.retire(); clearAttention(); ending = true; native?.close(); native = null; webDestination = null; webTitle = null
        ScanShortcuts.clear(context)
        uploadsPaused = true
        uploadAccount?.let { uploads.enable(it, false); Uploads.cancel(context, it) }
        job(changes = true) {
        carried?.wipe(); carried = null
        WidgetStore(context).clear(); WallpaperWorker.cancel(context); WidgetWorker.schedule(context)
        try { client?.logout() } finally {
            client = null
        }
        uploadAccount = null
        ({ carriedStatus = emptyMap(); uploadRows = emptyList(); uploadReceipts = emptyList(); uploadSync = false; uploadMessage = ""; resendUnavailable = emptyList(); user = ""; apps = emptyList(); selected = null; webGrant = null; resetBrowser(); screen = Screen.SIGN_IN })
    } }
    fun forgetUnreadableSession() { files.retire(); job(changes = true) {
        val target = preferences.getString("origin", null)?.let(ClientAddress::parse) ?: origin
        RefreshVault(context, target).save(null)
        client = connection(target)
        ({ origin = target; resetBrowser(); screen = Screen.SIGN_IN })
    } }
    fun showUploads() {
        if (ending || busy) return
        selected = null; webGrant = null; screen = Screen.UPLOADS; refreshUploads()
        refreshDeviceDeletes()
    }
    /** What Home says about uploads beside the sync switch: failures and what still waits. Call from a worker. */
    internal fun uploadSummary(): UploadSummary = uploadAccount?.let { uploads.counts(it) }.orEmpty().let { counts ->
        UploadSummary(counts["failed"] ?: 0, listOf("queued", "sending", "confirming").sumOf { counts[it] ?: 0 }, counts["review"] ?: 0)
    }
    fun refreshUploads() {
        val owner = uploadAccount ?: return
        uploadOriginalAccess = Uploads.originalAllowed(context)
        uploadRows = uploads.rows(owner); uploadSync = uploads.enabled(owner); uploadMessage = uploads.notice(owner)
        deviceDeleteCount = pendingDeviceDeletes(owner)
        compatibleWaitingRoots = uploads.waitingRecoveryRoots(owner)
    }
    internal fun openScan(expectedOrigin: String?, expectedAccount: String?, complete: (ScanSession?) -> Unit) {
        worker.execute {
            val lease = client
            val result = runCatching {
                check(!ending && lease != null && lease.session.signedIn && lease.origin.toASCIIString() == expectedOrigin)
                val me = lease.me().word("sub")!!
                check(me == expectedAccount && uploadAccount == uploadOwner(lease.origin.toASCIIString(), me))
                val entries = scanEntries(lease)
                check(entries.isNotEmpty())
                ScanSession(uploadOwner(lease.origin.toASCIIString(), me), lease.origin.toASCIIString(), me, entries)
            }.getOrNull()
            main.post {
                if (client === lease && lease?.session?.signedIn == true && !ending) {
                    ScanShortcuts.replace(context, lease.origin.toASCIIString(), expectedAccount.orEmpty(), result?.apps.orEmpty())
                    complete(result)
                } else complete(null)
            }
        }
    }
    private fun scanEntries(c: HmcClient): List<LauncherApp> = c.apps().objects("apps").map { item ->
        val id = item.word("app")!!; val base = item.word("base_path")!!
        c.app(base)
        LauncherApp(id, item.word("name") ?: id, base, ScanDeclaration.from(item), item.word("icon"))
    }.filter { it.scan != null }
    private fun scanClient(request: ScanSession): HmcClient {
        val c = requireNotNull(client)
        check(!ending && !uploadsPaused && c.session.signedIn && uploadAccount == request.owner &&
            c.origin.toASCIIString() == request.origin && uploadOwner(request.origin, request.account) == request.owner)
        return c
    }
    internal fun sendScan(request: ScanSession, uri: android.net.Uri, filename: String, destination: String, source: String, complete: (String?) -> Unit) {
        worker.execute {
            val result = runCatching {
                val c = scanClient(request)
                val entries = scanEntries(c)
                main.post { if (client === c && uploadAccount == request.owner && !ending) ScanShortcuts.replace(context, request.origin, request.account, entries) }
                val target = entries.single { it.id == destination }
                check(scanClient(request) === c)
                val targets = buildJsonArray { add(buildJsonObject { put("app", target.id); target.scan?.hint?.let { put("hint", it) } }) }
                val row = uploads.rows(request.owner).firstOrNull { it.source == source }
                    ?: uploads.stage(request.owner, uri, source = source, review = false, targets = targets.toString(), destination = target.name,
                        nameOverride = requireNotNull(ScanNames.normalize(filename)), mimeOverride = "application/pdf",
                        stopped = { ending || client !== c || uploadAccount != request.owner || uploadsPaused })
                row.id
            }.getOrNull()
            main.post {
                if (result != null && uploadAccount == request.owner && !ending) {
                    Uploads.schedule(context, request.owner, uploads.enabled(request.owner)); refreshUploads(); complete(result)
                } else complete(null)
            }
        }
    }
    internal fun refreshScanReceipt(request: ScanSession, row: UploadRow, active: () -> Boolean, complete: (Boolean) -> Unit) {
        worker.execute {
            val refreshed = runCatching {
                if (!active()) return@runCatching false
                val c = scanClient(request)
                val saved = row.scanReceipt()
                val id = saved?.get("id")?.jsonPrimitive?.longOrNull
                val app = row.scanApp() ?: return@runCatching false
                val parameters = if (id != null && id < Long.MAX_VALUE) {
                    mapOf("app" to app, "limit" to "1", "before" to (id + 1).toString())
                } else mapOf("app" to app, "limit" to "50")
                val result = c.api("GET", "receipts", parameters = parameters)?.objects("receipts")
                    ?.firstOrNull { row.matchesScanReceipt(it) && (id == null || it["id"]?.jsonPrimitive?.longOrNull == id) }
                    ?: return@runCatching false
                if (uploadAccount != request.owner || ending || client !== c) return@runCatching false
                uploads.storeScanReceipt(request.owner, row, result)
                true
            }.getOrDefault(false)
            main.post {
                if (refreshed && uploadAccount == request.owner && !ending) refreshUploads()
                complete(refreshed)
            }
        }
    }

    internal fun undoScan(request: ScanSession, rowId: String, receiptId: Long, complete: (Boolean) -> Unit) {
        worker.execute {
            val undone = runCatching {
                val c = scanClient(request)
                val row = uploads.rows(request.owner).single { it.id == rowId }
                val receipt = requireNotNull(row.scanReceipt())
                check(receipt["id"]?.jsonPrimitive?.longOrNull == receiptId && receipt.word("result") == "delivered")
                val result = c.undo(receiptId)
                if (result.word("result") != "undone") return@runCatching false
                uploads.storeScanReceipt(request.owner, row, JsonObject(receipt + ("result" to JsonPrimitive("undone"))))
                true
            }.getOrDefault(false)
            main.post {
                if (undone && !ending && uploadAccount == request.owner) refreshUploads()
                complete(undone && !ending && uploadAccount == request.owner)
            }
        }
    }
    /** The first device to upload asks once for the whole account. Later ones follow what was chosen. */
    var photoSetup by mutableStateOf(false); private set
    var photoSyncAvailable by mutableStateOf(false); private set
    internal var photoDeleteReview by mutableIntStateOf(0); private set
    internal var photoRunning by mutableStateOf(false); private set
    fun beginMediaSync(uploadOnly: Boolean = false) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        job(failed = { error = R.string.photo_sync_unavailable }) {
            var board = c.readSyncBoard()
            // Somebody else choosing first on another device is an answer too.
            if (uploadOnly && board?.revision == 0L) board = SyncBoard(c.saveSyncBoard(0, buildJsonObject { put("sync", false) }).board)
            val undecided = board?.revision == 0L
            ({ if (uploadAccount == owner && client === c) { photoSetup = undecided; if (!undecided) enableSync(true) } })
        }
    }
    fun cancelPhotoSetup() { photoSetup = false }
    fun openPhotoSync() {
        val c = client ?: return
        if (busy || screen != Screen.UPLOADS) return
        // The page itself comes from HMC; a board this app does not understand is not offered at all.
        worker.execute {
            val known = runCatching { c.readSyncBoard() != null }.getOrDefault(false)
            main.post { if (client === c && screen == Screen.UPLOADS) { if (known) openHmcPage(origin.resolve("/_hmc/sync"), R.string.photo_sync_settings, Screen.UPLOADS) else error = R.string.photo_sync_unavailable } }
        }
    }
    internal fun runPhotoSync(kind: PhotoRunKind) {
        val owner = uploadAccount ?: return
        uploadsPaused = false; photoRunning = true
        Uploads.schedule(context, owner, uploads.enabled(owner), kind)
    }
    private val deviceId: String get() = preferences.getString("photoDevice", null) ?: java.util.UUID.randomUUID().toString().also { id -> preferences.edit { putString("photoDevice", id) } }

    /** HMFoto as the photo app of this session, or null where it does not follow a board. */
    private fun photoApp(c: HmcClient): Pair<AppClient, PhotoSyncDeclaration>? {
        val row = c.apps().objects("apps").firstOrNull { it.word("app") == "hmfoto" } ?: return null
        val app = c.app(row.word("base_path")!!)
        return PhotoSyncDeclaration.of(app.contract())?.let { app to it }
    }
    /** After uploads: what this device deleted, what HMFoto deleted, and the device's report. */
    private fun followCorrections(owner: String, c: HmcClient) {
        val (app, declaration) = photoApp(c) ?: return
        if (declaration.corrections) uploads.corrections.follow(owner, app, declaration)
        val waiting = uploads.corrections.pendingCount(owner)
        main.post { if (uploadAccount == owner) { photoCorrectionsAvailable = declaration.corrections; photoCorrectionsWaiting = waiting } }
    }
    internal var photoFindings by mutableStateOf<PhotoFindings?>(null); private set
    internal var photoCorrectionsAvailable by mutableStateOf(false); private set
    internal var photoCorrectionsWaiting by mutableIntStateOf(0); private set
    internal var photoCorrectionMessage by mutableStateOf(""); private set
    private fun <T> corrections(c: HmcClient, work: (AppClient, String) -> T): T {
        val (app, declaration) = photoApp(c)?.takeIf { it.second.corrections } ?: throw ProtocolException("HMFoto offers no corrections")
        return work(app, declaration.path)
    }
    private fun readFindings(c: HmcClient, state: String, after: String?): PhotoFindings = corrections(c) { app, path ->
        val page = app.photoFindings(path, state, after = after)
        PhotoFindings(state, page.objects("items").map { row ->
            fun flag(name: String) = (row[name] as? JsonPrimitive)?.booleanOrNull == true
            PhotoFinding((row["id"] as? JsonPrimitive)?.longOrNull ?: throw ProtocolException("Invalid finding"), row.word("uri") ?: throw ProtocolException("Invalid finding"),
                row.word("kind") ?: throw ProtocolException("Invalid finding"), (row["confidence"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..1.0 } ?: throw ProtocolException("Invalid finding"),
                flag("review"), flag("correctable"), flag("auto"))
        }, page.word("next"))
    }
    internal fun loadPhotoFindings(state: String, more: Boolean = false) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        val before = photoFindings?.takeIf { more && it.state == state }
        job {
            val page = readFindings(c, state, before?.next)
            if (!more) followCorrections(owner, c)
            ({ if (uploadAccount == owner) photoFindings = page.copy(rows = before?.rows.orEmpty() + page.rows) })
        }
    }
    internal fun photoFindingPreview(id: Long, after: Boolean, ready: (android.graphics.Bitmap?) -> Unit) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        worker.execute {
            val image = runCatching { corrections(c) { app, path -> app.photoPreview(path, id, after) }.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
            main.post { if (uploadAccount == owner) { ready(image); if (image == null) error = R.string.connection_error } }
        }
    }
    internal fun decidePhotoFinding(id: Long, accept: Boolean, done: () -> Unit) = changeFindings(done) { app, path ->
        val answer = app.decidePhotos(path, buildJsonArray { addJsonObject { put("id", id); put("decision", if (accept) "accept" else "reject") } }, java.util.UUID.randomUUID().toString())
        if (answer.objects("items").singleOrNull()?.word("result") != "done") throw ProtocolException("The correction was refused")
    }
    internal fun acceptPhotoFindings(percent: Int) = changeFindings({}) { app, path -> app.acceptPhotosAbove(path, percent / 100.0, null, java.util.UUID.randomUUID().toString()) }
    private fun changeFindings(done: () -> Unit, change: (AppClient, String) -> Unit) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        val state = photoFindings?.state ?: return
        job {
            corrections(c, change)
            followCorrections(owner, c)
            val page = readFindings(c, state, null)
            ({ if (uploadAccount == owner) { photoFindings = page; photoCorrectionMessage = ""; done() } })
        }
    }
    internal fun preparePhotoCorrections(ready: (PhotoCorrectionReview) -> Unit) {
        val owner = uploadAccount ?: return
        job {
            val review = uploads.corrections.review(owner)
            val waiting = uploads.corrections.pendingCount(owner)
            ({ if (uploadAccount == owner) { photoCorrectionsWaiting = waiting; if (review.items.isNotEmpty()) ready(review) } })
        }
    }
    internal fun applyPhotoCorrections(review: PhotoCorrectionReview) {
        val c = client ?: return
        if (uploadAccount != review.owner) return
        job {
            val (app, declaration) = photoApp(c) ?: throw ProtocolException("HMFoto is unavailable")
            val result = uploads.corrections.apply(review, app, declaration) { client === c && uploadAccount == review.owner && !ending }
            val waiting = uploads.corrections.pendingCount(review.owner)
            ({ if (uploadAccount == review.owner) {
                photoCorrectionsWaiting = waiting
                photoCorrectionMessage = context.getString(R.string.photo_correction_result, result.written, result.reverted, result.leftAlone)
            } })
        }
    }
    private fun followPhotoBoard(owner: String, c: HmcClient, board: SyncBoard, kind: PhotoRunKind, confirmed: Boolean = false) {
        val (app, declaration) = photoApp(c) ?: return
        uploads.board.observe(owner, board.since("deleted_items", SyncBoard.TO_HMFOTO, declaration))
        val sent = uploads.board.sendGone(owner, app, declaration, board, deviceId, confirmed)
        uploads.board.receiveDeletes(owner, app, declaration, board)
        uploads.board.report(owner, c, deviceId, android.os.Build.MODEL ?: "Android", kind)
        val waiting = if (sent) 0 else uploads.board.goneCount(owner)
        main.post { if (uploadAccount == owner) { photoDeleteReview = waiting; refreshUploads() } }
    }
    /** The person answered the question about many deletes: send them to HMFoto's bin, or keep them there. */
    internal fun decidePhotoDeletes(send: Boolean) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        job {
            if (!send) uploads.board.keepInHmFoto(owner)
            else c.readSyncBoard()?.let { followPhotoBoard(owner, c, it, PhotoRunKind.SYNC, confirmed = true) }
            ({ if (uploadAccount == owner && !send) photoDeleteReview = 0 })
        }
    }
    internal fun prepareCleanup(ready: (PhotoCleanup) -> Unit) {
        val owner = uploadAccount ?: return
        val c = client ?: return
        job {
            val board = c.readSyncBoard()
            val found = if (board == null) null else photoApp(c)?.let { (app, declaration) -> uploads.board.freeable(owner, app, declaration, board) }
            val media = found?.media?.map { it.media.toString() }.orEmpty()
            uploads.board.removing(owner, media)
            ({
                if (uploadAccount == owner && screen == Screen.UPLOADS && !ending && media.isNotEmpty()) ready(found!!)
                else { worker.execute { uploads.board.removed(owner, media.toSet(), emptySet()) }; error = R.string.photo_cleanup_nothing }
            })
        }
    }
    internal fun completeCleanup(cleanup: PhotoCleanup) = worker.execute {
        uploads.completeCleanup(cleanup)
        main.post { if (uploadAccount == cleanup.owner) runPhotoSync(PhotoRunKind.SYNC) }
    }

    fun enableSync(value: Boolean) {
        val owner = uploadAccount ?: return
        uploads.enable(owner, value)
        if (value) { uploadsPaused = false; Uploads.schedule(context, owner, true) }
        else Uploads.cancel(context, owner)
        refreshUploads()
    }
    fun stageFiles(uris: List<android.net.Uri>, targets: JsonArray? = null) {
        val owner = uploadAccount ?: return
        val destination = if (targets != null) native?.tripSnapshot?.trip?.word("name") else null
        job {
            try {
                require(uris.size <= 100)
                for (uri in uris.distinct()) {
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    uploads.stage(owner, uri, targets = targets?.toString(), destination = destination)
                }
                uploads.notice(owner, context.getString(R.string.upload_review_notice))
            } catch (failure: Exception) {
                android.util.Log.w("HMC", "Upload staging failed (${failure.javaClass.simpleName})")
                uploads.notice(owner, context.getString(when (failure) { is OriginalAccessNeeded -> R.string.upload_original_needed; is OriginalUnavailable -> R.string.upload_original_unavailable; else -> R.string.upload_copy_failed })) }
            ({ screen = Screen.UPLOADS; refreshUploads() })
        }
    }
    /** A shared passage goes the way of a file, so the receiving app reads it as one. */
    internal fun stageText(text: String) {
        val owner = uploadAccount ?: return
        job {
            val file = java.io.File.createTempFile("shared", ".txt", context.cacheDir)
            try {
                file.writeText(text)
                uploads.stage(owner, android.net.Uri.fromFile(file), nameOverride = context.getString(R.string.share_text_name), mimeOverride = "text/plain")
                uploads.notice(owner, context.getString(R.string.upload_review_notice))
            } catch (failure: java.io.IOException) { uploads.notice(owner, context.getString(R.string.upload_copy_failed)); android.util.Log.w("HMC", "Text staging failed (${failure.javaClass.simpleName})") }
            finally { file.delete() }
            ({ screen = Screen.UPLOADS; refreshUploads() })
        }
    }
    fun sendReviewed() {
        val owner = uploadAccount ?: return
        uploads.approve(owner); uploadsPaused = false
        Uploads.schedule(context, owner, uploads.enabled(owner)); refreshUploads()
    }
    fun discardReviewed() { uploadAccount?.let { uploads.discardReview(it) }; refreshUploads() }
    fun refreshUploadReceipts() {
        if (screen != Screen.UPLOADS || busy) return
        receiptFilters = ReceiptFilters()
        receiptCursor = null
        receiptDetail = null
        uploadReceipts = emptyList()
        receiptSearchSupported = true
        screen = Screen.RECEIPTS
        loadReceipts(receiptFilters)
    }

    internal fun loadReceipts(filters: ReceiptFilters, older: Boolean = false) {
        if (screen != Screen.RECEIPTS || busy || filters.filename.codePointCount(0, filters.filename.length) > 200) return
        val before = if (older) receiptCursor ?: return else null
        val searchable = receiptSearchSupported
        val owner = uploadAccount
        val lease = client ?: return
        job {
            val (items, next) = lease.uploadReceiptPage(before, 50, filters.app, filters.via,
                filters.result.takeIf { searchable }, filters.filename.trim().takeIf { searchable && it.isNotBlank() })
            if (next != null && (items.isEmpty() || before != null && next >= before)) {
                throw ProtocolException("Receipt cursor did not advance")
            }
            if (owner != null && uploadAccount == owner && client === lease && !ending) {
                items.filter { it.word("result") == "undone" }.mapNotNull { it["id"]?.jsonPrimitive?.longOrNull }
                    .forEach { uploads.recoveredReceiptUndone(owner, it) }
            }
            ({
                if (screen == Screen.RECEIPTS) {
                    receiptFilters = filters
                    receiptCursor = next
                    uploadReceipts = (if (older) uploadReceipts + items else items).distinctBy { it["id"] }
                }
            })
        }
    }

    internal fun openReceipt(row: JsonObject) {
        if (screen != Screen.RECEIPTS || busy || row !in uploadReceipts) return
        receiptItemUnavailable = false
        val uri = liveReceiptUri(row)
        if (uri == null) { receiptDetail = row; return }
        job {
            val c = requireNotNull(client)
            val target = try {
                val resolved = c.resolve(uri)
                val url = resolved.word("url")
                if (url == null || resolved.word("uri") != uri || resolved.word("app") != row.word("app")) null
                else runCatching { c.origin.resolve(url) }.getOrNull()?.takeIf(BrowserPolicy(c.origin)::allows)
            } catch (error: HttpException) {
                if (error.status != 404) throw error else null
            }
            ({
                if (screen == Screen.RECEIPTS) {
                    if (target == null) { receiptItemUnavailable = true; receiptDetail = row }
                    else openHmcPage(target, R.string.upload_receipts, Screen.RECEIPTS)
                }
            })
        }
    }

    internal fun undoReceipt(row: JsonObject) {
        val owner = uploadAccount ?: return
        val id = row["id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: return
        if (screen != Screen.RECEIPTS || busy || row !in uploadReceipts || row.word("result") != "delivered") return
        val lease = client ?: return
        job {
            check(uploadAccount == owner && client === lease && !ending)
            val reply = lease.undo(id)
            val undone = reply.word("result") == "undone"
            if (undone) uploads.recoveredReceiptUndone(owner, id)
            ({
                if (uploadAccount == owner && screen == Screen.RECEIPTS) {
                    if (undone) {
                        refreshUploads()
                        loadReceipts(receiptFilters)
                    } else error = R.string.receipt_undo_refused
                }
            })
        }
    }

    internal fun backFromReceipts() {
        if (busy) return
        if (receiptDetail != null) {
            receiptDetail = null
            receiptItemUnavailable = false
        } else showUploads()
    }

    private fun pendingDeviceDeletes(owner: String) = uploads.deviceDeleteCount(owner) + uploads.board.receivedCount(owner)
    internal fun refreshDeviceDeletes() {
        val owner = uploadAccount ?: return
        val lease = client ?: return
        val hmFoto = apps.firstOrNull { it.id == "hmfoto" } ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (checkingDeviceDeletes || ending || busy || (owner == lastDeviceDeleteOwner && now < nextDeviceDeleteCheck)) return
        lastDeviceDeleteOwner = owner
        nextDeviceDeleteCheck = now + 30_000
        checkingDeviceDeletes = true
        worker.execute {
            try {
                val app = lease.app(hmFoto.base)
                for (pageNumber in 0 until 5) {
                    if (client !== lease || uploadAccount != owner || ending) break
                    val cursor = uploads.deviceDeleteCursor(owner)
                    val page = app.deviceDeletes(cursor)
                    if (client !== lease || uploadAccount != owner || ending) break
                    uploads.queueDeviceDeletes(owner, cursor, page)
                    if (page.requests.size < 100) break
                }
            } catch (_: Exception) {
                main.post { nativeSessionRefused(lease) }
            } finally {
                main.post {
                    checkingDeviceDeletes = false
                    if (uploadAccount == owner && client === lease) deviceDeleteCount = pendingDeviceDeletes(owner)
                }
            }
        }
    }

    internal fun prepareDeviceDeletes(ready: (DeviceDeleteReview) -> Unit) {
        val owner = uploadAccount ?: return
        if (screen != Screen.UPLOADS || deviceDeleteCount == 0) return
        job {
            // Deletes that follow the board need its policy as it is now; explicit ones carry their own.
            val followed = if (uploads.board.receivedCount(owner) == 0) emptyList() else runCatching {
                val c = requireNotNull(client)
                val board = c.readSyncBoard()
                val declaration = photoApp(c)?.second
                if (board?.since("deleted_items", SyncBoard.TO_DEVICE, declaration) != null) uploads.board.receivedDeletes(owner) else emptyList()
            }.getOrDefault(emptyList())
            val review = uploads.prepareDeviceDeletes(owner, followed)
            uploads.board.removing(owner, review.originals.map { it.media.toString() })
            ({
                if (uploadAccount == owner && screen == Screen.UPLOADS && !ending) {
                    deviceDeleteCount = pendingDeviceDeletes(owner)
                    if (review.unverified > 0) error = R.string.upload_device_delete_unverified
                    if (review.originals.isNotEmpty()) ready(review)
                }
            })
        }
    }

    internal fun completeDeviceDeletes(review: DeviceDeleteReview) {
        worker.execute {
            uploads.completeDeviceDeletes(review)
            main.post {
                if (uploadAccount == review.owner) deviceDeleteCount = pendingDeviceDeletes(review.owner)
            }
        }
    }

    internal fun previewFailedMedia(id: String, read: (android.graphics.Bitmap?) -> Unit) {
        val owner = uploadAccount ?: return
        job {
            val image = runCatching { uploads.previewFailure(owner, id) }.getOrNull()
            ({ if (uploadAccount == owner) read(image) else image?.recycle() })
        }
    }

    internal fun sendCompatibleCopy(id: String) {
        val owner = uploadAccount ?: return
        job {
            val result = runCatching { uploads.convertFailure(owner, id) }
            if (result.isSuccess && uploadAccount == owner && !ending) {
                Uploads.schedule(context, owner, uploads.enabled(owner))
            }
            ({
                if (uploadAccount == owner) {
                    if (result.isFailure) error = R.string.upload_compatible_failed
                    refreshUploads()
                }
            })
        }
    }

    fun removeFailedUploads() { uploadAccount?.let { uploads.discardFailed(it) }; refreshUploads() }
    fun retryWaitingUploads() {
        val owner = uploadAccount ?: return
        Uploads.schedule(context, owner, uploads.enabled(owner))
        refreshUploads()
    }

    fun retryUploads(id: String? = null) {
        val owner = uploadAccount ?: return
        job {
            val missing = uploads.resend(owner, id)
            Uploads.schedule(context, owner, uploads.enabled(owner))
            ({
                if (uploadAccount == owner) {
                    resendUnavailable = missing
                    refreshUploads()
                }
            })
        }
    }

    fun refreshUploadDelivery() {
        val owner = uploadAccount ?: return
        val c = client ?: return
        if (checkingUploadDelivery || busy) return
        checkingUploadDelivery = true
        worker.execute {
            runCatching { if (client === c && uploadAccount == owner && !ending) uploads.refreshDelivery(owner, c) }
            main.post {
                checkingUploadDelivery = false
                if (uploadAccount == owner && client === c) refreshUploads()
            }
        }
    }
    internal fun uploadNotice(owner: String, message: String) {
        uploads.notice(owner, message)
        main.post { if (uploadAccount == owner) refreshUploads() }
    }
    internal fun deliverUploads(owner: String, kind: PhotoRunKind = PhotoRunKind.SYNC, stopped: () -> Boolean) {
        val lease = try { worker.submit<HmcClient> {
            if (ending || stopped()) throw UploadStopped()
            val target = preferences.getString("origin", null)?.let(ClientAddress::parse) ?: throw UploadStopped()
            val c = client ?: connection(target, RefreshVault(context, target).read()).also { client = it }
            val identity = c.me()["sub"]?.jsonPrimitive?.content ?: throw ProtocolException("Missing account")
            if (uploadOwner(c.origin.toASCIIString(), identity) != owner) throw UploadStopped()
            c
        }.get() } catch (failure: java.util.concurrent.ExecutionException) { throw (failure.cause as? Exception ?: failure) }
        synchronized(uploads.deliveryLock) {
            try {
                // A policy that cannot be read stops the run: an old one is never assumed.
                val board = lease.readSyncBoard()
                main.post { if (uploadAccount == owner) photoSyncAvailable = board != null }
                uploads.run(owner, lease, { stopped() || uploadsPaused || client !== lease }, newItems = board?.uploadsNewItems ?: true, everything = kind == PhotoRunKind.CHECK) {
                    main.post { if (uploadAccount == owner) refreshUploads() }
                }
                if (board != null && !stopped() && client === lease) followPhotoBoard(owner, lease, board, kind)
                // No row of the board gates these: accepting one was the person's decision about that photograph.
                if (!stopped() && client === lease) followCorrections(owner, lease)
            } finally { main.post { photoRunning = false } }
        }
    }
    fun prepareBrowser(complete: () -> Unit) {
        val owner = origin.toASCIIString() + "\u0000" + user
        if (browserOwner == owner) { complete(); return }
        clearBrowser { cleared ->
            if (!cleared) { notice(R.string.webview_update_required); return@clearBrowser }
            if (screen == Screen.WEB && origin.toASCIIString() + "\u0000" + user == owner) {
                browserOwner = owner; complete()
            }
        }
    }
    private fun resetBrowser() { browserOwner = null; clearBrowser() }
    fun notice(message: Int) { error = message }
    private fun clearAttention() {
        attention = null; attentionDetail = null; requestedUpdates = emptySet()
        webReturn = null; connectionOk = false; admin = false; iconStyle = null; canDismissAttention = false
        badgeSnapshot = null; badgesCurrent = false
    }

    /** [changes]: it replaces the account or its copies, so nothing may overtake it. */
    private fun job(quiet: Boolean = false, changes: Boolean = false, on: java.util.concurrent.Executor = worker, finished: () -> Unit = {}, failed: () -> Unit = {}, work: () -> (() -> Unit)) {
        if (busy) return
        busy = !quiet; if (!quiet) error = null
        if (changes) ordered++
        val stamp = ++generation
        on.execute {
            try {
                val update = work()
                main.post { if (changes) ordered--; finished(); if (stamp == generation) { busy = false; ending = false; update(); followWidget() } }
            } catch (failure: Exception) {
                val retained = client?.session?.signedIn == true
                val target = client?.origin
                val message = when (failure) {
                    is VaultException, is CredentialPersistenceException -> R.string.storage_error
                    is HttpException -> if (failure.status == 401) R.string.sign_in_error else R.string.connection_error
                    else -> R.string.connection_error
                }
                main.post { if (changes) ordered--; finished(); if (stamp == generation) {
                    busy = false; ending = false; error = message; failed()
                    if (target != null) origin = target
                    if (!retained) { carried?.account?.lockReaders(); native?.close(); native = null; clearAttention(); screen = Screen.SIGN_IN; user = ""; apps = emptyList(); selected = null; webGrant = null; resetBrowser() }
                    else if (screen == Screen.STARTING || screen == Screen.SIGN_IN) screen = Screen.HOME
                    followWidget()
                } }
            }
        }
    }
    companion object {
        fun clearBrowser(complete: (Boolean) -> Unit = {}) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingData(WebStorage.getInstance()) {
                    CookieManager.getInstance().removeAllCookies { complete(true) }
                }
            } else {
                // Refuse the next browser session unless cleanup can be observed completing.
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies { complete(false) }
            }
        }
    }
}
