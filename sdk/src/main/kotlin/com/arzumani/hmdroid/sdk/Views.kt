package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.net.URI

/** Immutable, schema-checked description. Unknown field types/layout words are dropped (§13). */
class ViewsDocument private constructor(val document: JsonObject, val language: String, val app: String?) {
    val entities: List<JsonObject> get() = document.objects("entities")
    val home: String? get() = entities.firstOrNull()?.text("kind")
    fun entity(kind: String): JsonObject = entities.firstOrNull { it.text("kind") == kind }
        ?: throw ContractException("Unknown entity")
    fun action(kind: String, id: String): JsonObject = entity(kind).array("actions").map { it.jsonObject }
        .firstOrNull { it.text("id") == id } ?: throw ContractException("Unknown action")
    fun text(value: JsonElement?): String? = (value as? JsonObject)?.let { it.text(language) ?: it.text("en") }
    fun inputLabel(input: JsonObject): String = text(input["labels"]) ?: input.text("label")!!
    fun inputHelp(input: JsonObject): String? = text(input["helps"]) ?: input.text("help")
    fun inputChoiceLabel(input: JsonObject, value: String): String =
        text((input["choices_texts"] as? JsonObject)?.get(value)) ?: value

    fun fieldLabel(kind: String, key: String): String = text(entity(kind).objects("fields").firstOrNull { it.text("key") == key }?.get("label")) ?: key
    fun layout(kind: String, modules: Set<String> = emptySet()): String = entity(kind).array("layouts").map { it.jsonPrimitive.content }
        .firstOrNull { it in GENERIC_LAYOUTS || it.removePrefix("custom:") in modules } ?: "web"
    fun prefill(kind: String, action: String, item: JsonObject): JsonObject = JsonObject(
        this.action(kind, action).array("form").map { it.jsonObject }.filter { it.text("key") in item }.associate { input ->
            val key = input.text("key")!!
            val value = item.getValue(key)
            key to when (input.text("type")) {
                "item" -> JsonPrimitive(value.jsonPrimitive.content.substringAfterLast('/'))
                "items" -> JsonArray(value.jsonArray.map { JsonPrimitive(it.jsonPrimitive.content.substringAfterLast('/')) })
                else -> value
            }
        })
    /** Unknown form kinds remain web destinations, never a partially submitted native action. */
    fun offered(kind: String, item: JsonObject): List<JsonObject> = entity(kind).array("actions").map { it.jsonObject }.filter { action ->
        "{id}" in action.text("path")!! && !action.flag("many") && action.array("form").map { it.jsonObject }.all {
            it.text("type") in setOf("string", "int", "bool", "enum", "url", "secret", "date", "datetime", "item", "items", "lines", "file")
        } && (action["when"] as? JsonObject).orEmpty().all { (key, choices) -> item[key] in choices.jsonArray }
    }

