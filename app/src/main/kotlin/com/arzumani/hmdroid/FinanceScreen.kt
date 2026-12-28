package com.arzumani.hmdroid

import android.app.AlertDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arzumani.hmdroid.sdk.*
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** HMFin opens on Accounts and Investments as its web does (docs/architecture.md). */
@Composable internal fun FinanceScreen(model: NativeViewsModel, finance: FinanceModel, palette: NativePalette, modifier: Modifier,
    /** Under the shared bars: what they cover. The range is in their options then. */ room: PaddingValues? = null) = Box(modifier.fillMaxWidth()) {
    when (model.page.pane) {
        "fin-range" -> RangePicker(model, finance, model.financeBoard, palette)
        "fin-form" -> finance.form?.let { FormPage(model, finance, it, palette) }
        "fin-bookings" -> Bookings(model, palette)
        else -> if (finance.supported == null && model.financeBoard.error == null) Box(Modifier.padding(room ?: PaddingValues())) { Working() } else FinancePage(model, finance, model.financeBoard, palette, room)
    }
}
@Composable private fun Working() = androidx.compose.ui.viewinterop.AndroidView(factory = { android.widget.ProgressBar(it, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } },
    modifier = Modifier.fillMaxWidth().height(4.dp))

/** The order both pages share: range, chips, then what the page has. */
@Composable private fun FinancePage(model: NativeViewsModel, finance: FinanceModel, board: FinanceBoard, palette: NativePalette, room: PaddingValues?) {
    fun word(word: FinanceWord) = word.text(finance.lang)
    key(board.page) {
        Column(Modifier.fillMaxSize().verticalScroll(board.scroll).pointerInput(board) { detectTapGestures { board.cross = null } }
            .then(if (room == null) Modifier else Modifier.padding(room).padding(horizontal = 16.dp, vertical = 12.dp)), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (room == null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Step("‹", word(FinanceWord.EARLIER), palette) { finance.range(board, board.range.moved(-1, YearMonth.now())) }
                    Figure(board.range.label(finance.lang) + " ⌄", palette.text, Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = word(FinanceWord.RANGE)) { model.financePush("fin-range") }
                        .semantics { contentDescription = word(FinanceWord.RANGE) + ": " + board.range.label(finance.lang) }.heightIn(min = 48.dp).wrapContentHeight(), 17.sp, bold = true, align = TextAlign.Center)
                    Step("›", word(FinanceWord.LATER), palette) { finance.range(board, board.range.moved(1, YearMonth.now())) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { board.offered.forEach { Chip(it, palette) { finance.press(board, it) } } }
            }
            if (board.loading) Working()
            board.error?.let { Figure(it, palette.bad); NativeButton(word(FinanceWord.RETRY), null, palette) { finance.load(board, fresh = true) } }
            board.refusal?.let { Figure(it, palette.bad) }
            if (board.drawn) { if (board.page == FinanceClient.Page.ACCOUNTS) Accounts(model, finance, board, palette) else Investments(model, finance, board, palette) }
        }
    }
}
@Composable private fun Step(sign: String, label: String, palette: NativePalette, enabled: Boolean = true, action: () -> Unit) =
    Box(Modifier.size(48.dp).clickable(enabled = enabled, role = Role.Button, onClick = action).semantics(mergeDescendants = true) { contentDescription = label }, contentAlignment = Alignment.Center) {
        Figure(sign, if (enabled) palette.accent else palette.border, Modifier.clearAndSetSemantics {}, 26.sp)
    }
