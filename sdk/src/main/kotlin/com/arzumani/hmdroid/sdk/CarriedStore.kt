package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant

/** Private storage only. Callers must obtain account from an authenticated /me, never a login field. */
class CarriedAccount(root: File, server: URI, val account: String,
    private val syncDirectory: (File) -> Unit = { directory ->
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }) {
    val origin: URI = canonicalOrigin(server)
    val directory = File(root, digest((origin.toASCIIString() + "\u0000" + account).toByteArray()))
    private val identity = jsonBody("origin" to origin.toASCIIString(), "account" to account)
    internal val lock = locks.computeIfAbsent(directory.absolutePath) { Any() }
    /** The last durable value of each small file. Every write goes through [atomic], so a reader never waits for one. */
    internal class Cached(val value: JsonObject?) {
        val resources: Map<String, JsonObject> by lazy {
            (value?.get("rows") as? JsonObject)?.values.orEmpty().flatMap { it.jsonObject.objects("resources") }
                .filter { it.text("path") != null }.associateBy { it.text("path")!! }
        }
    }
    private val cache = caches.computeIfAbsent(directory.absolutePath) { java.util.concurrent.ConcurrentHashMap() }
    @Volatile private var closed = false
    init {
        require(account.isNotBlank())
        synchronized(lock) {
            check(directory.mkdirs() || directory.isDirectory)
            val existing = File(directory, "identity.json")
            if (existing.exists()) check(parseObject(existing.readBytes()) == identity)
            else atomic(existing, identity)
        }
    }
    internal fun atomic(file: File, value: JsonObject) = atomicBytes(file, value.toString().toByteArray(), value)
    internal fun atomicBytes(file: File, bytes: ByteArray, value: JsonObject? = null) {
        check(!closed) { "Carried account is closed" }
        check(file.parentFile.mkdirs() || file.parentFile.isDirectory)
        val temporary = File.createTempFile(".pending-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (value != null && file.name != JOURNAL) cache[file.path] = Cached(value)
            syncDirectory(file.parentFile)
        } finally { temporary.delete() }
    }
    internal fun publishFile(temporary: File, file: File) {
        check(!closed)
        FileOutputStream(temporary, true).use { it.fd.sync() }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(file.parentFile)
    }
    internal fun read(file: File): JsonObject? = entry(file).value
    internal fun entry(file: File): Cached {
        check(!closed) { "Carried account is closed" }
        cache[file.path]?.let { return it }
        return synchronized(lock) {
            check(!closed) { "Carried account is closed" }
            cache[file.path] ?: run {
                diskRead(file)
                check(parseObject(File(directory, "identity.json").readBytes()) == identity)
                Cached(if (file.isFile) parseObject(file.readBytes()) else null).also { if (file.name != JOURNAL) cache[file.path] = it }
            }
        }
    }
    fun metadata(): JsonObject? = read(File(directory, "metadata.json"))
    fun metadata(value: JsonObject) = synchronized(lock) { atomic(File(directory, "metadata.json"), value) }
    fun lockReaders() = synchronized(lock) { atomic(File(directory, "locked.json"), buildJsonObject { put("locked", true) }) }
    /** Readers are refused from this instant. The caller persists the same with [lockReaders] off the UI thread. */
    fun refuseReaders() { if (!closed) cache[File(directory, "locked.json").path] = Cached(buildJsonObject { put("locked", true) }) }
    fun authorize() = synchronized(lock) { atomic(File(directory, "locked.json"), buildJsonObject { put("locked", false) }) }
    fun readable(): Boolean = read(File(directory, "locked.json"))?.flag("locked") != true
    fun app(id: String): CarriedStore { require(id.matches(APP)); return CarriedStore(this, id) }
    /** Apps with files here, also one the launcher no longer names. */
    fun apps(): List<String> = directory.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(APP) }.map { it.name }.sorted()
    /** Nothing is read first, so a damaged file goes too. */
    internal fun erase(files: List<File>) {
        check(!closed) { "Carried account is closed" }
        files.forEach { file ->
            check(!file.exists() || file.deleteRecursively()) { "Carried file could not be deleted" }
            if (file.name != JOURNAL) cache[file.path] = Cached(null)
            cache.keys.removeAll { it.startsWith(file.path + File.separator) }
        }
    }
    fun wipe() = synchronized(lock) {
        closed = true
        try { check(directory.deleteRecursively()) } finally { cache.clear() }
    }
    companion object {
        internal const val JOURNAL = "walk.json"
        private val APP = Regex("[a-z][a-z0-9]{1,23}")
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        private val caches = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Cached>>()
        /** Told of every file read and parse, so a client can prove none happens on its UI thread. */
        @Volatile var diskRead: (File) -> Unit = {}
        /** What a process restart does. */
        internal fun forgetCached() = caches.values.forEach { it.clear() }
        fun canonicalOrigin(server: URI): URI {
            origin(server)
            val port = server.port.takeUnless { it == -1 || it == 443 && server.scheme == "https" || it == 80 && server.scheme == "http" }
            return URI(server.scheme.lowercase(), null, server.host.lowercase(), port ?: -1, "/", null, null)
        }
    }
}

