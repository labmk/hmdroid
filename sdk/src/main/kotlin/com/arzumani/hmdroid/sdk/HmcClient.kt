package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.net.URI
import java.time.Instant
import java.util.UUID

/** One in-process refresh owner. Platform persistence runs under the same session lock. */
class SessionStore(initialRefreshToken: String? = null, private val persist: (String?) -> Unit = {}) {
    private var refreshToken = initialRefreshToken
    /** Credential-store boundary. Never log the returned value. */
    fun readRefreshToken(): String? = synchronized(lock) { refreshToken }
    internal val lock = Any()
    internal var boundOrigin: URI? = null
    internal var grant: Grant? = null
        set(value) {
            try { persist(value?.refresh) }
            catch (_: Exception) {
                // Never keep using an old family after an uncertain credential-store write.
                field = null; refreshToken = null; generation++
                runCatching { persist(null) }
                throw CredentialPersistenceException()
            }
            field = value; refreshToken = value?.refresh
        }
    internal var generation: Long = 0
    val signedIn: Boolean get() = synchronized(lock) { refreshToken != null }
}
class CredentialPersistenceException : Exception("Credential storage unavailable")
internal class Grant(val access: String, val refresh: String, val expiresAt: Long, val user: String = "", val lifetime: Long = 900)

data class SessionInfo(val user: String, val expiresIn: Long)
/** Access token for a native web view; deliberately no generated toString. */
class AccessGrant(val token: String, val expiresAt: Long, val expiresIn: Long)