    companion object {
        private val schema = JsonSchema("hm-views.schema.json", templates = true)
        internal val FIELD_TYPES = setOf("text", "number", "bool", "date", "datetime", "image", "video", "file", "geo", "ref", "uri", "enum")
        private val GENERIC_LAYOUTS = setOf("list", "gallery", "timeline", "map")
        private val LAYOUT = Regex("(list|gallery|timeline|map|custom:[a-z][a-z0-9]{1,23}\\.[a-z][a-z0-9_-]{0,31})")
        private val ROLES = mapOf("title" to setOf("text"), "subtitle" to setOf("text", "number", "date", "datetime", "enum", "uri"),
            "thumb" to setOf("image"), "date" to setOf("date", "datetime"), "geo" to setOf("geo"))
        fun parse(bytes: ByteArray, language: String = "en", app: String? = null, declaredKinds: Set<String>? = null): ViewsDocument {
            try {
                val raw = parseObject(bytes)
                raw.objects("entities").forEach { e ->
                    if (e["layouts"] !is JsonArray || e.array("layouts").isEmpty()) throw ContractException("Missing layouts")
                    if (e.array("layouts").any { it !is JsonPrimitive || !it.isString }) throw ContractException("Invalid layout word")
                }
                val cleaned = JsonObject(raw + ("entities" to JsonArray(raw.objects("entities").map { e ->
                    JsonObject(e + mapOf(
                        "fields" to JsonArray(e.objects("fields").filter { it.text("type") == null || it.text("type") in FIELD_TYPES }),
                        "layouts" to JsonArray(e.array("layouts").filter { it is JsonPrimitive && it.isString && LAYOUT.matches(it.content) })
                    ))
                })))
                schema.validate(cleaned)
                fun valid(ok: Boolean) { if (!ok) throw ContractException("Invalid views declaration") }
                fun labels(value: JsonElement?) {
                    if (value == null) return
                    valid(value is JsonObject && value.all { (k, v) -> k.matches(Regex("[a-z]{2}")) && v is JsonPrimitive && v.isString && v.content.isNotBlank() })
                }
                fun form(inputs: JsonArray) {
                    val fields = inputs.map { it.jsonObject }
                    valid(fields.map { it.text("key") }.distinct().size == fields.size)
                    fields.forEach { f ->
                        val choices = f.array("choices")
                        valid(if (f.text("type") == "enum") choices.isNotEmpty() && choices.distinct().size == choices.size else "choices" !in f)
                        for ((plain, localized) in listOf("label" to "labels", "help" to "helps")) {
                            f[localized]?.let { texts ->
                                labels(texts)
                                valid(texts.jsonObject.text("en") == f.text(plain))
                            }
                        }
                        f["choices_texts"]?.let { texts ->
                            valid(f.text("type") == "enum" && texts is JsonObject)
                            texts.jsonObject.forEach { (value, translations) ->
                                valid(JsonPrimitive(value) in choices)
                                labels(translations)
                                valid(translations.jsonObject.text("en") != null)
                            }
                        }
                        f["default"]?.takeIf { it != JsonNull }?.let { v ->
                            valid(when (f.text("type")) {
                                "int" -> v is JsonPrimitive && !v.isString && v.longOrNull != null
                                "bool" -> v is JsonPrimitive && !v.isString && v.booleanOrNull != null
                                "enum" -> v in choices
                                else -> v is JsonPrimitive && v.isString
                            })
                        }
                    }
                }
                val entities = cleaned.objects("entities")
                valid(entities.map { it.text("kind") }.distinct().size == entities.size)
                labels(cleaned["help"])
                cleaned["ask"]?.jsonObject?.text("path")?.let { valid('{' !in it && '}' !in it) }
                entities.forEach { e ->
                    valid(declaredKinds == null || e.text("kind") in declaredKinds)
                    labels(e["title"])
                    val detail = e["detail"]!!.jsonObject.text("path")!!
                    valid(detail.split("{id}").size == 2 && detail.replace("{id}", "").none { it in "{}" })
                    valid(e["list"]!!.jsonObject.text("path")!!.none { it in "{}" })
                    val fields = e.objects("fields")
                    valid(fields.map { it.text("key") }.distinct().size == fields.size && fields.none { it.text("key") == "id" })
                    val roleFields = fields.filter { "role" in it }
                    valid(roleFields.map { it.text("role") }.distinct().size == roleFields.size)
                    val roles = roleFields.associateBy { it.text("role")!! }
                    valid("title" in roles)
                    fields.forEach { f ->
                        labels(f["label"])
                        valid((f.text("type") == "ref") == ("of" in f))
                        valid(if (f.text("type") == "enum") f.array("choices").isNotEmpty() else "choices" !in f)
                        f.text("role")?.let { valid(f.text("type") in ROLES.getValue(it) && !f.flag("many")) }
                    }
                    val list = e["list"]!!.jsonObject
                    valid(!list.flag("histogram") || "date" in roles)
                    valid(!list.flag("picture") || list.flag("search"))
                    valid("range" !in list || "date" in roles)
                    val filters = list.array("filters").map { it.jsonObject }
                    valid(filters.map { it.text("key") }.distinct().size == filters.size)
                    filters.forEach { f ->
                        val key = f.text("key")!!
                        valid(key !in setOf("limit", "after", "q", "order", "histogram", "until", "match") && !("range" in list && key in setOf("from", "to")))
                        labels(f["label"]); labels(f["default_label"])
                        valid("path" in f || "default_label" !in f && "seen" !in f)
                        if ("path" in f) {
                            valid("label" in f && f.text("path")!!.none { it in "{}" })
                            f["create"]?.jsonObject?.let { labels(it["label"]); form(it["form"]!!.jsonArray) }
                        } else {
                            val field = fields.firstOrNull { it.text("key") == key }
                            valid(field != null && field.text("type") in setOf("bool", "enum", "ref") &&
                                (!field.flag("many") || field.text("type") == "ref") && "create" !in f)
                        }
                    }
                    e["gallery"]?.jsonObject?.get("columns")?.jsonArray?.let { cols ->
                        valid(cols.isNotEmpty() && cols.distinct().size == cols.size && cols.all { it.jsonPrimitive.int in 1..6 })
                    }
                    val layouts = e.array("layouts").map { it.jsonPrimitive.content }
                    valid(layouts.distinct().size == layouts.size)
                    layouts.forEach { l ->
                        mapOf("gallery" to "thumb", "timeline" to "date", "map" to "geo")[l]?.let { valid(it in roles) }
                        if (l.startsWith("custom:") && app != null) valid(l.substringAfter(':').substringBefore('.') == app)
                    }
                    val actions = e.array("actions").map { it.jsonObject }
                    valid(actions.map { it.text("id") }.distinct().size == actions.size)
                    actions.forEach { a ->
                        labels(a["label"])
                        val path = a.text("path")!!
                        valid(path.split("{id}").size <= 2 && path.replace("{id}", "").none { it in "{}" })
                        valid(path.substringAfter('?', "").none { it in "{}" })
                        valid(!a.flag("many") || "{id}" !in path)
                        valid("{id}" in path || a.text("method") == "POST")
                        valid(a.text("method") != "DELETE" || a.array("form").isEmpty())
                        form(a.array("form"))
                    }
                }
                return ViewsDocument(cleaned, language, app)
            } catch (_: Exception) { throw ContractException("Invalid views document") }
        }
    }
}