/** One atomically published manifest, an independent resumable walk, and immutable hash-addressed resources. */
class CarriedStore internal constructor(val owner: CarriedAccount, val app: String) {
    internal val directory = File(owner.directory, app)
    private val manifest = File(directory, "complete.json")
    private val journal = File(directory, CarriedAccount.JOURNAL)
    private val state = File(directory, "state.json")
    private val blobs = File(directory, "blobs")
    private val removal = File(directory, "removed.json")
    /** Pages of the app that no sync carries, as they were last answered. They are part of the copy and go with it. */
    private val pages = File(directory, "pages")
    private val identity = jsonBody("origin" to owner.origin.toASCIIString(), "account" to owner.account, "app" to app)
    private fun wrap(value: JsonObject) = JsonObject(value + ("identity" to identity))
    internal fun read(file: File): JsonObject? = owner.read(file)?.also { check(it["identity"] == identity) }
    internal fun save(file: File, value: JsonObject) = owner.atomic(file, wrap(value))
    fun metadata(): JsonObject? = read(File(directory, "metadata.json"))
    fun metadata(value: JsonObject) = synchronized(owner.lock) { save(File(directory, "metadata.json"), value) }
    fun status(): JsonObject = read(state) ?: JsonObject(emptyMap())
    fun status(message: String, locked: Boolean = status().flag("locked")) = synchronized(owner.lock) {
        save(state, buildJsonObject { put("message", message); put("locked", locked) })
    }
    /** The person keeps no copy of this app: it is read online, and a sync only sends what waits. */
    val removed: Boolean get() = read(removal) != null
    /** What the copy takes up. The queue with its files and the declaration stay, so they are not counted. */
    fun copyBytes(): Long = manifest.length() + journal.length() + (blobs.walk() + pages.walk()).filter { it.isFile }.sumOf { it.length() }
    /**
     * Erases the copy; the caller has ended the app's sync. The mark is durable before anything is erased, so
     * [finishRemoval] completes a removal that was cut short.
     */
    fun removeCopy() = synchronized(owner.lock) {
        if (runCatching { removed }.getOrDefault(false).not()) save(removal, buildJsonObject { put("removed", true) })
        eraseCopy()
    }
    fun finishRemoval() = synchronized(owner.lock) { if (removed && listOf(manifest, journal, blobs, pages).any { it.exists() }) eraseCopy() }
    private fun eraseCopy() {
        // An unreadable state counts as locked: the next sync that is let in opens it again.
        val locked = runCatching { status().flag("locked") }.getOrDefault(true)
        owner.erase(listOf(manifest, journal, blobs, pages))
        status("Online only", locked)
    }
    fun keepCopy() = synchronized(owner.lock) {
        if (removed) { status("Sync interrupted; no copy yet"); owner.erase(listOf(removal)) }
    }
    fun refuse() = synchronized(owner.lock) {
        if (!removed) save(journal, buildJsonObject { put("snapshot", true) })
        status("Sign in or restore access to sync", true)
    }
    private fun authorized(): CarriedAccount.Cached {
        check(owner.readable() && !status().flag("locked")) { "Carried content needs authorization" }
        if (removed) return CarriedAccount.Cached(null)
        return owner.entry(manifest).also { entry -> entry.value?.let { check(it["identity"] == identity) } }
    }
    fun publication(): JsonObject? = authorized().value
    /** The current publication's descriptor of a path, from an index built once per publication. */
    fun descriptor(path: String): JsonObject? = authorized().resources[path]
    private fun page(name: String) = File(pages, java.security.MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
    /** Keeps an answer for a time without HMC; not where the person keeps no copy of the app. */
    fun keepPage(name: String, value: JsonObject) = synchronized(owner.lock) { authorized(); if (!removed) save(page(name), buildJsonObject { put("page", value) }) }
    fun keptPage(name: String): JsonObject? { authorized(); return if (removed) null else read(page(name))?.get("page") as? JsonObject }
    internal fun previous(): JsonObject? = read(manifest)
    fun change(uri: String): JsonObject? = publication()?.get("rows")?.jsonObject?.get(uri) as? JsonObject
    fun resource(path: String): ByteArray? {
        val descriptor = descriptor(path) ?: return null
        val bytes = try { File(directory, "blobs/${descriptor.text("sha256")}").takeIf(File::isFile)?.readBytes() }
            catch (_: java.io.FileNotFoundException) { null } ?: return null
        check(digest(bytes) == descriptor.text("sha256") && bytes.size.toLong() == descriptor.integer("bytes")) { "Carried resource is corrupt" }
        return bytes
    }
    /** On-demand optional recovery uses the same verified, account-scoped blob, once. */
    fun recoverResource(path: String, fetch: () -> ByteArray): ByteArray {
        resource(path)?.let { return it }
        val sha = (descriptor(path) ?: throw ProtocolException("Resource is no longer carried")).text("sha256")!!
        // One fetch per file. The account's own lock is taken only to commit, so a slow answer holds nobody else.
        return synchronized(fetches.computeIfAbsent("${directory.path}/$sha") { Any() }) {
            resource(path)?.let { return@synchronized it }
            val bytes = fetch()
            synchronized(owner.lock) {
                val current = descriptor(path)
                if (current?.text("sha256") != sha) throw ProtocolException("Resource is no longer carried")
                require(bytes.size.toLong() == current.integer("bytes") && digest(bytes) == sha)
                owner.atomicBytes(File(directory, "blobs/$sha"), bytes)
            }
            bytes
        }
    }
    private fun valid(file: File, descriptor: JsonObject): Boolean {
        if (!file.isFile || file.length() != descriptor.integer("bytes")) return false
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) } }
        return hash.digest().joinToString("") { "%02x".format(it) } == descriptor.text("sha256")
    }
    fun copyResource(path: String, destination: File): Boolean {
        val descriptor = descriptor(path) ?: return false
        val file = File(directory, "blobs/${descriptor.text("sha256")}")
        check(valid(file, descriptor)) { "Carried resource unavailable or corrupt" }
        file.inputStream().use { input -> FileOutputStream(destination).use { input.copyTo(it, 64 * 1024); it.fd.sync() } }
        return true
    }
    private companion object { val fetches = java.util.concurrent.ConcurrentHashMap<String, Any>() }
    fun tombstone(value: JsonObject) = synchronized(owner.lock) {
        val old = read(manifest) ?: return@synchronized
        val rows = old["rows"]!!.jsonObject - value.text("uri")!!
        save(manifest, JsonObject(old + ("rows" to JsonObject(rows))))
    }
    /** Pull one complete walk. Neither page failures nor resource failures expose partial rows. */
    fun pull(page: (String?, String?) -> JsonObject, resource: (String) -> ByteArray): Boolean {
        return pullFiles(page) { descriptor, destination -> destination.writeBytes(resource(descriptor.text("path")!!)) }
    }
    fun pullFiles(page: (String?, String?) -> JsonObject, resource: (JsonObject, File) -> Unit): Boolean = pullFiles(page, { false }, resource)
    fun pullFiles(page: (String?, String?) -> JsonObject, external: (JsonObject) -> Boolean, resource: (JsonObject, File) -> Unit): Boolean {
        check(!removed) { "No copy is kept of this app" }
        var restarts = 0
        while (true) {
            try { return walk(page, external, resource) }
            catch (failure: RestartSnapshot) {
                if (++restarts > 3) throw ProtocolException("Repeated sync restart")
                synchronized(owner.lock) { save(journal, buildJsonObject { put("snapshot", true) }) }
            } catch (failure: Exception) {
                val refused = failure is HttpException && failure.status in setOf(401, 403, 404)
                if (refused) {
                    synchronized(owner.lock) { save(journal, buildJsonObject { put("snapshot", true) }) }
                    if ((failure as HttpException).status == 401) owner.lockReaders()
                }
                status(if (refused) "Sign in or restore access to sync" else "Sync interrupted; previous complete copy retained", refused || status().flag("locked"))
                throw failure
            }
        }
    }
    private class RestartSnapshot : Exception()
    private fun walk(page: (String?, String?) -> JsonObject, external: (JsonObject) -> Boolean, fetch: (JsonObject, File) -> Unit): Boolean {
        val old = previous()
        val declaration = metadata()?.get("views") as? JsonObject
        val views = declaration?.let { ViewsDocument.parse(it.toString().toByteArray(), app = app) }
        var pending = synchronized(owner.lock) { read(journal) } ?: buildJsonObject {
            put("snapshot", old == null || status().flag("locked"))
            if (old != null && !status().flag("locked")) put("since", old["as_of"]!!)
        }
        val snapshot = pending.flag("snapshot")
        var finished = pending.flag("finished")
        while (!finished) {
            val cursor = pending.text("next")
            val response = try { page(if (cursor == null) pending["since"]?.jsonPrimitive?.content else null, cursor) }
            catch (failure: HttpException) { if (failure.status == 410) throw RestartSnapshot() else throw failure }
            if (!snapshot && old?.get("scope") != response["scope"]) throw RestartSnapshot()
            if (!snapshot && (response.integer("as_of") ?: -1) < (pending.integer("since") ?: 0)) throw ProtocolException("Sync revision moved backwards")
            if (pending["as_of"] != null && (pending["as_of"] != response["as_of"] || pending["scope"] != response["scope"])) throw RestartSnapshot()
            val seen = pending.array("seen").map { it.jsonPrimitive.content }.toMutableSet()
            val next = response.text("next")
            if (next != null && !seen.add(next)) throw ProtocolException("Repeated sync cursor")
            val changes = (pending["changes"] as? JsonObject).orEmpty().toMutableMap()
            response.array("changes").forEach { raw ->
                val value = raw.jsonObject; val uri = value.text("uri")!!
                if (!snapshot && (value.integer("rev") ?: -1) <= (pending.integer("since") ?: -1)) throw ProtocolException("Delta repeated an old revision")
                if (uri in changes) throw ProtocolException("Repeated sync item")
                changes[uri] = if (!value.flag("deleted") && views != null) {
                    val kind = uri.removePrefix("hm://$app/").substringBefore('/')
                    JsonObject(value + ("item" to viewItem(views.entity(kind), value["item"]!!)))
                } else value
            }
            pending = JsonObject(pending + mapOf("as_of" to response["as_of"]!!, "scope" to response["scope"]!!,
                "next" to (next?.let(::JsonPrimitive) ?: JsonNull), "seen" to JsonArray(seen.map(::JsonPrimitive)),
                "changes" to JsonObject(changes), "finished" to JsonPrimitive(next == null)))
            synchronized(owner.lock) { save(journal, pending) }
            finished = next == null
            status("Downloading carried items (${changes.size})")
        }
        val rows = if (snapshot) mutableMapOf() else old?.get("rows")?.jsonObject.orEmpty().toMutableMap()
        pending["changes"]!!.jsonObject.forEach { (uri, raw) -> if (raw.jsonObject.flag("deleted")) rows.remove(uri) else rows[uri] = raw }
        val resources = rows.values.flatMap { it.jsonObject.array("resources") }.map { it.jsonObject }
        resources.groupBy { it.text("path") }.values.forEach { versions ->
            if (versions.map { listOf(it["sha256"], it["bytes"], it["mime"]) }.distinct().size != 1) throw ProtocolException("Conflicting resource versions")
        }
        if (resources.groupBy { it.text("sha256") }.values.any { versions -> versions.map { it.integer("bytes") }.distinct().size != 1 }) throw ProtocolException("Inconsistent resource lengths")
        var missing = 0; var fetched = false
        val onDevice = mutableSetOf<String>()
        resources.groupBy { it.text("sha256") }.values.map { versions -> versions.firstOrNull { !it.flag("optional") } ?: versions.first() }.forEach { descriptor ->
            if (descriptor.flag("optional") && external(descriptor)) {
                onDevice += descriptor.text("sha256")!!
                return@forEach
            }
            val blob = File(directory, "blobs/${descriptor.text("sha256")}")
            if (!valid(blob, descriptor)) {
                var temporary: File? = null
                try {
                    synchronized(owner.lock) { check(blob.parentFile.mkdirs() || blob.parentFile.isDirectory); temporary = File.createTempFile(".resource-", ".tmp", blob.parentFile) }
                    fetch(descriptor, temporary!!)
                    if (!valid(temporary!!, descriptor)) throw ProtocolException("Resource hash or length mismatch")
                    synchronized(owner.lock) { owner.publishFile(temporary!!, blob) }; fetched = true
                } catch (failure: Exception) { if (!descriptor.flag("optional") || failure is HttpException && failure.status in setOf(401,403,404)) throw failure else missing++ }
                finally { temporary?.delete() }
            }
        }
        // The same content stays the same generation, so nothing that shows it is read or decoded again.
        val generation = old?.takeIf { !fetched && it["rows"] == JsonObject(rows) && it["scope"] == pending["scope"] && it.integer("missing_optional") == missing.toLong() }?.text("generation")
            ?: java.util.UUID.randomUUID().toString()
        synchronized(owner.lock) {
            save(manifest, buildJsonObject {
                put("as_of", pending["as_of"]!!); put("scope", pending["scope"]!!); put("rows", JsonObject(rows))
                put("completed", Instant.now().toString()); put("generation", generation); put("missing_optional", missing)
            })
            check(!journal.exists() || journal.delete())
            val retained = resources.mapNotNull { it.text("sha256") }.toSet() - onDevice
            File(directory, "blobs").listFiles()?.filter { it.name !in retained }?.forEach { it.delete() }
            status("Complete carried copy; optional resources missing: $missing", false)
        }
        return snapshot
    }
}