@Composable private fun Chip(account: Finance.Account, palette: NativePalette, press: () -> Unit) =
    Box(Modifier.border(1.dp, if (account.shown) palette.accent else palette.border, RoundedCornerShape(8.dp)).background(if (account.shown) palette.raised else palette.background, RoundedCornerShape(8.dp))
        .clickable(role = Role.Checkbox, onClick = press).semantics(mergeDescendants = true) { contentDescription = account.short; selected = account.shown }.heightIn(min = 48.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Figure(account.short, if (account.shown) palette.text else palette.muted, size = 14.sp, struck = !account.shown)
    }
@Composable private fun Section(title: String, palette: NativePalette, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Figure(title, palette.text, Modifier.semantics { heading() }, 20.sp, bold = true); content()
}
@Composable private fun Note(text: String, palette: NativePalette) = Figure(text, palette.muted, size = 14.sp)
/** A name and its amount, with facts under them; an amount that is not known stays empty. */
@Composable private fun Entry(title: String, amount: String?, facts: List<List<String>>, palette: NativePalette, open: (() -> Unit)? = null, extra: @Composable ColumnScope.() -> Unit = {}) =
    Column((if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier).fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Figure(title, palette.text, Modifier.padding(end = 8.dp)); if (amount != null) Figure(amount, palette.text)
        }
        facts.map { line -> line.filter(String::isNotEmpty).joinToString(" · ") }.filter(String::isNotEmpty).forEach { Note(it, palette) }
        extra()
    }