internal fun JsonObject.array(key: String): JsonArray = get(key) as? JsonArray ?: JsonArray(emptyList())
private val ITEM_ID = Regex("[A-Za-z0-9._-]{1,64}")
private val HM_URI = Regex("hm://([a-z][a-z0-9]{1,23})/([a-z][a-z0-9_-]{0,31})/([A-Za-z0-9._-]{1,64})")
private val MONTH = Regex("[0-9]{4}-(0[1-9]|1[0-2])")

/** Validates wire data rather than silently coercing fields for native consumers. */
internal fun viewItem(entity: JsonObject, value: JsonElement): JsonObject {
    val raw = value as? JsonObject ?: throw ProtocolException("Invalid item")
    if (raw.text("id")?.matches(ITEM_ID) != true) throw ProtocolException("Invalid item id")
    val fields = entity.objects("fields").associateBy { it.text("key")!! }
    fun validValue(value: JsonElement, f: JsonObject): Boolean {
        if (value == JsonNull) return true
        if (f.flag("many")) return value is JsonArray && value.all { validValue(it, JsonObject(f + ("many" to JsonPrimitive(false)))) }
        val p = value as? JsonPrimitive
        val s = p?.takeIf { it.isString }?.content
        fun number(v: JsonElement?): Double? = (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
        return when (f.text("type")) {
            "text" -> s != null
            "number" -> number(value) != null
            "bool" -> p != null && !p.isString && p.booleanOrNull != null
            "date" -> s?.matches(Regex("[0-9]{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12][0-9]|3[01]))?)?")) == true
            "datetime" -> s?.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(:[0-9]{2}(\\.[0-9]+)?)?(Z|[+-][0-9]{2}:[0-9]{2})")) == true
            "file" -> value is JsonObject && value.keys.containsAll(setOf("path", "mime", "name")) && value.keys.all { it in setOf("path", "mime", "name", "bytes") } &&
                value.text("path")?.let { runCatching { resourcePath(URI("https://contract.invalid/base/"), it) }.isSuccess } == true &&
                value.text("mime")?.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")) == true &&
                value.text("name")?.let { it.isNotEmpty() && '/' !in it } == true && ("bytes" !in value || (value.integer("bytes") ?: -1) >= 0)
            "image", "video" -> s != null && runCatching { resourcePath(URI("https://contract.invalid/base/"), s) }.isSuccess
            "geo" -> value is JsonObject && value.keys == setOf("lat", "lon") && number(value["lat"])?.let { it in -90.0..90.0 } == true && number(value["lon"])?.let { it in -180.0..180.0 } == true
            "ref" -> s != null && HM_URI.matchEntire(s)?.groupValues?.get(2) == f.text("of")
            "uri" -> s != null && (HM_URI.matches(s) || runCatching { URI(s).let { it.scheme in setOf("http", "https") && it.host != null } }.getOrDefault(false))
            "enum" -> value in f.array("choices")
            else -> false
        }
    }
    val kept = raw.filterKeys { it == "id" || it in fields }
    if (kept.any { (k, v) -> k != "id" && !validValue(v, fields.getValue(k)) }) throw ProtocolException("Invalid item field")
    return JsonObject(kept)
}

fun AppClient.views(language: String = "en"): ViewsClient {
    val contract = contract()
    val path = contract.document.text("views") ?: throw ContractException("App declares no views")
    val raw = request("GET", path) ?: throw ProtocolException("Missing views document")
    val kinds = contract.document.array("entities").map { it.jsonPrimitive.content }.toSet()
    return ViewsClient(this, ViewsDocument.parse(raw.toString().toByteArray(), language, contract.app, kinds))
}

/** Content operations use the same mounted session or standalone device token as the app client. */
class ViewsClient(val app: AppClient, val views: ViewsDocument, val carried: CarriedReader? = null) {
    fun list(kind: String, parameters: Map<String, String> = emptyMap(), filters: Map<String, String> = emptyMap()): JsonObject {
        val e = views.entity(kind); val list = e["list"]!!.jsonObject
        val keys = list.array("filters").map { it.jsonObject.text("key") }.toSet()
        if (filters.keys.any { it !in keys } || parameters.keys.any { it !in setOf("limit", "q", "after", "order", "until", "match") && !(it in setOf("from", "to") && list["range"] is JsonObject) }) throw ContractException("Unknown list parameter")
        if ("from" !in parameters) carried?.list(kind, parameters, filters)?.let { return it }
        val b = app.request("GET", list.text("path")!!, parameters = filters + parameters) ?: throw ProtocolException("Missing page")
        if (b.keys != setOf("items", "next")) throw ProtocolException("Invalid page")
        val rows = b["items"] as? JsonArray ?: throw ProtocolException("Invalid page items")
        val items = rows.map { viewItem(e, it) }
        val next = b["next"]!!
        if (next != JsonNull && (next !is JsonPrimitive || !next.isString || next.content.isEmpty())) throw ProtocolException("Invalid cursor")
        if (list.text("page") == "none" && next != JsonNull) throw ProtocolException("Unexpected cursor")
        if (items.map { it.text("id") }.distinct().size != items.size) throw ProtocolException("Duplicate page item")
        return buildJsonObject { put("items", JsonArray(items)); put("next", next) }
    }
    fun listAll(kind: String, parameters: Map<String, String> = emptyMap(), filters: Map<String, String> = emptyMap()): List<JsonObject> {
        val all = mutableListOf<JsonObject>(); val seen = mutableSetOf<String>(); var args = parameters
        repeat(10_000) {
            val b = list(kind, args, filters); all.addAll(b.objects("items"))
            if (b["next"] == JsonNull) return all
            val next = b.text("next")!!
            if (!seen.add(next)) throw ContractException("Repeated pagination cursor")
            args = parameters + ("after" to next)
        }
        throw ContractException("Pagination limit exceeded")
    }
    fun detail(kind: String, id: String): JsonObject {
        carried?.detail(kind, id)?.let { return it }
        val e = views.entity(kind)
        return viewItem(e, app.request("GET", e["detail"]!!.jsonObject.text("path")!!.replace("{id}", routeSegment(id))) ?: JsonNull)
    }
    fun histogram(kind: String, parameters: Map<String, String> = emptyMap()): JsonObject {
        val e = views.entity(kind); val list = e["list"]!!.jsonObject
        if (!list.flag("histogram")) throw ContractException("No histogram")
        val b = app.request("GET", list.text("path")!!, parameters = parameters + ("histogram" to "month")) ?: throw ProtocolException("Missing histogram")
        if (b.keys != setOf("buckets")) throw ProtocolException("Invalid histogram")
        val buckets = b.objects("buckets")
        val months = buckets.map { it.text("key") ?: throw ProtocolException("Invalid month") }
        if (months.any { !MONTH.matches(it) } || months.distinct().size != months.size || months != months.sortedDescending() ||
            buckets.any { it.keys != setOf("key", "count") || (it.integer("count") ?: 0) < 1 }) throw ProtocolException("Invalid histogram buckets")
        return b
    }
    private fun choiceFilter(kind: String, key: String): JsonObject = views.entity(kind)["list"]!!.jsonObject.array("filters")
        .map { it.jsonObject }.firstOrNull { it.text("key") == key && "path" in it } ?: throw ContractException("Unknown choice filter")
    private fun unread(value: JsonObject) = "unread" !in value || (value.integer("unread") ?: -1) >= 0
    private fun choice(value: JsonObject): JsonObject {
        if (!value.keys.containsAll(setOf("id", "title")) || (value.keys - setOf("id", "title", "unread")).isNotEmpty() || !unread(value) || value.text("id")?.matches(ITEM_ID) != true || value.text("title").isNullOrBlank()) throw ProtocolException("Invalid choice")
        return value
    }
    fun choices(kind: String, key: String): JsonObject {
        carried?.choices(kind, key)?.let { return it }
        val b = app.request("GET", choiceFilter(kind, key).text("path")!!) ?: throw ProtocolException("Missing choices")
        if ("items" !in b || (b.keys - setOf("items", "unread")).isNotEmpty() || !unread(b)) throw ProtocolException("Invalid choices")
        val choices = b.objects("items").map(::choice)
        if (choices.map { it.text("id") }.distinct().size != choices.size) throw ProtocolException("Duplicate choice")
        return b
    }
    /** Marks one choice read, or the unfiltered one (2.30). Reading a list marks nothing. */
    fun choiceSeen(kind: String, key: String, id: String? = null) {
        val seen = choiceFilter(kind, key).text("seen") ?: throw ContractException("Choice keeps no unread count")
        app.request("POST", seen, parameters = id?.let { mapOf(key to it) } ?: emptyMap())
    }
    fun createChoice(kind: String, key: String, form: JsonObject): JsonObject {
        carried?.createChoice(kind, key, form)?.let { return it }
        val f = choiceFilter(kind, key)
        if ("create" !in f) throw ContractException("Choice cannot be created")
        return choice(app.request("POST", f.text("path")!!, form) ?: throw ProtocolException("Missing choice"))
    }
    fun act(kind: String, action: String, id: String? = null, ids: List<String> = emptyList(), form: JsonObject = JsonObject(emptyMap()), filters: Map<String, String> = emptyMap()): JsonElement? {
        val a = views.action(kind, action); var path = a.text("path")!!
        if ("{id}" in path) path = path.replace("{id}", id?.let(::routeSegment) ?: throw ContractException("Item action needs an id"))
        val body = if (a.text("method") == "DELETE") null else if (a.flag("many")) JsonObject(form + ("ids" to JsonArray(ids.map { JsonPrimitive(routeSegment(it)) }))) else form
        val choiceKeys = views.entity(kind)["list"]!!.jsonObject.array("filters").map { it.jsonObject }.filter { "path" in it }.map { it.text("key") }.toSet()
        if (filters.isNotEmpty() && ("{id}" in a.text("path")!! || a.flag("many") || filters.keys.any { it !in choiceKeys })) throw ContractException("Invalid action choice filter")
        val result = app.requestAction(a.text("method")!!, path, body, filters) ?: return null
        return if (a.flag("many")) buildJsonObject { put("items", JsonArray(result.objects("items").map { viewItem(views.entity(kind), it) })) }
            else viewItem(views.entity(kind), result)
    }
    fun ask(question: String, language: String = views.language): JsonObject {
        val path = views.document["ask"]?.jsonObject?.text("path") ?: throw ContractException("No ask endpoint")
        val b = app.request("POST", path, jsonBody("q" to question, "lang" to language)) ?: throw ProtocolException("Missing answer")
        if (b.keys != setOf("answer", "refs") || b.text("answer").isNullOrBlank() || b["refs"] !is JsonArray || b.array("refs").any { it !is JsonPrimitive || !it.isString || !HM_URI.matches(it.content) }) throw ProtocolException("Invalid answer")
        return b
    }
    fun openReference(uri: String): JsonObject {
        val match = HM_URI.matchEntire(uri) ?: carried?.let {
            Regex("hm://([a-z][a-z0-9]{1,23})/([a-z][a-z0-9_-]{0,31})/(local:[0-9a-f-]{36})").matchEntire(uri)
        } ?: throw ContractException("Invalid reference")
        val (_, appId, kind, id) = match.groupValues
        return if (appId == views.app && views.entities.any { it.text("kind") == kind }) buildJsonObject {
            put("via", "detail"); put("kind", kind); put("item", detail(kind, id))
        } else {
            val resolver = app.resolveReference ?: throw ContractException("Reference needs HMC")
            JsonObject(resolver(uri) + ("via" to JsonPrimitive("resolve")))
        }
    }
}
