package com.arzumani.hmdroid

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.work.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.net.URI
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owned by the session executor. Native readers only enqueue commands under the SDK file lock. */
internal class CarriedLibrary(private val context: Context, val origin: URI, val identity: String,
    private val progressed: () -> Unit = {}, private val changed: (String) -> Unit) {
    val account = CarriedAccount(context.noBackupFilesDir.resolve("carried"), origin, identity) { directory ->
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
    val owner = uploadOwner(origin.toASCIIString(), identity)
    private val albumImages = AlbumDeviceImages(context, owner)
    init { account.apps().forEach { id -> runCatching { account.app(id).finishRemoval() } } }
    @Volatile private var halted = false
    private val downloads: MutableSet<DownloadControl> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Ends a running sync at its next step, also while a file waits for its next byte. */
    fun halt() { halted = true; downloads.forEach { it.cancel() } }
    fun resume() { halted = false }
    private fun carry(client: HmcClient, url: URI, file: java.io.File, bytes: Long) {
        val control = DownloadControl(); downloads += control
        try { if (halted) throw UploadStopped(); client.resourceFile(url, file, bytes, control) } finally { downloads -= control }
    }
    /** Every app that keeps something here or was told to keep nothing, largest first. */
    fun storage(): List<StoredApp> {
        val names = launcher()?.objects("apps").orEmpty().associate { it.word("app")!! to (it.word("name") ?: it.word("app")!!) }
        return (names.keys + account.apps()).map { id ->
            val store = account.app(id)
            StoredApp(id, names[id] ?: id, store.copyBytes(), runCatching { CarriedOutbox(store).waiting() }.getOrDefault(0),
                id in names && runCatching { store.removed }.getOrDefault(false), runCatching { store.publication()?.word("completed") }.getOrNull())
        }.filter { it.bytes > 0 || it.waiting > 0 || it.removed }.sortedWith(compareByDescending<StoredApp> { it.bytes }.thenBy { it.name })
    }
    /** Sends what waits in one app, whether or not a copy is kept. Answers how many changes are left. */
    fun send(client: HmcClient, id: String): Int {
        val outbox = CarriedOutbox(account.app(id))
        val base = launcher()?.objects("apps")?.firstOrNull { it.word("app") == id }?.word("base_path") ?: return outbox.waiting()
        val target = client.app(base)
        val contract = AppContract.parse(outbox.store.metadata()!!["contract"].toString().toByteArray(), target.base)
        outbox.retry(); outbox.drain(target.withCarriedContract(contract))
        return outbox.waiting()
    }
    fun launcher() = account.metadata()?.get("launcher") as? JsonObject
    fun remember(launcher: JsonObject, language: String? = null) = account.metadata(buildJsonObject {
        put("launcher", launcher); put("language", language ?: account.metadata()?.word("language") ?: java.util.Locale.getDefault().language)
    })
    fun content(client: HmcClient, app: LauncherApp): ViewsClient? {
        check(launcher()?.objects("apps")?.any { it.word("app") == app.id && it.word("base_path") == app.base } == true)
        val store = account.app(app.id)
        val metadata = store.metadata() ?: return null
        val target = client.app(app.base)
        val contract = AppContract.parse(metadata["contract"].toString().toByteArray(), target.base)
        val document = ViewsDocument.parse(metadata["views"].toString().toByteArray(), account.metadata()?.word("language") ?: "en", app.id,
            contract.document["entities"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        return ViewsClient(target.withCarriedContract(contract), document, CarriedReader(store, document) { changed(app.id) }.also { it.publicationWarm() })
    }
    fun verifyLauncher(client: HmcClient): JsonObject {
        val old = launcher()?.objects("apps").orEmpty()
        try {
            if (client.me().word("sub") != identity) {
                account.lockReaders()
                throw ProtocolException("Carried account identity changed")
            }
            val response = client.apps()
            val fresh = response.launcherApps(client)
            old.filter { prior -> fresh.none { it.id == prior.word("app") } }
                .forEach { account.app(it.word("app")!!).refuse() }
            remember(response)
            return response
        } catch (failure: Exception) {
            val refused = !client.session.signedIn || !account.readable() || failure is HttpException && failure.status in setOf(401, 403)
            old.forEach { entry ->
                val store = account.app(entry.word("app")!!)
                if (refused) store.refuse() else if (!store.status().flag("locked")) store.status("Offline; previous complete copy retained")
            }
            if (refused) account.lockReaders()
            progressed()
            throw failure
        }
    }
    /** Each app sends its own queue before it reads changes, side by side, so a slow or broken app delays no other. */
    fun synchronize(client: HmcClient, verifiedLauncher: JsonObject? = null, only: Set<String>? = null, clearWaits: Boolean = false, ended: () -> Boolean = { false }) {
        val stopped = { halted || ended() }
        if (stopped() || launcher() == null) return
        val launcher = if (only != null && account.readable()) launcher()!! else verifiedLauncher ?: verifyLauncher(client)
        if (only == null) {
            val language = try { client.personApi().account().word("language") }
            catch (failure: Exception) { if (!client.session.signedIn) throw failure else null }
            remember(launcher, language)
        }
        val reauthorizing = !account.readable()
        if (reauthorizing) {
            launcher.objects("apps").forEach { account.app(it.word("app")!!).refuse() }
            account.authorize() // Each previously locked app still requires its complete authorized snapshot.
        }
        val rows = launcher.objects("apps").filter { reauthorizing || only == null || it.word("app") in only }
        if (rows.isEmpty()) return
        val pool = Executors.newFixedThreadPool(minOf(4, rows.size))
        try {
            rows.map { entry -> pool.submit { synchronizeApp(client, entry, clearWaits || reauthorizing, stopped) } }.forEach {
                try { it.get() } catch (failure: ExecutionException) { throw failure.cause as? Exception ?: failure }
            }
        } finally { pool.shutdownNow() }
    }
    private fun synchronizeApp(client: HmcClient, entry: JsonObject, clearWaits: Boolean, stopped: () -> Boolean) {
        if (stopped()) return
        val id = entry.word("app")!!
        val store = account.app(id)
        try {
            val target = client.app(entry.word("base_path")!!)
            val contract = target.contract()
            if (contract.document["sync"] == null || contract.document["views"] == null) return
            val live = target.views()
            val previousSync = (store.metadata()?.get("contract") as? JsonObject)?.get("sync")
            if (previousSync != null && previousSync != contract.document["sync"]) store.refuse()
            store.metadata(buildJsonObject { put("contract", contract.document); put("views", live.views.document) })
            val outbox = CarriedOutbox(store)
            fun send() {
                if (clearWaits) outbox.retry()
                outbox.drain(target) { stopped() }
            }
            // A locked copy may not be read, its queue included, until a whole authorized walk has replaced it.
            val locked = store.status().flag("locked")
            if (!locked) send()
            if (store.removed) {
                // The app answered this account, so its queue may be read. Nothing else is locked: no copy is here.
                store.status("Online only", false)
                if (locked) send()
                progressed()
                return
            }
            val wire = SyncClient(target.withCarriedContract(contract))
            store.status("Downloading carried items")
            progressed()
            fun pull() = store.pullFiles({ since, after -> if (stopped()) throw UploadStopped(); progressed(); wire.page(since, after) },
                { descriptor -> id == "hmfoto" && runCatching { albumImages.resolve(descriptor) != null }.getOrDefault(false) },
                { descriptor, file -> if (stopped()) throw UploadStopped(); progressed(); carry(client, target.base.resolve(descriptor.word("path")!!), file, descriptor["bytes"]!!.jsonPrimitive.long) })
            if (pull()) pull() // A snapshot is followed immediately by changes made during that walk.
            if (locked && !stopped()) { send(); pull() }
            progressed()
        } catch (failure: Exception) {
            val refused = failure is HttpException && failure.status in setOf(401,403,404)
            if (refused) store.refuse() else store.status("Sync interrupted; previous complete copy retained")
            progressed()
            if (!client.session.signedIn) { account.lockReaders(); throw failure }
        }
    }
    /** When the earliest change waiting for another attempt may be sent, over all apps. */
    fun nextAttempt(): Long? = launcher()?.objects("apps").orEmpty().mapNotNull { entry ->
        runCatching { CarriedOutbox(account.app(entry.word("app")!!)).nextAttempt() }.getOrNull()
    }.minOrNull()
    fun statuses(): Map<String, String> = launcher()?.objects("apps").orEmpty().associate { entry ->
        val id = entry.word("app")!!
        val store = account.app(id)
        id to store.carriedTileText(context)
    }
    fun schedule() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("carried-$owner", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CarriedWorker>(15, TimeUnit.MINUTES)
                .setInputData(workDataOf("owner" to owner)).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
    fun wipe() { WorkManager.getInstance(context).cancelUniqueWork("carried-$owner"); account.wipe() }
}

internal class StoredApp(val id: String, val name: String, val bytes: Long, val waiting: Int, val removed: Boolean, val completed: String?)

/** A tile has room for one fact. The app itself shows the whole sentence. "!" marks a state without a readable copy. */
internal fun CarriedStore.carriedTileText(context: Context): String {
    val state = status()
    val completed = runCatching { publication()?.word("completed") }.getOrNull()
    return when {
        state.flag("locked") || !owner.readable() -> "! " + context.getString(R.string.carried_tile_refused)
        removed -> context.getString(R.string.storage_online_only)
        completed != null -> context.getString(R.string.carried_tile_ready, EuropeanFormats.completionTime(completed))
        state.word("message").orEmpty().startsWith("Downloading") -> context.getString(R.string.carried_tile_downloading)
        else -> "! " + context.getString(R.string.carried_tile_unavailable)
    }
}

internal fun CarriedStore.carriedStatusText(context: Context, showSyncDetails: Boolean = false): String {
    val state = status()
    val completed = runCatching { publication()?.word("completed") }.getOrNull()
    val message = state.word("message").orEmpty()
    val ready = context.getString(R.string.carried_ready)
    val transient = message.startsWith("Offline") || message.startsWith("Sync interrupted")
    val text = when {
        state.flag("locked") || !owner.readable() -> context.getString(R.string.carried_refused)
        removed -> context.getString(R.string.storage_online_only)
        completed != null && message.startsWith("Complete") -> ready + message.substringAfterLast(": ", "0").toIntOrNull()
            ?.takeIf { it > 0 }?.let { "\n" + context.getString(R.string.carried_missing, it) }.orEmpty()
        completed != null && !showSyncDetails && (transient || message.startsWith("Downloading")) -> ready
        message.startsWith("Downloading") -> context.getString(R.string.carried_downloading)
        completed == null && (transient || message.startsWith("Complete")) -> context.getString(R.string.carried_unavailable)
        message.startsWith("Offline") -> context.getString(R.string.carried_offline)
        message.startsWith("Sync interrupted") -> context.getString(R.string.carried_interrupted)
        else -> message
    }
    return text + completed?.let { "\n" + context.getString(R.string.carried_completed, EuropeanFormats.completionTime(it)) }.orEmpty()
}

class CarriedWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        return try {
            (applicationContext as HmcApplication).session.syncCarriedBlocking(owner) { isStopped }
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}