@Composable private fun Accounts(model: NativeViewsModel, finance: FinanceModel, board: FinanceBoard, palette: NativePalette) {
    val lang = finance.lang; fun word(word: FinanceWord) = word.text(lang)
    fun bookings(from: YearMonth, to: YearMonth, way: String, group: String?, title: String) = model.financeBookings(from, to, board.offered.filter { it.shown }.map { it.id }, way, group, title)
    Section(word(FinanceWord.BALANCES), palette) { board.lines?.let { FinanceLines(it, word(FinanceWord.BALANCE_WHAT), board, lang, palette) } ?: Note(word(FinanceWord.BALANCE_EMPTY), palette) }
    Section(word(FinanceWord.IN_AND_OUT), palette) {
        board.flow?.let { flow -> FinanceBars(flow, board, lang, palette) { bar, way -> bookings(bar.from, bar.to, way, null, word(if (way == "in") FinanceWord.MONEY_IN else FinanceWord.MONEY_OUT) + ", " + bar.name) } }
            ?: Note(word(FinanceWord.FLOW_EMPTY), palette)
    }
    Section(word(FinanceWord.OUT_PER_GROUP), palette) {
        if (board.groups.isEmpty()) Note(word(FinanceWord.GROUPS_EMPTY), palette)
        board.groups.forEach { group ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { bookings(board.range.lo, board.range.hi, "out", group.id, FinanceWord.GROUP.text(lang, "name" to group.name)) }
                .semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Figure(group.name, palette.text, Modifier.padding(end = 8.dp)); Figure(Finance.money(group.cents), palette.text) }
                Box(Modifier.fillMaxWidth((group.cents.toFloat() / maxOf(board.groups[0].cents, 1)).coerceIn(.01f, 1f)).height(6.dp).background(palette.tone(group.tone), RoundedCornerShape(2.dp)))
            }
        }
    }
    if (board.watch.isNotEmpty()) Section(word(FinanceWord.WATCH), palette) {
        board.watch.take(3).forEach { item -> Entry(model.financeTitle("watch", item), null, listOf(listOf(Finance.day(item.word("published"))?.let(Finance::text).orEmpty())), palette, { model.financeOpen("watch", item.word("id")!!) }) }
        NativeButton(word(FinanceWord.ALL), null, palette, !model.busy) { model.kind("watch", pushed = true) }
    }
    if (board.needs.isNotEmpty()) Section(word(FinanceWord.NEEDS), palette) {
        board.needs.forEach { need ->
            val page = need.page(finance.client.base)
            // A paper is accepted on HMFin's own page, so an item opens that; statements are native.
            Entry(need.text + if (need.opensInvestments || page != null) " ›" else "", null, emptyList(), palette,
                if (need.opensInvestments) ({ model.financeTab("fin-investments") }) else if (page != null) ({ model.financeWeb(page) }) else null)
        }
    }
    if (model.has("document")) FinanceFold("recent", word(FinanceWord.RECENT), board.documents.size.toString(), board, palette) {
        if (board.documents.isEmpty()) Note(word(FinanceWord.RECENT_EMPTY), palette)
        board.documents.forEach { item ->
            val state = item.word("state")?.takeIf { it != "accepted" }
            Entry(model.financeTitle("document", item), null, listOf(listOf(item.word("type").orEmpty().shown(), Finance.day(item.word("date"))?.let(Finance::text).orEmpty(), amount(item).orEmpty())), palette, { model.financeOpen("document", item.word("id")!!) }) {
                if (state != null) Figure(state.shown(), if (state == "failed") palette.bad else palette.accent, size = 14.sp, bold = true)
            }
        }
    }
    board.completeness?.takeIf { it.accounts.isNotEmpty() }?.let { all ->
        FinanceFold("completeness", word(FinanceWord.COMPLETENESS), all.missing.toString(), board, palette, attention = if (all.missing > 0) word(FinanceWord.MISSING) else null) {
            Note(word(FinanceWord.COMPLETENESS_NOTE), palette)
            all.accounts.filter { it.years.isNotEmpty() }.forEach { Years(it, lang, palette) }
        }
    }
}
private fun String.shown() = replaceFirstChar(Char::uppercase)
/** A booking's or document's own amount, in its own currency: nothing is converted. */
private fun amount(item: JsonObject): String? = (item["amount"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBigDecimalOrNull()
    ?.let { Finance.money(it.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_EVEN).toLong(), item.word("currency")?.ifEmpty { null } ?: "EUR") }

/** One account's months, a year at a time: the latest in view, the others a swipe or a step away. */
@Composable private fun Years(row: Finance.Coverage, lang: String, palette: NativePalette) {
    val pager = rememberPagerState(row.years.lastIndex) { row.years.size }; val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Figure(row.short, palette.text, bold = true); row.roleWord?.let { Note(it.text(lang), palette) } }
            Step("‹", FinanceWord.YEAR_BEFORE.text(lang) + ", " + row.short, palette, pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
            Step("›", FinanceWord.YEAR_AFTER.text(lang) + ", " + row.short, palette, pager.currentPage < row.years.lastIndex) { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }
        }
        val density = LocalDensity.current
        // Twelve letters in a row have no room to grow; the names are spoken in full.
        CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.2f))) {
            HorizontalPager(pager) { index ->
                val year = row.years[index]
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Note(year.toString(), palette)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (1..12).forEach { number ->
                            val month = YearMonth.of(year, number); val word = row.word(month)
                            Box(Modifier.weight(1f).widthIn(max = 36.dp).aspectRatio(1f).background(when (word) { FinanceWord.COMPLETE -> palette.good; FinanceWord.MISSING -> palette.bad; else -> palette.border }, CircleShape)
                                .clearAndSetSemantics { contentDescription = Finance.title(month, lang) + ": " + word.text(lang) }, contentAlignment = Alignment.Center) {
                                Figure(Finance.monthNames(lang)[number - 1].take(1), if (word == FinanceWord.NOT_COUNTED) palette.text else palette.background, size = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Investments(model: NativeViewsModel, finance: FinanceModel, board: FinanceBoard, palette: NativePalette) {
    val lang = finance.lang; val context = LocalContext.current; val names = board.names
    fun word(word: FinanceWord, vararg values: Pair<String, String>) = word.text(lang, *values)
    fun units(micro: Long) = word(FinanceWord.UNITS, "qty" to Finance.units(micro))
    fun day(iso: String?) = Finance.day(iso)?.let(Finance::text).orEmpty()
    fun kind(kind: String) = FinanceForm.kinds.firstOrNull { it.first == kind }?.let { word(it.second) } ?: kind
    Section(word(FinanceWord.VALUE), palette) {
        board.lines?.let { FinanceLines(it, word(FinanceWord.VALUE), board, lang, palette) } ?: Note(word(FinanceWord.NO_VALUE), palette)
        board.portfolio?.unpriced?.takeIf { it.isNotEmpty() }?.let { Note(word(FinanceWord.UNPRICED, "names" to it.joinToString(", ")), palette) }
    }
    val portfolio = board.portfolio ?: return
    Section(word(FinanceWord.HELD), palette) {
        if (portfolio.held.isEmpty()) Note(word(FinanceWord.NOTHING_HELD), palette)
        portfolio.held.forEach { h ->
            val source = when (h.priceSource) { "statement" -> word(FinanceWord.FROM_STATEMENT); "trade" -> word(FinanceWord.FROM_TRADE); "manual" -> word(FinanceWord.FROM_HAND); "exchange" -> word(FinanceWord.FROM_EXCHANGE); else -> h.priceSource.orEmpty() }
            val price = h.priceE4?.let { word(FinanceWord.PRICE_ON, "price" to Finance.price(it, h.currency), "day" to day(h.priceOn), "source" to source) } ?: word(FinanceWord.NO_PRICE_YET)
            Entry(h.name, h.value?.let { Finance.money(it, h.currency) }, listOf(listOf(units(h.micro), h.isin ?: word(FinanceWord.NO_ISIN), names[h.account] ?: h.accountName.orEmpty()),
                listOf(price, h.gain?.let { word(FinanceWord.GAIN_OF, "gain" to Finance.money(it, h.currency, plus = true)) }.orEmpty())), palette)
        }
    }
    if (portfolio.awards.isNotEmpty()) Section(word(FinanceWord.AWARDS), palette) {
        Note(word(FinanceWord.AWARDS_NOTE), palette)
        portfolio.awards.forEach { a -> Entry(a.name, a.value?.let { Finance.money(it) }, listOf(listOf(units(a.micro), a.vestsOn?.let { word(FinanceWord.VESTS, "day" to day(it)) }.orEmpty(), a.account?.let(names::get) ?: a.accountName)), palette) }
    }
    FinanceFold("shares", word(FinanceWord.SHARES), Finance.money(portfolio.value), board, palette) {
        LaunchedEffect(finance) { finance.readFetch() }
        FigureRow(word(FinanceWord.VALUE), Finance.money(portfolio.value), palette)
        FigureRow(word(FinanceWord.COST), Finance.money(portfolio.cost), palette)
        FigureRow(word(FinanceWord.GAIN), Finance.money(portfolio.value - portfolio.cost, plus = true), palette)
        Note(word(FinanceWord.VALUE_NOTE), palette)
        NativeButton(word(if (finance.fetching) FinanceWord.FETCHING else FinanceWord.FETCH), null, palette, !finance.fetching) { finance.fetchPrices() }
        finance.fetch?.note(lang) { EuropeanFormats.receiptTime(it).orEmpty() }?.let { Note(it, palette) }
    }
    if (portfolio.statements.isNotEmpty()) FinanceFold("statements", word(FinanceWord.STATEMENTS), portfolio.statements.size.toString(), board, palette, attention = if (portfolio.statements.any { !it.ok }) word(FinanceWord.ADDS_NOT_UP) else null) {
        portfolio.statements.forEach { s ->
            Entry(s.name, units(s.closing), listOf(listOf(s.account?.let(names::get).orEmpty(), (if (s.from == null) "" else day(s.from) + " – ") + day(s.to)),
                listOf(word(FinanceWord.STATEMENT_LINE, "open" to Finance.units(s.opening), "plus" to Finance.units(s.plus), "minus" to Finance.units(s.minus)))), palette,
                if (model.has("document")) ({ model.financeOpen("document", s.document.toString()) }) else null) {
                Figure(word(if (s.ok) FinanceWord.ADDS_UP else FinanceWord.ADDS_NOT_UP), if (s.ok) palette.muted else palette.bad, size = 14.sp, bold = !s.ok)
            }
        }
    }
    val years = portfolio.years.filter { it.currency == "EUR" }
    FinanceFold("years", word(FinanceWord.PER_YEAR), years.size.toString(), board, palette) {
        if (years.isEmpty()) Note(word(FinanceWord.NO_TRADE), palette)
        years.forEach { y ->
            Figure(y.year, palette.text, Modifier.padding(top = 8.dp), bold = true)
            FigureRow(word(FinanceWord.REALISED), Finance.money(y.realised, plus = true), palette)
            FigureRow(word(FinanceWord.INCOME), Finance.money(y.dividends + y.interest), palette)
            FigureRow(word(FinanceWord.TAX_WITHHELD), Finance.money(y.tax), palette)
        }
    }
    FinanceFold("trades", word(FinanceWord.TRADES), board.trades.size.toString(), board, palette) {
        board.trades.take(100).forEach { t ->
            val title = kind(t.kind) + " " + t.name
            Entry(title, Finance.money(t.cents), listOf(listOf(day(t.on), if (t.micro == 0L) "" else units(t.micro))), palette)
            if (t.document != null) { if (model.has("document")) NativeButton(word(FinanceWord.FROM_DOCUMENT), null, palette, !model.busy) { model.financeOpen("document", t.document.toString()) } }
            else NativeButton(word(FinanceWord.REMOVE), "del", palette, description = word(FinanceWord.REMOVE) + ": " + title) {
                model.showDialog(AlertDialog.Builder(context).setTitle(word(FinanceWord.REMOVE_QUESTION)).setMessage(title + ", " + day(t.on))
                    .setNegativeButton(word(FinanceWord.CANCEL), null).setPositiveButton(word(FinanceWord.REMOVE)) { _, _ -> finance.remove(t) }.create())
            }
        }
        FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NativeButton(word(FinanceWord.ADD_TRADE), "add", palette) { finance.openForm(true); model.financePush("fin-form") }
            if (portfolio.holdings.isNotEmpty()) NativeButton(word(FinanceWord.ADD_PRICE), "add", palette) { finance.openForm(false); model.financePush("fin-form") }
        }
    }
}

/** The ready ranges, or any From and To as month and year. */
@Composable private fun RangePicker(model: NativeViewsModel, finance: FinanceModel, board: FinanceBoard, palette: NativePalette) {
    val lang = finance.lang; fun word(word: FinanceWord) = word.text(lang)
    val context = LocalContext.current; val now = YearMonth.now()
    var lo by remember { mutableStateOf(board.range.lo) }; var hi by remember { mutableStateOf(board.range.hi) }
    val years = (minOf(board.chips?.since ?: now.year, lo.year, hi.year)..maxOf(now.year, lo.year, hi.year)).toList().reversed()
    fun choose(range: Finance.Range) { model.goBack(); finance.range(board, range) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Finance.Preset.entries.forEach { preset -> NativeButton(preset.word.text(lang), null, palette, active = board.range.preset == preset) { choose(Finance.Range.of(preset, now)) } }
        }
        listOf(Triple(FinanceWord.FROM, lo) { value: YearMonth -> lo = value }, Triple(FinanceWord.TO, hi) { value: YearMonth -> hi = value }).forEach { (name, month, set) ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Figure(word(name), palette.text, Modifier.widthIn(min = 48.dp))
                val months = Finance.monthNames(lang)
                NativeButton(months[month.monthValue - 1], null, palette, description = word(name) + ": " + months[month.monthValue - 1]) { nativeChoice(model, context, word(name), months) { set(month.withMonth(it + 1)) } }
                NativeButton(month.year.toString(), null, palette, description = word(name) + ": " + month.year) { nativeChoice(model, context, word(name), years.map(Int::toString)) { set(month.withYear(years[it])) } }
            }
        }
        val range = Finance.Range.of(lo, hi, now)
        if (range == null) Figure(word(FinanceWord.TOO_LONG), palette.bad)
        NativeButton(word(FinanceWord.APPLY), null, palette, range != null) { range?.let(::choose) }
    }
}

/** The bookings a bar or a group adds up, for the accounts shown. */
@Composable private fun Bookings(model: NativeViewsModel, palette: NativePalette) = LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val page = model.page
    items(page.rows, key = { it.word("id")!! }) { item ->
        Entry(model.financeTitle("txn", item), amount(item), listOf(listOf(Finance.day(item.word("date"))?.let(Finance::text).orEmpty())), palette, { model.financeOpen("txn", item.word("id")!!) })
    }
    if (page.rows.isEmpty() && !model.busy && model.error == null) item { Label(stringResource(R.string.native_empty), palette.muted) }
    if (page.next != null) item { NativeButton(stringResource(R.string.native_more), null, palette, !model.busy) { model.more() } }
}

@Composable private fun FormPage(model: NativeViewsModel, finance: FinanceModel, form: FinanceForm, palette: NativePalette) {
    val lang = finance.lang; fun word(word: FinanceWord) = word.text(lang)
    val context = LocalContext.current; val resources = LocalResources.current; val ready = !form.busy
    @Composable fun Typed(name: FinanceWord, type: String) { Label(word(name), palette.text); NativeTextInput(stringResource(R.string.native_input, word(name)), form.typed[name].orEmpty(), type, palette, ready) { form.typed[name] = it } }
    @Composable fun Day() = NativeButton(word(FinanceWord.DAY) + ": " + Finance.text(form.day), null, palette, ready) { nativeDate(model, context, resources, form.day) { form.day = it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (form.busy) Working()
        if (form.trade) {
            val fresh = word(FinanceWord.NEW_DEPOT_OPTION)
            NativeButton(word(FinanceWord.DEPOT) + ": " + (form.depots.firstOrNull { it.first == form.depot }?.second ?: fresh), null, palette, ready) {
                nativeChoice(model, context, word(FinanceWord.DEPOT), form.depots.map { it.second } + fresh) { form.depot = form.depots.getOrNull(it)?.first }
            }
            if (form.depot == null) { Typed(FinanceWord.NEW_DEPOT, "string"); Typed(FinanceWord.BANK, "string") }
            NativeButton(word(FinanceWord.KIND) + ": " + word(FinanceForm.kinds.first { it.first == form.kind }.second), null, palette, ready) {
                nativeChoice(model, context, word(FinanceWord.KIND), FinanceForm.kinds.map { word(it.second) }) { form.kind = FinanceForm.kinds[it].first }
            }
            Label("ISIN", palette.text); NativeTextInput(stringResource(R.string.native_input, "ISIN"), form.isin, "code", palette, ready) { form.isin = it }
            Typed(FinanceWord.NAME, "string"); Day()
            listOf(FinanceWord.QUANTITY, FinanceWord.AMOUNT, FinanceWord.FEES, FinanceWord.TAX).forEach { Typed(it, "decimal") }
        } else {
            NativeButton(word(FinanceWord.SECURITY) + ": " + form.securities.firstOrNull { it.id == form.security }?.title.orEmpty(), null, palette, ready && form.securities.isNotEmpty()) {
                nativeChoice(model, context, word(FinanceWord.SECURITY), form.securities.map { it.title }) { form.security = form.securities[it].id }
            }
            Day(); Typed(FinanceWord.PRICE, "decimal")
        }
        form.error?.let { Figure(it, palette.bad) }
        Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NativeButton(word(FinanceWord.CANCEL), "close", palette, ready) { model.goBack() }
            NativeButton(word(FinanceWord.ADD), "add", palette, ready) { finance.send(form) { model.financeSent() } }
        }
    }
}
