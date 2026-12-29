package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.*
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The manifest is data, never a second implementation of the SDK's HTTP/session behavior. */
class SharedCasesTest {
    @TestFactory fun cases(): List<DynamicTest> {
        SharedCaseRun.validate(manifest)
        return manifest["cases"]!!.jsonArray.map { entry ->
            val case = entry.jsonObject
            val id = case.text("id")!!
            DynamicTest.dynamicTest(id) {
                try {
                    Assertions.assertTimeoutPreemptively(Duration.ofSeconds(30)) {
                        MockHmc(testControl = true).use { mock ->
                            SharedCaseRun(mock.origin, manifest).run(case["steps"]!!.jsonArray)
                        }
                    }
                    outcomes[id] = "passed"
                } catch (error: Throwable) { outcomes[id] = "failed"; throw error }
            }
        }
    }

    companion object {
        private val root = Path.of(System.getProperty("hmdroid.root"))
        private val pin = root.resolve("contract").toFile().listFiles()!!.single { it.isDirectory }.toPath()
        private val manifest = parseObject(pin.resolve("sdk-cases.json").toFile().readBytes())
        private val outcomes = ConcurrentHashMap<String, String>()

        @JvmStatic @AfterAll fun report() {
            val ids = manifest["cases"]!!.jsonArray.map { it.jsonObject.text("id")!! }
            val states = ids.map { outcomes[it] ?: "not-run" }
            val report = buildJsonObject {
                put("hmkit_sha", pin.resolve("PIN").toFile().readText().trim().split(' ').last())
                put("format", manifest["format"]!!)
                for (state in listOf("passed", "failed", "skipped", "not-run")) put(state, states.count { it == state })
                put("cases", JsonArray(ids.map { id -> buildJsonObject { put("id", id); put("status", outcomes[id] ?: "not-run") } }))
            }
            val output = root.resolve("sdk/build/reports/sdk-conformance.json").toFile()
            output.parentFile.mkdirs(); output.writeText(report.toString() + "\n")
        }
    }
}

/** Opaque runner handles deliberately have no printable credential representation. */
private class Snapshot(val token: String?)

internal class SharedCaseRun(private val origin: URI, private val doc: JsonObject) {
    private val handles = ConcurrentHashMap<String, Any>()
    private val clocks = ConcurrentHashMap<String, String>()
    private fun clock() = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
    private val files = doc["files"]!!.jsonObject
    private val hashes = files.mapValues { sha(it.value.jsonObject.text("text")!!.toByteArray()) }
    private val wire = HttpTransport()
    private val pinned = ContractVersion.parse(doc.text("contract")!!)

