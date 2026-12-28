package com.arzumani.hmdroid

import androidx.compose.runtime.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** A thread's or a rule's form while it is filled in. */
internal class FollowForm(val start: NewsEntry) {
    var draft by mutableStateOf(start)
    /** What stands in a word field and was not confirmed, by the field's name. It counts all the same: Save right after it loses nothing. */
    val typing = mutableStateMapOf<String, String>()
    /** "" is the form itself; "words" and "feeds" are its pages. */
    var pane by mutableStateOf("")
    var tried by mutableStateOf<NewsTry?>(null)
    var trouble by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
    var failed by mutableStateOf<String?>(null)
    val turn = AtomicInteger()
    /** The same form sent again after a lost answer is answered, not made twice. */
    var attempt: Pair<JsonObject, String>? = null
    val whole: NewsEntry get() {
        fun more(name: String, words: List<String>) = NewsWords.adding(typing[name].orEmpty(), words)
        return when (val d = draft) {
            is NewsThread -> d.copy(any = more("any", d.any), none = more("none", d.none))
            is NewsRule -> d.copy(any = more("any", d.any), all = more("all", d.all), none = more("none", d.none))
        }
    }
    val changed get() = whole != start
}

/** HMNews's Follow section (docs/architecture.md): read and changed with HMNews itself, never through the outbox. */
internal class FollowModel(private val views: ViewsClient, private val main: android.os.Handler, private val texts: (Int) -> String,
    private val refused: (Exception) -> Unit, private val changed: () -> Unit) {
    private val client = NewsFollowClient(views.app)
    /** HMNews's answer: the feeds to choose from and what may be changed. Null while only the phone's copy is there. */
    var page by mutableStateOf<NewsFollow?>(null); private set
    var threads by mutableStateOf<List<NewsThread>>(emptyList()); private set
    var rules by mutableStateOf<List<NewsRule>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    /** False is an HMNews from before this section for apps: its own page stands here. */
    var supported by mutableStateOf<Boolean?>(null); private set
    var error by mutableStateOf<String?>(null)
    /** Why a form did not open. */
    var refusal by mutableStateOf<String?>(null)
    var form by mutableStateOf<FollowForm?>(null); private set
    /** A form is on its way: a topic's own, or the first read. */
    var opening by mutableStateOf(false); private set
    private val work = Executors.newCachedThreadPool()
    private val turn = AtomicInteger()
    @Volatile private var closed = false
    fun close() { closed = true; work.shutdownNow() }
    fun clear() { turn.incrementAndGet(); page = null; threads = emptyList(); rules = emptyList(); loaded = false; form = null; error = null }
    private fun post(update: () -> Unit) { main.post { if (!closed) update() } }
    private fun run(task: () -> Unit) { if (!closed) work.execute(task) }

    fun load() {
        val stamp = turn.incrementAndGet(); loading = true; error = null
        run {
            try {
                val got = client.read()
                post { if (stamp == turn.get()) { page = got; threads = got.threads; rules = got.rules; loaded = true; loading = false; supported = true } }
            } catch (failure: Exception) {
                if (failure is HttpException && failure.status == 404) { post { if (stamp == turn.get()) { loading = false; supported = false } }; return@run }
                // The phone's copy, to read: without HMNews nothing can be changed.
                val kept = if (views.carried == null) null else runCatching {
                    fun rows(kind: String) = views.listAll(kind).sortedBy { (it["order"] as? JsonPrimitive)?.doubleOrNull ?: 0.0 }
                    rows("thread").map { NewsThread.of(it).locked() } to rows("rule").map { NewsRule.of(it).locked() }
                }.getOrNull()
                post {
                    if (stamp != turn.get()) return@post
                    loading = false; page = null
                    threads = kept?.first ?: threads.map { it.locked() }; rules = kept?.second ?: rules.map { it.locked() }
                    if (kept != null) loaded = true
                    if (!loaded) error = message(failure)
                    refused(failure)
                }
            }
        }
    }

    fun open(entry: NewsEntry) = begin(older = "${entry.kind}s/new") { entry }
    /** Follow and Mute on a topic: the same forms, filled in. */
    fun open(topic: String, mute: Boolean) = begin(older = (if (mute) "rules" else "threads") + "/new?topic=$topic") { client.from(topic, mute) }
    /** The web's own form, where HMNews has none for apps. */
    var older: (String) -> Unit = {}
    private fun begin(older: String, entry: () -> NewsEntry) {
        if (opening) return
        opening = true
        run {
            try {
                val known = page ?: client.read()
                val start = entry()
                post { opening = false; supported = true; page = known; if (!loaded) { threads = known.threads; rules = known.rules; loaded = true }; form = FollowForm(start) }
            } catch (failure: Exception) {
                post { opening = false; if (failure is HttpException && failure.status == 404 && page == null) { supported = false; this.older(older) } else { refusal = message(failure); refused(failure) } }
            }
        }
    }
    fun closeForm() { form = null }

    fun attempt(form: FollowForm) {
        val stamp = form.turn.incrementAndGet(); val entry = form.whole
        run {
            try { val got = client.attempt(entry); post { if (stamp == form.turn.get()) { form.tried = got; form.trouble = null } } }
            catch (failure: Exception) { post { if (stamp == form.turn.get()) { form.trouble = if (failure is IOException && failure !is HttpException) texts(R.string.follow_no_matches_offline) else message(failure); refused(failure) } } }
        }
    }
    fun save(form: FollowForm) {
        val entry = form.whole
        if (form.saving || !entry.valid) return
        form.saving = true
        val key = form.attempt?.takeIf { it.first == entry.body }?.second ?: UUID.randomUUID().toString().also { form.attempt = entry.body to it }
        change({ client.save(entry, key) }, { form.saving = false; form.failed = it }) { form.saving = false; if (this.form === form) this.form = null }
    }
    fun remove(entry: NewsEntry, failed: (String) -> Unit) = change({ client.remove(entry) }, failed) { form = null }
    private fun change(send: () -> Unit, failed: (String) -> Unit, done: () -> Unit) = run {
        try { send(); post { done(); load(); changed() } }
        catch (failure: Exception) { post { failed(message(failure)); refused(failure) } }
    }

    private fun message(failure: Exception): String = when {
        failure is HttpException && failure.status in 400..499 && failure.status != 401 ->
            runCatching { Json.parseToJsonElement(failure.responseBody.decodeToString()).jsonObject.let { it.word("error") ?: it.word("detail") } }.getOrNull()?.takeIf { it.isNotBlank() && it.length <= 300 } ?: texts(R.string.native_request_error)
        failure is IOException && failure !is HttpException -> texts(R.string.follow_offline_save)
        else -> texts(R.string.native_request_error)
    }
}
