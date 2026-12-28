package com.arzumani.hmdroid.sdk

import java.util.Locale
import kotlinx.serialization.json.*

/** A folder's path as people read it, and the parts of one. */
object ArchivePath {
    private fun parts(path: String) = path.split('/').filter(String::isNotEmpty)
    fun words(path: String) = parts(path).joinToString(" / ")
    fun name(path: String) = parts(path).lastOrNull().orEmpty()
    fun parent(path: String) = parts(path).dropLast(1).joinToString("/")
    /** Directly inside [path], not deeper. */
    fun holds(path: String, child: String) = child.isNotEmpty() && child != path && parent(child) == path
}

data class ArchiveShelf(val path: String, val name: String, val total: Int, /** Of the unsorted folder: how many of its documents Review asks about. */ val asks: Int = 0) {
    companion object { fun of(o: JsonObject) = ArchiveShelf(o.string("path"), o.string("name"), o.count("total"), o.count("asks")) }
}

data class ArchiveDocument(val id: String, val title: String, val sender: String = "", val date: String = "", val folder: String = "", val state: String = "", val problem: String = "",
    /** Where its first page is drawn; empty for a file that has none. */
    val picture: String = "",
    /** Of Review: the folder others from this sender went to. */
    val likely: String = "",
    /** Of a search in the text. */
    val snippet: String = "") {
    val unread get() = state == "failed"
    companion object {
        fun of(o: JsonObject) = ArchiveDocument(o.string("id"), o.string("title"), o.string("sender"), o.string("date"), o.string("folder"), o.string("state"), o.string("problem"), o.string("picture"), o.string("likely"), o.string("snippet"))
    }
}

data class ArchiveFolder(val path: String, val name: String, val about: String, val total: Int, val folders: List<ArchiveShelf>, val lost: ArchiveShelf?, val documents: List<ArchiveDocument>,
    val next: String?, val persons: List<String>, val kinds: List<String>, val asks: Int, /** Another app takes documents. */ val send: Boolean) {
    companion object {
        fun of(o: JsonObject) = ArchiveFolder(o.string("path"), o.string("name"), o.string("about"), o.count("total"), o.rows("folders", ArchiveShelf::of), (o["lost"] as? JsonObject)?.let(ArchiveShelf::of),
            o.rows("documents", ArchiveDocument::of).distinctBy { it.id }, o.string("next").ifEmpty { null }, o.words("persons"), o.words("kinds"), o.count("asks"), (o["send"] as? JsonPrimitive)?.booleanOrNull == true)
    }
}

data class ArchiveChoices(val folders: List<ArchiveShelf>, val recent: List<String>, val likely: String?) {
    fun inside(path: String) = folders.filter { ArchivePath.holds(path, it.path) }
    /** By the folder's own name first, then by where it stands. */
    fun named(words: String): List<ArchiveShelf> {
        val q = words.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val hits = folders.filter { q in it.name.lowercase(Locale.ROOT) }
        return hits + folders.filter { q in ArchivePath.words(it.path).lowercase(Locale.ROOT) && it !in hits }
    }
}

/** A new folder whose documents HMArchive describes and asks the person about. */
data class ArchiveNewFolder(val path: String, val text: String)
data class ArchiveReview(val count: Int, val documents: List<ArchiveDocument>, val folders: List<ArchiveNewFolder>)
data class ArchiveFound(val folders: List<ArchiveShelf>, val names: List<ArchiveDocument>, val texts: List<ArchiveDocument>) { val empty get() = folders.isEmpty() && names.isEmpty() && texts.isEmpty() }
/** [rule]: the senders whose next document goes to this folder by itself. */
data class ArchiveOutcome(val done: List<String>, val refused: List<Pair<String, String>>, val asks: Int, val rule: List<String>)

/** What narrows and orders a folder's documents. */
data class ArchiveLook(val byDate: Boolean = false, val person: String = "", val kind: String = "") {
    val narrowed get() = person.isNotEmpty() || kind.isNotEmpty()
    internal fun query(path: String, after: String?) = mapOf("path" to path, "order" to if (byDate) "date" else "", "person" to person, "kind" to kind, "after" to after.orEmpty()).filterValues(String::isNotEmpty)
}

/** HMArchive's Folders and Review (hmarchivist docs/architecture.md, "The phone's folders"). Nothing here goes through the outbox. */
class ArchiveClient(private val app: AppClient) {
    /** Throws [HttpException] 404 from an HMArchive that has no such routes yet; a folder that is gone answers 404 too. */
    fun folder(path: String, look: ArchiveLook, after: String? = null): JsonObject = get("folders", look.query(path, after))
    fun choices(document: String?): ArchiveChoices = get("folders/all", document?.let { mapOf("document" to it) }.orEmpty()).let { ArchiveChoices(it.rows("folders", ArchiveShelf::of), it.words("recent"), it.string("likely").ifEmpty { null }) }
    fun review(): ArchiveReview = get("review").let { o -> ArchiveReview(o.count("count"), o.rows("documents", ArchiveDocument::of).distinctBy { it.id }, o.rows("folders") { ArchiveNewFolder(it.string("path"), it.string("text")) }) }
    fun find(words: String): ArchiveFound = get("find", mapOf("q" to words)).let { ArchiveFound(it.rows("folders", ArchiveShelf::of), it.rows("names", ArchiveDocument::of), it.rows("texts", ArchiveDocument::of)) }
    /** [key] names one change, here and below, so a repeat after a lost answer is not a second one. */
    fun newFolder(path: String, name: String, key: String) = ArchiveShelf.of(change("folder", key) { put("path", path); put("name", name) })
    fun about(path: String, text: String, key: String) { change("about", key) { put("path", path); put("text", text) } }
    fun move(ids: List<String>, folder: String, key: String) = outcome(change("move", key) { put("ids", JsonArray(ids.map(::JsonPrimitive))); put("folder", folder) })
    fun trash(ids: List<String>, key: String) = outcome(change("trash", key) { put("ids", JsonArray(ids.map(::JsonPrimitive))) })
    fun readAgain(id: String, key: String) { change("item/" + routeSegment(id), key) {} }

    private fun get(path: String, parameters: Map<String, String> = emptyMap()) = app.request("GET", "api/hm/$path", parameters = parameters) ?: throw ProtocolException("Missing archive answer")
    private fun change(what: String, key: String, body: JsonObjectBuilder.() -> Unit): JsonObject {
        val answer = app.exchange("POST", "api/hm/items/$what", buildJsonObject(body), mapOf("Idempotency-Key" to key), timeout = java.time.Duration.ofSeconds(60)).success()
        return if (answer.body.isEmpty()) JsonObject(emptyMap()) else parseObject(answer.body)
    }
    private fun outcome(o: JsonObject) = ArchiveOutcome(o.words("done"), o.rows("refused") { it.string("id") to it.string("message") }, o.count("asks"), o.words("rule"))
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.count(key: String) = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
private fun JsonObject.words(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
private fun <T> JsonObject.rows(key: String, read: (JsonObject) -> T): List<T> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map(read)