    private fun substitute(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.mapValues { substitute(it.value) })
        is JsonArray -> JsonArray(value.map(::substitute))
        is JsonPrimitive -> if (!value.isString) value else when (val text = value.content) {
            "\$pinned" -> JsonPrimitive(doc.text("contract")!!)
            "\$next_minor" -> JsonPrimitive("${pinned.major}.${pinned.minor + 1}")
            "\$now" -> JsonPrimitive(clock())
            else -> if (text.startsWith("\$now:")) JsonPrimitive(clocks.computeIfAbsent(text.removePrefix("\$now:")) { clock() })
                else if (text.startsWith("\$sha256:")) JsonPrimitive(hashes.getValue(text.removePrefix("\$sha256:"))) else value
        }
    }

    fun run(steps: JsonArray) { steps.forEachIndexed { i, step -> step(step.jsonObject, "step[$i]") } }
    private fun step(st: JsonObject, at: String) {
        val op = st.text("op")!!
        check(op in OPERATIONS) { "$at unknown operation" }
        if (op == "concurrent") {
            val steps = st["steps"]!!.jsonArray
            val pool = Executors.newFixedThreadPool(steps.size)
            try {
                val futures = steps.mapIndexed { i, s -> pool.submit { step(s.jsonObject, "$at.concurrent[$i]") } }
                futures.forEach { it.get(20, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
                check(pool.awaitTermination(5, TimeUnit.SECONDS)) { "$at concurrent operations did not stop" }
            }
            return
        }
        val ex = substitute(st["expect"] ?: JsonObject(emptyMap())).jsonObject
        val a = substitute(st["args"] ?: JsonObject(emptyMap())).jsonObject
        val result: Any
        try { result = operation(op, a, ex) }
        catch (error: Exception) {
            val category = when (error) {
                is HttpException -> when (error.status) { 401 -> "unauthenticated"; 403 -> "forbidden"; else -> "http" }
                is ContractException -> "contract"
                is ProtocolException -> if (op in setOf("parse_contract", "parse_version", "sources_all", "app_contract", "sync_all", "badges", "home", "apps")) "contract" else "decoding"
                is IllegalArgumentException -> if (op in setOf("parse_contract", "parse_version")) "contract" else null
                is IOException -> "transport"
                else -> null
            }
            // Never pass SDK errors as assertion causes: input/body could contain a credential.
            check(category != null && category == ex.text("error") &&
                (ex["status"] == null || (error as? HttpException)?.status?.toLong() == ex.integer("status"))) {
                "$at $op: unexpected failure category ${category ?: "runner"}"
            }
            return
        }
        st.text("as")?.let { handles[it] = result }
        check("error" !in ex) { "$at $op: expected error but succeeded" }
        ex["result"]?.let { check(matches(it, normalized(result))) { "$at $op: normalized result mismatch" } }
    }

    private fun operation(op: String, a: JsonObject, ex: JsonObject): Any {
        fun client() = handles.getValue(a.text("client")!!) as HmcClient
        fun app() = handles.getValue(a.text("app")!!) as AppClient
        fun views() = handles.getValue(a.text("views")!!) as ViewsDocument
        fun content() = ViewsClient(app(), views())
        fun person() = client().personApi()
        fun admin() = AdminApi(client())
        fun strings(key: String) = a.array(key).map { it.jsonPrimitive.content }
        fun selected(vararg keys: String) = JsonObject(a.filterKeys { it in keys })
        fun store() = handles.getValue(a.text("store")!!) as SessionStore
        fun obj(handle: String) = handles.getValue(a.text(handle)!!) as JsonObject
        fun params(vararg keys: String) = keys.filter { it in a }.associateWith { a[it]!!.jsonPrimitive.content }.toMutableMap()
        fun info(value: SessionInfo) = buildJsonObject { put("user", value.user); put("expires_in", value.expiresIn) }
        fun normalizeContract(value: AppContract) = buildJsonObject {
            put("app", value.document["app"]!!); put("contract", value.document["contract"]!!)
            put("base_path", value.document["base_path"] ?: JsonNull)
        }
        fun token(handle: String): String? = when (val value = handles.getValue(handle)) {
            is SessionStore -> value.readRefreshToken()
            is Snapshot -> value.token
            else -> error("Expected opaque credential handle")
        }
        return when (op) {
            "store" -> SessionStore(a.text("from")?.let { if (it == "garbage") "never-issued" else token(it) })
            // The store owns its lock; every client sharing it necessarily serializes refreshes.
            "client" -> HmcClient(origin, session = a.text("store")?.let { handles.getValue(it) as SessionStore } ?: SessionStore())
            "login" -> info(client().login(a.text("user")!!, a.text("passphrase_of")?.let { (handles.getValue(it) as ShownSecret).reveal() } ?: a.text("passphrase")!!))
            "refresh" -> info(client().refresh())
            "logout" -> { client().logout(); JsonNull }
            "healthy" -> JsonPrimitive(client().healthy())
            "keys" -> buildJsonObject { put("keys", projectRows(client().keys()["keys"]!!.jsonArray, "kid", "kty", "crv", "alg")) }
            "me" -> project(client().me(), "sub")
            "apps" -> client().apps().let { b -> buildJsonObject {
                put("contract", b["contract"] ?: JsonNull)
                put("hmc", b["hmc"] ?: JsonNull)
                put("apps", JsonArray(b.objects("apps").map { row -> JsonObject(project(row, "app", "name", "version", "base_path", "icon", "health", "scan") + mapOf("badge" to JsonPrimitive(row.flag("badge")), "default" to JsonPrimitive(row.flag("default")))) }))
                put("upload", (b["upload"] as? JsonObject)?.let { upload -> JsonObject(upload + mapOf("parts" to JsonPrimitive(upload.flag("parts")), "parts_above" to (upload["parts_above"] ?: upload["max_bytes"]!!))) } ?: JsonNull)
            } }
            "board" -> JsonObject(client().syncBoard() + ("available" to JsonPrimitive(true)))
            "save_board" -> {
                val save = client().saveSyncBoard(a.integer("revision")!!, selected("preset", "sync", "rows", "cleanup"))
                buildJsonObject { put("saved", save.saved); put("board", save.board) }
            }
            "report_run" -> client().reportPhotoSync(a.text("device")!!, a.text("name")!!, a["last_run"])
            "photo_proof", "photo_bin", "photo_binned", "photo_restore", "photo_deletes", "photo_albums" -> {
                val app = app()
                val path = app.contract().document["photo_sync"]?.jsonObject?.text("path")
                    ?: throw ContractException("Missing photo sync route")
                val after = a.text("after")?.let { obj("after")["next"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content }
                val limit = a.integer("limit")?.toInt()
                when (op) {
                    "photo_proof" -> buildJsonObject {
                        put("items", JsonArray(app.photoProof(path, a["items"]!!.jsonArray).objects("items").map { proof ->
                            JsonObject(proof + ("delivered" to JsonPrimitive(proof["delivered"]?.let { it != JsonNull } ?: false)))
                        }))
                    }
                    "photo_binned" -> app.binnedPhotos(path, after, limit)
                    "photo_deletes" -> app.photoDeletionFeed(path, after, limit)
                    "photo_restore" -> app.restoreBinnedPhotos(path, a["uris"]!!.jsonArray, a.text("key")!!)
                    "photo_albums" -> normalizePhotoWrite(app.writePhotoAlbums(path, a["ops"]!!.jsonArray,
                        a.text("device")!!, a.integer("board")!!, a.text("key")!!))
                    else -> {
                        val supplied = a["items"]!!.jsonArray
                        val count = a.integer("repeat")?.toInt() ?: supplied.size
                        val items = JsonArray(List(count) { supplied[it % supplied.size] })
                        normalizePhotoWrite(app.binPhotos(path, items, a.text("device")!!, a.integer("board")!!,
                            a.text("key")!!, a.flag("confirmed")))
                    }
                }
            }
            "photo_findings", "photo_preview", "photo_decide", "photo_versions", "photo_version_file" -> {
                val app = app()
                val path = app.contract().document["photo_sync"]?.jsonObject?.text("path") ?: throw ContractException("Missing photo sync route")
                fun png(bytes: ByteArray) = buildJsonObject { put("type", "image/png"); put("etag", bytes.isNotEmpty()) }
                when (op) {
                    "photo_findings" -> app.photoFindings(path, a.text("state"), a.text("uri"), limit = a.integer("limit")?.toInt())
                    "photo_preview" -> png(app.photoPreview(path, a.integer("id")!!, a.text("side") == "after"))
                    "photo_decide" -> if ("min_confidence" in a) app.acceptPhotosAbove(path, a["min_confidence"]!!.jsonPrimitive.double, a["uris"] as? JsonArray, a.text("key")!!).let(::versionRows)
                        else app.decidePhotos(path, a["decisions"]!!.jsonArray, a.text("key")!!).let(::versionRows)
                    "photo_versions" -> app.photoVersions(path, a.text("after")?.let { (handles.getValue(it) as VersionPage).value.text("next") }, a.integer("limit")?.toInt()).let(::VersionPage)
                    else -> {
                        val row = (handles.getValue(a.text("versions")!!) as VersionPage).value.objects("versions").last { it.text("uri") == a.text("uri") && it.text("corrected") != null }
                        when (val image = app.photoVersionImage(path, a.text("uri")!!, row.text("corrected")!!)) {
                            is PhotoVersionImage.Png -> png(image.bytes)
                            PhotoVersionImage.Changed -> buildJsonObject { put("refused", "changed") }
                        }
                    }
                }
            }
            "signed_in" -> JsonPrimitive(client().session.signedIn)
            "access_grant" -> buildJsonObject { put("expires_in", client().accessGrant().expiresIn) }
            "store_state" -> JsonPrimitive(if (store().readRefreshToken() == null) "absent" else "present")
            "snapshot" -> Snapshot(store().readRefreshToken())
            "compare" -> JsonPrimitive(if (token(a.text("a")!!) == token(a.text("b")!!)) "same" else "differs")
            "app" -> if ("client" in a) {
                val c = client()
                val app = c.apps()["apps"]!!.jsonArray.map { it.jsonObject }.firstOrNull { it.text("app") == a.text("app") }
                    ?: throw HttpException(404, ByteArray(0))
                c.app(app.text("base_path")!!)
            } else {
                val auth = a.text("auth") ?: "none"
                val token = when (auth) { "none" -> null; "garbage" -> "not.a.token"; else -> handles.getValue(auth) as String }
                AppClient.standalone(origin.resolve(a.text("base")!!), token)
            }
            "app_contract" -> normalizeContract((handles.getValue(a.text("app")!!) as AppClient).contract())
            "app_get" -> {
                val path = a.text("path")!!
                val args = if ('?' !in path) emptyMap() else path.substringAfter('?').split('&').associate {
                    val parts = it.split('=', limit = 2)
                    URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
                }
                (handles.getValue(a.text("app")!!) as AppClient).request("GET", path.substringBefore('?'), parameters = args) ?: JsonNull
            }
            "parse_version" -> ContractVersion.parse(a.text("text")!!).let { v -> buildJsonObject { put("major", v.major); put("minor", v.minor) } }
            "parse_contract" -> {
                val raw = a.text("raw") ?: run {
                    val data = doc["fixtures"]!!.jsonObject[a.text("document")]!!.jsonObject.toMutableMap()
                    data.putAll((a["set"] as? JsonObject).orEmpty())
                    (a["unset"] as? JsonArray).orEmpty().forEach { data.remove(it.jsonPrimitive.content) }
                    JsonObject(data).toString()
                }
                normalizeContract(AppContract.parse(raw.toByteArray(), a.text("fetched_from")?.let(::URI)))
            }
            "mint" -> ctl("POST", "/_mock/mint", a).text("token")!!
            "mock" -> { ctl("POST", "/_mock/control", a); JsonNull }
            "mark" -> { ctl("DELETE", "/_mock/requests"); JsonNull }
            "requests" -> {
                val counts = ctl("GET", "/_mock/requests")["counts"]!!.jsonObject.toMutableMap()
                (ex["result"] as? JsonObject).orEmpty().keys.forEach { counts.putIfAbsent(it, JsonPrimitive(0)) }
                JsonObject(counts)
            }
            "ingest" -> {
                val file = files[a.text("file")]!!.jsonObject
                normalizeIngest(client().ingest(file.text("name")!!, file.text("type")!!, file.text("text")!!.toByteArray(), a["targets"], a.text("source"), params("taken", "place", "overwrite", "overwrite_manual")))
            }
            "upload_start" -> {
                val f = files[a.text("file")]!!.jsonObject
                client().uploadStart(f.text("name")!!, f.text("type")!!, a.integer("bytes") ?: f.text("text")!!.toByteArray().size.toLong(), hashes.getValue(a.text("sha256_of") ?: a.text("file")!!))
            }
            "upload_parts" -> {
                val data = files[a.text("file")]!!.jsonObject.text("text")!!.toByteArray()
                val upload = obj("upload"); val size = upload.integer("part_bytes")!!.toInt()
                val indices = (a["only"] as? JsonArray)?.map { it.jsonPrimitive.int } ?: (0 until (data.size + size - 1) / size).toList()
                indices.forEach { i ->
                    val start = minOf(i.toLong() * size, data.size.toLong()).toInt()
                    val bytes = data.copyOfRange(start, minOf(start.toLong() + size, data.size.toLong()).toInt())
                    client().uploadPart(upload.text("upload")!!, i, if (a.flag("short")) bytes.copyOf(bytes.size - 1) else bytes)
                }; JsonNull
            }
            "upload_status" -> client().uploadStatus(obj("upload").text("upload")!!)
            "upload_complete" -> normalizeIngest(client().uploadComplete(obj("upload").text("upload")!!, selected("targets", "source", "taken", "place", "overwrite", "overwrite_manual")))
            "upload_cancel" -> { client().uploadCancel(obj("upload").text("upload")!!); JsonNull }
            "send" -> normalizeIngest(client().send(obj("spool").text("spool")!!, a["targets"]!!))
            "discard" -> { client().discard(obj("spool").text("spool")!!); JsonNull }
            "undo" -> project(client().undo(obj("receipt")["receipts"]!!.jsonArray.first().jsonObject.integer("id")!!), "result")
            "recover" -> {
                val original = obj("receipt")["receipts"]!!.jsonArray.first().jsonObject.integer("id")!!
                val copy = obj("by")["receipts"]!!.jsonArray.first().jsonObject.integer("id")!!
                when (val link = client().recoverReceipt(original, copy)) {
                    is ReceiptRecovery.Linked -> buildJsonObject { put("original", link.original); put("by", link.by); put("state", link.state) }
                    is ReceiptRecovery.Refused -> buildJsonObject { put("refused", link.reason) }
                }
            }
            "receipts" -> {
                val before = a.text("before")?.let { obj("before")["next"]?.jsonPrimitive?.longOrNull }
                val (rows, next) = client().uploadReceiptPage(before, a.integer("limit")?.toInt(), a.text("app"),
                    a.text("via"), a.text("result"), a.text("q"))
                buildJsonObject {
                    put("receipts", projectRows(JsonArray(rows), *RECEIPT))
                    put("next", next?.let(::JsonPrimitive) ?: JsonNull)
                }
            }
            "sources" -> {
                val p = params("prefix", "since", "limit")
                a.text("after")?.let { p["after"] = obj("after")["next"]!!.jsonPrimitive.content }
                val b = client().api("GET", "ingest/sources", parameters = p)!!
                buildJsonObject { put("sources", projectRows(b["sources"]!!.jsonArray, *SOURCE)); put("next", b["next"]!!) }
            }
            "sources_all" -> buildJsonObject { put("sources", projectRows(JsonArray(client().sources(params("prefix", "since", "limit"))), *SOURCE)) }
            "claim" -> {
                val items = (a["files"] as? JsonArray).orEmpty().map { item ->
                    val x = item.jsonObject
                    jsonBody("sha256" to hashes.getValue(x.text("file")!!), "source" to x.text("source")!!)
                } + List(a.integer("unknown")?.toInt() ?: 0) { i -> jsonBody("sha256" to sha("unknown-$i".toByteArray()), "source" to "test-unknown:$i") }
                client().claim(items)
            }
            "search" -> client().search(a.text("q")!!).let { b -> buildJsonObject {
                put("q", b["q"]!!)
                put("apps", JsonArray(b["apps"]!!.jsonArray.map { x ->
                    val app = x.jsonObject
                    JsonObject(project(app, "app", "label", "status", "partial") + ("rows" to projectRows(app["rows"]!!.jsonArray, "from")))
                }))
            } }
            "resolve" -> {
                val uri = a.text("uri") ?: obj("receipt")["receipts"]!!.jsonArray.first().jsonObject.text("uri")!!
                project(client().resolve(uri), "uri", "label", "url", "kind", "app")
            }
            "push" -> client().push()
            "push_register" -> client().registerPush(a.text("id")!!, a.text("device_token")!!,
                a.text("environment")!!, a.text("name")!!)
            "push_remove" -> client().removePush(a.text("id")!!)
            "views" -> app().views(a.text("lang") ?: "en").views
            "parse_views" -> ViewsDocument.parse(doc["fixtures"]!!.jsonObject[a.text("document")]!!.toString().toByteArray(), a.text("lang") ?: "en", "demo")
            "layout" -> JsonPrimitive(views().layout(a.text("kind")!!, strings("modules").toSet()))
            "list", "list_all" -> {
                val parameters = params("limit", "q", "order", "until", "match")
                val filters = (a["filter"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content }
                if (op == "list_all") buildJsonObject { put("items", JsonArray(content().listAll(a.text("kind")!!, parameters, filters))) }
                else {
                    a.text("after")?.let { parameters["after"] = obj("after").text("next")!! }
                    content().list(a.text("kind")!!, parameters, filters)
                }
            }
            "detail" -> content().detail(a.text("kind")!!, a.text("id")!!)
            "histogram" -> content().histogram(a.text("kind")!!, params("q"))
            "choices" -> content().choices(a.text("kind")!!, a.text("filter")!!)
            "choice_seen" -> { content().choiceSeen(a.text("kind")!!, a.text("filter")!!, a.text("id")); JsonNull }
            "create_choice" -> content().createChoice(a.text("kind")!!, a.text("filter")!!, a["form"]!!.jsonObject)
            "act" -> content().act(a.text("kind")!!, a.text("action")!!, a.text("id"), strings("ids"), a["form"]?.jsonObject ?: JsonObject(emptyMap())) ?: JsonNull
            "offered" -> JsonArray(views().offered(a.text("kind")!!, content().detail(a.text("kind")!!, a.text("id")!!)).map { it["id"]!! })
            "sync", "sync_all" -> {
                val sync = SyncClient(app())
                val raw = a["since"]
                val since = (raw as? JsonPrimitive)?.content?.let { value -> (handles[value] as? JsonObject)?.get("as_of")?.jsonPrimitive?.content ?: value }
                if (op == "sync_all") sync.all(since, a.integer("limit")?.toInt())
                else sync.page(since, a.text("after")?.let { obj("after").text("next") }, a.integer("limit")?.toInt())
            }
            "write" -> {
                val base = a["base_rev"]?.let { raw ->
                    if (raw is JsonObject) {
                        val walk = handles.getValue(raw.text("walk")!!) as JsonObject
                        if ("changes" in walk) walk.objects("changes").first { it["uri"] == raw["uri"] }.integer("rev")!! else walk.integer("rev")!!
                    } else raw.jsonPrimitive.long
                }
                content().write(a.text("kind")!!, a.text("action")!!, a.text("op_id")!!, a.text("id"), a["form"] as? JsonObject ?: JsonObject(emptyMap()), base)
            }
            "stage" -> files[a.text("file")]!!.jsonObject.let { f -> SyncClient(app()).stage(a.text("id")!!, f.text("name")!!, f.text("type")!!, f.text("text")!!.toByteArray()) }
            "stage_get" -> SyncClient(app()).stageGet(a.text("id")!!)
            "stage_delete" -> { SyncClient(app()).stageDelete(a.text("id")!!); JsonNull }
            "prefill" -> views().prefill(a.text("kind")!!, a.text("action")!!, obj("item"))
            "ask" -> content().ask(a.text("q")!!, a.text("lang") ?: views().language)
            "open_ref" -> content().openReference(a.text("uri")!!)
            "account" -> project(person().account(), *ACCOUNT)
            "set_email" -> project(person().setEmail(a.text("email")!!), *ACCOUNT)
            "change_passphrase" -> info(person().changePassphrase(a.text("current")!!, a.text("new")!!))
            "attention" -> attention(person().attention())
            "acknowledge" -> attention(person().acknowledge(a.text("key")!!, a.text("reason") ?: "", a.flag("dismiss")))
            "people" -> admin().people().let { JsonObject(it + ("people" to projectRows(it["people"]!!.jsonArray, *PERSON))) }
            "person" -> project(admin().person(a.text("handle")!!), *PERSON)
            "create_person" -> project(admin().createPerson(a.text("handle")!!, a.text("passphrase")!!, a.text("display"), a["is_admin"]?.jsonPrimitive?.boolean), *PERSON)
            "update_person" -> project(admin().updatePerson(a.text("handle")!!, selected("display", "email", "is_admin", "disabled")), *PERSON)
            "set_access" -> project(admin().setAccess(a.text("handle")!!, a["levels"]?.jsonObject, a["links"]?.jsonObject), *PERSON)
            "set_passphrase" -> project(admin().setPassphrase(a.text("handle")!!, a.text("passphrase")!!), *PERSON)
            "reset_passphrase" -> admin().resetPassphrase(a.text("handle")!!)
            "settings_schema" -> buildJsonObject { put("keys", JsonArray(admin().settingsSchema().objects("settings").map { it["key"]!! })) }
            "settings_config" -> config(admin().settingsConfig())
            "put_settings" -> config(admin().putSettings(a["values"]!!.jsonObject))
            "system" -> admin().system().let { b -> buildJsonObject {
                put("version", project(b["version"]!!.jsonObject, "running", "newer"))
                put("scopes", b["scopes"]!!); put("recovery", project(b["recovery"]!!.jsonObject, "set"))
                put("api_tokens", JsonArray(b.objects("api_tokens").map(::tokenRow)))
                put("attention", b["attention"]!!); put("pages", JsonArray(b["pages"]!!.jsonObject.keys.sorted().map(::JsonPrimitive)))
            } }
            "attention_update" -> client().attentionUpdate(a.text("key")!!)
            "badges" -> client().badges()
            "home" -> client().home()
            "put_home" -> client().putHome(selected("order", "default"))
            "update_hmc" -> person().updateHmc(a.text("tag")!!)
            "create_token" -> admin().createToken(a.text("name")!!, strings("scopes"))
            "set_token_scopes" -> tokenRow(admin().setTokenScopes((handles.getValue(a.text("token")!!) as CreatedApiToken).metadata.integer("id")!!, strings("scopes")))
            "revoke_token" -> tokenRow(admin().revokeToken((handles.getValue(a.text("token")!!) as CreatedApiToken).metadata.integer("id")!!))
            "ops_apps" -> buildJsonObject { put("apps", projectRows(admin().opsApps()["apps"]!!.jsonArray, "app", "owner", "tag", "state", "busy", "tags_available")) }
            "ops_run" -> person().opsRun(a.text("app_id")!!, a.text("action")!!, a.text("tag"), confirm = a.text("confirm"))
            "ops_wait" -> project(admin().opsWait(a.text("app_id")!!, obj("op").integer("op")!!), "op", "app", "kind", "state", "from_image", "to_image")
            "audit_events" -> {
                val parameters = params("actor", "action", "limit")
                a.text("before")?.let { parameters["before"] = obj("before").integer("next")!!.toString() }
                val b = admin().auditEvents(parameters)
                buildJsonObject { put("events", projectRows(b["events"]!!.jsonArray, *EVENT)); put("next", b["next"]!!) }
            }
            "audit_all" -> buildJsonObject { put("events", projectRows(JsonArray(admin().auditAll(params("actor", "action", "limit"))), *EVENT)) }
            else -> error("Unknown operation")
        }
    }

    // Raw HTTP is reserved for the mock's documented control plane, never SDK operations.
    private fun ctl(method: String, path: String, body: JsonObject? = null): JsonObject {
        check(path in setOf("/_mock/control", "/_mock/requests", "/_mock/mint"))
        val response = wire.execute(WireRequest(method, origin.resolve(path), body = body?.toString()?.toByteArray())).success()
        return if (response.status == 204) JsonObject(emptyMap()) else parseObject(response.body)
    }

    private fun normalized(value: Any): JsonElement = when (value) {
        is ViewsDocument -> normalizeViews(value)
        is ShownSecret -> JsonPrimitive("shown")
        is CreatedApiToken -> buildJsonObject { put("token", tokenRow(value.metadata)); put("text", "shown") }
        is VersionPage -> versionRows(value.value)
        is JsonElement -> value
        else -> JsonNull
    }
    private fun normalizeViews(v: ViewsDocument): JsonObject = buildJsonObject {
        put("home", v.home?.let(::JsonPrimitive) ?: JsonNull)
        put("help", v.text(v.document["help"])?.let(::JsonPrimitive) ?: JsonNull)
        put("theme", v.document["theme"] ?: JsonNull); put("ask", "ask" in v.document)
        put("entities", JsonArray(v.entities.map { e -> buildJsonObject {
            val kind = e.text("kind")!!
            put("kind", kind); put("title", v.text(e["title"])!!); put("icon", e["icon"] ?: JsonNull)
            put("layouts", e["layouts"]!!)
            val list = e["list"]!!.jsonObject
            put("page", list.text("page") ?: "cursor")
            for (key in listOf("search", "random", "histogram", "picture")) put(key, list.flag(key))
            put("fields", JsonArray(e.objects("fields").map { f -> buildJsonObject {
                put("key", f["key"]!!); put("type", f["type"]!!); put("label", v.fieldLabel(kind, f.text("key")!!))
            } }))
            put("filters", JsonArray(list.array("filters").map { it.jsonObject }.map { f -> buildJsonObject {
                put("key", f["key"]!!); put("by", if ("path" in f) "choice" else "field")
                put("label", v.text(f["label"]) ?: v.fieldLabel(kind, f.text("key")!!)); put("create", "create" in f)
                put("default_label", v.text(f["default_label"])?.let(::JsonPrimitive) ?: JsonNull); put("seen", "seen" in f)
            } }))
            put("actions", JsonArray(e.array("actions").map { it.jsonObject }.map { a -> buildJsonObject {
                put("id", a["id"]!!); put("label", v.text(a["label"])!!); put("method", a["method"]!!)
                put("when", a["when"] ?: JsonNull)
                put("scope", if ("{id}" in a.text("path")!!) "item" else if (a.flag("many")) "many" else "entity")
                val form = a.array("form").map { it.jsonObject }
                put("form", JsonArray(form.map { it["key"]!! }))
                put("input_text", JsonArray(form.map { field -> buildJsonObject {
                    put("key", field["key"]!!)
                    put("label", v.inputLabel(field))
                    put("help", v.inputHelp(field)?.let(::JsonPrimitive) ?: JsonNull)
                    put("choices", buildJsonObject {
                        field.array("choices").forEach { choice ->
                            val value = choice.jsonPrimitive.content
                            put(value, v.inputChoiceLabel(field, value))
                        }
                    })
                } }))
            } }))
        } }))
    }

    companion object {
        private val ACCOUNT = arrayOf("handle", "display", "email", "is_admin", "language")
        private val PERSON = arrayOf("handle", "display", "email", "is_admin", "disabled", "access", "failed", "links")
        private val EVENT = arrayOf("id", "actor", "action", "target", "result")
        private fun tokenRow(b: JsonObject) = JsonObject(project(b, "id", "name", "scopes") + ("revoked" to JsonPrimitive(b["revoked"] != null && b["revoked"] != JsonNull)))
        private fun config(b: JsonObject) = buildJsonObject { put("values", JsonObject(b["values"]!!.jsonObject.mapValues { (_, entry) ->
            val value = entry.jsonObject
            project(value, if ("set" in value) "set" else "value", "source")
        })) }
        private fun attention(b: JsonObject) = buildJsonObject {
            put("summary", b["summary"]!!)
            put("items", JsonArray(b.objects("items").map { i -> JsonObject(project(i, "key", "severity", "update", "subject", "status", "reason", "facts") +
                ("ack" to (i["ack"]?.takeIf { it != JsonNull }?.let { project(it.jsonObject, "by", "reason") } ?: JsonNull))) }))
        }
        /** Keeps the digests for photo_version_file; the report only says whether there is one. */
        private class VersionPage(val value: JsonObject)
        private fun versionRows(b: JsonObject) = JsonObject(b + ("versions" to JsonArray(b.objects("versions").map {
            JsonObject(it + ("corrected" to JsonPrimitive(it.text("corrected") != null)))
        })))
        private val RECEIPT = arrayOf("id", "parent", "sha256", "filename", "app", "hint", "uri", "label", "via", "result", "detail", "source", "bytes", "recovers")
        private val SOURCE = arrayOf("sha256", "bytes", "source", "result")
        private val OPERATIONS = setOf("photo_findings", "photo_preview", "photo_decide", "photo_versions", "photo_version_file", "board", "save_board", "report_run", "photo_proof", "photo_bin",
            "photo_binned", "photo_restore", "photo_deletes", "photo_albums", "recover", "upload_start", "upload_parts", "upload_status", "upload_complete", "upload_cancel", "offered", "sync", "sync_all", "write", "stage", "stage_get", "stage_delete", "attention_update", "badges", "push", "push_register", "push_remove", "home", "put_home", "store", "client", "login", "refresh", "logout", "me", "apps", "keys", "healthy", "signed_in", "access_grant", "store_state", "snapshot", "compare", "app", "app_contract", "app_get", "parse_contract", "parse_version", "mint", "mock", "mark", "requests", "ingest", "send", "discard", "undo", "receipts", "sources", "sources_all", "claim", "search", "resolve", "concurrent", "views", "parse_views", "layout", "list", "list_all", "detail", "histogram", "choices", "choice_seen", "create_choice", "act", "prefill", "ask", "open_ref", "account", "set_email", "change_passphrase", "attention", "acknowledge", "people", "person", "create_person", "update_person", "set_access", "set_passphrase", "reset_passphrase", "settings_schema", "settings_config", "put_settings", "system", "update_hmc", "create_token", "set_token_scopes", "revoke_token", "ops_apps", "ops_run", "ops_wait", "audit_events", "audit_all")
        private val MATCHERS = setOf("\$len", "\$type", "\$min", "\$max", "\$has")
        private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun project(b: JsonObject, vararg keys: String) = JsonObject(keys.associateWith { b[it] ?: JsonNull })
        private fun projectRows(rows: JsonArray, vararg keys: String) = JsonArray(rows.map { project(it.jsonObject, *keys) })
        private fun normalizePhotoWrite(result: PhotoSyncWrite): JsonObject = when (result) {
            is PhotoSyncWrite.Applied -> result.reply
            is PhotoSyncWrite.BoardChanged -> buildJsonObject { put("refused", "board"); put("revision", result.revision) }
            is PhotoSyncWrite.ConfirmationRequired -> buildJsonObject { put("refused", "burst"); put("count", result.count) }
        }
        private fun normalizeIngest(b: JsonObject) = if ("receipts" in b) buildJsonObject {
            put("receipts", projectRows(b["receipts"]!!.jsonArray, *RECEIPT))
        } else buildJsonObject {
            project(b, "spool", "sha256", "preselected").forEach { (key, value) -> put(key, value) }
            put("targets", projectRows(b["targets"]!!.jsonArray, "app", "label", "hints", "into", "into_only"))
            b["automatic"]?.let { put("automatic", projectRows(it.jsonArray, "app", "hint")) }
        }

        fun validate(doc: JsonObject) {
            check(doc.text("format") == "hm-sdk-cases/1") { "Unknown suite format" }
            check(doc["operations"]!!.jsonObject.keys == OPERATIONS) { "Unsupported suite operation vocabulary" }
            val cases = doc["cases"]!!.jsonArray
            val ids = cases.map { it.jsonObject.text("id")!! }
            check(ids.isNotEmpty() && ids.toSet().size == ids.size) { "Missing or duplicate cases" }
            fun matchers(value: JsonElement) {
                when (value) {
                    is JsonObject -> value.forEach { (key, child) ->
                        check(!key.startsWith('$') || key in MATCHERS) { "Unknown matcher" }; matchers(child)
                    }
                    is JsonArray -> value.forEach(::matchers)
                    else -> Unit
                }
            }
            fun steps(steps: JsonArray) { steps.forEach { s ->
                val st = s.jsonObject
                check(st.text("op") in OPERATIONS) { "Unknown operation" }
                st["expect"]?.let(::matchers)
                st["steps"]?.jsonArray?.let(::steps)
            } }
            cases.forEach { steps(it.jsonObject["steps"]!!.jsonArray) }
        }

        fun matches(want: JsonElement, got: JsonElement): Boolean = when (want) {
            is JsonObject -> {
                if (want.isNotEmpty() && want.keys.all { it.startsWith('$') }) {
                    check(want.keys.all { it in MATCHERS }) { "Unknown matcher" }
                    want.all { (key, value) -> when (key) {
                        "\$len" -> (when (got) { is JsonArray -> got.size; is JsonPrimitive -> if (got.isString) got.content.codePointCount(0, got.content.length) else -1; else -> -1 }) == value.jsonPrimitive.int
                        "\$type" -> when (value.jsonPrimitive.content) {
                            "null" -> got == JsonNull
                            "object" -> got is JsonObject
                            "array" -> got is JsonArray
                            "string" -> got is JsonPrimitive && got.isString
                            "integer" -> got is JsonPrimitive && !got.isString && got.longOrNull != null
                            "boolean" -> got is JsonPrimitive && !got.isString && got.booleanOrNull != null
                            else -> error("Unknown matcher type")
                        }
                        "\$min", "\$max" -> (got as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBigDecimalOrNull()?.let { n ->
                            val bound = value.jsonPrimitive.content.toBigDecimal()
                            if (key == "\$min") n >= bound else n <= bound
                        } ?: false
                        "\$has" -> got is JsonArray && got.any { matches(value, it) }
                        else -> error("Unknown matcher")
                    } }
                } else got is JsonObject && want.all { (key, value) -> key in got && matches(value, got.getValue(key)) }
            }
            is JsonArray -> got is JsonArray && want.size == got.size && want.indices.all { matches(want[it], got[it]) }
            else -> want == got
        }
    }
}