class HmcClient(
    server: URI,
    private val transport: Transport = HttpTransport(),
    val session: SessionStore = SessionStore(),
    private val now: () -> Long = { Instant.now().epochSecond }
) {
    val origin: URI = origin(server)
    private val api = origin.resolve("_hmc/api/")
    init {
        synchronized(session.lock) {
            require(session.boundOrigin == null || session.boundOrigin == origin) { "Session belongs to another origin" }
            session.boundOrigin = origin
        }
    }

    fun login(user: String, passphrase: String) = synchronized(session.lock) {
        val result = raw("POST", "login", jsonBody("user" to user, "passphrase" to passphrase)).success()
        session.grant = decodeGrant(result)
        session.generation++
        session.grant!!.let { SessionInfo(it.user, it.lifetime) }
    }
    fun refresh() = synchronized(session.lock) { renew() }
    fun logout() = synchronized(session.lock) {
        val refresh = session.readRefreshToken() ?: return@synchronized
        try { raw("POST", "logout", jsonBody("refresh_token" to refresh)).success() }
        finally { session.grant = null; session.generation++ }
    }
    fun healthy(): Boolean = rawHealth().status == 200
    private fun rawHealth() = transport.execute(WireRequest("GET", origin.resolve("_hmc/healthz")))

    fun accessGrant(): AccessGrant = synchronized(session.lock) {
        if (session.grant == null || session.grant!!.expiresAt < now() + 30) renew()
        val grant = session.grant!!
        AccessGrant(grant.access, grant.expiresAt, grant.expiresAt - now())
    }

    fun keys(): JsonObject = parseObject(raw("GET", "keys").success().body)
    fun me(): JsonObject = api("GET", "me")!!
    @Volatile private var uploadPolicy: JsonObject? = null
    fun apps(): JsonObject = api("GET", "apps")!!.also { response ->
        // §0: another major is another protocol. Refuse it here, before any reading of its rows.
        if (ContractVersion.parse(response.text("contract") ?: throw ContractException("Missing contract")).major != ContractVersion.PINNED.major)
            throw ContractException("Incompatible contract major")
        response.objects("apps").forEach { ScanDeclaration.from(it) }
        uploadPolicy = response["upload"] as? JsonObject
    }

    /** Generic person/admin endpoint access retains structured errors and fresh 502 bodies. */
    fun api(method: String, path: String, body: JsonObject? = null, parameters: Map<String, String> = emptyMap()): JsonObject? {
        val endpoint = relative(api, path)
        require(endpoint.path.removePrefix(api.path) !in listOf("login", "refresh", "logout", "account/passphrase")) { "Use the session lifecycle methods" }
        val response = authorized(WireRequest(method, query(endpoint, parameters), body = body?.toString()?.toByteArray()))
        return if (response.status == 204) null else parseObject(response.body)
    }

    fun changePassphrase(current: String, replacement: String) = synchronized(session.lock) {
        try {
            val response = authorized(WireRequest("POST", api.resolve("account/passphrase"),
                body = jsonBody("current" to current, "new" to replacement).toString().toByteArray()))
            session.grant = decodeGrant(response)
            session.generation++
            session.grant!!.let { SessionInfo(it.user, it.lifetime) }
        } catch (error: Exception) {
            // A refused value preserves the session. An uncertain rotation cannot.
            if (error !is HttpException || error.status != 400) session.grant = null
            throw error
        }
    }

    fun app(basePath: String): AppClient {
        require(basePath.matches(Regex("/[a-z][a-z0-9]{1,23}"))) { "Invalid app mount" }
        return AppClient(origin.resolve(basePath.drop(1) + "/"), transport, ::authorized, ::resolve)
    }

    /** Same-origin bounded bytes for native icons/downloads, with ordinary session renewal. */
    fun resource(url: URI): ByteArray {
        require(BrowserPolicy(origin).allows(url)) { "Unsafe resource URL" }
        val path = url.rawPath.ifEmpty { "/" } + (url.rawQuery?.let { "?$it" } ?: "")
        val target = URI(origin.toASCIIString().removeSuffix("/") + path)
        return authorized(WireRequest("GET", target)).body
    }
    fun resourceFile(url: URI, destination: java.io.File, declaredBytes: Long, control: DownloadControl? = null) {
        require(BrowserPolicy(origin).allows(url)) { "Unsafe resource URL" }
        authorized(WireRequest("GET", url, timeout = java.time.Duration.ofMinutes(5), download = ResourceDownload(destination, declaredBytes, control = control)))
    }

    /** A file the person asked for: streamed, stoppable, and never longer than declared. */
    fun downloadFile(url: URI, destination: java.io.File, declaredBytes: Long?, limit: Long, control: DownloadControl, progress: (Long, Long?) -> Unit) {
        require(BrowserPolicy(origin).allows(url)) { "Unsafe resource URL" }
        val path = url.rawPath + (url.rawQuery?.let { "?$it" } ?: "")
        authorized(WireRequest("GET", URI(origin.toASCIIString().removeSuffix("/") + path), timeout = java.time.Duration.ofMinutes(30),
            download = ResourceDownload(destination, declaredBytes, limit, control, progress)))
    }

    /** Installation endpoints of the pinned contract. Android does not register with APNs. */
    fun push(): JsonObject {
        val version = ContractVersion.parse(apps().text("contract") ?: "0.0")
        if (version.major != 2 || version.minor < 35) return buildJsonObject { put("available", false) }
        val state = api("GET", "push") ?: throw ContractException("Missing push status")
        return buildJsonObject {
            put("available", true)
            put("platforms", state["platforms"] as? JsonArray ?: throw ContractException("Missing push platforms"))
            put("installations", JsonArray(state.array("installations").map { pushInstallation(it.jsonObject) }))
        }
    }

    fun registerPush(id: String, token: String, environment: String, name: String): JsonObject =
        pushInstallation(api("PUT", "push/${segment(id)}",
            jsonBody("platform" to "apns", "token" to token, "environment" to environment, "name" to name))
            ?: throw ContractException("Missing push installation"))

    fun removePush(id: String) {
        api("DELETE", "push/${segment(id)}")
    }

    private fun pushInstallation(row: JsonObject): JsonObject = buildJsonObject {
        for (key in listOf("id", "platform", "environment", "name", "updated")) {
            put(key, row.text(key) ?: throw ContractException("Missing push installation field"))
        }
        put("kinds", row["kinds"] as? JsonArray ?: throw ContractException("Missing push kinds"))
    }

    fun search(text: String): JsonObject = api("GET", "search", parameters = mapOf("q" to text))!!
    fun widgets(surface: String = "home"): WidgetFeed = WidgetFeed(api("GET", "widgets", parameters = mapOf("surface" to surface))!!)
    fun wallpaperSources(language: String): List<WallpaperSource> = api("GET", "wallpaper/sources")!!.objects("sources").mapNotNull { row ->
        val title = row["title"] as? JsonObject
        WallpaperSource(row.text("app") ?: return@mapNotNull null, row.text("id") ?: return@mapNotNull null, title?.text(language) ?: title?.text("en") ?: return@mapNotNull null)
    }
    /** One image to fill the size, not one answered in the last day while the source holds another. */
    fun wallpaper(width: Int, height: Int, source: WallpaperSource): ByteArray {
        val parameters = mapOf("w" to width.coerceIn(64, 8192).toString(), "h" to height.coerceIn(64, 8192).toString(), "source" to source.app + "/" + source.id)
        return authorized(WireRequest("GET", query(relative(api, "wallpaper"), parameters))).body
    }
    fun resolve(uri: String): JsonObject = api("GET", "resolve", parameters = mapOf("uri" to uri))!!

    fun ingest(filename: String, contentType: String, content: ByteArray, targets: JsonElement? = null, source: String? = null, metadata: Map<String, String> = emptyMap()): JsonObject {
        require(filename.isNotBlank() && filename.none { it.isISOControl() || it in "\"\\" }) { "Invalid filename" }
        require(contentType.matches(Regex("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+")))
        // Source is a multipart value, not a header. HMC validates its byte limit and controls.
        val boundary = "hmdroid-${UUID.randomUUID()}"
        val output = java.io.ByteArrayOutputStream()
        fun text(value: String) { output.write(value.toByteArray()) }
        fun field(name: String, value: String) {
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        targets?.let { field("targets", if (it is JsonPrimitive && it.isString) it.content else it.toString()) }
        source?.let { field("source", it) }
        require(metadata.keys.all { it in setOf("taken", "place", "overwrite", "overwrite_manual") })
        metadata.forEach { (key, value) -> field(key, value) }
        text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $contentType\r\n\r\n")
        output.write(content); text("\r\n--$boundary--\r\n")
        return parseObject(authorized(WireRequest("POST", api.resolve("ingest"), body = output.toByteArray(),
            contentType = "multipart/form-data; boundary=$boundary")).body)
    }

    fun uploadStart(name: String, mime: String, size: Long, sha256: String): JsonObject =
        api("POST", "ingest/uploads", buildJsonObject { put("name", name); put("type", mime); put("bytes", size); put("sha256", sha256) })!!
    fun uploadPart(upload: String, index: Int, bytes: ByteArray) {
        require(index >= 0)
        authorized(WireRequest("PUT", api.resolve("ingest/uploads/${segment(upload)}/parts/$index"), body = bytes,
            contentType = "application/octet-stream", timeout = java.time.Duration.ofMinutes(4)))
    }
    fun uploadStatus(upload: String): JsonObject = api("GET", "ingest/uploads/${segment(upload)}")!!
    fun uploadComplete(upload: String, fields: JsonObject = JsonObject(emptyMap())): JsonObject = parseObject(
        authorized(WireRequest("POST", api.resolve("ingest/uploads/${segment(upload)}/complete"), body = fields.toString().toByteArray(), timeout = java.time.Duration.ofMinutes(4))).body)
    fun uploadCancel(upload: String) { api("DELETE", "ingest/uploads/${segment(upload)}") }

    fun send(spool: String, targets: JsonElement): JsonObject = api("POST", "ingest/${segment(spool)}/send",
        buildJsonObject { put("targets", targets) })!!
    fun discard(spool: String) { api("DELETE", "ingest/${segment(spool)}") }
    fun undo(receipt: Long): JsonObject = api("POST", "receipts/$receipt/undo")!!

    /** Bounded-memory multipart of an app-private immutable original, reopened on a 401 retry. */
    fun ingestFile(file: java.io.File, filename: String, contentType: String, source: String,
        targets: JsonElement = JsonPrimitive("auto"), progress: (Long, Long) -> Unit = { _, _ -> }): JsonObject {
        require(filename.isNotBlank() && filename.none { it.isISOControl() || it in "\"\\" })
        require(contentType.matches(Regex("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+")))
        require(file.isFile)
        val size = file.length()
        val policy = uploadPolicy ?: apps()["upload"] as? JsonObject
        val maxBytes = policy?.integer("max_bytes")
        val threshold = policy?.integer("parts_above") ?: maxBytes
        if (policy?.flag("parts") == true && threshold != null && size > threshold) {
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) {
                val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n)
            } }
            val announced = uploadStart(filename, contentType, size, hash.digest().joinToString("") { "%02x".format(it) })
            val upload = announced.text("upload") ?: throw ProtocolException("Missing upload id")
            val partBytes = announced.integer("part_bytes")?.takeIf { it > 0 } ?: throw ProtocolException("Invalid upload part size")
            var sent = 0L; var index = 0
            while (sent < size) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val offset = sent
                val count = minOf(partBytes, size - offset)
                val slice = object : WireBody {
                    override val length = count
                    override fun writeTo(output: java.io.OutputStream) {
                        if (file.length() != size) throw java.io.IOException("Upload source changed")
                        file.inputStream().use { input ->
                            input.skipNBytes(offset)
                            val buffer = ByteArray(64 * 1024)
                            var remaining = count
                            progress(offset, size)
                            while (remaining > 0) {
                                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                if (n < 0) throw java.io.IOException("Upload source changed")
                                output.write(buffer, 0, n); remaining -= n
                                progress(offset + count - remaining, size)
                            }
                        }
                        if (file.length() != size) throw java.io.IOException("Upload source changed")
                    }
                }
                authorized(WireRequest("PUT", api.resolve("ingest/uploads/${segment(upload)}/parts/${index++}"),
                    contentType = "application/octet-stream", timeout = java.time.Duration.ofMinutes(4), stream = slice))
                sent += count
            }
            return uploadComplete(upload, buildJsonObject { put("targets", targets); put("source", source) })
        }
        val boundary = "hmdroid-${UUID.randomUUID()}"
        val header = buildString {
            append("--$boundary\r\nContent-Disposition: form-data; name=\"targets\"\r\n\r\n")
            append(if (targets is JsonPrimitive && targets.isString) targets.content else targets.toString())
            append("\r\n--$boundary\r\nContent-Disposition: form-data; name=\"source\"\r\n\r\n$source\r\n")
            append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $contentType\r\n\r\n")
        }.toByteArray()
        val footer = "\r\n--$boundary--\r\n".toByteArray()
        val body = object : WireBody {
            override val length = header.size + size + footer.size
            override fun writeTo(output: java.io.OutputStream) {
                if (file.length() != size) throw java.io.IOException("Upload source changed")
                progress(0, size); output.write(header)
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var sent = 0L
                    while (sent < size) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size - sent).toInt())
                        if (n < 0) throw java.io.IOException("Upload source changed")
                        output.write(buffer, 0, n); sent += n; progress(sent, size)
                    }
                    if (input.read() != -1) throw java.io.IOException("Upload source changed")
                }
                output.write(footer)
            }
        }
        return parseObject(authorized(WireRequest("POST", api.resolve("ingest"), contentType = "multipart/form-data; boundary=$boundary",
            timeout = java.time.Duration.ofMinutes(4), stream = body)).body)
    }

    fun sources(parameters: Map<String, String> = emptyMap()): List<JsonObject> =
        pages("ingest/sources", "sources", "after", parameters)
    fun receipts(parameters: Map<String, String> = emptyMap()): List<JsonObject> =
        pages("receipts", "receipts", "before", parameters)

    fun uploadReceiptPage(before: Long? = null, limit: Int? = null, app: String? = null, via: String? = null,
        result: String? = null, filename: String? = null): Pair<List<JsonObject>, Long?> {
        val args = buildMap {
            limit?.let { put("limit", it.toString()) }
            before?.let { put("before", it.toString()) }
            app?.let { put("app", it) }
            via?.let { put("via", it) }
            result?.let { put("result", it) }
            filename?.let { put("q", it) }
        }
        val page = api("GET", "receipts", parameters = args)!!
        val rows = (page["receipts"] as? JsonArray)?.map {
            it as? JsonObject ?: throw ProtocolException("Malformed receipt")
        } ?: throw ProtocolException("Missing receipts")
        val next = page["next"] ?: throw ProtocolException("Missing next cursor")
        return rows to if (next == JsonNull) null else next.jsonPrimitive.longOrNull
            ?: throw ProtocolException("Malformed cursor")
    }

    fun claim(items: List<JsonObject>): JsonObject {
        val claimed = mutableListOf<JsonElement>(); val unknown = mutableListOf<JsonElement>()
        items.chunked(500).forEach { batch ->
            val result = api("POST", "ingest/claim", buildJsonObject { put("items", JsonArray(batch)) })!!
            claimed.addAll(result["claimed"] as? JsonArray ?: throw ProtocolException("Missing claim result"))
            unknown.addAll(result["unknown"] as? JsonArray ?: throw ProtocolException("Missing claim result"))
        }
        return buildJsonObject { put("claimed", JsonArray(claimed)); put("unknown", JsonArray(unknown)) }
    }

    private fun pages(path: String, key: String, cursorKey: String, parameters: Map<String, String>): List<JsonObject> {
        val seen = mutableSetOf<String>()
        val output = mutableListOf<JsonObject>()
        var cursor = parameters[cursorKey]
        repeat(10_000) {
            cursor?.let { if (!seen.add(it)) throw ProtocolException("Repeated pagination cursor") }
            val args = parameters.toMutableMap(); cursor?.let { args[cursorKey] = it }
            val page = api("GET", path, parameters = args)!!
            val rows = page[key] as? JsonArray ?: throw ProtocolException("Missing page rows")
            rows.forEach { output += it as? JsonObject ?: throw ProtocolException("Malformed page row") }
            val next = page["next"] ?: throw ProtocolException("Missing next cursor")
            if (next == JsonNull) return output
            cursor = (next as? JsonPrimitive)?.content ?: throw ProtocolException("Malformed cursor")
        }
        throw ProtocolException("Pagination limit exceeded")
    }

    internal fun hmcWrite(method: String, path: String, body: JsonObject, headers: Map<String, String> = emptyMap()): JsonObject =
        parseObject(authorized(WireRequest(method, relative(api, path), body = body.toString().toByteArray(), headers = headers)).body)

    internal fun authorized(request: WireRequest): WireResponse {
        require(request.uri.scheme == origin.scheme && request.uri.rawAuthority == origin.rawAuthority)
        val snapshot = synchronized(session.lock) {
            if (session.grant == null || session.grant!!.expiresAt < now() + 30) renew()
            session.grant!! to session.generation
        }
        val (before, generation) = snapshot
        fun send(grant: Grant) = transport.execute(WireRequest(request.method, request.uri,
            grant.access, request.body, request.contentType, request.timeout, request.stream, request.headers, request.download))
        val first = send(before)
        if (first.status != 401) return first.success()
        val retry = synchronized(session.lock) {
            if (session.grant == null || session.generation != generation) throw HttpException(401, ByteArray(0))
            if (session.grant === before) renew()
            session.grant!!
        }
        val second = send(retry)
        // A terminal 401 invalidates only this generation, never a newer sign-in.
        if (second.status == 401) synchronized(session.lock) { if (session.grant === retry) session.grant = null }
        return second.success()
    }

    private fun renew(): SessionInfo {
        val refresh = session.readRefreshToken() ?: throw HttpException(401, ByteArray(0))
        try {
            session.grant = decodeGrant(raw("POST", "refresh", jsonBody("refresh_token" to refresh)).success())
            return session.grant!!.let { SessionInfo(it.user, it.lifetime) }
        } catch (error: Exception) {
            // Spec §5: only a refused refresh signs out. A restart or timeout preserves
            // the credential, reports the failure, and lets a later call try again.
            if (error is HttpException && error.status == 401) session.grant = null
            throw error
        }
    }
    private fun raw(method: String, path: String, body: JsonObject? = null): WireResponse =
        transport.execute(WireRequest(method, relative(api, path), body = body?.toString()?.toByteArray()))

    private fun decodeGrant(response: WireResponse): Grant {
        val value = parseObject(response.body)
        val access = value.text("access_token")?.takeIf { it.isNotEmpty() } ?: throw ProtocolException("Missing access token")
        val refresh = value.text("refresh_token")?.takeIf { it.isNotEmpty() } ?: throw ProtocolException("Missing refresh token")
        val seconds = value.integer("expires_in")?.takeIf { it in 1..900 } ?: throw ProtocolException("Invalid token lifetime")
        if (value.text("token_type") != "Bearer") throw ProtocolException("Unsupported token type")
        return Grant(access, refresh, Math.addExact(now(), seconds), value.text("user") ?: throw ProtocolException("Missing user"), seconds)
    }
    private fun segment(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9._-]+")) && value !in listOf(".", ".."))
        return value
    }
}
