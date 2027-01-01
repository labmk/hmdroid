package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

internal fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
internal fun multipartFile(name: String, mime: String, bytes: ByteArray, fields: Map<String, String>): Pair<String, ByteArray> {
    require(name.isNotBlank() && name.none { it.isISOControl() || it in "\"\\" })
    require(mime.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")))
    val boundary = "hmdroid-${UUID.randomUUID()}"
    val out = java.io.ByteArrayOutputStream()
    fun text(s: String) { out.write(s.toByteArray()) }
    fields.forEach { (key, value) -> text("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n") }
    text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: $mime\r\n\r\n")
    out.write(bytes); text("\r\n--$boundary--\r\n")
    return "multipart/form-data; boundary=$boundary" to out.toByteArray()
}
private fun invalidSync(): Nothing = throw ProtocolException("Invalid sync representation")
private fun checkSync(ok: Boolean) { if (!ok) invalidSync() }
private val SYNC_URI = Regex("hm://([a-z][a-z0-9]{1,23})/([a-z][a-z0-9_-]{0,31})/([A-Za-z0-9._-]{1,64})")
private fun JsonObject.revision(key: String): Long = integer(key)?.takeIf { it >= 0 } ?: invalidSync()

/** A declaration-driven wire client; durable mirror/outbox policy belongs to the platform. */
class SyncClient(private val app: AppClient) {
    private val contract by lazy { app.contract() }
    private val declaration by lazy { contract.document["sync"] as? JsonObject ?: throw ContractException("No sync declared") }
    private val kinds get() = declaration.array("kinds").map { it.jsonPrimitive.content }.toSet()
    private val classes get() = declaration.array("offline").mapNotNull { (it as? JsonObject)?.text("id") }.toSet()
    fun page(since: String? = null, after: String? = null, limit: Int? = null): JsonObject {
        val params = mutableMapOf<String, String>()
        since?.let { params["since"] = it }; after?.let { params["after"] = it }; limit?.let { params["limit"] = it.toString() }
        val b = app.request("GET", declaration.text("url")!!, parameters = params) ?: invalidSync()
        checkSync(b.keys == setOf("as_of", "scope", "next", "changes"))
        val rev = b.revision("as_of")
        checkSync(!b.text("scope").isNullOrEmpty())
        checkSync(b["next"] == JsonNull || !b.text("next").isNullOrEmpty())
        val changes = b["changes"] as? JsonArray ?: invalidSync()
        val seen = mutableSetOf<String>()
        changes.forEach { raw ->
            val c = raw as? JsonObject ?: invalidSync()
            val uri = c.text("uri") ?: invalidSync()
            val match = SYNC_URI.matchEntire(uri) ?: invalidSync()
            checkSync(seen.add(uri) && match.groupValues[1] == contract.app && match.groupValues[2] in kinds && c.revision("rev") <= rev)
            if ("deleted" in c) {
                checkSync(c.keys.containsAll(setOf("uri", "rev", "deleted")) && c.keys.all { it in setOf("uri", "rev", "deleted", "reason") })
                checkSync(c["deleted"] == JsonPrimitive(true) && ("reason" !in c || c.text("reason") == "revoked"))
            } else {
                checkSync(c.keys == setOf("uri", "rev", "item", "resources") && c["item"] is JsonObject)
                checkSync(c["item"]!!.jsonObject.text("id") == match.groupValues[3])
                val resources = c["resources"] as? JsonArray ?: invalidSync()
                resources.forEach { value ->
                    val f = value as? JsonObject ?: invalidSync()
                    checkSync(f.keys - setOf("class", "at") == setOf("path", "sha256", "bytes", "mime", "optional"))
                    // 2.25: a budgeted file names its class and its date together, and may always be left behind.
                    checkSync(("class" in f) == ("at" in f))
                    if ("class" in f) checkSync(f.text("class") in classes && f.flag("optional") &&
                        (f["at"] == JsonNull || f.text("at")?.let { runCatching { java.time.Instant.parse(it) }.isSuccess } == true))
                    if (runCatching { resourcePath(app.base, f.text("path") ?: invalidSync()) }.isFailure) invalidSync()
                    checkSync(f.text("sha256")?.matches(Regex("[0-9a-f]{64}")) == true)
                    f.revision("bytes")
                    checkSync(f.text("mime")?.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")) == true)
                    checkSync(f["optional"] is JsonPrimitive && !f["optional"]!!.jsonPrimitive.isString && f["optional"]!!.jsonPrimitive.booleanOrNull != null)
                }
            }
        }
        return b
    }
    fun all(since: String? = null, limit: Int? = null): JsonObject {
        var first: JsonObject? = null; var cursor: String? = null
        val seen = mutableSetOf<String>(); val changes = mutableListOf<JsonElement>()
        repeat(10_000) {
            val b = page(if (cursor == null) since else null, cursor, limit)
            if (first == null) first = b else if (first["as_of"] != b["as_of"] || first["scope"] != b["scope"]) throw ContractException("Sync walk changed")
            changes.addAll(b.array("changes"))
            if (b["next"] == JsonNull) return buildJsonObject { put("as_of", first["as_of"]!!); put("scope", first["scope"]!!); put("changes", JsonArray(changes)) }
            cursor = b.text("next")!!
            if (!seen.add(cursor)) throw ContractException("Repeated sync cursor")
        }
        throw ContractException("Sync pagination limit exceeded")
    }
    private fun stagePath(id: String): String {
        require(UUID.fromString(id).toString() == id)
        return (declaration.text("stage") ?: throw ContractException("No stage declared")).trimEnd('/') + "/$id"
    }
    private fun stageValue(b: JsonObject): JsonObject {
        checkSync(b.keys == setOf("id", "sha256", "bytes", "mime", "name", "expires", "attached"))
        checkSync(b.text("id")?.let { runCatching { UUID.fromString(it) }.isSuccess } == true)
        checkSync(b.text("sha256")?.matches(Regex("[0-9a-f]{64}")) == true); b.revision("bytes")
        checkSync(!b.text("name").isNullOrEmpty() && !b.text("mime").isNullOrEmpty())
        checkSync(b.text("expires")?.let { runCatching { java.time.Instant.parse(it) }.isSuccess } == true)
        checkSync(b["attached"] == JsonNull || SYNC_URI.matches(b.text("attached") ?: ""))
        return b
    }
    fun stage(id: String, name: String, mime: String, bytes: ByteArray): JsonObject {
        val (type, data) = multipartFile(name, mime, bytes, mapOf("sha256" to digest(bytes)))
        val response = app.exchange("PUT", stagePath(id), bytes = data, contentType = type)
        if (response.status !in setOf(200, 201, 409)) response.success()
        val b = parseObject(response.body)
        return buildJsonObject { put("status", response.status); put("stage", stageValue(if (response.status == 409) b["stage"]!!.jsonObject else b)) }
    }
    /** Replayable bounded-memory staging of an app-private immutable original. */
    fun stageFile(id: String, name: String, mime: String, file: java.io.File): JsonObject {
        require(name.isNotBlank() && name.none { it.isISOControl() || it in "\"\\" })
        require(mime.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")))
        val size = file.length()
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) } }
        val sha = hash.digest().joinToString("") { "%02x".format(it) }
        val boundary = "hmdroid-${UUID.randomUUID()}"
        val header = ("--$boundary\r\nContent-Disposition: form-data; name=\"sha256\"\r\n\r\n$sha\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: $mime\r\n\r\n").toByteArray()
        val footer = "\r\n--$boundary--\r\n".toByteArray()
        val body = object : WireBody {
            override val length = header.size + size + footer.size
            override fun writeTo(output: java.io.OutputStream) {
                check(file.isFile && file.length() == size)
                output.write(header)
                val sentHash = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024); var sent = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        val n = input.read(buffer); if (n < 0) break
                        sent += n; check(sent <= size); sentHash.update(buffer, 0, n); output.write(buffer, 0, n)
                    }
                    check(sent == size && sentHash.digest().joinToString("") { "%02x".format(it) } == sha)
                }
                output.write(footer)
            }
        }
        val response = app.exchange("PUT", stagePath(id), contentType = "multipart/form-data; boundary=$boundary", stream = body, timeout = java.time.Duration.ofMinutes(4))
        if (response.status !in setOf(200, 201, 409)) response.success()
        val b = parseObject(response.body)
        val stage = stageValue(if (response.status == 409) b["stage"]!!.jsonObject else b)
        if (response.status != 409) checkSync(stage.text("id") == id && stage.text("sha256") == sha && stage.integer("bytes") == size && stage.text("mime") == mime)
        return buildJsonObject { put("status", response.status); put("stage", stage) }
    }
    fun stageGet(id: String): JsonObject = stageValue(app.request("GET", stagePath(id)) ?: invalidSync())
    fun stageDelete(id: String) { app.exchange("DELETE", stagePath(id)).success() }
}

