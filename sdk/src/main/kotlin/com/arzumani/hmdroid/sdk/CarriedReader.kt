package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

/** A form's immutable read boundary. Publication never refreshes its conditional revision. */
class CarriedDraft internal constructor(internal val owner: String, val kind: String, val target: String,
    val item: JsonObject, val revision: Long?)

/** The same reader serves online and cold offline screens, including pending local identities. */
class CarriedReader(val store: CarriedStore, val views: ViewsDocument, private val changed: () -> Unit = {}) {
    val outbox = CarriedOutbox(store)
    fun requestSync() = changed()
    /** Off the UI thread, before a screen reads: everything it asks for is in memory afterwards. */
    fun publicationWarm() { runCatching { outbox.operations(); kinds.forEach { outbox.projection(it, views) } } }
    /** None once the copy is removed: every read and write then goes to the server. */
    private val kinds get() = if (store.removed) emptyList() else store.metadata()?.get("contract")?.jsonObject?.get("sync")?.jsonObject?.array("kinds")?.map { it.jsonPrimitive.content }.orEmpty()
    fun declares(kind: String) = kind in kinds
    fun carries(kind: String) = declares(kind) && store.publication() != null
    fun detail(kind: String, id: String): JsonObject? {
        if (!carries(kind)) return null
        return outbox.projection(kind, views)[outbox.resolve(id)]
            ?: if (windowed(kind)) null else throw ProtocolException("Item absent from carried copy")
    }
    fun contains(kind: String, id: String) = outbox.resolve(id) in outbox.projection(kind, views)
    /** Label-only lookup: no transport and no access outside this authorized carried namespace. */
    fun referenceTitle(uri: String): String? = runCatching {
        run {
            val match = Regex("hm://${Regex.escape(store.app)}/([a-z][a-z0-9_-]{0,31})/([A-Za-z0-9._-]{1,64}|local:[0-9a-f-]{36})")
                .matchEntire(uri) ?: return@run null
            val (kind, id) = match.destructured
            if (!carries(kind)) return@run null
            val title = views.entity(kind).objects("fields").firstOrNull { it.text("role") == "title" }?.text("key")
                ?: return@run null
            detail(kind, id)?.text(title)?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()
    fun capture(kind: String, id: String): CarriedDraft = synchronized(store.owner.lock) {
        val item = detail(kind, id) ?: throw ContractException("Item is not carried")
        CarriedDraft(store.owner.directory.name + ":" + store.app, kind, id, item, outbox.revision(kind, id))
    }
    private fun text(value: JsonElement?): String = when (value) {
        null, JsonNull -> ""
        is JsonPrimitive -> value.content
        is JsonArray -> value.joinToString(" ") { text(it) }
        is JsonObject -> value.values.joinToString(" ") { text(it) }
    }
    private fun folded(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()
    /** Kinds carried for their last days only (§17 Windows): the server knows older ones. */
    fun windowed(kind: String): Boolean = kind in (((store.metadata()?.get("contract") as? JsonObject)?.get("sync") as? JsonObject)?.get("window") as? JsonObject).orEmpty()
    fun list(kind: String, parameters: Map<String, String>, filters: Map<String, String>): JsonObject? {
        if (!carries(kind) || parameters["match"] == "picture") return null
        val entity = views.entity(kind)
        val fields = entity.objects("fields")
        // An endpoint with choices does not describe private membership. Fall back to its public network read.
        if (filters.keys.any { key -> fields.none { it.text("key") == key } }) return null
        var rows = outbox.projected(kind, views)
        filters.forEach { (key, expected) ->
            val resolved = outbox.resolve(expected)
            fun matches(value: JsonElement?): Boolean = if (value is JsonArray) value.any(::matches) else
                (value as? JsonPrimitive)?.content?.let { it == resolved || it == "hm://${store.app}/${fields.first { f -> f.text("key") == key }.text("of")}/$resolved" } == true
            rows = rows.filter { matches(it[key]) }
        }
        parameters["q"]?.takeIf { it.isNotBlank() }?.let { q ->
            if (entity["list"]!!.jsonObject.flag("search")) {
                // Every word has to be somewhere in the item; case and accents do not matter.
                val words = folded(q).split(Regex("\\s+")).filter { it.isNotEmpty() }
                rows = rows.filter { item -> val shown = fields.map { folded(text(item[it.text("key")])) }; words.all { word -> shown.any { word in it } } }
            }
        }
        val date = fields.firstOrNull { it.text("role") == "date" }?.text("key")
        val title = fields.firstOrNull { it.text("role") == "title" }?.text("key")
        parameters["until"]?.let { until -> if (date != null) rows = rows.filter { it.text(date)?.take(7)?.let { month -> month <= until } == true } }
        if (entity["list"]!!.jsonObject.flag("order").not()) rows = rows.sortedWith(compareBy<JsonObject> { it.text(title.orEmpty()).orEmpty() }.thenBy { it.text("id") })
        if (date != null) rows = if (entity["list"]!!.jsonObject.flag("order")) byCapture(rows, date, kind) else rows.sortedWith(compareByDescending<JsonObject> { it.text(date).orEmpty() })
        val publication = store.publication()!!
        val signature = digest((publication.text("generation") + kind + parameters.filterKeys { it != "after" }.toSortedMap() + filters.toSortedMap() + outbox.operations().toString()).toByteArray())
        val prefix = "carried:$signature:"
        val after = parameters["after"]
        val offset = if (after == null) 0 else { require(after.startsWith(prefix)); after.removePrefix(prefix).toInt() }
        require(offset in 0..rows.size)
        val end = minOf(rows.size, offset + (parameters["limit"]?.toIntOrNull() ?: 200).coerceIn(1,500))
        return buildJsonObject { put("items", JsonArray(rows.subList(offset, end))); put("next", if (end < rows.size) JsonPrimitive(prefix + end) else JsonNull) }
    }
    /** The server's date order: when it was taken, then the id, newest first; undated rows last. The date field may name only the
     *  day, so the time within it comes from the item's carried files (`at`). Without a full order, photos of one day could stand
     *  differently after a sync. A file's time from another day (a date edit not synced yet) does not count. */
    private fun byCapture(rows: List<JsonObject>, date: String, kind: String): List<JsonObject> {
        val carried = store.publication()?.get("rows") as? JsonObject
        fun at(id: String?, day: String) = (carried?.get("hm://${store.app}/$kind/$id") as? JsonObject)?.objects("resources").orEmpty()
            .mapNotNull { it.text("at") }.maxOrNull()?.takeIf { day.isNotEmpty() && it.startsWith(day.take(10)) }.orEmpty()
        return rows.map { val day = it.text(date).orEmpty(); Triple(it, day, at(it.text("id"), day)) }
            .sortedWith(compareByDescending<Triple<JsonObject, String, String>> { it.second }.thenByDescending { it.third }
                .thenByDescending { it.first.text("id")?.toLongOrNull() ?: -1 }.thenByDescending { it.first.text("id") }).map { it.first }
    }
    fun choices(kind: String, key: String): JsonObject? {
        val entity = views.entity(kind)
        val filter = entity["list"]!!.jsonObject.array("filters").map { it.jsonObject }.firstOrNull { it.text("key") == key } ?: return null
        val of = filter.text("of") ?: entity.objects("fields").firstOrNull { it.text("key") == key && it.text("type") == "ref" }?.text("of") ?: return null
        if (!carries(of)) return null
        val title = views.entity(of).objects("fields").firstOrNull { it.text("role") == "title" }?.text("key")
        return buildJsonObject { put("items", JsonArray(outbox.projected(of, views).map { item -> buildJsonObject {
            put("id", item["id"]!!); put("title", item.text(title.orEmpty()) ?: "Pending")
        } })) }
    }
    fun createChoice(kind: String, key: String, form: JsonObject): JsonObject? {
        val filter = views.entity(kind)["list"]!!.jsonObject.array("filters").map { it.jsonObject }.first { it.text("key") == key }
        val of = filter.text("of") ?: return null
        if (!declares(of)) return null
        check(carries(of)) { "Waiting for a complete carried copy" }
        val action = JsonObject(filter["create"]!!.jsonObject + mapOf("method" to JsonPrimitive("POST"), "path" to filter["path"]!!))
        val op = outbox.enqueue(of, action, null, form)
        changed()
        return buildJsonObject { put("id", op["local"]!!); put("title", form.text("title") ?: "Pending") }
    }
    /** Stored before the send. The caller sends it at once when there is a connection, then asks for a walk. */
    fun write(kind: String, action: JsonObject, id: String?, form: JsonObject, files: List<JsonObject> = emptyList(), query: Map<String,String> = emptyMap(), draft: CarriedDraft? = null): JsonObject {
        check(carries(kind)) { "This action needs a connected carried copy" }
        val held = draft ?: id?.let { capture(kind, it) }
        val op = outbox.enqueue(kind, action, id, form, files, query, held)
        return op
    }
}
