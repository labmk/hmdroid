package com.arzumani.hmdroid

import androidx.compose.runtime.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** One folder as it stands on the screen; the empty path holds the top folders. */
internal class ArchivePage(val path: String, val name: String) {
    var folder by mutableStateOf<ArchiveFolder?>(null)
    /** Read without the server: what was here last. */
    var old by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var reading by mutableStateOf(false)
    var more by mutableStateOf(false)
    var selecting by mutableStateOf(false)
    var picked by mutableStateOf<Set<String>>(emptySet())
    /** What was refused of a change, and why. */
    var note by mutableStateOf<String?>(null)
    var working by mutableStateOf(false)
    var query by mutableStateOf<String?>(null)
    var found by mutableStateOf<ArchiveFound?>(null)
    var findError by mutableStateOf<String?>(null)
    val turn = AtomicInteger(); val findTurn = AtomicInteger()
    fun leaveSelect() { selecting = false; picked = emptySet(); note = null }
}

/** One question of Review, and what became of it. */
internal class ArchiveCard(val document: ArchiveDocument?, val folder: ArchiveNewFolder?) {
    sealed interface Answer { data class Moved(val folder: String, val rule: Boolean) : Answer; data object Again : Answer; data object Text : Answer }
    val id = if (document != null) "d" + document.id else "f" + folder!!.path
    var answer by mutableStateOf<Answer?>(null)
    var note by mutableStateOf<String?>(null)
    var text by mutableStateOf(folder?.text.orEmpty())
}

/** What is being moved, and the folder being chosen for it. */
internal class ArchiveMove(val name: String, /** One document, whose sender has a likeliest folder. */ val document: String?, val sender: String,
    /** Where it stands, which is no place to move it to. */ val from: String?, /** The path form of an HMArchive without folders for apps. */ val older: (() -> Unit)? = null,
    val run: (to: String, done: () -> Unit, failed: (String) -> Unit) -> Unit) {
    var choices by mutableStateOf<ArchiveChoices?>(null)
    var error by mutableStateOf<String?>(null)
    var path by mutableStateOf("")
    var query by mutableStateOf("")
    var note by mutableStateOf<String?>(null)
    var working by mutableStateOf(false)
    val target get() = path.takeUnless { it.isEmpty() || it == from }
    fun pick(path: String) { this.path = path; query = ""; note = null }
}