/** The caller retains its draft on each conflict; no retry or last-write-wins is hidden here. */
fun ViewsClient.write(kind: String, action: String, operation: String, id: String? = null,
    form: JsonObject = JsonObject(emptyMap()), baseRevision: Long? = null): JsonObject {
    val a = views.action(kind, action)
    require(operation.isNotBlank() && operation.none(Char::isISOControl))
    var path = a.text("path")!!
    if ("{id}" in path) path = path.replace("{id}", id?.let(::routeSegment) ?: throw ContractException("Missing item id"))
    val headers = mutableMapOf("Idempotency-Key" to operation)
    baseRevision?.let { require(it >= 0); headers["If-Match"] = "\"$it\"" }
    val response = app.exchange(a.text("method")!!, path, if (a.text("method") == "DELETE") null else form, headers)
    val b = if (response.status == 204 || response.body.isEmpty()) JsonNull else parseObject(response.body)
    return buildJsonObject {
        put("status", response.status)
        when {
            response.status in 200..299 -> {
                val rev = response.revision()
                val location = response.header("Location")
                checkSync(location == null || SYNC_URI.matches(location))
                put("rev", rev?.let(::JsonPrimitive) ?: JsonNull)
                put("uri", location?.let(::JsonPrimitive) ?: id?.let { JsonPrimitive("hm://${views.app}/$kind/$it") } ?: JsonNull)
                put("item", if (a.flag("many")) JsonNull else b)
            }
            response.status == 412 -> { put("rev", b.jsonObject["rev"] ?: invalidSync()); put("current", b.jsonObject["current"] ?: invalidSync()) }
            response.status == 410 && "tombstone" in b.jsonObject -> put("tombstone", b.jsonObject["tombstone"]!!)
            response.status in setOf(409, 410) -> b.jsonObject["stage"]?.let { put("stage", it) }
            else -> response.success()
        }
    }
}
