package com.arzumani.hmdroid

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Which chart has the box, and where: a day of a line, or a pair of bars. One box stands at a time. */
internal data class FinanceCross(val bars: Boolean, val at: Int)

/** What one page shows: the range, this person's chips, and the figures for both. */
internal class FinanceBoard(val page: FinanceClient.Page) {
    var range by mutableStateOf(Finance.Range.of(Finance.Preset.MONTHS12, YearMonth.now()))
    var chips by mutableStateOf<Finance.Accounts?>(null)
    var cross by mutableStateOf<FinanceCross?>(null)
    var error by mutableStateOf<String?>(null)
    /** A change HMFin did not take. The figures read again after it do not clear it. */
    var refusal by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var drawn by mutableStateOf(false)
    var lines by mutableStateOf<Finance.StepChart?>(null)
    var flow by mutableStateOf<Finance.FlowChart?>(null)
    var groups by mutableStateOf<List<Finance.Group>>(emptyList())
    var needs by mutableStateOf<List<Finance.Need>>(emptyList())
    var portfolio by mutableStateOf<Finance.Portfolio?>(null)
    var trades by mutableStateOf<List<Finance.Trade>>(emptyList())
    var completeness by mutableStateOf<Finance.Completeness?>(null)
    var watch by mutableStateOf<List<JsonObject>>(emptyList())
    var documents by mutableStateOf<List<JsonObject>>(emptyList())
    /** Kept here, so a booking opened from the page leads back to the same place. */
    /** HMC did not answer at all. */
    var unreached by mutableStateOf(false)
    val folds = mutableStateMapOf<String, Boolean>()
    val scroll = ScrollState(0)
    val turn = AtomicInteger()
    val peaks = java.util.concurrent.ConcurrentHashMap<List<Long>, Long>()

    /** Accounts has a chip for every account with bookings, Investments for every one it is given. */
    val offered get() = offered(chips)
    /** The chips' names, so a line and its chip read alike. */
    val names get() = offered.associate { it.id to it.short }
    companion object { fun offered(chips: Finance.Accounts?) = chips?.accounts.orEmpty().filter { it.bookings != false } }
}

/** A trade or a price being typed in, as HMFin's own forms take them. */
internal class FinanceForm(val trade: Boolean) {
    var depots by mutableStateOf<List<Pair<Long, String>>>(emptyList())
    var securities by mutableStateOf<List<Finance.Security>>(emptyList())
    /** null is a new depot, named below. */
    var depot by mutableStateOf<Long?>(null)
    var security by mutableStateOf<Long?>(null)
    var kind by mutableStateOf("buy")
    var day by mutableStateOf<LocalDate>(LocalDate.now())
    val typed = mutableStateMapOf<FinanceWord, String>()
    var isin by mutableStateOf("")
    var busy by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    private fun text(word: FinanceWord) = typed[word].orEmpty().trim()

    /** What is sent, or the words of what is wrong before anything is. */
    fun tradeBody(lang: String): Pair<JsonObject?, String?> {
        val code = isin.filterNot { it.isWhitespace() }.uppercase()
        if (!Finance.validIsin(code)) return null to FinanceWord.NOT_ISIN.text(lang, "isin" to code.ifEmpty { "ISIN" })
        if (depot == null && text(FinanceWord.NEW_DEPOT).isEmpty()) return null to FinanceWord.NEEDS_DEPOT.text(lang)
        val quantity = text(FinanceWord.QUANTITY)
        if (quantity.isEmpty() && kind in setOf("buy", "sell")) return null to FinanceWord.NEEDS_UNITS.text(lang)
        val units = if (quantity.isEmpty()) null else Finance.number(quantity) ?: return null to FinanceWord.NOT_QUANTITY.text(lang)
        val amounts = listOf("amount_cents" to FinanceWord.AMOUNT, "fee_cents" to FinanceWord.FEES, "tax_cents" to FinanceWord.TAX).mapNotNull { (key, word) ->
            if (text(word).isEmpty() && word != FinanceWord.AMOUNT) null
            else key to (Finance.cents(text(word)) ?: return null to FinanceWord.NOT_AMOUNT.text(lang, "what" to word.text(lang)))
        }
        return buildJsonObject {
            put("kind", kind); put("isin", code); put("on_date", day.toString())
            val known = depot
            if (known != null) put("account_id", known) else { put("depot", text(FinanceWord.NEW_DEPOT)); put("institution", text(FinanceWord.BANK)) }
            text(FinanceWord.NAME).takeIf(String::isNotEmpty)?.let { put("name", it) }
            units?.let { put("quantity", it.toPlainString()) }
            amounts.forEach { (key, cents) -> put(key, cents) }
        } to null
    }

    companion object { val kinds = listOf("buy" to FinanceWord.BUY, "sell" to FinanceWord.SELL, "dividend" to FinanceWord.DIVIDEND, "interest" to FinanceWord.INTEREST, "fee" to FinanceWord.FEE) }
}