/** HMArchive's Folders and Review (docs/architecture.md): read and changed with HMArchive itself, never through the outbox. */
internal class ArchiveModel(private val views: ViewsClient, private val main: android.os.Handler, private val texts: (Int) -> String,
    private val refused: (Exception) -> Unit, private val changed: () -> Unit) {
    private val client = ArchiveClient(views.app)
    /** False is an HMArchive from before these screens for apps: its own pages stand in both sections. */
    var supported by mutableStateOf<Boolean?>(null); private set
    var asks by mutableIntStateOf(0); private set
    /** The options stay chosen from folder to folder. */
    var look by mutableStateOf(ArchiveLook()); private set
    /** The folders that are open, the top first. */
    val open = mutableStateListOf(ArchivePage("", ""))
    val page get() = open.last()
    /** The path of the unsorted folder, while something is in it. */
    private var lost: String? = null
    /** The unsorted folder keeps one folder a year, which nobody chose either. */
    fun unsorted(path: String) = lost?.let { path == it || path.startsWith("$it/") } == true
    val cards = mutableStateListOf<ArchiveCard>()
    var reviewed by mutableStateOf(false); private set
    var reviewError by mutableStateOf<String?>(null); private set
    var reviewOffline by mutableStateOf(false); private set
    /** The card whose answer is on its way. */
    var busy by mutableStateOf<String?>(null); private set
    var move by mutableStateOf<ArchiveMove?>(null); private set
    private val work = Executors.newCachedThreadPool()
    private val reviewTurn = AtomicInteger()
    @Volatile private var closed = false
    fun close() { closed = true; work.shutdownNow() }
    fun clear() {
        reviewTurn.incrementAndGet(); open.forEach { it.turn.incrementAndGet() }; open.clear(); open += ArchivePage("", "")
        cards.clear(); reviewed = false; reviewError = null; asks = 0; lost = null; move = null; busy = null; keys.clear()
    }
    private fun post(update: () -> Unit) { main.post { if (!closed) update() } }
    private fun run(task: () -> Unit) { if (!closed) work.execute(task) }
    /** The read goes on trying while HMC does not answer; the person is told meanwhile. */
    private fun late(update: () -> Unit) { main.postDelayed({ if (!closed) update() }, 3000) }

    // MARK: folders

    fun look(value: ArchiveLook) { look = value; load(page) }
    fun enter(path: String, name: String) { page.query = null; page.found = null; open += ArchivePage(path, name) }
    fun leave(): Boolean { if (open.size < 2) return false; page.turn.incrementAndGet(); open.removeAt(open.lastIndex); return true }
    /** Back to the top folders, as a section that is tapped again. */
    fun top() { while (leave()) Unit }

    private fun key(path: String) = "folder|$path"
    fun load(page: ArchivePage) {
        val stamp = page.turn.incrementAndGet(); val asked = look; val had = page.folder?.documents?.size ?: 0
        page.reading = true; page.error = null
        fun mine() = stamp == page.turn.get()
        if (page.folder == null) late { if (mine() && page.reading && page.folder == null) kept(page) {} }
        run {
            try {
                val answer = client.folder(page.path, asked); var got = ArchiveFolder.of(answer)
                // As far down as the person had read, so a change does not throw them back to the first page.
                while (got.next != null && got.documents.size < had) got = joined(got, client.folder(page.path, asked, got.next))
                if (!asked.narrowed && !closed) runCatching { views.carried?.store?.keepPage(key(page.path), JsonObject(answer - "next")) }
                post { if (mine()) {
                    page.reading = false; page.folder = got; page.old = false; page.error = null; asks = got.asks; supported = true
                    if (page.path.isEmpty()) lost = got.lost?.path ?: lost
                    page.picked = page.picked intersect got.documents.map { it.id }.toSet()
                } }
            } catch (failure: Exception) {
                post {
                    if (!mine()) return@post
                    page.reading = false
                    if (failure is HttpException && failure.status == 404) { if (page.path.isEmpty()) supported = false else { page.folder = null; page.error = texts(R.string.archive_folder_gone) }; return@post }
                    refused(failure)
                    kept(page) { page.error = message(failure, R.string.archive_offline) }
                }
            }
        }
    }
    private fun joined(folder: ArchiveFolder, answer: JsonObject) = ArchiveFolder.of(answer).let { rest -> folder.copy(documents = (folder.documents + rest.documents).distinctBy { it.id }, next = rest.next) }
    /** What was here last, to read: without HMArchive nothing can be changed. */
    private fun kept(page: ArchivePage, none: () -> Unit) {
        fun show(folder: ArchiveFolder) { page.folder = folder.copy(next = null); page.old = true; page.error = null; page.query = null; page.leaveSelect() }
        page.folder?.let { show(it); return }
        val stamp = page.turn.get()
        run {
            val folder = runCatching { views.carried?.store?.keptPage(key(page.path))?.let(ArchiveFolder::of) }.getOrNull()
            post { if (stamp == page.turn.get() && page.folder == null) { if (folder == null) none() else show(folder) } }
        }
    }
    /** Whether the top folders can be shown without a connection. Read off the UI thread. */
    fun hasKept(answer: (Boolean) -> Unit) = run { val has = runCatching { views.carried?.store?.keptPage(key("")) != null }.getOrDefault(false); post { answer(has) } }

    fun more(page: ArchivePage) {
        val folder = page.folder ?: return; val next = folder.next ?: return
        if (page.more) return
        page.more = true; val stamp = page.turn.get(); val asked = look
        run {
            val rest = runCatching { client.folder(page.path, asked, next) }
            post { page.more = false; rest.onSuccess { r -> if (stamp == page.turn.get()) page.folder = page.folder?.let { joined(it, r) } }
                .onFailure { if (stamp == page.turn.get()) page.note = message(it as? Exception ?: IOException(it), R.string.archive_offline) } }
        }
    }

    fun find(page: ArchivePage, words: String) {
        val stamp = page.findTurn.incrementAndGet(); page.findError = null
        if (words.isBlank()) { page.found = null; return }
        run {
            try { val got = client.find(words.trim()); post { if (stamp == page.findTurn.get()) page.found = got } }
            catch (failure: Exception) { post { if (stamp == page.findTurn.get()) { page.found = null; page.findError = message(failure, R.string.archive_find_offline); refused(failure) } } }
        }
    }

    // MARK: changes

    /** The same change tried again has the same key, so a lost answer does not do it twice. */
    private val keys = ConcurrentHashMap<String, String>()
    private fun <T> once(what: String, send: (String) -> T): T {
        val key = keys.getOrPut(what) { UUID.randomUUID().toString() }
        // A refusal is an answer. Only a silence is asked again under the same key.
        return try { send(key).also { keys.remove(what) } } catch (failure: Exception) { if (failure !is IOException) keys.remove(what); throw failure }
    }
    private fun <T> change(what: String, send: (String) -> T, failed: (String) -> Unit, done: (T) -> Unit) = run {
        try { val out = once(what, send); post { done(out); changed(); load(page) } }
        catch (failure: Exception) { post { failed(message(failure, R.string.archive_needs_hmc)); refused(failure) } }
    }

    fun newFolder(path: String, name: String, failed: (String) -> Unit, made: (ArchiveShelf) -> Unit) = change("folder $path/$name", { client.newFolder(path, name, it) }, failed, made)

    private fun settle(page: ArchivePage, out: ArchiveOutcome) {
        page.picked -= out.done.toSet(); asks = out.asks
        page.folder = page.folder?.let { f -> f.copy(documents = f.documents.filter { it.id !in out.done }) }
        if (out.refused.isEmpty()) page.leaveSelect() else page.note = listOf(texts(R.string.archive_refused).format(out.refused.size), out.refused.first().second).filter(String::isNotEmpty).joinToString(" ")
    }
    fun moveSome(page: ArchivePage, name: String) {
        val some = page.folder?.documents.orEmpty().filter { it.id in page.picked }; val first = some.firstOrNull() ?: return; val ids = some.map { it.id }
        page.note = null
        choose(ArchiveMove(name, first.id.takeIf { some.size == 1 }, if (some.size == 1) first.sender else "", page.path) { to, done, failed ->
            change("move " + ids.joinToString(",") + " " + to, { client.move(ids, to, it) }, failed) { out -> done(); settle(page, out) }
        })
    }
    fun trash(page: ArchivePage) {
        val ids = page.picked.sorted(); if (ids.isEmpty() || page.working) return
        page.working = true; page.note = null
        change("trash " + ids.joinToString(","), { client.trash(ids, it) }, { page.working = false; page.note = it }) { out -> page.working = false; settle(page, out) }
    }

    /** One document, from Review or from its own page. */
    private fun moveOne(id: String, to: String, done: (ArchiveOutcome) -> Unit, failed: (String) -> Unit) =
        change("move $id $to", { client.move(listOf(id), to, it) }, failed) { out -> out.refused.firstOrNull()?.let { failed(it.second.ifEmpty { texts(R.string.archive_not_moved) }) } ?: run { asks = out.asks; done(out) } }
    fun moveDocument(id: String, name: String, sender: String, from: String, older: () -> Unit, moved: () -> Unit) =
        choose(ArchiveMove(name, id, sender, from, older) { to, done, failed -> moveOne(id, to, { done(); moved() }, failed) })

    fun choose(move: ArchiveMove) { this.move = move; readChoices(move) }
    fun readChoices(move: ArchiveMove) {
        move.error = null
        run {
            // What is unsorted is moved out of its folder, not into it.
            try { val got = client.choices(move.document); post { move.choices = got.copy(folders = got.folders.filter { !unsorted(it.path) }) } }
            catch (failure: Exception) { post {
                if (failure is HttpException && failure.status == 404 && move.older != null) { if (this.move === move) { this.move = null; supported = false; move.older.invoke() } }
                else { move.error = message(failure, R.string.archive_needs_hmc); refused(failure) }
            } }
        }
    }
    fun closeMove() { if (move?.working != true) move = null }
    fun go(move: ArchiveMove) {
        val to = move.target ?: return
        if (move.working) return
        move.working = true; move.note = null
        move.run(to, { move.working = false; if (this.move === move) this.move = null }) { move.working = false; move.note = it }
    }

    // MARK: Review

    /** A new read of what waits. Answered cards keep their line until the person asks for a fresh page. */
    fun review(fresh: Boolean = false) {
        val stamp = reviewTurn.incrementAndGet(); var there = false
        late { if (!there && stamp == reviewTurn.get()) reviewOffline = true }
        run {
            try {
                val got = client.review()
                post { if (stamp == reviewTurn.get()) {
                    there = true
                    val now = got.documents.map { ArchiveCard(it, null) } + got.folders.map { ArchiveCard(null, it) }
                    val before = cards.toList(); val answered = if (fresh) emptySet() else before.filter { it.answer != null }.map { it.id }.toSet()
                    val next = now.filter { it.id !in answered }.map { card -> before.firstOrNull { it.id == card.id && it.answer == null && it.document == card.document && it.folder == card.folder } ?: card }.toMutableList()
                    before.forEachIndexed { at, card -> if (card.id in answered) next.add(minOf(at, next.size), card) }
                    cards.clear(); cards += next; asks = got.count; reviewed = true; reviewError = null; reviewOffline = false; supported = true
                } }
            } catch (failure: Exception) { post { if (stamp == reviewTurn.get()) {
                there = true
                if (failure is HttpException && failure.status == 404) { supported = false; return@post }
                // Questions without a server cannot be answered: the page says so, whatever it showed before.
                reviewOffline = failure is IOException; reviewError = message(failure, R.string.archive_needs_hmc); refused(failure)
            } } }
        }
    }
    /** Review opened anew from another section begins with what still waits. */
    fun forgetAnswered() { cards.removeAll { it.answer != null } }
    private fun <T> answer(card: ArchiveCard, what: String, send: (String) -> T, done: (T) -> Unit) {
        if (busy != null) return
        busy = card.id; card.note = null
        change(what, send, { busy = null; card.note = it }) { busy = null; done(it) }
    }
    private fun moved(card: ArchiveCard, to: String, out: ArchiveOutcome) { card.note = null; card.answer = ArchiveCard.Answer.Moved(to, card.document!!.sender.let { it.isNotEmpty() && it in out.rule }) }
    fun into(card: ArchiveCard, to: String) {
        val id = card.document!!.id
        if (busy != null) return
        busy = card.id; card.note = null
        moveOne(id, to, { busy = null; moved(card, to, it) }) { busy = null; card.note = it }
    }
    fun choose(card: ArchiveCard) {
        val d = card.document!!
        choose(ArchiveMove(d.title, d.id, d.sender, (card.answer as? ArchiveCard.Answer.Moved)?.folder) { to, done, failed -> moveOne(d.id, to, { done(); moved(card, to, it) }, failed) })
    }
    fun again(card: ArchiveCard) { val id = card.document!!.id; answer(card, "again $id", { client.readAgain(id, it) }) { card.answer = ArchiveCard.Answer.Again; review() } }
    fun use(card: ArchiveCard) {
        val path = card.folder!!.path; val text = card.text.trim(); if (text.isEmpty()) return
        answer(card, "about $path $text", { client.about(path, text, it) }) { card.answer = ArchiveCard.Answer.Text; review() }
    }

    private fun message(failure: Exception, silent: Int): String = when {
        failure is IOException -> texts(silent)
        failure is HttpException && failure.status in 400..499 && failure.status != 401 ->
            runCatching { Json.parseToJsonElement(failure.responseBody.decodeToString()).jsonObject.let { it.word("message") ?: it.word("error") } }.getOrNull()?.takeIf { it.isNotBlank() && it.length <= 300 } ?: texts(R.string.native_request_error)
        else -> texts(R.string.native_request_error)
    }
}
