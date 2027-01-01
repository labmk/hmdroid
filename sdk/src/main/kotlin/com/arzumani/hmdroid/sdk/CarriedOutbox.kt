package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Durable commands and their resolved wire content share one atomic ledger. Never log its forms. */
class CarriedOutbox(val store: CarriedStore, private val now: () -> Long = { System.currentTimeMillis() }) {
    private val file = File(store.directory, "outbox.json")
    private fun ledger() = store.read(file) ?: buildJsonObject { put("operations", JsonArray(emptyList())); put("aliases", JsonObject(emptyMap())) }
    private fun save(operations: List<JsonObject>, aliases: JsonObject = ledger()["aliases"]!!.jsonObject) =
        store.save(file, buildJsonObject { put("operations", JsonArray(operations)); put("aliases", aliases) })
    fun operations(): List<JsonObject> {
        check(store.owner.readable() && !store.status().flag("locked"))
        return ledger().objects("operations")
    }
    /** How many changes the server does not have, also while the copy is locked. */
    fun waiting(): Int = ledger().objects("operations").count { it.text("state") !in setOf("sent", "discarded") }
    fun resolve(id: String): String =
        ledger()["aliases"]!!.jsonObject[id]?.jsonObject?.text("uri")?.substringAfterLast('/') ?: id
    fun revision(kind: String, id: String): Long? {
        val target = resolve(id)
        val uri = "hm://${store.app}/$kind/$target"
        val revisions = operations().filter { op -> op.text("state") == "sent" && op.text("kind") == kind &&
            resolve(op.text("target") ?: op.text("local") ?: "") == target &&
            ((op["answer"] as? JsonObject)?.text("uri") == null || (op["answer"] as? JsonObject)?.text("uri") == uri)
        }.mapNotNull { (it["answer"] as? JsonObject)?.integer("rev") } + listOfNotNull(store.change(uri)?.integer("rev"))
        return revisions.maxOrNull()
    }
    /** Copy at selection time, before the picker grant or original can disappear. */
    fun own(input: InputStream, key: String, name: String, mime: String, maxBytes: Long): JsonObject {
        check(store.owner.readable() && !store.status().flag("locked"))
        require(name.isNotBlank() && name.none { it.isISOControl() || it in "\"\\/" })
        require(mime.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")))
        val id = UUID.randomUUID().toString()
        val directory = File(store.directory, "originals").apply { check(mkdirs() || isDirectory) }
        val target = File(directory, id)
        val temporary = File.createTempFile(".picked-", ".tmp", directory)
        val hash = MessageDigest.getInstance("SHA-256"); var size = 0L
        return try {
            input.use { source -> FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val n = source.read(buffer); if (n < 0) break
                    size += n; require(size <= maxBytes); output.write(buffer, 0, n); hash.update(buffer, 0, n) }
                output.fd.sync()
            } }
            java.nio.file.Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            val descriptor = buildJsonObject {
                put("id", id); put("stage", id); put("key", key); put("name", name); put("mime", mime); put("bytes", size)
                put("sha256", hash.digest().joinToString("") { "%02x".format(it) })
            }
            // This manifest also flushes the containing directory; an unreferenced picked file is harmless.
            synchronized(store.owner.lock) { store.save(File(directory, "$id.json"), descriptor) }
            descriptor
        } finally { temporary.delete() }
    }
    fun enqueue(kind: String, action: JsonObject, target: String?, form: JsonObject,
        attachments: List<JsonObject> = emptyList(), query: Map<String, String> = emptyMap(), draft: CarriedDraft? = null): JsonObject = synchronized(store.owner.lock) {
        check(store.owner.readable() && !store.status().flag("locked"))
        require(draft == null || draft.owner == store.owner.directory.name + ":" + store.app && draft.kind == kind && target != null && resolve(draft.target) == resolve(target))
        require(action.text("method") in setOf("POST", "PUT", "PATCH", "DELETE"))
        require(action.array("form").none { it.jsonObject.text("type") == "secret" }) { "Secret operations need a connection" }
        require(!action.flag("many")) { "Bulk operations need a connection" }
        val id = UUID.randomUUID().toString()
        val itemAction = "{id}" in action.text("path").orEmpty()
        val conditional = itemAction && action.text("method") in setOf("PATCH", "PUT", "DELETE")
        require(!itemAction || target != null)
        val base = if (!conditional) null else if (draft != null) draft.revision else target?.takeUnless { it.startsWith("local:") }?.let { revision(kind, it) }
        require(!conditional || base != null || target!!.startsWith("local:")) { "Item revision is not carried" }
        val operation = buildJsonObject {
            put("id", id); put("key", id); put("kind", kind); put("action", action)
            put("target", target?.let(::JsonPrimitive) ?: JsonNull)
            put("local", if (!itemAction && action.text("method") == "POST") JsonPrimitive("local:$id") else JsonNull)
            put("base", base?.let(::JsonPrimitive) ?: JsonNull); put("form", form)
            put("captured", draft != null)
            put("files", JsonArray(attachments)); put("query", JsonObject(query.mapValues { JsonPrimitive(it.value) }))
            put("state", "queued"); put("attempts", 0); put("created", now()); put("next", 0)
        }
        save(ledger().objects("operations") + operation)
        operation
    }
    private fun replace(operation: JsonObject, aliases: JsonObject? = null) = synchronized(store.owner.lock) {
        val data = ledger()
        save(data.objects("operations").map { if (it.text("id") == operation.text("id")) operation else it }, aliases ?: data["aliases"]!!.jsonObject)
    }
    fun discard(id: String) = synchronized(store.owner.lock) {
        val op = operations().first { it.text("id") == id }
        require(removable(op)) { "An uncertain send must be reconciled" }
        replace(JsonObject(op + ("state" to JsonPrimitive("discarded"))))
    }
    /** The form keeps a refused change and its files; the queue does not. */
    fun withdraw(id: String) = synchronized(store.owner.lock) {
        val op = operations().first { it.text("id") == id }
        require(removable(op))
        replace(JsonObject(op + mapOf("state" to JsonPrimitive("discarded"), "cleaned" to JsonPrimitive(true))))
    }
    /** A send whose answer was lost stays until it is known. One whose answers cannot be read would stay for good. */
    fun removable(op: JsonObject) = op["wire"] == null || op.text("state") == "failed" || (op.integer("unreadable") ?: 0) >= 3
    /** When the earliest waiting send may be tried again, or null. */
    fun nextAttempt(): Long? = operations().filter { it.text("state") == "retry" }.mapNotNull { it.integer("next") }.minOrNull()
    fun retry() = synchronized(store.owner.lock) {
        save(operations().map { if (it.text("state") in setOf("retry", "authentication")) JsonObject(it + mapOf("state" to JsonPrimitive("queued"), "next" to JsonPrimitive(0))) else it })
    }
    /** Pending projections only use declared form fields; related-action response bodies never enter another kind. */
    fun projected(kind: String, views: ViewsDocument): List<JsonObject> = projection(kind, views).values.toList()
    private class Projection(val publication: JsonObject?, val ledger: JsonObject?, val views: ViewsDocument, val items: Map<String, JsonObject>)
    private val projections = java.util.concurrent.ConcurrentHashMap<String, Projection>()
    /** Built once per publication and queue, so a screen's many reference titles do not each walk every row. */
    internal fun projection(kind: String, views: ViewsDocument): Map<String, JsonObject> {
        val publication = store.publication(); val ledger = store.read(file)
        projections[kind]?.let { if (it.publication === publication && it.ledger === ledger && it.views === views) return it.items }
        return project(kind, views).also { projections[kind] = Projection(publication, ledger, views, it) }
    }
    private fun project(kind: String, views: ViewsDocument): Map<String, JsonObject> {
        val rows = store.publication()?.get("rows")?.jsonObject.orEmpty()
        val items = rows.filterKeys { it.startsWith("hm://${store.app}/$kind/") }.values.associate {
            val item = it.jsonObject["item"]!!.jsonObject; item.text("id")!! to item
        }.toMutableMap()
        val fields = views.entity(kind).objects("fields").mapNotNull { it.text("key") }.toSet()
        operations().filter { it.text("kind") == kind && it.text("state") in setOf("queued", "retry", "authentication", "sent") }.forEach { op ->
            val id = resolve(op.text("target") ?: op.text("local") ?: return@forEach)
            val confirmedRev = rows["hm://${store.app}/$kind/$id"]?.jsonObject?.integer("rev")
            val answerRev = (op["answer"] as? JsonObject)?.integer("rev")
            if (op.text("state") == "sent" && (answerRev == null || confirmedRev != null && confirmedRev >= answerRev)) return@forEach
            val action = op["action"]!!.jsonObject
            val form = op["form"]!!.jsonObject
            val plainEdit = action.text("method") in setOf("PUT", "PATCH") && form.keys.all { it in fields }
            val plainCreate = op.text("local") != null && form.keys.all { it in fields }
            if (action.text("method") == "DELETE") items.remove(id)
            else if (plainEdit || plainCreate) {
                val title = views.entity(kind).objects("fields").firstOrNull { it.text("role") == "title" }?.text("key")
                val current = items[id].orEmpty().toMutableMap()
                current.putAll(form); current["id"] = JsonPrimitive(id)
                views.entity(kind).objects("fields").filter { it.text("type") == "ref" }.forEach { field ->
                    val key = field.text("key")!!
                    fun reference(value: JsonElement): JsonElement = when (value) {
                        is JsonArray -> JsonArray(value.map(::reference))
                        is JsonPrimitive -> JsonPrimitive("hm://${store.app}/${field.text("of")}/${resolve(value.content.substringAfterLast('/'))}")
                        else -> value
                    }
                    form[key]?.let { current[key] = reference(it) }
                    if (form[key] == null) (op["query"] as? JsonObject)?.get(key)?.let { value ->
                        current[key] = if (field.flag("many")) JsonArray(listOf(reference(value))) else reference(value)
                    }
                }
                if (title != null && current[title] == null) current[title] = JsonPrimitive("Pending")
                items[id] = JsonObject(current)
            }
        }
        return items
    }
    /** Sends of one app run one at a time, whoever asks. A pull may run beside them. */
    fun drain(app: AppClient, timeout: java.time.Duration = java.time.Duration.ofSeconds(120), stopped: () -> Boolean = { false }) =
        synchronized(drains.computeIfAbsent(store.directory.absolutePath) { Any() }) { send(app, timeout, stopped) }
    private fun send(app: AppClient, timeout: java.time.Duration, stopped: () -> Boolean) {
        val sync = SyncClient(app)
        // Before 1.00.0 a changed revision stopped here and asked. The latest change wins now.
        operations().filter { it.text("state") == "conflict" && it.integer("current_rev") != null }
            .forEach { replace(again(it, it["current_rev"]!!)) }
        operations().filter { it.text("state") in setOf("sent", "discarded") && !it.flag("cleaned") }.forEach { op ->
            if (stopped()) return
            try {
                if (op.text("state") == "discarded") op.objects("files").forEach { f ->
                    try { sync.stageDelete(f.text("stage")!!) }
                    catch (failure: HttpException) { if (failure.status !in setOf(404,410)) throw failure }
                }
                op.objects("files").forEach { f ->
                    val id = UUID.fromString(f.text("id")).toString()
                    File(store.directory, "originals/$id").delete()
                    File(store.directory, "originals/$id.json").delete()
                }
                replace(JsonObject(op + ("cleaned" to JsonPrimitive(true))))
            } catch (_: Exception) { /* Durable cancellation remains visible; retry cleanup on the next pass. */ }
        }
        val blocked = mutableSetOf<String>()
        operations().forEach { original ->
            if (stopped()) return
            var op = original
            val targetKey = op.text("kind") + "/" + (op.text("target") ?: op.text("local") ?: op.text("id"))
            if (op.text("state") in setOf("sent", "discarded")) return@forEach
            if (targetKey in blocked) return@forEach
            if (op.text("state") !in setOf("queued", "retry", "authentication") || (op.integer("next") ?: 0) > now()) { blocked += targetKey; return@forEach }
            var resend: Boolean
            do { resend = false; try {
                if (op["wire"] == null) {
                    val action = op["action"]!!.jsonObject
                    val form = op["form"]!!.jsonObject.toMutableMap()
                    fun resolved(value: JsonElement): JsonElement = when (value) {
                        is JsonArray -> JsonArray(value.map(::resolved))
                        is JsonPrimitive -> {
                            val s = value.content
                            if (!s.startsWith("local:")) value else {
                                val id = resolve(s); if (id == s) throw WaitingDependency(); JsonPrimitive(id)
                            }
                        }
                        else -> value
                    }
                    action.array("form").map { it.jsonObject }.filter { it.text("type") in setOf("item", "items") }.forEach { f ->
                        val key = f.text("key")!!; form[key]?.let { form[key] = resolved(it) }
                    }
                    val files = op.objects("files")
                    files.forEach { f ->
                        val owned = File(store.directory, "originals/${UUID.fromString(f.text("id"))}")
                        val hash = MessageDigest.getInstance("SHA-256")
                        owned.inputStream().use { source -> val buffer = ByteArray(64 * 1024); while (true) { val n = source.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) } }
                        check(owned.length() == f.integer("bytes") && hash.digest().joinToString("") { "%02x".format(it) } == f.text("sha256"))
                        val answer = sync.stageFile(f.text("stage")!!, f.text("name")!!, f.text("mime")!!, owned)
                        if (answer.integer("status") == 409L) throw HttpException(409, ByteArray(0))
                    }
                    files.groupBy { it.text("key")!! }.forEach { (key, values) ->
                        val many = action.array("form").map { it.jsonObject }.first { it.text("key") == key }.flag("many")
                        form[key] = if (many) JsonArray(values.map { JsonPrimitive(it.text("stage")!!) }) else JsonPrimitive(values.single().text("stage")!!)
                    }
                    val target = op.text("target")?.let { raw -> resolve(raw).also { if (it.startsWith("local:")) throw WaitingDependency() } }
                    var base = op.integer("base")
                    val conditional = action.text("method") in setOf("PATCH", "PUT", "DELETE")
                    val earlier = operations().takeWhile { it.text("id") != op.text("id") }.lastOrNull {
                        it.text("state") == "sent" && it.text("kind") == op.text("kind") &&
                            resolve(it.text("target") ?: it.text("local") ?: "") == target &&
                            ((it["answer"] as? JsonObject)?.text("uri") == null || (it["answer"] as? JsonObject)?.text("uri") == "hm://${store.app}/${op.text("kind")}/$target")
                    }
                    // A held form must see a conflict if another accepted edit changed its fields.
                    // Local creates still supply the first server revision to their dependent edits.
                    val followsCreate = op.text("target")?.startsWith("local:") == true
                    if (conditional && (!op.flag("captured") || followsCreate) && op["rebases"] == null)
                        (earlier?.get("answer") as? JsonObject)?.integer("rev")?.let { base = maxOf(base ?: 0, it) }
                    var path = action.text("path")!!
                    if ("{id}" in path) { if (conditional) require(base != null); path = path.replace("{id}", routeSegment(requireNotNull(target))) }
                    val query = op["query"]!!.jsonObject.mapValues { resolved(it.value).jsonPrimitive.content }
                    val endpoint = query(resourcePath(app.base, path), query)
                    val wire = buildJsonObject {
                        put("method", action["method"]!!); put("path", app.base.relativize(endpoint).toASCIIString()); put("form", JsonObject(form))
                        put("base", base?.let(::JsonPrimitive) ?: JsonNull); put("key", op["key"]!!)
                    }
                    op = JsonObject(op + ("wire" to wire)); replace(op) // Durable before the first attempt.
                }
                val wire = op["wire"]!!.jsonObject
                val path = URI(wire.text("path")!!)
                val headers = mutableMapOf("Idempotency-Key" to wire.text("key")!!)
                wire.integer("base")?.let { headers["If-Match"] = "\"$it\"" }
                // Retry the same mounted route and query that were saved before the first send.
                val response = app.exchangeFrozen(wire.text("method")!!, path, wire["form"]!!.jsonObject, headers, timeout)
                val body = if (response.body.isEmpty() || response.status !in 200..299 && response.status !in setOf(410,412)) JsonNull
                    else Json.parseToJsonElement(response.body.decodeToString())
                when {
                    response.status in 200..299 -> {
                        if (response.status != 204 && (body !is JsonObject || body.text("id")?.matches(Regex("[A-Za-z0-9._-]{1,64}")) != true)) throw ProtocolException("Malformed write answer")
                        val rev = response.revision()
                            ?: throw ProtocolException("Missing write revision")
                        val uri = response.header("Location")
                        if (op.text("local") != null && uri?.matches(Regex("hm://${store.app}/${op.text("kind")}/[A-Za-z0-9._-]{1,64}")) != true) throw ProtocolException("Missing create identity")
                        val answer = buildJsonObject { put("rev", rev); put("uri", uri?.let(::JsonPrimitive) ?: JsonNull); put("body", body) }
                        val aliases = synchronized(store.owner.lock) { ledger()["aliases"]!!.jsonObject.toMutableMap() }
                        op.text("local")?.let { aliases[it] = answer }
                        op = JsonObject(op + mapOf("state" to JsonPrimitive("sent"), "answer" to answer))
                        replace(op, JsonObject(aliases))
                    }
                    response.status == 412 -> {
                        val current = body.jsonObject["current"] as? JsonObject ?: throw ProtocolException("Missing conflict current")
                        val rev = body.jsonObject.integer("rev") ?: throw ProtocolException("Missing conflict revision")
                        if ((op.integer("rebases") ?: 0) < 3) { op = again(op, JsonPrimitive(rev)); replace(op); resend = true }
                        else {
                            op = JsonObject(op + mapOf("state" to JsonPrimitive("failed"), "current" to current)); replace(op); blocked += targetKey
                        }
                    }
                    response.status == 410 && body is JsonObject && body["tombstone"] is JsonObject -> {
                        store.tombstone(body["tombstone"]!!.jsonObject)
                        op = JsonObject(op + mapOf("state" to JsonPrimitive("failed"), "answer" to body)); replace(op); blocked += targetKey
                    }
                    response.status == 410 && body is JsonObject && body["stage"] is JsonObject -> {
                        val expired = body["stage"]!!.jsonObject.text("id")
                        val files = op.objects("files").map { if (it.text("stage") == expired) JsonObject(it + ("stage" to JsonPrimitive(UUID.randomUUID().toString()))) else it }
                        check(files != op.objects("files"))
                        if ((op.integer("restaged") ?: 0) >= 3) throw HttpException(410, response.body, response.headers)
                        op = JsonObject((op - "wire") + mapOf("key" to JsonPrimitive(UUID.randomUUID().toString()), "files" to JsonArray(files), "state" to JsonPrimitive("queued"),
                            "restaged" to JsonPrimitive((op.integer("restaged") ?: 0) + 1)))
                        replace(op); resend = true
                    }
                    else -> throw HttpException(response.status, response.body, response.headers)
                }
            } catch (_: WaitingDependency) { blocked += targetKey }
            catch (failure: Exception) {
                val status = (failure as? HttpException)?.status
                val terminal = status != null && status !in setOf(401, 429) && status < 500
                val attempts = (op.integer("attempts") ?: 0) + 1
                // Without an answer the connection is the likely reason, and it can be back any moment.
                val longest = if (status == null) 60_000L else 3_600_000L
                op = JsonObject(op + mapOf("state" to JsonPrimitive(if (status == 401) "authentication" else if (terminal) "failed" else "retry"),
                    "attempts" to JsonPrimitive(attempts), "next" to JsonPrimitive(now() + minOf(longest, 1_000L * (1L shl minOf(attempts.toInt(), 12)))),
                    "unreadable" to JsonPrimitive((op.integer("unreadable") ?: 0) + if (failure is ProtocolException) 1 else 0),
                    "message" to JsonPrimitive(if (status != null) "HTTP $status" else "Delivery uncertain; retry retains the exact request")))
                replace(op); blocked += targetKey
                if (status == 401) { store.owner.lockReaders(); return }
            } } while (resend && !stopped())
        }
    }
    /** The same form over the revision the server named. A 412 wrote nothing, and its key would only repeat it. */
    private fun again(op: JsonObject, revision: JsonElement) = JsonObject((op - "wire" - "current" - "current_rev") + mapOf("base" to revision,
        "key" to JsonPrimitive(UUID.randomUUID().toString()), "state" to JsonPrimitive("queued"), "next" to JsonPrimitive(0),
        "rebases" to JsonPrimitive((op.integer("rebases") ?: 0) + 1)))
    private class WaitingDependency : Exception()
    private companion object { val drains = java.util.concurrent.ConcurrentHashMap<String, Any>() }
}