/** HMFin's Accounts and Investments (docs/architecture.md). The figures are live: read beside the page's own work, kept in memory only. */
internal class FinanceModel(private val views: ViewsClient, val lang: String, private val main: android.os.Handler,
    private val otherwise: String, private val refused: (Exception) -> Unit, private val older: () -> Unit) {
    val client = FinanceClient(views.app)
    val accounts = FinanceBoard(FinanceClient.Page.ACCOUNTS)
    val investments = FinanceBoard(FinanceClient.Page.INVESTMENTS)
    /** Whether this HMFin has the routes (2.34.0); null until asked. */
    var supported by mutableStateOf<Boolean?>(null); private set
    var form by mutableStateOf<FinanceForm?>(null)
    var fetch by mutableStateOf<Finance.Fetch?>(null); private set
    var fetching by mutableStateOf(false); private set
    private var asked = false
    private val work = Executors.newCachedThreadPool()
    @Volatile private var closed = false
    fun close() { closed = true; work.shutdownNow() }

    /** Forgets every figure, as when the app's copy is locked. */
    fun clear() {
        form = null; fetch = null
        listOf(accounts, investments).forEach {
            it.turn.incrementAndGet(); it.chips = null; it.cross = null; it.error = null; it.refusal = null; it.loading = false; it.drawn = false; it.lines = null; it.flow = null
            it.groups = emptyList(); it.needs = emptyList(); it.portfolio = null; it.trades = emptyList(); it.completeness = null; it.watch = emptyList(); it.documents = emptyList(); it.peaks.clear()
        }
    }
    private fun post(update: () -> Unit) { main.post { if (!closed) update() } }
    private fun run(task: () -> Unit) { if (!closed) work.execute(task) }

    /** Opens a page: what it has stays, and is read when it has nothing yet. */
    fun show(board: FinanceBoard) { if (!board.drawn && !board.loading) load(board) }
    fun range(board: FinanceBoard, range: Finance.Range) { if (range == board.range) return; board.range = range; board.cross = null; load(board) }

    /** [fresh] reads the chips again too, and what else may have changed without a new range or chip. */
    fun load(board: FinanceBoard, fresh: Boolean = false) {
        val stamp = board.turn.incrementAndGet(); val range = board.range; val kept = if (fresh) null else board.chips
        val extras = fresh || !board.drawn
        board.loading = true; board.error = null
        run {
            try {
                if (supported == null && !decide()) return@run
                val chips = kept ?: client.accounts(board.page).also { answer -> post { if (stamp == board.turn.get()) board.chips = answer } }
                if (fresh) board.peaks.clear()
                val only = FinanceBoard.offered(chips).filter { it.shown }.map { it.id }
                val names = FinanceBoard.offered(chips).associate { it.id to it.short }
                val (from, to) = range.days(LocalDate.now())
                val update = if (board.page == FinanceClient.Page.ACCOUNTS) readAccounts(board, range, from, to, only, chips.since, names) else readInvestments(board, from, to, only, names)
                post { if (stamp == board.turn.get()) { update(); board.unreached = false; board.drawn = true; board.loading = false } }
                if (extras && board.page == FinanceClient.Page.ACCOUNTS) readLists(board)
            } catch (failure: Exception) {
                val reason = if (failure is ExecutionException) failure.cause as? Exception ?: failure else failure
                post { if (stamp == board.turn.get()) { board.loading = false; board.error = message(reason); board.unreached = if (reason is HttpException) reason.status in 502..504 else reason is java.io.IOException; refused(reason) } }
            }
        }
    }

    /** Only a clear "no such route" is an older HMFin; without a connection the page says so itself. */
    private fun decide(): Boolean {
        val found = try { client.accounts(FinanceClient.Page.INVESTMENTS); true } catch (failure: HttpException) { if (failure.status == 404) false else { post { supported = true }; throw failure } }
            catch (failure: Exception) { post { supported = true }; throw failure }
        post { supported = found; if (!found && !asked) { asked = true; older() } }
        return found
    }

    /** Together: five answers one after another are five round trips. */
    private fun readAccounts(board: FinanceBoard, range: Finance.Range, from: LocalDate, to: LocalDate, only: List<Long>, since: Int, names: Map<Long, String>): () -> Unit {
        val balance = work.submit(Callable { client.series("balance", from, to, only) })
        val cash = work.submit(Callable { client.series("cashflow", from, to, only) })
        val out = work.submit(Callable { client.series("group", from, to, only) })
        val looks = work.submit(Callable { client.needs() })
        val peak = board.peaks[only] ?: Finance.FlowChart.peak(client.series("cashflow", LocalDate.of(since, 1, 1), LocalDate.now(), only)).also { board.peaks[only] = it }
        val lines = Finance.StepChart.of(balance.get(), names, lang); val flow = Finance.FlowChart.of(cash.get(), range.months, peak, lang)
        val groups = Finance.groups(out.get()); val needs = looks.get()
        return { board.lines = lines; board.flow = flow; board.groups = groups; board.needs = needs }
    }
    private fun readInvestments(board: FinanceBoard, from: LocalDate, to: LocalDate, only: List<Long>, names: Map<Long, String>): () -> Unit {
        val value = work.submit(Callable { client.series("value", from, to, only) })
        val held = work.submit(Callable { client.portfolio(only) })
        val trades = client.trades(only)
        val lines = Finance.StepChart.of(value.get(), names, lang); val portfolio = held.get()
        return { board.lines = lines; board.portfolio = portfolio; board.trades = trades }
    }
    /** Lists of their own: one that cannot be read leaves the charts alone. */
    private fun readLists(board: FinanceBoard) {
        run { runCatching { client.completeness() }.onSuccess { post { board.completeness = it } } }
        fun has(kind: String) = views.views.entities.any { it.word("kind") == kind }
        if (has("watch")) run { runCatching { views.list("watch").objects("items").take(20) }.onSuccess { post { board.watch = it } } }
        if (has("document")) run { runCatching { views.list("document").objects("items").filter { it.word("state") != "discarded" }.take(8) }.onSuccess { post { board.documents = it } } }
    }

    /** The chip changes at once and goes back when HMFin does not take it. */
    fun press(board: FinanceBoard, account: Finance.Account) {
        fun set(shown: Boolean) { board.chips = board.chips?.let { chips -> chips.copy(accounts = chips.accounts.map { if (it.id == account.id) it.copy(shown = shown) else it }) } }
        set(!account.shown); board.refusal = null; board.cross = null; load(board)
        run { try { client.show(board.page, account.id, !account.shown) } catch (failure: Exception) { post { set(account.shown); refuse(board, failure); load(board) } } }
    }
    private fun refuse(board: FinanceBoard, failure: Exception) { board.refusal = message(failure); refused(failure) }

    fun remove(trade: Finance.Trade) = run {
        try { client.removeTrade(trade.id); post { investments.refusal = null; load(investments, fresh = true) } } catch (failure: Exception) { post { refuse(investments, failure) } }
    }
    fun readFetch() { if (fetch == null) run { runCatching { client.priceFetch() }.onSuccess { post { fetch = it } } } }
    /** HMFin fetches on its own; the phone asks until the report is there. */
    fun fetchPrices() {
        if (fetching) return
        fetching = true
        run {
            try {
                var state = client.priceFetch(start = true); var turns = 0
                while (state.running && turns++ < 60) { Thread.sleep(2000); state = client.priceFetch() }
                post { fetching = false; fetch = state; investments.refusal = null; load(investments, fresh = true) }
            } catch (failure: Exception) { post { fetching = false; refuse(investments, failure) } }
        }
    }

    /** The first of each list is chosen once the lists are there, so no pick changes under a finger. */
    fun openForm(trade: Boolean) {
        val opened = FinanceForm(trade); form = opened
        // An HMFin before 2.35.0 has no such lists, so what the page shows stands in.
        val offered = investments.offered.filter { it.kind == "depot" }.map { it.id to it.short }
        val held = investments.portfolio?.holdings.orEmpty().distinctBy { it.security }.map { Finance.Security(it.security, it.isin, it.name) }.sortedBy { it.name }
        run {
            val depots = if (trade) runCatching { client.depots() }.getOrNull()?.takeIf { all -> all.all { it.short != null } }?.map { it.id to it.short!! } ?: offered else emptyList()
            val securities = if (trade) emptyList() else runCatching { client.securities() }.getOrDefault(held)
            post { opened.depots = depots; opened.depot = depots.firstOrNull()?.first; opened.securities = securities; opened.security = securities.firstOrNull()?.id; opened.busy = false }
        }
    }
    fun send(form: FinanceForm, done: () -> Unit) {
        if (form.busy) return
        val (body, problem) = if (form.trade) form.tradeBody(lang) else null to null
        val price = if (form.trade) null else Finance.number(form.typed[FinanceWord.PRICE].orEmpty())
        val security = form.security
        form.error = problem ?: if (!form.trade && (price == null || security == null)) FinanceWord.NOT_PRICE.text(lang) else null
        if (form.error != null) return
        form.busy = true
        run {
            try {
                if (body != null) client.addTrade(body) else client.addPrice(security!!, form.day, price!!.toPlainString())
                post { form.busy = false; investments.refusal = null; if (this.form === form) done(); load(investments, fresh = true) }
            } catch (failure: Exception) { post { form.busy = false; form.error = message(failure); refused(failure) } }
        }
    }

    /** What HMFin says is wrong, in its words; otherwise the app's own. */
    private fun message(failure: Exception): String = when (failure) {
        is HttpException -> failure.takeIf { it.status in 400..499 && it.status != 401 }
            ?.let { runCatching { Json.parseToJsonElement(it.responseBody.decodeToString()).jsonObject.word("error") }.getOrNull() }?.takeIf { it.isNotBlank() && it.length <= 300 } ?: otherwise
        is IOException -> FinanceWord.OFFLINE.text(lang)
        else -> otherwise
    }
}
