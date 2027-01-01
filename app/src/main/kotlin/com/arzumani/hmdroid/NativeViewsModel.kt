package com.arzumani.hmdroid

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.core.net.toUri
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.net.URI
import java.util.concurrent.Executors

/** An address a news row may open: https, a host, and no sign-in details in it. */
internal fun publisherAddress(value: String?): URI? = runCatching { URI(value.orEmpty()) }.getOrNull()
    ?.takeIf { it.scheme.equals("https", true) && !it.host.isNullOrEmpty() && it.rawUserInfo == null }
private val TRIP_FOUND = listOf("record", "document", "note")
internal fun JsonObject.word(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.objects(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

/** Each entry once. The lists are keyed by id: an entry a server names twice would close the app. */
internal fun List<JsonObject>.once() = distinctBy { it.word("id") }
internal fun JsonObject.words(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
internal data class NativePage(val kind: String, val rows: List<JsonObject>, val next: String?, val item: JsonObject?,
    val filters: Map<String, String>, val parameters: Map<String, String>, val layout: String, val dirty: Boolean = false, val pane: String = "content", val album: String? = null, val seenCursors: Set<String> = emptySet()) {
    fun queried(parameters: Map<String, String> = this.parameters, filters: Map<String, String> = this.filters) =
        copy(rows = emptyList(), next = null, parameters = parameters, filters = filters, seenCursors = emptySet())

    fun searched(text: String, picture: Boolean) = queried(
        parameters = if (text.isBlank()) emptyMap() else mapOf("q" to text) + if (picture) mapOf("match" to "picture") else emptyMap(),
        filters = if (picture) emptyMap() else filters
    )

    fun filtered(key: String, value: String?) =
        queried(filters = if (value == null) filters - key else filters + (key to value))
}
internal class NativeDraft(val declaration: JsonObject, val item: JsonObject?, val creatingChoice: String? = null, val carried: CarriedDraft? = null,
    val treePerson: TreePersonForm? = null) {
    val fields = declaration.objects("form")
    val values = mutableStateMapOf<String, String>()
    val files = mutableStateMapOf<String, List<android.net.Uri>>()
    val owned = mutableStateMapOf<String, List<JsonObject>>()
    val stages = mutableMapOf<String, List<String>>()
    init { fields.forEach { field ->
        val key = field.word("key")!!
        values[key] = if (field.word("type") == "secret") "" else (item?.get(key) ?: field["default"])?.takeUnless { it == JsonNull }?.let { value ->
            when (field.word("type")) {
                "items" -> value.jsonArray.joinToString("\n") { it.jsonPrimitive.content.substringAfterLast('/') }
                "lines" -> value.jsonArray.joinToString("\n") { it.jsonPrimitive.content }
                "item" -> value.jsonPrimitive.content.substringAfterLast('/')
                else -> (value as? JsonPrimitive)?.contentOrNull
            }
        } ?: if (field.word("type") == "bool") "false" else ""
    } }
    fun body(): JsonObject? {
        if (treePerson?.accepts(values["rel"], values["person"]) == false) return null
        val result = mutableMapOf<String, JsonElement>()
        fields.forEach { f ->
            val key = f.word("key")!!; val value = values[key].orEmpty(); val type = f.word("type")
            if (type == "file") {
                if (f.flag("required") && files[key].isNullOrEmpty() && owned[key].isNullOrEmpty()) return null
                return@forEach
            }
            if (f.flag("required") && value.isBlank()) return null
            if (value.isEmpty() && type !in setOf("string", "secret")) return@forEach
            if (value.isNotEmpty() && type == "date" && runCatching { java.time.LocalDate.parse(value) }.isFailure) return null
            if (value.isNotEmpty() && type == "datetime" && runCatching { java.time.OffsetDateTime.parse(value) }.isFailure) return null
            result[key] = when (type) {
                "bool" -> JsonPrimitive(value.toBooleanStrictOrNull() ?: return null)
                "int" -> JsonPrimitive(value.toLongOrNull() ?: return null)
                "enum" -> { if (value !in f.words("choices")) return null; JsonPrimitive(value) }
                "url" -> { if (value.isNotEmpty() && runCatching { URI(value).let { it.scheme in setOf("http", "https") && it.host != null } }.getOrDefault(false).not()) return null; JsonPrimitive(value) }
                "secret" -> { if (value.isEmpty()) return@forEach; JsonPrimitive(value) }
                "items", "lines" -> JsonArray(value.lines().filter { it.isNotBlank() }.map(::JsonPrimitive))
                else -> JsonPrimitive(value)
            }
        }
        return JsonObject(result)
    }
}

/** Declared native screens read through the same carried reader whenever the app declares sync. */
internal class NativeViewsModel(private val context: Context, val client: ViewsClient,
    val resource: (URI) -> ByteArray, private val failure: (Exception) -> Unit, private val importFiles: (List<android.net.Uri>, JsonArray) -> Unit, private val web: (URI?, String?) -> Unit,
    private val files: PrivateFiles.Lease, private val syncAll: () -> Unit,
    private val download: (URI, java.io.File, Long?, DownloadControl, (Long, Long?) -> Unit) -> Unit) {
    val document = client.views
    var carriedLocked by mutableStateOf(false); private set
    var carriedMessage by mutableStateOf(""); private set
    private var showSyncDetails = false
    var pending by mutableStateOf<List<JsonObject>>(emptyList()); private set
    var showPending by mutableStateOf(false)
    var queuedNotice by mutableStateOf(false); private set
    var carriedGeneration by mutableStateOf(""); private set
    private var refreshPending = false
    /** The copy and the pending changes the page was last read for. */
    private var shown: Pair<String, List<JsonObject>>? = null
    /** Set while a reload nobody asked for is started: it leaves the page usable. */
    private var quiet = false
    private var reloading = false
    private var recreating: String? = null
    private var deleteDraft: CarriedDraft? = null
    private fun editDraft(action: JsonObject, kind: String, item: JsonObject?): NativeDraft? {
        val reader = client.carried
        val capture = if (reader != null && reader.declares(kind) && item != null) {
            try { reader.capture(kind, item.word("id")!!) }
            catch (_: Exception) { updateCarriedStatus(); error = R.string.carried_wait_sync; return null }
        } else null
        val source = capture?.item ?: item
        val treePerson = if (document.app == "hmtree" && kind == "person" && source != null) TreePersonForm.of(action, source) else null
        return NativeDraft(action, source, carried = capture, treePerson = treePerson)
    }
    private fun recreationAction(operation: JsonObject): JsonObject? = document.entity(operation.word("kind")!!).objects("actions")
        .firstOrNull { it.word("method") == "POST" && "{id}" !in it.word("path").orEmpty() && !it.flag("many") && supportsNativeForm(it) }
    fun canRecreate(operation: JsonObject) = (operation["answer"] as? JsonObject)?.get("tombstone") is JsonObject && recreationAction(operation) != null
    fun recreatePending(operation: JsonObject) {
        if (busy || !canRecreate(operation)) return
        val action = recreationAction(operation) ?: return
        recreating = operation.word("id")
        page = page.copy(kind = operation.word("kind")!!, item = null, pane = "content")
        tripAction = null; showPending = false
        draft = NativeDraft(action, operation["form"]!!.jsonObject).also { form ->
            operation.objects("files").groupBy { it.word("key")!! }.forEach { (key, values) -> form.owned[key] = values }
        }
    }
    fun syncCarried() {
        if (client.carried == null) return
        showSyncDetails = true
        syncAll()
    }
    fun updateCarriedStatus() {
        val reader = client.carried ?: return
        try {
            val state = reader.store.status()
            val locked = state.flag("locked") || !reader.store.owner.readable()
            val message = reader.store.carriedStatusText(context, showSyncDetails)
            if (state.word("message")?.startsWith("Complete") == true) showSyncDetails = false
            if (locked) hideCarried(message) else { carriedLocked = false; carriedMessage = message }
        } catch (_: Exception) { hideCarried(context.getString(R.string.carried_storage)) }
    }
    private fun hideCarried(message: String) {
        if (!carriedLocked) {
            generation++; busy = false; reloading = false; shown = null; pager.cancel()
            page = page.copy(rows = emptyList(), item = null, next = null, pane = "content")
            tripSnapshot = null; passDeck?.close(); passDeck = null; tripResults = emptyList(); tripMapImage = null
            back.clear(); answer = null; extra = null; albumManifest = emptyList(); calendarReturn = null; calendar?.clear(); finance?.clear(); follow?.clear(); archive?.clear()
        }
        cancelTransfer()
        carriedLocked = true; carriedMessage = message; dismissDialogs()
    }
    fun publicationChanged() {
        val reader = client.carried ?: return
        updateCarriedStatus()
        if (carriedLocked) return
        try {
            carriedGeneration = reader.store.publication()?.word("generation").orEmpty()
            pending = reader.outbox.operations().filter { it.word("state") !in setOf("sent", "discarded") }
            page.item?.let { item -> if (reader.carries(page.kind) && !reader.windowed(page.kind) && !reader.contains(page.kind, item.word("id")!!)) {
                page = if (back.isNotEmpty()) back.removeAt(back.lastIndex).copy(dirty = true) else page.copy(item = null, rows = emptyList(), dirty = true)
            } }
            retainTrip(chosenTrip?.let(reader.outbox::resolve))
            val before = shown; shown = carriedGeneration to pending
            // The calendar and kinds without a carried copy are read from the server, which this says nothing about.
            if (before == shown && error == null && !busy && !reloading && !page.dirty && !isCalendar && !isFinance && reader.carries(page.kind)) return
            if (before != shown) back.indices.forEach { back[it] = back[it].copy(dirty = true) }
            if (busy) refreshPending = true else if (before == null) reload() else reloadQuietly()
        } catch (_: Exception) { hideCarried(context.getString(R.string.carried_storage)) }
    }
    fun additionalPreviews(): List<String> {
        val item = page.item ?: return emptyList()
        val reader = client.carried ?: return emptyList()
        val raw = reader.store.change("hm://${document.app}/${page.kind}/${item.word("id")}") ?: return emptyList()
        val displayed = entity.objects("fields").filter { it.word("type") == "image" }.mapNotNull { item.word(it.word("key")!!) }
        return raw.objects("resources").filter { it.word("mime").orEmpty().startsWith("image/") }.mapNotNull { it.word("path") }.filter { it !in displayed }.distinct()
    }
    fun canRemovePending(operation: JsonObject) = client.carried?.outbox?.removable(operation) == true
    fun removePending(id: String) {
        job { val reader = requireNotNull(client.carried)
            reader.outbox.discard(id)
            reader.requestSync()
            val rows = reader.outbox.operations().filter { it.word("state") !in setOf("sent", "discarded") }
            ({ pending = rows; refreshPending = true })
        }
    }
    fun itemOptions(field: JsonObject, query: String, result: (List<JsonObject>) -> Unit) {
        job { val rows = client.listAll(field.word("of")!!, if (query.isBlank()) emptyMap() else mapOf("q" to query)); ({ result(rows) }) }
    }
    fun treePersonOptions(form: NativeDraft, query: String, result: (List<TreePersonChoice>) -> Unit) {
        val purpose = form.treePerson ?: return
        val relation = form.values["rel"]
        val open = page.filters["tree"]
        val entity = document.entity("person")
        val title = entity.objects("fields").firstOrNull { it.word("role") == "title" }?.word("key").orEmpty()
        job {
            val choices = if (purpose.relatives != null) {
                purpose.relatives[relation].orEmpty().mapNotNull { id ->
                    val person = try { client.detail("person", id) }
                    catch (e: HttpException) { if (e.status in setOf(403, 404)) return@mapNotNull null else throw e }
                    TreePersonChoice(id, person.word(title) ?: id)
                }
            } else {
                val list = entity["list"]!!.jsonObject
                val treeFilter = list.objects("filters").firstOrNull { it.word("key") == "tree" && it.word("path") != null }
                val names = treeFilter?.let { readChoices("person", it).first.objects("items") }.orEmpty()
                    .associate { it.word("id")!! to it.word("title")!! }
                val tree = open?.takeIf { it in names }
                val parameters = if (query.isBlank() || !list.flag("search")) emptyMap() else mapOf("q" to query)
                // Search the open tree separately before the global search, which can cap its results.
                val near = tree?.let { client.listAll("person", parameters, mapOf("tree" to it)) }.orEmpty()
                val nearIds = near.mapNotNull { it.word("id") }.toSet()
                (near + client.listAll("person", parameters)).once().mapNotNull { person ->
                    val id = person.word("id")!!.takeUnless { it == purpose.subject } ?: return@mapNotNull null
                    val life = person.word("life")?.takeIf { it.isNotBlank() } ?: person.word("born")?.take(4)
                    val trees = if (id in nearIds) emptyList() else person.treeReferences("tree", "tree").mapNotNull(names::get)
                    TreePersonChoice(id, person.word(title) ?: id, (listOfNotNull(life) + trees).joinToString(", "))
                }
            }
            ({ if (draft === form) result(choices) })
        }
    }
    fun pickFiles(form: NativeDraft, field: JsonObject, uris: List<android.net.Uri>) {
        val reader = client.carried?.takeUnless { carried -> carried.store.removed ||
            tripAction?.first?.let { !carried.declares(it) } == true
        }
        val key = field.word("key")!!
        val selected = if (field.flag("many")) uris.take(100) else uris.take(1)
        if (reader == null) { form.files[key] = selected; form.stages.remove(key); return }
        job {
            val files = selected.map { uri ->
                val resolver = context.contentResolver
                val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Attachment"
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                val accepts = field.words("accepts")
                require(accepts.isEmpty() || accepts.any { it == mime || it.endsWith("/*") && mime.startsWith(it.removeSuffix("*")) })
                reader.outbox.own(requireNotNull(resolver.openInputStream(uri)), key, name, mime,
                    minOf((field["max_bytes"] as? JsonPrimitive)?.longOrNull ?: Uploads.MAX_BYTES, Uploads.MAX_BYTES))
            }
            ({ form.owned[key] = files })
        }
    }
    private fun connected(): Boolean = context.getSystemService(android.net.ConnectivityManager::class.java).let { manager ->
        manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
    private fun queue(kind: String, action: JsonObject, item: JsonObject?, body: JsonObject, held: CarriedDraft? = null): Boolean {
        val reader = client.carried ?: return false
        if (!reader.declares(kind)) return false
        if (!runCatching { reader.carries(kind) }.getOrDefault(false)) { updateCarriedStatus(); error = R.string.carried_wait_sync; return true }
        if (action.flag("many") || action.objects("form").any { it.word("type") == "secret" }) { error = R.string.carried_remote; return true }
        val files = draft?.owned?.values?.flatten().orEmpty()
        val capture = draft?.carried ?: held
        val previousDraft = recreating
        job {
            val queryKeys = document.entity(kind)["list"]!!.jsonObject.objects("filters").filter { "path" in it }.mapNotNull { it.word("key") }.toSet()
            val query = if ("{id}" !in action.word("path").orEmpty()) page.filters.filterKeys { it in queryKeys } else emptyMap()
            val op = reader.write(kind, action, item?.word("id"), body, files, query, capture)
            // With a connection the change goes out now, to its own app, whatever else is syncing.
            if (connected()) { reader.outbox.retry(); reader.outbox.drain(client.app, java.time.Duration.ofSeconds(20)) }
            if (!reader.store.owner.readable()) throw HttpException(401, ByteArray(0))
            val answered = reader.outbox.operations().first { it.word("id") == op.word("id") }
            if (answered.word("state") == "failed" && (answered["answer"] as? JsonObject)?.get("tombstone") == null && answered["current"] == null) {
                reader.outbox.withdraw(op.word("id")!!)
                return@job ({ error = R.string.carried_change_refused })
            }
            reader.requestSync()
            previousDraft?.let { reader.outbox.discard(it) }
            val operations = reader.outbox.operations().filter { it.word("state") !in setOf("sent", "discarded") }
            ({ draft = null; tripAction = null; recreating = null; queuedNotice = answered.word("state") != "sent"; pending = operations
                back.indices.forEach { back[it] = back[it].copy(dirty = true) }
                if (eventChanged()) Unit
                else if (action.word("method") == "DELETE") page = if (back.isNotEmpty()) back.removeAt(back.lastIndex).copy(dirty = true) else page.copy(item = null, rows = emptyList(), dirty = true)
                if (kind == "trip" && item == null) retainTrip(op.word("local"))
                refreshPending = true })
        }
        return true
    }
    /** The list on screen came from the device's copy although the server knows more. */
    var fromCopy by mutableStateOf(false); private set
    private fun readList(kind: String, parameters: Map<String, String>, filters: Map<String, String>): Pair<JsonObject, Boolean> {
        val ownPage = parameters["after"]?.startsWith("carried:") == true
        val windowed = client.carried?.windowed(kind) == true
        if (windowed && !ownPage && connected()) try {
            return ViewsClient(client.app, client.views).list(kind, parameters, filters) to false
        } catch (failure: java.io.IOException) { if (parameters["after"] != null) throw failure }
        return client.list(kind, parameters, filters) to windowed
    }
    /** What is new per choice, as the server counts it. A copy knows no counts, so offline there are none. */
    var unread by mutableStateOf<Map<String, Map<String?, Int>>>(emptyMap()); private set
    private fun readChoices(kind: String, filter: JsonObject): Pair<JsonObject, Boolean> {
        val key = filter.word("key")!!
        if (filter.word("seen") != null && connected()) try {
            return ViewsClient(client.app, client.views).choices(kind, key) to true
        } catch (_: java.io.IOException) { }
        val answer = client.choices(kind, key)
        val reader = client.carried
        if (document.app == "hmtree" && key == "tree" && reader?.carries("tree") == true) {
            // The local tree entity includes management rows. The live picker and tabs include active trees only.
            val active = answer.objects("items").filterNot { reader.detail("tree", it.word("id")!!)?.flag("archived") == true }
            return JsonObject(answer + ("items" to JsonArray(active))) to false
        }
        return answer to false
    }
    private fun counts(answer: JsonObject): Map<String?, Int> =
        (listOf<Pair<String?, Int?>>(null to answer.word("unread")?.toIntOrNull()) + answer.objects("items").map { it.word("id") to it.word("unread")?.toIntOrNull() })
            .mapNotNull { (id, count) -> count?.takeIf { it > 0 }?.let { id to it } }.toMap()
    /** The person is looking at this choice now. Never queued, and a refusal changes nothing on screen. */
    private fun markSeen(shown: NativePage) {
        if (shown.item != null || shown.parameters.isNotEmpty() || fromCopy || !connected()) return
        document.entity(shown.kind)["list"]!!.jsonObject.objects("filters").filter { it.word("seen") != null && it.word("key") in unread }.forEach { filter ->
            val key = filter.word("key")!!; val id = shown.filters[key]
            unread = unread + (key to (unread[key].orEmpty() - id))
            executor.execute { runCatching { ViewsClient(client.app, client.views).choiceSeen(shown.kind, key, id) } }
        }
    }
    val isNews get() = document.app == "hmnews" && page.kind == "topic"
    /** One tap reads the article; without one, or without a connection, the topic itself opens. */
    fun openTopic(topic: JsonObject) {
        if (busy) return
        val source = publisherAddress(topic.word("source"))
        if (source == null || !connected() || !openPublisher(source)) detail(topic)
        if (source != null) markRead(topic)
    }
    fun openPublisher(address: URI): Boolean = runCatching {
        // A tab over this screen: Back returns to the same row.
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, address.toASCIIString().toUri())
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtras(android.os.Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }))
    }.isSuccess
    fun openArticle(address: URI) { if (openPublisher(address)) page.item?.let(::markRead) }
    /** A read mark never interrupts reading: it waits in the outbox, or is made again by the next tap. */
    private fun markRead(topic: JsonObject) {
        val id = topic.word("id") ?: return
        val kind = page.kind
        if (!isNews && page.item == null || topic.flag("read")) return
        val action = document.offered(kind, topic).firstOrNull { it.word("id") == "read" && it.word("method") == "POST" && !it.flag("many") && it.objects("form").isEmpty() } ?: return
        executor.execute {
            val sent = runCatching {
                val reader = client.carried
                if (reader != null && reader.carries(kind)) {
                    reader.write(kind, action, id, JsonObject(emptyMap()), emptyList(), emptyMap(), null)
                    if (connected()) { reader.outbox.retry(); reader.outbox.drain(client.app, java.time.Duration.ofSeconds(20)) }
                    reader.requestSync()
                } else client.act(kind, "read", id)
            }.isSuccess
            if (sent) main.post { if (!closed) {
                fun marked(rows: List<JsonObject>) = rows.map { if (it.word("id") == id) JsonObject(it + ("read" to JsonPrimitive(true))) else it }
                page = page.copy(rows = if (page.kind == kind) marked(page.rows) else page.rows, item = page.item?.let { marked(listOf(it)).single() })
                back.indices.forEach { if (back[it].kind == kind) back[it] = back[it].copy(rows = marked(back[it].rows)) }
            } }
        }
    }
    fun searchEverywhere() { selection = emptySet(); selecting = false; page = page.queried(filters = emptyMap()); reload() }
    val entities get() = document.entities
    private val calendarKind = if (document.app == "hmbi") document.entities.firstOrNull { "custom:" + Agenda.MODULE in it.words("layouts") && Agenda.fits(it) }?.word("kind") else null
    /** An entity drawn by its own module comes first, as on the iPhone. */
    private val homeKind get() = calendarKind ?: "card".takeIf { hasCardTabs } ?: document.home!!
    private val hasFinance = document.app == "hmfin" && document.entities.any { it.word("kind") == "month" }
    private fun homePage(pane: String = "content") = NativePage(homeKind, emptyList(), null, null, emptyMap(), emptyMap(), nativeLayout(homeKind), pane = pane)
    var page by mutableStateOf(homePage(if (hasFinance) "fin-accounts" else "content")); private set
    /** HMFin's Accounts and Investments: pages of their own beside the lists it declares. An older HMFin has the lists alone. */
    val finance: FinanceModel? = if (!hasFinance) null else FinanceModel(client, document.language, Handler(Looper.getMainLooper()), context.getString(R.string.native_request_error), failure) {
        if (isFinance) { back.clear(); page = homePage(); reload() }
    }
    /** HMNews's threads and rules. An HMNews from before 0.18.0 has its own page alone. */
    val follow: FollowModel? = if (document.app != "hmnews") null else FollowModel(client, Handler(Looper.getMainLooper()), context::getString, failure) { client.carried?.requestSync(); followed = true }
        .also { it.older = ::openPage }
    /** Something was made, changed or removed there: a thread is a tab of News. */
    private var followed = false
    /** HMArchive's folders and Review. An HMArchive from before 2.35.0 has its own pages alone. */
    val archive: ArchiveModel? = if (document.app != "hmarchivist") null else ArchiveModel(client, Handler(Looper.getMainLooper()), context::getString, failure) { client.carried?.requestSync(); refiled = true }
    /** A document was moved or removed there: Newest is read again. */
    private var refiled = false
    val followConnected get() = client.carried == null || connected()
    val isFinance get() = finance != null && page.pane.startsWith("fin-")
    val financeBoard: FinanceBoard get() = requireNotNull(finance).let { if (page.pane == "fin-investments" || page.pane != "fin-accounts" && back.lastOrNull()?.pane == "fin-investments") it.investments else it.accounts }
    fun has(kind: String) = entities.any { it.word("kind") == kind }
    val financeTabs: List<Pair<String, String>> get() {
        val pages = finance?.takeIf { it.supported == true } ?: return emptyList()
        if (page.item != null || draft != null || extra != null || back.isNotEmpty() || page.pane !in setOf("content", "fin-accounts", "fin-investments")) return emptyList()
        return listOf("fin-accounts" to FinanceWord.ACCOUNTS.text(pages.lang), "fin-investments" to FinanceWord.INVESTMENTS.text(pages.lang)) +
            entities.filter { it.word("kind") in setOf("month", "document") }.map { it.word("kind")!! to title(it) }
    }
    fun financeTab(tab: String) {
        if (busy || tab == (if (isFinance) page.pane else page.kind)) return
        if (tab.startsWith("fin-")) { back.clear(); page = homePage(tab); clearMode(); finance?.show(financeBoard) } else kind(tab)
    }
    fun financePush(pane: String) { if (!busy) { back += page; page = page.copy(pane = pane) } }
    fun financeSent() { if (page.pane == "fin-form") goBack() }
    fun financeWeb(page: URI) = web(page, null)
    fun financeTitle(kind: String, item: JsonObject) = document.entity(kind).objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")?.let { item.word(it) } ?: item.word("id").orEmpty()
    fun financeOpen(kind: String, id: String) { val current = page
        job { val full = client.detail(kind, id); ({ back += current; page = NativePage(kind, emptyList(), null, full, emptyMap(), emptyMap(), nativeLayout(kind)); clearMode() }) }
    }
    /** The bookings behind a bar or a group. The list declares only its month's filters; these are HMFin's own, asked for by name and always live. */
    fun financeBookings(from: java.time.YearMonth, to: java.time.YearMonth, accounts: List<Long>, way: String, group: String?, title: String) {
        if (busy || !has("txn")) return
        back += page
        page = NativePage("txn", emptyList(), null, null, emptyMap(), buildMap { put("from", from.toString()); put("to", to.toString()); put("accounts", accounts.joinToString(",")); put("way", way); group?.let { put("group", it) }; put("title", title) }, "list", pane = "fin-bookings")
        clearMode(); reload()
    }
    private fun readBookings(asked: Map<String, String>, after: String?): JsonObject = requireNotNull(finance).client.bookings(document.entity("txn")["list"]!!.jsonObject.word("path")!!,
        java.time.YearMonth.parse(asked["from"]), java.time.YearMonth.parse(asked["to"]), asked["accounts"].orEmpty().split(',').filter(String::isNotEmpty).map(String::toLong), asked["way"]!!, asked["group"], after)
    private fun nativeLayout(kind: String) = document.layout(kind, supportedNativeModules(document.app).filterTo(mutableSetOf()) { it != Agenda.MODULE || kind == calendarKind })
    val treeTabs: List<String> get() = if (document.app == "hmtree" && page.kind == "person" &&
        entity.words("layouts").contains("custom:hmtree.canvas") && page.item == null && page.pane == "content") {
        listOf("custom:hmtree.canvas", "map", "timeline").filter { it in entity.words("layouts") }
    } else emptyList()
    val treeCanvas get() = treeTabs.isNotEmpty() && page.layout == "custom:hmtree.canvas"
    val treeSettings get() = entities.filter { it.word("kind") in setOf("tree", "union", "place") }
    fun treeTab(layout: String) {
        if (layout !in treeTabs || page.layout == layout || busy) return
        page = page.copy(layout = layout)
    }
    val isTrip get() = document.app == "hmtrip" && page.kind == "trip" && page.layout == "custom:hmtrip.itinerary" && page.item == null
    val tripDeclaration by lazy { TripDeclaration(document) }
    var tripSnapshot by mutableStateOf<TripSnapshot?>(null); private set
    var tripContract by mutableStateOf<JsonObject?>(null); private set
    private val tripSelection = context.getSharedPreferences("carried-selection", Context.MODE_PRIVATE)
    private val tripSelectionKey = client.carried?.store?.let { it.owner.directory.name + ":" + it.app }
    var chosenTrip by mutableStateOf<String?>(tripSelectionKey?.let { tripSelection.getString(it, null) }); private set
    private fun retainTrip(id: String?) { chosenTrip = id; tripSelectionKey?.let { key -> tripSelection.edit { putString(key, id) } } }
    var tripResults by mutableStateOf<List<TripResult>>(emptyList()); private set
    var passDeck by mutableStateOf<TripPassDeck?>(null); private set
    var tripMapImage by mutableStateOf<String?>(null); private set
    fun expiredSession(error: Exception) { failure(error) }
    fun prepareTripPasses(trip: JsonObject) {
        val key = trip.word("id") ?: return
        val ids = tripDeclaration.passIds(trip)
        if (passDeck?.trip == key && passDeck?.ids == ids) return
        passDeck?.close()
        passDeck = ids.takeIf { it.isNotEmpty() }?.let { TripPassDeck(this, key, it).apply { prepare() } }
    }

    fun showTripPasses(first: String? = null) {
        val trip = tripSnapshot?.trip ?: return
        prepareTripPasses(trip)
        if (passDeck == null || page.pane == "trip-passes") return
        back += page
        first?.let { id -> passDeck!!.ids.indexOf(id).takeIf { it >= 0 }?.let { passDeck!!.selected = it } }
        page = page.copy(pane = "trip-passes")
    }
    private var tripAction: Pair<String, JsonObject?>? = null
    private fun readTrip(trip: JsonObject): TripSnapshot {
        val id = trip.word("id")!!
        val full = client.detail("trip", id)
        fun rows(kind: String, reference: String): List<JsonObject> = when {
            tripDeclaration.entity(kind) == null -> emptyList()
            kind == "record" && full[reference] is JsonArray -> tripDeclaration.references(full, reference, kind).map { client.detail(kind, it) }
            tripDeclaration.filtered(kind) -> client.listAll(kind, filters = mapOf("trip" to id))
            else -> tripDeclaration.references(full, reference, kind).map { client.detail(kind, it) }
        }
        return TripSnapshot(full, rows("record", "itinerary").once(), rows("gap", "gaps").once(), rows("note", "notes").once(),
            if (tripDeclaration.filtered("photo")) runCatching { client.list("photo", mapOf("limit" to "6"), mapOf("trip" to id)).objects("items") }.getOrDefault(emptyList()).once() else emptyList(), rows("document", "documents").once())
    }
    fun pickTrip(id: String) {
        if (busy) return
        val selected = page.rows.firstOrNull { it.word("id") == id } ?: return
        job { val result = readTrip(selected); ({ retainTrip(id); tripSnapshot = result; tripResults = emptyList(); tripAnswered = ""; tripQuery = null }) }
    }
    val tripFloats get() = isTrip && page.pane == "content" && draft == null && extra == null && !showPending && !carriedLocked && back.isEmpty()
    var tripSection by mutableStateOf("timeline")
    /** Kept in the model, so the way back from a result finds the words and the answer. */
    var tripQuery by mutableStateOf<String?>(null); private set
    var tripAnswered by mutableStateOf(""); private set
    val tripSearchable get() = tripSnapshot != null && TRIP_FOUND.any(tripDeclaration::searchable)
    fun tripSearch(text: String?) { tripQuery = text; if (text.isNullOrBlank()) { tripResults = emptyList(); tripAnswered = "" } }
    fun findInTrip() {
        val id = tripSnapshot?.trip?.word("id") ?: return; val asked = tripQuery?.trim().orEmpty()
        if (busy || asked.isEmpty() || asked == tripAnswered) return
        job {
            val results = TRIP_FOUND.filter(tripDeclaration::searchable).flatMap { kind -> client.listAll(kind, mapOf("q" to asked), mapOf("trip" to id)).map { TripResult(kind, it) } }
            ({ tripAnswered = asked; tripResults = results })
        }
    }
    private fun gapAction(gap: JsonObject, ignore: Boolean) = if (tripDeclaration.entity("gap") == null) null else document.offered("gap", gap).firstOrNull {
        if (ignore) it.word("id") == "ignore" && it.objects("form").any { f -> f.word("key") == "ignored" } else it.word("id") != "ignore" && it.objects("form").isNotEmpty() && supportsTripForm(it) }
    /** What the app declares as the answer to a warning. */
    fun gapAnswer(gap: JsonObject) = gapAction(gap, false)
    fun canIgnore(gap: JsonObject) = gapAction(gap, true) != null
    fun ignoreGap(gap: JsonObject) {
        val action = gapAction(gap, true) ?: return; if (busy) return
        tripAction = "gap" to gap
        performTrip(action, buildJsonObject { put("ignored", !gap.flag("ignored")) })
    }
    fun tripAction(action: JsonObject, kind: String = "trip", item: JsonObject? = tripSnapshot?.trip) {
        if (busy) return
        tripAction = kind to item
        if (action.objects("form").isEmpty()) performTrip(action, JsonObject(emptyMap())) else draft = editDraft(action, kind, item)
    }
    private fun performTrip(action: JsonObject, body: JsonObject) {
        val (kind, item) = tripAction ?: return
        if (queue(kind, action, item, body)) return
        val current = page
        val form = draft
        job {
            val payload = body.toMutableMap()
            form?.fields?.filter { it.word("type") == "file" }?.forEach { field ->
                val key = field.word("key")!!
                val uris = form.files[key].orEmpty()
                if (uris.isNotEmpty()) {
                    val retained = form.stages[key].orEmpty()
                    val ids = uris.mapIndexed { index, uri ->
                        retained.getOrNull(index)?.let { return@mapIndexed it }
                        val resolver = context.contentResolver
                        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Attachment"
                        val mime = resolver.getType(uri) ?: "application/octet-stream"
                        val accepts = field.words("accepts")
                        require(accepts.isEmpty() || accepts.any { it == mime || it.endsWith("/*") && mime.startsWith(it.removeSuffix("*")) })
                        val limit = (field["max_bytes"] as? JsonPrimitive)?.longOrNull ?: Uploads.MAX_BYTES
                        val id = java.util.UUID.randomUUID().toString()
                        val copy = files.write("staging", "original") { target ->
                            requireNotNull(resolver.openInputStream(uri)).use { input -> target.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024); var size = 0L
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                                    val n = input.read(buffer); if (n < 0) break
                                    size += n; require(size <= limit && size <= Uploads.MAX_BYTES); output.write(buffer, 0, n)
                                }
                            } }
                        }
                        try {
                            val response = SyncClient(client.app).stageFile(id, name, mime, copy)
                            if (response["status"]!!.jsonPrimitive.int !in setOf(200, 201) || response["stage"]!!.jsonObject["attached"] != JsonNull) throw ProtocolException("Stage is already attached")
                        } finally { copy.delete() }
                        form.stages[key] = form.stages[key].orEmpty() + id
                        id
                    }
                    payload[key] = if (field.flag("many")) JsonArray(ids.map(::JsonPrimitive)) else JsonPrimitive(ids.single())
                }
            }
            val fresh = client.act(kind, action.word("id")!!, item?.word("id"), form = JsonObject(payload))
            val refreshed = runCatching {
            val trips = client.listAll("trip").once()
            val id = if (kind == "trip" && item == null) (fresh as? JsonObject)?.word("id") else chosenTrip ?: tripSnapshot?.trip?.word("id")
            val selected = trips.firstOrNull { it.word("id") == id } ?: trips.firstOrNull()
            val result = selected?.let(::readTrip)
            Triple(trips, selected, result)
            }
            ({
                draft = null; tripAction = null
                refreshed.onSuccess { (trips, selected, result) -> retainTrip(selected?.word("id")); tripSnapshot = result; page = current.copy(rows = trips, dirty = false) }
                    .onFailure { problem ->
                        failure(problem as? Exception ?: ProtocolException("Trip readback failed"))
                        if (closed) return@onFailure
                        // The mutation already succeeded. Retry reloads content, never repeats it.
                        val trip = (fresh as? JsonObject)?.takeIf { kind == "trip" }
                        if (trip != null) { retainTrip(trip.word("id")); tripSnapshot = TripSnapshot(trip, emptyList(), emptyList(), emptyList(), emptyList(), emptyList()) }
                        page = current.copy(dirty = true); error = R.string.trip_saved_reload_error
                    }
            })
        }
    }
    /** The card scan is live only: a scan ends within a day, so no copy of it is carried. */
    /** A booking has no Edit button: its fields are tapped, and its notes are a row of the page. */
    val isBooking get() = document.app == "hmtrip" && page.kind == "record" && page.item != null
    val bookingEdit: JsonObject? get() = page.item?.takeIf { isBooking }?.let { item -> document.offered(page.kind, item).firstOrNull {
        it.word("id").orEmpty().startsWith("edit") && it.word("method") == "PATCH" && it.objects("form").isNotEmpty() && supportsNativeForm(it) } }
    val bookingNote: JsonObject? get() = page.item?.takeIf { isBooking }?.let { item -> document.offered(page.kind, item).firstOrNull {
        it.word("id") == "note" && it.word("method") == "POST" && it.objects("form").isNotEmpty() && supportsNativeForm(it) } }
    /** One field of the booking, edited alone: only it is sent. */
    fun editField(key: String) {
        val action = bookingEdit ?: return
        chooseAction(JsonObject(action + ("form" to JsonArray(action.objects("form").filter { it.word("key") == key }))))
    }
    val isCalendar get() = calendar != null && page.kind == calendarKind && page.layout == "custom:" + Agenda.MODULE && page.item == null && page.pane == "content"
    private val calendarChoice = context.getSharedPreferences("calendar", Context.MODE_PRIVATE)
    val calendar: CalendarModel? = calendarKind?.let { kind ->
        val kept = CalendarMode.entries.firstOrNull { it.name == calendarChoice.getString("mode", null) } ?: CalendarMode.THREE
        CalendarModel(client, kind, kept, Handler(Looper.getMainLooper()), ::connected, failure) { mode -> calendarChoice.edit { putString("mode", mode.name) } }
    }
    fun calendarTitle(event: AgendaEvent): String = event.item.word(document.entity(calendarKind!!).objects("fields").firstOrNull { it.word("role") == "title" }?.word("key").orEmpty()) ?: event.id
    fun openOccurrence(event: AgendaEvent) = detail(event.item)
    private val taskKind get() = entities.firstOrNull { it.word("kind") == "task" && "list" in it.words("layouts") }
    /** Calendar, Tasks and Review stand under the shared bars; an event, a form and an answer keep the older header. */
    val timeFloats get() = calendar != null && page.item == null && draft == null && extra == null && page.pane == "content" && !showPending && !carriedLocked && back.isEmpty() &&
        (page.kind == calendarKind || page.kind == taskKind?.word("kind"))
    val timeSection get() = if (page.kind == calendarKind) "calendar" else page.kind
    val timeSections get() = listOfNotNull(BarSection("calendar", title(document.entity(calendarKind!!))), taskKind?.let { BarSection(it.word("kind")!!, title(it)) }, BarSection("review", context.getString(R.string.calendar_review)))
    var timeSearching by mutableStateOf(false); private set
    /** Review is HMC's own web page, drawn under the same bars. */
    var reviewing by mutableStateOf(false)
    fun openTimeSection(id: String) {
        if (busy) return
        if (id == "review") { reviewing = true; web(client.app.base.resolve("review"), context.getString(R.string.calendar_review)); return }
        reviewing = false
        if (id != timeSection) { timeSearching = false; kind(if (id == "calendar") calendarKind!! else id) }
    }
    /** The calendar searches in a list over it; Tasks narrows its own. */
    fun openTimeSearch() { timeSearching = true; if (page.kind == calendarKind) page = page.copy(layout = "list", rows = emptyList(), next = null) }
    fun closeTimeSearch() {
        timeSearching = false
        if (page.kind == calendarKind) { clearMode(); page = homePage(); calendar?.load() } else if (page.parameters["q"].orEmpty().isNotEmpty()) search("")
    }
    fun taskTick(item: JsonObject): JsonObject? = document.offered(page.kind, item).firstOrNull { it.word("method") == "PATCH" && it.objects("form").any { f -> f.word("key") == "completed" } }
    fun finishTask(item: JsonObject) {
        val action = taskTick(item) ?: return; val current = page; val body = buildJsonObject { put("completed", !TaskGroup.done(item)) }
        if (queue(current.kind, action, item, body)) return
        job { client.act(current.kind, action.word("id")!!, item.word("id"), form = body); ({ reload() }) }
    }
    /** Where an event's form was opened from. Leaving it returns there; a change returns to the calendar, read again. */
    private var calendarReturn: NativePage? = null
    private fun leaveEvent(): Boolean { val origin = calendarReturn ?: return false; calendarReturn = null; draft = null; page = origin; return true }
    private fun eventChanged(): Boolean {
        if (!leaveEvent()) return false
        while (page.item != null && back.isNotEmpty()) page = back.removeAt(back.lastIndex)
        calendar?.refresh(); if (!isCalendar) reload()
        return true
    }
    private val eventMaker: Pair<String, JsonObject>? = if (calendarKind == null) null else document.entities.flatMap { e -> e.objects("actions").map { e.word("kind")!! to it } }.filter { (_, action) ->
        action.word("method") == "POST" && "{id}" !in action.word("path").orEmpty() && !action.flag("many") && supportsNativeForm(action) && action.objects("form").any { it.word("type") == "datetime" }
    }.let { found -> found.firstOrNull { (_, action) -> action.objects("form").any { it.word("key") == "start" } } ?: found.firstOrNull() }
    val canCreateEvent get() = eventMaker != null
    private fun stamp(at: java.time.ZonedDateTime) = java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.withNano(0)) // locale-check: wire
    /** Without a time: the next full hour of the day the calendar is on. */
    fun newEvent(at: java.time.LocalDateTime? = null) {
        val (kind, action) = eventMaker ?: return; val shown = calendar ?: return
        if (busy) return
        val start = (at ?: shown.anchor.atTime(minOf(java.time.LocalTime.now().hour + 1, 23), 0)).atZone(shown.zone)
        calendarReturn = page
        page = NativePage(kind, emptyList(), null, null, emptyMap(), emptyMap(), nativeLayout(kind)); clearMode()
        draft = NativeDraft(action, buildJsonObject { put("start", stamp(start)); put("end", stamp(start.plusHours(1))) })
    }
    private fun eventOf(item: JsonObject): Pair<String, String>? {
        val field = document.entity(calendarKind ?: return null).objects("fields").firstOrNull { it.word("type") == "ref" && it.word("of") == "event" } ?: return null
        val match = Regex("hm://${Regex.escape(document.app.orEmpty())}/event/([A-Za-z0-9._~:-]+)").matchEntire(item.word(field.word("key")!!).orEmpty()) ?: return null
        return if (document.entities.any { it.word("kind") == "event" }) "event" to match.groupValues[1] else null
    }
    /** What can be done to the event behind the occurrence on screen: change it, or delete it with every repeat. */
    fun occurrenceActions(): List<JsonObject> {
        val item = page.item?.takeIf { page.kind == calendarKind } ?: return emptyList()
        val (kind, _) = eventOf(item) ?: return emptyList()
        return document.entity(kind).objects("actions").filter { "{id}" in it.word("path").orEmpty() && it.word("method") in setOf("PATCH", "PUT", "DELETE") && supportsNativeForm(it) }
    }
    fun eventAction(action: JsonObject) {
        val current = page; val (kind, id) = current.item?.let(::eventOf) ?: return
        job {
            val event = client.detail(kind, id)
            ({
                if (document.offered(kind, event).none { it.word("id") == action.word("id") }) error = R.string.native_request_error
                else { calendarReturn = current; page = current.copy(kind = kind, item = event); clearMode(); chooseAction(action) }
            })
        }
    }
    val deletesSeries get() = calendarReturn?.item?.flag("repeats") == true || page.kind == "event" && page.item?.word("repeat").let { it != null && it != "never" }
    /** Leaving out the date the delete was opened from: the event's own edit, with that day added to the skipped ones. */
    private fun skipping(): Pair<JsonObject, JsonObject>? {
        val event = page.item?.takeIf { page.kind == "event" && deletesSeries } ?: return null
        val day = calendarReturn?.item?.word("start")?.take(10)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return null
        val edit = document.offered(page.kind, event).firstOrNull { it.word("method") == "PATCH" && it.objects("form").any { field -> field.word("key") == "skipped" } } ?: return null
        return edit to buildJsonObject { put("skipped", Repeats.with(event.word("skipped"), day)) }
    }
    val skipsDate get() = skipping() != null
    fun skipDate() {
        val (action, body) = skipping() ?: return; val capture = deleteDraft
        confirmation = null; deleteDraft = null; perform(action, body, capture)
    }
    private fun moveAction(event: AgendaEvent): JsonObject? {
        if (event.allDay || (event.item["repeats"] as? JsonPrimitive)?.booleanOrNull != false) return null
        val (kind, _) = eventOf(event.item) ?: return null
        return document.entity(kind).objects("actions").firstOrNull { action -> action.word("method") == "PATCH" && "prepare" !in action &&
            action.objects("form").filter { it.word("type") == "datetime" }.map { it.word("key") }.containsAll(listOf("start", "end")) }
    }
    fun canMove(event: AgendaEvent) = !busy && moveAction(event) != null
    fun moveEvent(event: AgendaEvent, to: java.time.LocalDateTime) {
        val action = moveAction(event) ?: return; val (kind, id) = eventOf(event.item) ?: return
        val start = to.atZone(calendar!!.zone)
        val body = buildJsonObject { put("start", stamp(start)); put("end", stamp(start.plusSeconds(event.end.epochSecond - event.start.epochSecond))) }
        if (queue(kind, action, buildJsonObject { put("id", id) }, body)) return
        job { client.act(kind, action.word("id")!!, id, form = body); ({ calendar.refresh() }) }
    }
    val isCardScan get() = document.app == "hmcards" && page.kind == "scan" && page.layout == "custom:hmcards.scan" &&
        page.pane in setOf("content", "card-match", "card-others", "card-photo")
    private val scans = ViewsClient(client.app, document)
    var cardMatches by mutableStateOf<List<JsonObject>>(emptyList()); private set
    var cardMatch by mutableStateOf<JsonObject?>(null); private set
    /** Whose collections this person may open: every child for a parent, their own for a child. The server decides. */
    var cardChildren by mutableStateOf<List<JsonObject>?>(null); private set
    val hasCardTabs get() = document.app == "hmcards" && document.entities.any { it.word("kind") == "scan" && "custom:hmcards.scan" in it.words("layouts") } &&
        document.entities.any { e -> e.word("kind") == "card" && e["list"]!!.jsonObject.objects("filters").any { it.word("key") == "child" && "path" in it } }
    /** Scan, then the children by name; a null id is Scan. */
    val cardTabs: List<Pair<String?, String>> get() =
        if (!hasCardTabs || page.item != null || draft != null || extra != null || back.isNotEmpty() || page.pane != "content" || page.kind !in setOf("scan", "card")) emptyList()
        else listOf<Pair<String?, String>>(null to title(document.entity("scan"))) + cardChildren.orEmpty().map { it.word("id") to it.word("title").orEmpty() }
    val cardTab: String? get() = if (page.kind == "card") page.filters["child"] else null
    fun cardTab(child: String?) { if (busy || child == cardTab) return; if (child == null) kind("scan") else kind("card", mapOf("child" to child)) }
    /** The names on screen stay when they cannot be read. */
    private fun readChildren(): List<JsonObject>? = try { client.choices("card", "child").objects("items") } catch (failure: HttpException) { if (failure.status == 401) throw failure else null } catch (_: java.io.IOException) { null }
    private fun readMatches(kind: String, scan: JsonObject): List<JsonObject> =
        if (document.app == "hmcards" && kind == "scan" && scan.word("state") in setOf("matches", "unsure"))
            scans.list("match", filters = mapOf("scan" to scan.word("id")!!)).objects("items").once() else emptyList()
    fun noCamera() { error = R.string.cards_no_camera }
    /** A photo the camera left in this app's own cache; one from the library is the person's and stays. */
    fun discardPhoto(photo: android.net.Uri) { runCatching { context.contentResolver.delete(photo, null, null) } }
    val takesPlace get() = document.action("scan", "new").objects("form").any { it.word("key") == "place" }
    /** [own] is a photo the camera just took: it has the phone's place. One from the library has its own or none. */
    fun scanCard(photo: android.net.Uri, own: Boolean = false) {
        val current = page
        job {
            val directory = context.cacheDir.resolve("cards").apply { check(mkdirs() || isDirectory) }
            val copy = java.io.File.createTempFile("card-", ".jpg", directory)
            val scan = try {
                val place = if (!takesPlace) null else if (own) CardPlace.here(context) else CardPlace.of(context.contentResolver, photo)
                CardPhoto.write(context.contentResolver, photo, copy)
                val id = java.util.UUID.randomUUID().toString()
                val response = SyncClient(client.app).stageFile(id, "card.jpg", "image/jpeg", copy)
                if (response["status"]!!.jsonPrimitive.int !in setOf(200, 201)) throw ProtocolException("Photo was not staged")
                scans.act("scan", "new", form = buildJsonObject { put("photo", id); place?.let { put("place", it) } }) as JsonObject
            } finally { copy.delete(); if (own) discardPhoto(photo) }
            val together = cardPhoto(scan)
            val rows = together?.let(::readPhoto).orEmpty()
            val matches = if (together == null) readMatches("scan", scan) else emptyList()
            ({
                if (current.item == null) back += current.copy(dirty = true)
                if (together != null) {
                    page = NativePage("scan", rows, null, null, emptyMap(), mapOf("photo" to together), nativeLayout("scan"), pane = "card-photo"); clearMode()
                    return@job
                }
                // The camera stands on Cards too: a scan is a page of its own kind, whatever was on screen.
                page = if (current.kind == "scan") current.copy(item = scan, pane = "content") else NativePage("scan", emptyList(), null, scan, emptyMap(), emptyMap(), nativeLayout("scan"))
                clearMode(); cardMatches = matches
            })
        }
    }
    /** The scans of one photo, read live: a card may have been chosen, collected or ended on its own page. */
    private fun readPhoto(together: String) = cardsOf(scans.list("scan").objects("items").once(), together)
    fun refreshPhoto() { if (page.pane == "card-photo" && !busy && !reloading) reloadQuietly() }
    fun findCard(text: String) {
        val scan = page.item?.word("id") ?: return
        val query = text.trim()
        job {
            val matches = scans.list("match", if (query.isEmpty()) emptyMap() else mapOf("q" to query), mapOf("scan" to scan)).objects("items").once()
            ({ cardMatches = matches })
        }
    }
    /** Changes language or variant of the chosen card. An HMCards before 0.08.0 has no such action and asks for both before it shows a value. */
    val cardChange: JsonObject? get() = document.entity("scan").objects("actions").firstOrNull { it.word("id") == "change" }
    fun chooseCard(match: JsonObject) {
        if (busy) return
        if (cardChange != null) { takeCard(match.word("id") ?: return, JsonObject(emptyMap()), page.pane == "card-others"); return }
        back += page; cardMatch = match; page = page.copy(pane = "card-match")
    }
    fun confirmCard(language: String, variant: String) {
        takeCard(cardMatch?.word("id") ?: return, buildJsonObject { put("language", language); put("variant", variant) }, true)
    }
    /** [opened]: the choice stands on a page of its own over the scan, which closes with it. */
    private fun takeCard(match: String, form: JsonObject, opened: Boolean) {
        val scan = page.item?.word("id") ?: return
        job {
            scans.act("match", "confirm", match, form = form)
            val result = scans.detail("scan", scan)
            ({
                if (opened && back.isNotEmpty()) back.removeAt(back.lastIndex)
                back.indices.forEach { back[it] = back[it].copy(dirty = true) }
                page = page.copy(item = result, pane = "content"); clearMode()
            })
        }
    }
    /** The chosen card is not the right one: its other matches, and the search. */
    fun otherCards() {
        val scan = page.item?.word("id") ?: return
        job {
            val matches = scans.list("match", filters = mapOf("scan" to scan)).objects("items").once()
            ({ back += page; page = page.copy(pane = "card-others"); cardMatches = matches })
        }
    }
    fun changeCard(key: String, word: String) {
        val scan = page.item?.word("id") ?: return
        job {
            val result = scans.act("scan", "change", scan, form = buildJsonObject { put(key, word) }) as JsonObject
            ({ back.indices.forEach { back[it] = back[it].copy(dirty = true) }; page = page.copy(item = result); clearMode() })
        }
    }
    fun readCollections() { job { val rows = client.choices("card", "child").objects("items"); ({ cardChildren = rows }) } }
    fun collectCard(child: String) {
        val scan = page.item?.word("id") ?: return
        job {
            val result = scans.act("scan", "collect", scan, form = buildJsonObject { put("child", child) }) as JsonObject
            client.carried?.requestSync()
            ({ back.indices.forEach { back[it] = back[it].copy(dirty = true) }; page = page.copy(item = result); clearMode() })
        }
    }
    fun archiveTrip() {
        val trip = tripSnapshot?.trip ?: return
        val action = tripDeclaration.archive(trip) ?: return
        tripAction = "trip" to trip
        performTrip(action, buildJsonObject { put("archived", !trip.flag("archived")) })
    }
    /** The trip's own picture of its map, for without a network. */
    val tripPicture get() = tripSnapshot?.trip?.word("map")?.takeIf { tripDeclaration.entity.objects("fields").any { f -> f.word("key") == "map" && f.word("type") == "image" } }
    fun showTripPicture() { val image = tripPicture ?: return; back += page; tripMapImage = image; page = page.copy(pane = "trip-map") }
    fun openTripResult(result: TripResult) = reference("hm://${document.app}/${result.kind}/${result.item.word("id")}")
    /** One file on its way to another app. It runs beside the screen, which stays usable. */
    data class Transfer(val file: JsonObject, val name: String, val done: Long = 0, val total: Long? = null, val failed: Boolean = false)
    var transfer by mutableStateOf<Transfer?>(null); private set
    private val transfers = Executors.newSingleThreadExecutor()
    private var transferControl: DownloadControl? = null
    fun cancelTransfer() { transferControl?.cancel(); transferControl = null; transfer = null }
    fun openFile(file: JsonObject) {
        if (closed || carriedLocked) return
        cancelTransfer()
        val path = file.word("path") ?: return
        val name = file.word("name").orEmpty().map { if (it.isISOControl() || it in "\"/\\") '_' else it }.joinToString("").take(100).ifBlank { "download.bin" }
        val control = DownloadControl().also { transferControl = it }
        val declared = (file["bytes"] as? JsonPrimitive)?.longOrNull
        transfer = Transfer(file, name, total = declared)
        transfers.execute {
            var shown = 0L
            val result = runCatching {
                files.write("downloads", name) { target ->
                    if (client.carried?.store?.copyResource(path, target) != true) {
                        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
                        if ((declared ?: 0) > storage.getAllocatableBytes(storage.getUuidForPath(requireNotNull(target.parentFile)))) throw java.io.IOException("Not enough space")
                        download(client.app.base.resolve(path), target, declared, control) { done, total ->
                            val now = System.nanoTime()
                            if (now - shown > 100_000_000L) { shown = now; main.post { if (transferControl === control) transfer = transfer?.copy(done = done, total = total) } }
                        }
                    }
                }
            }
            main.post {
                if (closed || transferControl !== control) { result.getOrNull()?.delete(); return@post }
                result.onSuccess { target -> transfer = null; transferControl = null; handOver(target, name, file.word("mime")) }
                    .onFailure { problem -> (problem as? Exception)?.let(failure); if (!closed) transfer = transfer?.copy(failed = true) }
            }
        }
    }
    fun retryTransfer() { transfer?.file?.let(::openFile) }
    private fun handOver(target: java.io.File, name: String, mime: String?) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", target)
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = android.content.ClipData.newUri(context.contentResolver, name, uri)
            files.handOver(target) {
                context.startActivity(android.content.Intent.createChooser(intent, context.getString(R.string.open_file)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (_: Exception) { error = R.string.download_error }
    }
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var draft by mutableStateOf<NativeDraft?>(null); private set
    var confirmation by mutableStateOf<JsonObject?>(null); private set
    var choices by mutableStateOf<Map<String, List<JsonObject>>>(emptyMap()); private set
    var months by mutableStateOf(emptyList<JsonObject>()); private set
    var selection by mutableStateOf<Set<String>>(emptySet()); private set
    var selecting by mutableStateOf(false); private set
    var galleryColumns by mutableStateOf<Map<String, Int>>(emptyMap()); private set
    fun columnChoices() = (entity["gallery"] as? JsonObject)?.get("columns")?.jsonArray?.map { it.jsonPrimitive.int } ?: listOf(1, 2)
    fun columns() = galleryColumns[page.kind] ?: columnChoices().first()
    fun columns(value: Int) { if (value in columnChoices()) galleryColumns = galleryColumns + (page.kind to value) }
    var extraKey by mutableStateOf(""); private set
    var extra by mutableStateOf<String?>(null); private set
    var question by mutableStateOf("")
    var answer by mutableStateOf<JsonObject?>(null); private set
    private val back = mutableListOf<NativePage>()
    private var memeGallery: NativePage? = null
    /** Make a meme, over everything else while it is open. */
    var making by mutableStateOf<MemeMaking?>(null); private set
    val makesMemes get() = document.app == "hmeme" && page.kind == "meme"
    fun makeMeme() {
        if (making != null || closed) return
        making = MemeMaking(context, client.app, ::imageBytes, files, failure) { saved -> making?.close(); making = null; if (saved) { memeGallery = memeGallery?.copy(dirty = true); if (!isMemeDraw) reload() } }
    }
    var drawnMeme by mutableStateOf<JsonObject?>(null); private set
    private val memeTrail = mutableStateListOf<JsonObject>()
    private val memeBatch = ArrayDeque<JsonObject>()
    val hasPreviousMeme get() = memeTrail.isNotEmpty()
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var generation = 0L
    private var closed = false
    private val dialogs = mutableSetOf<android.app.Dialog>()
    fun showDialog(dialog: android.app.Dialog) { if (closed) return; leaveField(dialog.context); dialogs += dialog; dialog.setOnDismissListener { dialogs -= dialog }; dialog.show() }
    /** A field that keeps the focus behind a dialog brings the keyboard back over the page when the dialog closes. */
    private fun leaveField(from: Context) {
        val activity = generateSequence(from) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull() ?: return
        val field = activity.currentFocus ?: return
        activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }
    fun dismissDialogs() { dialogs.toList().forEach { it.dismiss() }; dialogs.clear() }
    private val galleryReads = Executors.newFixedThreadPool(2)
    private val pager = GalleryPager(galleryReads, { main.post(it) }) { syncPager() }
    var galleryReading by mutableStateOf(false); private set
    private var failedCursor by mutableStateOf<String?>(null)
    private fun syncPager() { galleryReading = pager.reading; failedCursor = pager.failedCursor }
    val canResumeGallery get() = canPageGallery && failedCursor != null && failedCursor == page.next
    fun retry() {
        if (busy || galleryReading) return
        if (canResumeGallery) { error = null; readGallery(page, failedCursor) } else reload()
    }
    /** The rows on screen with their positions, shared by every read of this page. */
    private var gallery: GalleryRows? = null
    fun galleryRows(): GalleryRows = gallery?.takeIf { it.rows === page.rows } ?: GalleryRows(page.rows).also { gallery = it }
    val pictures = PictureLoader<android.graphics.Bitmap>(Runtime.getRuntime().maxMemory() / 4, 4, { it.allocationByteCount.toLong() }) { key ->
        decodeNativePicture(imageBytes(key.path, carriedOnly = key.generation.startsWith("album:")), key.edge)
    }
    val canPageGallery get() = page.layout == "gallery" && page.pane == "content" && page.item == null &&
        page.parameters["match"] != "picture" && draft == null && extra == null
    private val choiceCache = mutableMapOf<String, Map<String, List<JsonObject>>>()
    val entity get() = document.entity(page.kind)
    val isHmFoto get() = document.app == "hmfoto"
    private val albumPhotoEntity get() = entities.firstOrNull { candidate ->
        candidate.word("kind") == entities.firstOrNull { it.word("kind") == "collection" }?.objects("fields")
            ?.firstOrNull { it.word("key") == "items" && it.word("type") == "ref" }?.word("of") && "gallery" in candidate.words("layouts")
    }
    val hasAlbums get() = isHmFoto && client.carried?.declares("collection") == true && albumPhotoEntity != null
    val isAlbumPane get() = page.pane in setOf("albums", "album", "album-photo")
    var albumManifest by mutableStateOf<List<CollectionAlbum>>(emptyList()); private set
    val currentAlbum get() = albumManifest.firstOrNull { it.uri == page.album }
    private val albumDeviceImages by lazy { AlbumDeviceImages(context, requireNotNull(client.carried).store.owner.let { uploadOwner(it.origin.toASCIIString(), it.account) }) }
    fun showAlbums() {
        if (busy || !hasAlbums) return
        back += page
        page = page.copy(kind = albumPhotoEntity!!.word("kind")!!, item = null, rows = emptyList(), pane = "albums", album = null, layout = "gallery")
        clearMode(); reload()
    }
    private fun albumRows(album: CollectionAlbum): List<JsonObject> {
        val photo = requireNotNull(albumPhotoEntity)
        val thumb = photo.objects("fields").firstOrNull { it.word("role") == "thumb" }?.word("key")
        val title = photo.objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")
        val preview = photo["list"]?.jsonObject?.word("preview")
        return album.members.mapIndexed { index, member -> buildJsonObject {
            put("id", member.uri.substringAfterLast('/'))
            title?.let { put(it, context.getString(R.string.albums_photo, index + 1, album.members.size)) }
            thumb?.let { put(it, member.resource["path"]!!) }
            preview?.let { put(it, member.resource["path"]!!) }
        } }
    }
    fun openAlbum(album: CollectionAlbum) {
        if (busy) return
        back += page; page = page.copy(rows = albumRows(album), item = null, pane = "album", album = album.uri)
    }
    fun openAlbumPhoto(row: JsonObject) {
        if (busy) return
        back += page; page = page.copy(item = row, pane = "album-photo")
    }
    fun albumPath(row: JsonObject): String? = currentAlbum?.members?.firstOrNull { it.uri.substringAfterLast('/') == row.word("id") }?.resource?.word("path")
    fun imageBytes(path: String, carriedOnly: Boolean = false): ByteArray {
        val store = client.carried?.store
        if (hasAlbums && store != null) {
            val descriptor = store.descriptor(path)
            if (descriptor != null) {
                albumDeviceImages.read(descriptor)?.let { return it }
                return store.recoverResource(path) { resource(client.app.base.resolve(path)) }
            }
        }
        if (carriedOnly) throw ProtocolException("Album original is no longer carried")
        return resource(client.app.base.resolve(path))
    }
    val isMemeGallery get() = document.app == "hmeme" && page.kind == "meme" && page.layout == "gallery"
    val isPhotoGallery get() = (isHmFoto || isMemeGallery) && page.layout == "gallery"
    val hasMemeDraw get() = isMemeGallery && (entity["list"] as? JsonObject)?.flag("random") == true && field("thumb") != null
    val isMemeDraw get() = hasMemeDraw && page.pane == "random"
    private val photoPlacesFilter = entities.firstNotNullOfOrNull { photo ->
        if ("gallery" !in photo.words("layouts")) return@firstNotNullOfOrNull null
        val filters = photo["list"]!!.jsonObject.objects("filters").mapNotNull { it.word("key") }.toSet()
        val key = photo.objects("fields").firstNotNullOfOrNull {
            it.word("key")?.takeIf { key -> key in filters && it.word("type") == "ref" && it.word("of") == "place" }
        }
        key?.let { photo.word("kind")!! to it }
    }
    val isPhotoPlaces get() = isHmFoto && page.kind == "place" && photoPlacesFilter != null
    /** The pages the shared bars stand over; an item, a form and an answer keep the older header. */
    val photoFloats get() = (isHmFoto || document.app == "hmeme" && page.kind == "meme") && page.item == null && draft == null && extra == null && !showPending && !carriedLocked &&
        (page.pane == "content" && (isPhotoGallery || isPhotoPlaces) || isMemeDraw || page.pane in setOf("albums", "album"))
    val floats get() = photoFloats || timeFloats || tripFloats || appFloats
    /** Apps whose sections [AppHome] puts together (hmkit design/maui.md). */
    private val sectioned: Boolean get() = when (document.app) {
        "hmnews" -> has("topic"); "hmcards" -> hasCardTabs; "hmfin" -> hasFinance; "hmarchivist" -> has("item")
        "hmtree" -> document.entity("person").words("layouts").contains("custom:hmtree.canvas"); else -> false
    }
    val appFloats get() = sectioned && page.item == null && draft == null && extra == null && !showPending && !carriedLocked && !selecting && back.isEmpty() && nativeSection != null
    val appTitle get() = mapOf("hmnews" to "HMNews", "hmcards" to "HMCards", "hmfin" to "HMFin", "hmarchivist" to "HMArchive", "hmtree" to "HMTree")[document.app].orEmpty()
    /** The section that is the web's own page and stands on screen; null while the native side does. */
    var webSection by mutableStateOf<String?>(null)
    var searchOnOpen = false
    private val nativeSection: String? get() = when (document.app) {
        "hmnews" -> when { page.kind != "topic" -> null; page.pane == "content" -> "news"; page.pane == "follow" -> "follow"; else -> null }
        "hmcards" -> page.kind.takeIf { it in setOf("card", "scan") && page.pane == "content" }
        "hmfin" -> when { page.pane == "fin-accounts" -> "accounts"; page.pane == "fin-investments" -> "invest"; page.pane != "content" -> null
            else -> mapOf("month" to "accounts", "watch" to "invest", "document" to "papers")[page.kind] }
        "hmarchivist" -> when { page.kind != "item" -> null; page.pane == "content" -> "newest"; page.pane in setOf("folders", "review") -> page.pane; else -> null }
        "hmtree" -> page.layout.takeIf { it in treeTabs }
        else -> null
    }
    val appSection: String get() = requireNotNull(nativeSection)
    val appSections: List<BarSection> get() {
        fun named(id: String, text: Int) = BarSection(id, context.getString(text))
        fun money(id: String, word: FinanceWord) = BarSection(id, word.text(document.language))
        return when (document.app) {
            "hmnews" -> listOf(named("news", R.string.section_news), named("follow", R.string.section_follow))
            "hmcards" -> listOf(named("card", R.string.section_cards), named("scan", R.string.section_scans))
            "hmfin" -> listOf(money("accounts", FinanceWord.ACCOUNTS), money("invest", FinanceWord.INVEST), money("plan", FinanceWord.PLAN), money("papers", FinanceWord.PAPERS))
            "hmarchivist" -> listOf(named("folders", R.string.section_folders), named("newest", R.string.section_newest), named("review", R.string.calendar_review).copy(count = archive?.asks ?: 0))
            else -> document.entity("person").words("layouts").let { has -> listOf("custom:hmtree.canvas" to R.string.tree_tab, "map" to R.string.native_map, "timeline" to R.string.native_timeline).filter { it.first in has }.map { named(it.first, it.second) } }
        }
    }
    /** HMFin's figures cannot be asked for: what the phone carries, or an older HMFin serves, stands in their place. */
    private val financeLists get() = finance?.supported == false || client.carried != null && !connected()
    private fun webPath(id: String): String? = when (id) { "follow" -> id.takeIf { follow?.supported == false }; "plan" -> id; "review" -> id.takeIf { archive?.supported == false }; "folders" -> "".takeIf { archive?.supported == false }; "papers" -> id.takeUnless { financeLists && has("document") }; else -> null }
    fun isWebSection(id: String) = webPath(id) != null
    fun openAppSection(id: String) = openAppSection(id, false)
    fun openAppSection(id: String, returning: Boolean) {
        if (busy) return
        val path = webPath(id)
        if (path != null) { if (page.pane in setOf("follow", "folders", "review")) page = page.copy(pane = "content"); webSection = id; web(client.app.base.resolve(path), appSections.first { it.id == id }.title); return }
        webSection = null
        // A thread made or removed on Follow is a tab here.
        if (id == nativeSection) { if (returning && document.app == "hmnews") reload(); return }
        when (id) {
            "follow" -> page = page.copy(pane = "follow")
            "folders" -> page = page.copy(pane = "folders")
            "review" -> { archive?.forgetAnswered(); page = page.copy(pane = "review") }
            // The list stands as it was left, unless a thread or a rule changed it.
            "news" -> if (page.pane != "follow") kind("topic") else { page = page.copy(pane = "content"); if (followed || page.dirty) { followed = false; reload() } }; "newest" -> if (page.kind != "item") kind("item") else { page = page.copy(pane = "content"); if (refiled || page.dirty) { refiled = false; reload() } }; "scan" -> kind("scan"); "card" -> kind("card")
            "accounts", "invest" -> if (financeLists) financeList(id) else financeTab(if (id == "accounts") "fin-accounts" else "fin-investments")
            "papers" -> kind("document")
            else -> treeTab(id)
        }
    }
    private fun financeList(id: String) { val kind = if (id == "accounts") "month" else "watch"; if (has(kind)) kind(kind) else financeTab(if (id == "accounts") "fin-accounts" else "fin-investments") }
    /** HMC did not answer: the carried list of the same section. */
    fun financeCopy() { if (client.carried != null && !busy) nativeSection?.let { id -> if (has(if (id == "accounts") "month" else "watch")) financeList(id) } }
    /** A page of the app that is no section, on the web. */
    fun openPage(path: String) { webSection = null; web(if (path.startsWith("?")) URI(client.app.base.toString() + path) else client.app.base.resolve(path), null) }
    /** The filter whose choices are the strip under the header. */
    val stripFilter get() = when (document.app) { "hmnews" -> "thread"; "hmcards" -> "child".takeIf { page.kind == "card" }; "hmtree" -> "tree"; else -> null }
        ?.takeIf { key -> entity["list"]!!.jsonObject.objects("filters").any { it.word("key") == key } }
    val stripChoices: List<JsonObject> get() = stripFilter?.let { choices[it] ?: cardChildren.takeIf { _ -> document.app == "hmcards" } }.orEmpty()
    val stripAll: String get() = entity["list"]!!.jsonObject.objects("filters").firstOrNull { it.word("key") == stripFilter }?.let { document.text(it["default_label"]) } ?: context.getString(R.string.native_all)
    private val childChoice = context.getSharedPreferences("cards", Context.MODE_PRIVATE)
    fun pickSubject(id: String?) { if (busy) return; if (document.app == "hmcards" && id != null) childChoice.edit { putString(document.app, id) }; filter(stripFilter ?: return, id) }
    val photoTitle get() = if (document.app == "hmeme") "HMeme" else "HMFoto"
    val photoSections: List<BarSection> get() {
        if (hasMemeDraw) return listOf(BarSection("random", context.getString(R.string.native_random)), BarSection(page.kind, title()))
        val shown = entities.filter { e -> document.layout(e.word("kind")!!) != "web" && (e.word("kind") != "collection" || hasAlbums) }
        return shown.map { BarSection(it.word("kind")!!, title(it)) }
    }
    val photoSection: String get() = if (isMemeDraw) "random" else if (isAlbumPane) "collection" else if (photoPushed) back.first().let { if (it.pane == "albums") "collection" else it.kind } else page.kind
    val photoPushed get() = back.isNotEmpty() && page.pane != "albums"
    /** What a page below a section is about: the album, or the place. */
    val photoContext get() = currentAlbum?.takeIf { page.pane == "album" }?.title
        ?: photoPlacesFilter?.let { (_, key) -> page.filters[key] }?.let { id -> back.lastOrNull()?.rows?.firstOrNull { it.word("id") == id }?.let { row -> document.entity("place").objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")?.let(row::word) } }
        ?: title()
    private val photoPages = HashMap<String, NativePage>()
    /** Each section keeps its place: its rows, its filter and its scroll. */
    fun openPhotoSection(id: String) {
        if (busy || id == photoSection) return
        if (hasMemeDraw) { memeTab(id == "random"); return }
        photoPages[photoSection] = page; back.clear(); clearMode()
        val held = photoPages[id]
        when {
            held != null -> { page = held; if (held.dirty) reload() }
            id == "collection" -> { page = page.copy(kind = albumPhotoEntity!!.word("kind")!!, item = null, rows = emptyList(), next = null, filters = emptyMap(), parameters = emptyMap(), pane = "albums", album = null, layout = "gallery"); reload() }
            else -> kind(id)
        }
    }
    fun selectAll(on: Boolean) { selection = if (on) page.rows.mapNotNull { it.word("id") }.toSet() else emptySet() }
    val photoSiblings get() = if (page.pane == "album-photo") currentAlbum?.let(::albumRows).orEmpty() else if (isPhotoGallery && back.lastOrNull()?.kind == page.kind) back.last().rows else emptyList()
    fun title(e: JsonObject = entity) = document.text(e["title"]) ?: e.word("kind").orEmpty()
    fun field(role: String) = entity.objects("fields").firstOrNull { it.word("role") == role }?.word("key")
    fun itemTitle(item: JsonObject) = item.word(field("title").orEmpty()) ?: item.word("id").orEmpty()
    fun referenceTitle(uri: String): String {
        val (app, kind) = uri.removePrefix("hm://").split('/').let { it.first() to it.getOrElse(1) { "" } }
        if (app == document.app) client.carried?.referenceTitle(uri)?.let { return it }
        return names[uri] ?: document.entities.takeIf { app == document.app }?.firstOrNull { it.word("kind") == kind }?.let(::title)
            ?: kind.replaceFirstChar(Char::uppercase)
    }
    private val names = mutableStateMapOf<String, String>()
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Asks for a name the carried copy does not hold; until it is there the link says its kind. */
    fun nameReference(uri: String) {
        if (closed || uri in names || uri.startsWith("hm://${document.app}/") && client.carried?.referenceTitle(uri) != null || !asked.add(uri)) return
        galleryReads.execute {
            val name = runCatching {
                val found = client.openReference(uri)
                if (found.word("via") != "detail") found.word("label")
                else document.entity(found.word("kind")!!).objects("fields").firstOrNull { it.word("role") == "title" }?.word("key")?.let { found["item"]!!.jsonObject.word(it) }
            }.getOrNull()?.takeIf(String::isNotBlank)
            main.post { asked.remove(uri); if (!closed && name != null) names[uri] = name }
        }
    }
    fun close() { closed = true; making?.close(); making = null; generation++; dismissDialogs(); pager.cancel(); cancelTransfer(); calendar?.close(); finance?.close(); follow?.close(); archive?.close(); transfers.shutdownNow(); pictures.close(); executor.shutdownNow(); galleryReads.shutdownNow(); passDeck?.close() }
    private fun reloadQuietly() { quiet = true; try { reload() } finally { quiet = false } }
    private fun job(work: () -> (() -> Unit)) {
        if (busy || closed || carriedLocked) return
        val quietly = quiet; val started = page
        // What the person asked for goes first; the reload it replaces follows it.
        if (quietly) reloading = true else { busy = true; if (reloading) { reloading = false; refreshPending = true } }
        error = null; pager.cancel(); val stamp = ++generation
        executor.execute {
            try { val update = work(); main.post { if (!closed && stamp == generation) {
                if (quietly) { reloading = false; if (page !== started) { reloadQuietly(); return@post } } else busy = false
                update(); if (refreshPending) { refreshPending = false; reload() } else openWaiting() } } }
            catch (error: Exception) { main.post { if (!closed && stamp == generation) { if (quietly) reloading = false else busy = false; failure(error); if (!closed) this.error = R.string.native_request_error } } }
        }
    }
    fun importBooking(uris: List<android.net.Uri>, targets: JsonArray) { if (!closed) importFiles(uris, targets) }
    /** Opened for one item, as from a widget. A trip is its own front page, any other item opens over the app's first page. */
    fun start(item: String? = null) {
        val trip = item?.takeIf { isTrip }?.let(Regex("hm://hmtrip/trip/([A-Za-z0-9._~-]+)")::matchEntire)?.groupValues?.get(1)
        if (trip != null) retainTrip(trip) else waiting = item
        // HMArchive opens on its folders; without a connection only where they were opened before.
        val folders = archive.takeIf { sectioned }
        fun read() { if (client.carried != null) publicationChanged() else if (folders == null || item != null) reload() }
        if (folders == null) { read(); return }
        if (client.carried == null || connected()) { page = page.copy(pane = "folders", dirty = true); read(); return }
        // The page is chosen before anything is read: a list that arrives puts back the page it was asked for.
        folders.hasKept { has -> if (has) page = page.copy(pane = "folders"); read() }
    }
    private var waiting: String? = null
    private fun openWaiting() { val item = waiting ?: return; if (busy) return; waiting = null; reference(item) }
    fun reload() {
        if (galleryReading && !busy && !closed && !carriedLocked) {
            pager.cancel()
        }
        if (isAlbumPane) {
            val current = page
            job {
                val albums = CollectionAlbums.read(requireNotNull(client.carried).store, requireNotNull(albumPhotoEntity).word("kind")!!)
                val album = albums.firstOrNull { it.uri == current.album }
                val rows = album?.let(::albumRows).orEmpty()
                val selected = rows.firstOrNull { it.word("id") == current.item?.word("id") }
                ({
                    albumManifest = albums
                    page = when {
                        current.pane == "albums" || album == null -> current.copy(pane = "albums", rows = emptyList(), item = null, album = null, dirty = false)
                        current.pane == "album-photo" && selected != null -> current.copy(rows = rows, item = selected, dirty = false)
                        else -> current.copy(rows = rows, item = null, pane = "album", dirty = false)
                    }
                })
            }
            return
        }
        if (page.pane == "card-photo") {
            val current = page
            job {
                val rows = readPhoto(current.parameters.getValue("photo"))
                ({ page = current.copy(rows = rows, dirty = false); if (rows.isEmpty()) goBack() })
            }
            return
        }
        if (isMemeDraw) {
            val id = drawnMeme?.word("id")
            if (id == null) drawMeme()
            else job {
                val fresh = client.detail(page.kind, id)
                ({ drawnMeme = fresh; page = page.copy(dirty = false) })
            }
            return
        }
        if (isCalendar) { page = page.copy(dirty = false); calendar?.refresh(); openWaiting(); return }
        if (isFinance) {
            val current = page
            if (current.pane == "fin-bookings") job { val answer = readBookings(current.parameters, null); ({ page = current.copy(rows = answer.objects("items"), next = answer.word("next"), dirty = false, seenCursors = emptySet()) }) }
            else { page = page.copy(dirty = false); if (current.pane in setOf("fin-accounts", "fin-investments")) finance?.load(financeBoard, fresh = true); openWaiting() }
            return
        }
        if (isTrip && page.pane == "content") {
            job {
                val contract = client.app.contract().document
                val trips = client.listAll("trip").once()
                val today = java.time.LocalDate.now().toString()
                val resolvedTrip = chosenTrip?.let { client.carried?.outbox?.resolve(it) ?: it }
                val selected = trips.firstOrNull { it.word("id") == resolvedTrip }
                    ?: TripDays.current(trips, today)
                val result = selected?.let(::readTrip)
                ({ tripContract = contract; tripSnapshot = result; retainTrip(selected?.word("id")); page = page.copy(rows = trips, dirty = false) })
            }
            return
        }
        val current = page
        job {
            val answers = document.entity(current.kind)["list"]!!.jsonObject.objects("filters").filter { "path" in it }.associate { f ->
                f.word("key")!! to readChoices(current.kind, f)
            }
            val options = answers.mapValues { it.value.first.objects("items") }
            val fresh = answers.filterValues { it.second }.mapValues { counts(it.value.first) }
            val children = if (hasCardTabs && current.kind in setOf("scan", "card")) readChildren() else null
            // Cards are one child's: the one looked at last, else the first.
            val child = if (hasCardTabs && current.kind == "card" && current.item == null && "child" !in current.filters)
                (children ?: options["child"]).orEmpty().let { all -> all.firstOrNull { it.word("id") == childChoice.getString(document.app, null) } ?: all.firstOrNull() }?.word("id") else null
            val selectedTree = current.filters["tree"]
            val filters = if (document.app == "hmtree" && selectedTree != null && options["tree"]?.none { it.word("id") == selectedTree } == true)
                current.filters - "tree" else current.filters
            val effective = current.copy(filters = filters + (if (child != null) mapOf("child" to child) else emptyMap()) + options.filter { (key, values) -> values.size == 1 && key !in filters && (client.carried == null || document.entity(current.kind).objects("fields").any { it.word("key") == key }) }.mapValues { it.value.single().word("id")!! })
            var copy = false
            val treeRoot = document.app == "hmtree" && current.kind == "person" && current.item == null
            val matches = if (current.item != null) readMatches(current.kind, current.item) else emptyList()
            val result = if (current.item != null) client.detail(current.kind, current.item.word("id")!!)
                else if (treeRoot) {
                    val rows = client.listAll(current.kind, effective.parameters, effective.filters)
                    // Live lists only need to supply layout fields. Read native person cards on demand
                    // when the carried declaration cannot provide the relationship fields.
                    val people = if (client.carried?.declares("person") == true) rows else withTreeRelationships(rows)
                    buildJsonObject { put("items", JsonArray(people)); put("next", JsonNull) }
                } else readList(current.kind, effective.parameters, effective.filters).also { copy = it.second }.first
            ({ if (current.item == null) fromCopy = copy; if (children != null) cardChildren = children; choices = options; choiceCache[current.kind] = options; cardMatches = matches; page = if (current.item != null) current.copy(item = result, dirty = false)
                else effective.copy(rows = result.objects("items").once(), next = result.word("next"), dirty = false, seenCursors = emptySet()); months = emptyList(); unread = fresh; markSeen(page) })
        }
    }
    private fun withTreeRelationships(rows: List<JsonObject>): List<JsonObject> {
        val pool = Executors.newFixedThreadPool(4)
        try {
            return rows.take(1500).chunked(4).flatMap { batch ->
                batch.map { person -> pool.submit<JsonObject> {
                    try { client.detail("person", person.word("id")!!) }
                    catch (failure: HttpException) { if (failure.status in setOf(403, 404)) person else throw failure }
                } }.map { it.get() }
            }
        } finally { pool.shutdownNow() }
    }

    fun kind(kind: String, filter: Map<String, String> = emptyMap(), pushed: Boolean = false) {
        if (busy) return
        if (kind == "collection" && hasAlbums) { showAlbums(); return }
        if (document.layout(kind) == "web") { web(null, null); return }
        if (pushed) back += page else back.clear()
        val layout = if (isHmFoto && "gallery" in document.entity(kind).words("layouts")) "gallery" else nativeLayout(kind)
        page = NativePage(kind, emptyList(), null, null, filter, emptyMap(), layout); clearMode(); reload()
    }
    fun layout(value: String) { if (value in entity.words("layouts") && value in setOf("list", "gallery", "timeline", "map")) page = page.copy(layout = value) }
    private fun appendPage(current: NativePage, cursor: String, answer: JsonObject): NativePage {
        val items = answer.objects("items")
        val ids = current.rows.map { it.word("id") }.toMutableSet()
        val distinct = items.filter { ids.add(it.word("id")) }
        val seen = current.seenCursors + cursor
        val continuation = answer.word("next")
        return current.copy(rows = current.rows + distinct, next = continuation, seenCursors = seen)
    }

    fun more() {
        val current = page
        val cursor = current.next ?: return
        job {
            val (answer, copy) = if (current.pane == "fin-bookings") readBookings(current.parameters, cursor) to false else readList(current.kind, current.parameters + ("after" to cursor), current.filters)
            val result = appendPage(current, cursor, answer)
            if (result.next in result.seenCursors || result.rows.size != current.rows.size + answer.objects("items").size)
                throw ProtocolException("Repeated page")
            ({ page = result; fromCopy = copy })
        }
    }

    fun pageGallery() {
        val current = page
        val cursor = current.next ?: return
        if (!canPageGallery || busy || galleryReading || error != null) return
        readGallery(current, cursor)
    }

    private fun readGallery(current: NativePage, cursor: String? = null) {
        val query = GalleryPager.Query(current.kind, current.parameters, current.filters)
        val read = { asked: GalleryPager.Query, after: String? ->
            client.list(asked.kind, asked.parameters + if (after == null) emptyMap() else mapOf("after" to after), asked.filters)
        }
        val done = { outcome: GalleryPager.Outcome ->
            if (!closed && page === current && !carriedLocked) when (outcome) {
                is GalleryPager.Outcome.Rows -> { gallery = outcome.rows; page = current.copy(rows = outcome.rows.rows, next = outcome.next) }
                is GalleryPager.Outcome.Repeated -> { gallery = outcome.rows; page = current.copy(rows = outcome.rows.rows, next = null); error = R.string.gallery_repeated_page }
                is GalleryPager.Outcome.Failed -> { (outcome.failure as? Exception)?.let(failure); if (!closed) error = R.string.native_request_error }
            }
        }
        if (cursor == null) pager.first(query, read, done) else pager.next(query, cursor, galleryRows(), read, done)
    }

    fun search(text: String, picture: Boolean = false) {
        if (busy) return
        val gallery = canPageGallery
        selection = emptySet(); selecting = false
        page = page.searched(text, picture)
        if (gallery) {
            error = null
            readGallery(page)
        } else reload()
    }
    fun random() { selection = emptySet(); selecting = false; page = page.copy(rows = emptyList(), next = null, parameters = mapOf("order" to "random", "limit" to "30")); reload() }
    fun memeTab(random: Boolean) {
        if (busy || !hasMemeDraw || random == isMemeDraw) return
        if (random) {
            memeGallery = page
            page = page.copy(pane = "random", rows = emptyList(), next = null, filters = emptyMap(), parameters = emptyMap())
            clearMode()
            if (drawnMeme == null) drawMeme()
        } else {
            page = memeGallery ?: return
            memeGallery = null
            clearMode()
            if (page.dirty) reload()
        }
    }
    fun drawMeme() {
        if (busy || !isMemeDraw) return
        if (memeBatch.isNotEmpty()) {
            showMeme(memeBatch.removeFirst())
            return
        }
        val kind = page.kind
        val thumb = field("thumb") ?: return
        val shown = drawnMeme?.word("id")
        job {
            val batch = client.list(kind, mapOf("order" to "random", "limit" to "20")).objects("items")
                .filter { it.word(thumb) != null && it.word("id") != shown }
            ({
                memeBatch.addAll(batch)
                if (memeBatch.isNotEmpty()) showMeme(memeBatch.removeFirst())
            })
        }
    }
    private fun showMeme(item: JsonObject) {
        drawnMeme?.let { memeTrail.add(it) }
        drawnMeme = item
    }
    /** The action one tap on the drawn picture's heart runs: the one whose form is that key alone, else one that has it. */
    val heart: JsonObject? get() = drawnMeme?.let { item ->
        if (entity.objects("fields").none { it.word("key") == "favorite" && it.word("type") == "bool" }) return@let null
        val own = document.offered(page.kind, item).filter { a -> !a.flag("many") && a.word("method") != "DELETE" && "prepare" !in a && a.objects("form").any { it.word("key") == "favorite" } }
        own.firstOrNull { it.objects("form").size == 1 } ?: own.firstOrNull()
    }
    fun flipHeart() {
        val item = drawnMeme ?: return; val action = heart ?: return; val kind = page.kind
        val on = (item["favorite"] as? JsonPrimitive)?.booleanOrNull == true
        job {
            val result = client.act(kind, action.word("id")!!, item.word("id"), form = buildJsonObject { put("favorite", !on) }) as? JsonObject
            ({ if (drawnMeme?.word("id") == item.word("id")) drawnMeme = JsonObject(item + (result ?: JsonObject(mapOf("favorite" to JsonPrimitive(!on))))); memeGallery = memeGallery?.copy(dirty = true) })
        }
    }
    /** The picture as shown. */
    fun shareDrawn() {
        val item = drawnMeme ?: return
        val path = (entity["list"] as? JsonObject)?.word("preview")?.let { item.word(it) } ?: field("thumb")?.let { item.word(it) } ?: return
        job {
            val data = imageBytes(path)
            val mime = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, it) }.outMimeType
            val name = "meme." + (mime?.substringAfter('/')?.replace("jpeg", "jpg") ?: "png")
            val file = files.write("downloads", name) { target -> if (mime != null) target.writeBytes(data) else target.outputStream().use { decodeNativePicture(data, 2048).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            ({ sharePicture(context, files, file, mime ?: "image/png") })
        }
    }
    fun previousMeme() {
        if (busy || !isMemeDraw || memeTrail.isEmpty()) return
        drawnMeme?.let { memeBatch.addFirst(it) }
        drawnMeme = memeTrail.removeAt(memeTrail.lastIndex)
    }
    fun filter(key: String, value: String?) { selection = emptySet(); selecting = false; page = page.filtered(key, value); reload() }
    fun histogram() { val current = page; job { val result = client.histogram(current.kind, current.filters + current.parameters.filterKeys { it == "q" }); ({ months = result.objects("buckets") }) } }
    fun month(value: String) { selection = emptySet(); selecting = false; page = page.copy(rows = emptyList(), next = null, parameters = page.parameters - setOf("order", "match") + ("until" to value)); reload() }
    fun detail(item: JsonObject) { if (selecting) { toggle(item); return }; val current = page
        job { val full = client.detail(current.kind, item.word("id")!!); val matches = readMatches(current.kind, full)
            ({ back += current; page = current.copy(item = full, pane = "content"); clearMode(); cardMatches = matches }) }
    }
    fun openPlace(item: JsonObject) {
        val (kind, key) = photoPlacesFilter ?: return
        kind(kind, mapOf(key to item.word("id")!!), pushed = true)
    }
    fun stepPhoto(offset: Int) {
        val current = page
        val siblings = photoSiblings
        val index = siblings.indexOfFirst { it.word("id") == current.item?.word("id") }
        if (index < 0) return
        val id = siblings.getOrNull(index + offset)?.word("id") ?: return
        if (current.pane == "album-photo") { page = current.copy(item = siblings.first { it.word("id") == id }); return }
        job { val full = client.detail(current.kind, id); ({ page = current.copy(item = full); clearMode() }) }
    }
    fun reference(uri: String) = reference(uri, client)
    /** Read from the server: the phone's copy has a card just added only after its next sync. */
    fun openCollected(uri: String) = reference(uri, scans)
    private fun reference(uri: String, client: ViewsClient) { val current = page
        job { val result = client.openReference(uri); ({
            if (result.word("via") == "detail") { back += current; page = current.copy(kind = result.word("kind")!!, item = result["item"]!!.jsonObject, pane = "content"); clearMode() }
            else result.word("url")?.let { web(URI(it), result.word("label")) } ?: run { error = R.string.native_request_error }
        }) }
    }
    /** Back in a form of Follow: from its page to the form, and out of the form after a question if it was changed. */
    private fun leaveFollow(): Boolean {
        val follow = follow ?: return false; val form = follow.form ?: return false
        when {
            form.pane.isNotEmpty() -> form.pane = ""
            form.saving -> Unit
            !form.changed -> follow.closeForm()
            else -> showDialog(android.app.AlertDialog.Builder(followContext ?: return true).setTitle(R.string.follow_discard_question).setPositiveButton(R.string.follow_discard) { _, _ -> follow.closeForm() }.setNegativeButton(R.string.follow_keep_editing, null).create())
        }
        return true
    }
    /** Back in HMArchive: out of the page that chooses a folder, or up to the folder before. */
    private fun leaveArchive(): Boolean {
        val archive = archive ?: return false
        archive.move?.let { move -> if (move.path.isEmpty()) archive.closeMove() else if (!move.working) move.pick(ArchivePath.parent(move.path)); return true }
        return nativeSection == "folders" && page.item == null && draft == null && extra == null && !showPending && back.isEmpty() && archive.leave()
    }
    /** A document from Folders or Review: from HMArchive itself, or from the phone's copy without it. */
    fun openDocument(id: String, copy: Boolean) = "hm://hmarchivist/item/$id".let { if (copy) reference(it) else openCollected(it) }
    /** Move on a document's own page chooses a folder instead of typing its path. */
    private fun moveDocument(action: JsonObject): Boolean {
        val archive = archive ?: return false; val current = page; val item = current.item ?: return false
        if (current.kind != "item" || action.word("id") != "move" || archive.supported == false) return false
        val id = item.word("id")!!
        archive.moveDocument(id, itemTitle(item), item.word("sender").orEmpty(), item.word("folder").orEmpty(), older = { draft = editDraft(action, current.kind, current.item) }) {
            job { val full = scans.detail("item", id); ({ if (page.item?.word("id") == id) page = page.copy(item = full); back.indices.forEach { back[it] = back[it].copy(dirty = true) } }) }
        }
        return true
    }
    /** The screen the form stands on: a dialog needs an activity. */
    var followContext: Context? = null
    fun goBack(): Boolean {
        if (busy) return true
        if (leaveFollow() || leaveArchive()) return true
        if (leaveEvent()) return true
        if (draft != null) { draft = null; tripAction = null; return true }
        if (extra != null) { extra = null; return true }
        if (selecting) { selecting = false; selection = emptySet(); return true }
        if (back.isEmpty()) return false
        generation++; busy = false; reloading = false; pager.cancel(); page = back.removeAt(back.lastIndex); choices = choiceCache[page.kind].orEmpty(); clearMode(); if (page.dirty) reload(); return true
    }
    fun select() { selecting = !selecting; selection = emptySet() }
    fun toggle(item: JsonObject) { val id = item.word("id")!!; selection = if (id in selection) selection - id else selection + id }
    /** A slide picked these. */
    fun pick(ids: Set<String>) { if (selecting) selection = ids }
    private fun clearMode() { error = null; draft = null; tripAction = null; selection = emptySet(); selecting = false; extra = null; months = emptyList() }
    fun chooseAction(action: JsonObject) {
        if (busy || moveDocument(action)) return
        tripAction = null
        if (action.word("method") == "DELETE") {
            val form = editDraft(action, page.kind, page.item) ?: return
            deleteDraft = form.carried; confirmation = action; return
        }
        if (action.objects("form").isEmpty()) perform(action, JsonObject(emptyMap()))
        else draft = editDraft(action, page.kind, page.item)
    }
    fun cancelDraft() { if (!busy) { draft = null; leaveEvent(); tripAction = null; recreating = null; error = null } }
    fun confirmDelete(accept: Boolean) { val action = confirmation ?: return; val capture = deleteDraft; confirmation = null; deleteDraft = null; if (accept) perform(action, JsonObject(emptyMap()), capture) else leaveEvent() }
    fun createChoice(filter: JsonObject) { draft = NativeDraft(filter["create"]!!.jsonObject, null, filter.word("key")) }
    fun save() { val form = draft ?: return; val body = form.body() ?: return
        if (tripAction != null) { performTrip(form.declaration, body); return }
        if (form.creatingChoice == null) perform(form.declaration, body)
        else { val current = page; job { val created = client.createChoice(current.kind, form.creatingChoice, body); ({ draft = null; page = current.copy(filters = current.filters + (form.creatingChoice to created.word("id")!!)); reload() }) } }
    }
    private fun perform(action: JsonObject, body: JsonObject, capture: CarriedDraft? = null) {
        if (queue(page.kind, action, page.item, body, capture)) return
        val current = page; val selected = selection.toList()
        val choiceKeys = entity["list"]!!.jsonObject.objects("filters").filter { "path" in it }.mapNotNull { it.word("key") }.toSet()
        job {
            val result = client.act(current.kind, action.word("id")!!, current.item?.word("id"), selected, body,
                if ("{id}" !in action.word("path").orEmpty() && !action.flag("many")) current.filters.filterKeys { it in choiceKeys } else emptyMap())
            ({ draft = null; if (eventChanged()) return@job; selection = emptySet(); selecting = false
                memeGallery = memeGallery?.copy(dirty = true)
                back.indices.forEach { index -> back[index] = back[index].copy(dirty = true) }
                if (action.word("method") == "DELETE") {
                    val deleted = current.item?.word("id")
                    if (deleted != null && isMemeGallery) {
                        memeBatch.removeAll { it.word("id") == deleted }
                        memeTrail.removeAll { it.word("id") == deleted }
                        if (drawnMeme?.word("id") == deleted) drawnMeme = null
                    }
                    if (!goBack()) { page = current.copy(item = null, dirty = true); reload() }
                }
                else if (!action.flag("many") && result is JsonObject) {
                    if (current.item == null) back += current.copy(dirty = true)
                    page = current.copy(item = result, dirty = false)
                } else reload()
            })
        }
    }
    fun showAsk() { if (!busy) { back += page; page = page.copy(item = null, pane = "ask"); clearMode() } }
    fun showAbout(intro: String) { extraKey = "about"; extra = intro + "\n\n" + context.assets.open("AndroidSVG-LICENSE.txt").bufferedReader().use { it.readText() } }
    fun showHelp() { extraKey = "help"; extra = document.text(document.document["help"]) }
    fun ask(text: String) { job {
        try { val response = client.ask(text); ({ answer = response }) }
        catch (failure: Exception) { if (client.carried == null) throw failure else ({ error = R.string.carried_remote }) }
    } }
    fun openWeb() { webSection = null; web(null, null) }
}
