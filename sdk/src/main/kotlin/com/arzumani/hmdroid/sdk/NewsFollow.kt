package com.arzumani.hmdroid.sdk

import java.util.Locale
import kotlinx.serialization.json.*

/** Words as HMNews's forms hold them: one string, comma separated. */
object NewsWords {
    fun split(text: String): List<String> = text.split(',', '\n').map(String::trim).filter(String::isNotEmpty).distinctBy { it.lowercase(Locale.ROOT) }
    fun join(words: List<String>) = words.joinToString(", ")
    /** With what is being typed: a word that is there already is not there twice. */
    fun adding(typed: String, words: List<String>) = words + split(typed).filter { w -> words.none { it.equals(w, ignoreCase = true) } }
}

data class NewsFeed(val id: String, val title: String, val trouble: Boolean)

/** A thread or a rule. An empty id is a new one; a copy read without HMC cannot be changed. */
sealed interface NewsEntry {
    val id: String; val name: String; val household: Boolean; val editable: Boolean
    val any: List<String>; val none: List<String>; val feedIds: List<String>
    /** The feeds by name, for a copy that does not know their numbers. */
    val feeds: String
    val kind: String
    /** What decides the matches. */
    val look: JsonObject
    val body: JsonObject
    val valid: Boolean
    fun locked(): NewsEntry
}

data class NewsThread(override val id: String = "", override val name: String = "", override val any: List<String> = emptyList(), override val none: List<String> = emptyList(),
    val days: Int = 7, override val household: Boolean = false, override val feedIds: List<String> = emptyList(), override val feeds: String = "", override val editable: Boolean = false) : NewsEntry {
    override val kind get() = "thread"
    override val look get() = buildJsonObject {
        put("words_any", NewsWords.join(any)); put("words_none", NewsWords.join(none)); put("days", days); put("feed_ids", JsonArray(feedIds.map(::JsonPrimitive)))
    }
    override val body get() = JsonObject(look + mapOf("name" to JsonPrimitive(name.trim()), "household" to JsonPrimitive(household)))
    override val valid get() = name.isNotBlank()
    override fun locked() = copy(editable = false)

    companion object {
        fun of(o: JsonObject) = NewsThread(o.string("id"), o.string("name"), NewsWords.split(o.string("words_any")), NewsWords.split(o.string("words_none")),
            (o["days"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 7, o.yes("household"), o.ids(), o.string("feeds"), o.yes("editable"))
    }
}

data class NewsRule(override val id: String = "", override val name: String = "", override val any: List<String> = emptyList(), val all: List<String> = emptyList(), override val none: List<String> = emptyList(),
    val about: String = "", val heat: Double = 0.0, val feed: Boolean = false, val alert: Boolean = false, val mute: Boolean = false,
    override val household: Boolean = false, override val feedIds: List<String> = emptyList(), override val feeds: String = "", override val editable: Boolean = false) : NewsEntry {
    override val kind get() = "rule"
    override val look get() = buildJsonObject {
        put("words_any", NewsWords.join(any)); put("words_all", NewsWords.join(all)); put("words_none", NewsWords.join(none)); put("about", about.trim())
        put("min_heat", number(heat)); put("feed_ids", JsonArray(feedIds.map(::JsonPrimitive)))
    }
    override val body get() = JsonObject(look + mapOf("name" to JsonPrimitive(name.trim()), "do_feed" to JsonPrimitive(feed), "do_alert" to JsonPrimitive(alert),
        "do_mute" to JsonPrimitive(mute), "household" to JsonPrimitive(household)))
    override val valid get() = name.isNotBlank() && (feed || alert || mute)
    override fun locked() = copy(editable = false)

    companion object {
        /** "0" and "2.5", as HMNews writes it. */
        fun number(n: Double) = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
        fun of(o: JsonObject) = NewsRule(o.string("id"), o.string("name"), NewsWords.split(o.string("words_any")), NewsWords.split(o.string("words_all")), NewsWords.split(o.string("words_none")),
            o.string("about"), o.string("min_heat").toDoubleOrNull() ?: 0.0, o.yes("do_feed"), o.yes("do_alert"), o.yes("do_mute"), o.yes("household"), o.ids(), o.string("feeds"), o.yes("editable"))
    }
}

data class NewsFollow(val admin: Boolean, val days: List<Int>, val feeds: List<NewsFeed>, val threads: List<NewsThread>, val rules: List<NewsRule>)

/** What a form would match now. [waiting]: the rule's sentence cannot be judged at the moment. */
data class NewsTry(val count: Int, val titles: List<String>, val left: Int, val waiting: Boolean)

/** HMNews's Follow section (its docs/architecture.md, "Follow on the phone"). Nothing here goes through the outbox. */
class NewsFollowClient(private val app: AppClient) {
    /** Throws [HttpException] 404 from an HMNews that has no such section for apps yet. */
    fun read(): NewsFollow = answer(app.request("GET", "api/hm/follow")).let { o ->
        NewsFollow(o.yes("admin"), o.rows("days") { it.jsonPrimitive.int }, o.rows("feeds") { NewsFeed(it.jsonObject.string("id"), it.jsonObject.string("title"), it.jsonObject.yes("trouble")) },
            o.rows("threads") { NewsThread.of(it.jsonObject) }, o.rows("rules") { NewsRule.of(it.jsonObject) })
    }
    /** The forms a topic opens: Follow's, or Mute's. */
    fun from(topic: String, mute: Boolean): NewsEntry = answer(app.request("GET", "api/hm/follow/from/" + routeSegment(topic))).let {
        if (mute) NewsRule.of(it["rule"]!!.jsonObject) else NewsThread.of(it["thread"]!!.jsonObject)
    }
    fun attempt(entry: NewsEntry): NewsTry = answer(app.request("POST", "api/hm/follow/try/" + entry.kind, entry.look)).let { o ->
        fun count(key: String) = (o[key] as? JsonPrimitive)?.intOrNull ?: 0
        NewsTry(count("count"), o.rows("matches") { it.jsonObject.string("title") }, count("left"), o.yes("waiting"))
    }
    /** [key] names this one save, so a repeat after a lost answer does not make a second one. */
    fun save(entry: NewsEntry, key: String) {
        val path = "api/hm/items/" + entry.kind + if (entry.id.isEmpty()) "" else "/" + routeSegment(entry.id)
        app.exchange(if (entry.id.isEmpty()) "POST" else "PATCH", path, entry.body, mapOf("Idempotency-Key" to key), timeout = java.time.Duration.ofSeconds(60)).success()
    }
    /** Gone already is what was asked. */
    fun remove(entry: NewsEntry) {
        try { app.exchange("DELETE", "api/hm/items/" + entry.kind + "/" + routeSegment(entry.id)).let { if (it.status != 410) it.success() } }
        catch (failure: HttpException) { if (failure.status != 404) throw failure }
    }
    private fun answer(o: JsonObject?) = o ?: throw ProtocolException("Missing Follow answer")
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.yes(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
private fun <T> JsonObject.rows(key: String, read: (JsonElement) -> T): List<T> = (this[key] as? JsonArray).orEmpty().map(read)
private fun JsonObject.ids() = rows("feed_ids") { it.jsonPrimitive.content }
