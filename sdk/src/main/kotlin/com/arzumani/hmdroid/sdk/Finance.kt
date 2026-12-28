package com.arzumani.hmdroid.sdk

import java.math.BigDecimal
import java.net.URI
import java.text.DecimalFormat
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Currency
import java.util.Locale
import kotlinx.serialization.json.*

/**
 * HMFin's Accounts and Investments (hmdroid#97): the range, the series and what a chart draws from
 * them. The arithmetic is hmfin/web.py's, so the phone and the web show the same ticks, bars and
 * labels for the same range. Amounts are cents with their sign; nothing is converted.
 */
object Finance {
    fun day(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
    fun month(text: String?): YearMonth? = text?.let { runCatching { YearMonth.parse(it.take(7)) }.getOrNull() }
    /** Day first, as every date the household reads. */
    fun text(day: LocalDate) = "%02d.%02d.%04d".format(Locale.ROOT, day.dayOfMonth, day.monthValue, day.year)

    private val english = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val german = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")
    private val russian = listOf("Январь", "Февраль", "Март", "Апрель", "Май", "Июнь", "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь")
    fun monthNames(lang: String) = when (lang) { "de" -> german; "ru" -> russian; else -> english }
    fun title(month: YearMonth, lang: String) = monthNames(lang)[month.monthValue - 1] + " " + month.year
    /** The three letters an axis has room for. */
    private fun short(month: YearMonth, lang: String) = monthNames(lang)[month.monthValue - 1].take(3)
    /** How many months `lo..hi` has. */
    fun count(lo: YearMonth, hi: YearMonth) = ChronoUnit.MONTHS.between(lo, hi).toInt() + 1

    enum class Preset(val word: FinanceWord) {
        MONTH(FinanceWord.MONTH), LAST_MONTH(FinanceWord.LAST_MONTH), MONTHS3(FinanceWord.MONTHS3), MONTHS6(FinanceWord.MONTHS6),
        MONTHS12(FinanceWord.MONTHS12), YEAR(FinanceWord.YEAR), LAST_YEAR(FinanceWord.LAST_YEAR), YEARS3(FinanceWord.YEARS3),
        YEARS5(FinanceWord.YEARS5), YEARS10(FinanceWord.YEARS10);

        fun months(now: YearMonth): Pair<YearMonth, YearMonth> = when (this) {
            MONTH -> now to now
            LAST_MONTH -> now.minusMonths(1) to now.minusMonths(1)
            MONTHS3 -> now.minusMonths(2) to now
            MONTHS6 -> now.minusMonths(5) to now
            MONTHS12 -> now.minusMonths(11) to now
            YEAR -> YearMonth.of(now.year, 1) to YearMonth.of(now.year, 12)
            LAST_YEAR -> YearMonth.of(now.year - 1, 1) to YearMonth.of(now.year - 1, 12)
            YEARS3 -> now.minusMonths(35) to now
            YEARS5 -> now.minusMonths(59) to now
            YEARS10 -> now.minusMonths(119) to now
        }
    }

    /** The months both pages show. A From and To that a preset covers is that preset. */
    data class Range(val lo: YearMonth, val hi: YearMonth, val preset: Preset?) {
        val months: List<YearMonth> get() = List(count(lo, hi)) { lo.plusMonths(it.toLong()) }

        /** ‹ and ›: the range before or after this one, of the same length. */
        fun moved(by: Int, now: YearMonth): Range {
            val n = count(lo, hi).toLong() * by
            return of(lo.plusMonths(n), hi.plusMonths(n), now) ?: this
        }

        /** The first and last day asked for: a range that runs into the future ends today. */
        fun days(today: LocalDate): Pair<LocalDate, LocalDate> = lo.atDay(1).let { it to maxOf(minOf(hi.atEndOfMonth(), today), it) }

        /** One month by its name, a longer preset by its own, anything else from month to month. */
        fun label(lang: String): String = when {
            lo == hi -> title(lo, lang)
            preset != null -> preset.word.text(lang)
            else -> FinanceWord.SPAN.text(lang, "a" to title(lo, lang), "b" to title(hi, lang))
        }

        companion object {
            /** `store.SPAN_MAX`: the most months one range may cover. */
            const val LONGEST = 360
            fun of(preset: Preset, now: YearMonth) = preset.months(now).let { (lo, hi) -> Range(lo, hi, preset) }
            /** Either order; null when it is longer than HMFin answers. */
            fun of(a: YearMonth, b: YearMonth, now: YearMonth): Range? {
                val lo = minOf(a, b); val hi = maxOf(a, b)
                if (count(lo, hi) > LONGEST) return null
                return Range(lo, hi, Preset.entries.firstOrNull { it.months(now) == lo to hi })
            }
        }
    }

    // What the routes answer.

    /** [short] is the chip's text, built by HMFin. Only Accounts says [bookings]: a chip stands for an account with some. */
    data class Account(val id: Long, val short: String, val name: String, val kind: String?, val bookings: Boolean?, val shown: Boolean)
    /** [since] is the year the range picker's years start at. */
    data class Accounts(val accounts: List<Account>, val since: Int)
    data class Point(val period: String, val cents: Long)
    /** [gaps] holds the first and last day of each stretch no statement covers. */
    data class Line(val key: String, val name: String?, val account: Long?, val currency: String, val points: List<Point>, val gaps: List<Pair<String, String>>)
    data class Series(val from: String, val to: String, val lines: List<Line>) {
        /** The charts are in euro, as on the web. */
        val euro get() = lines.filter { it.currency == "EUR" }
    }

    data class Need(val id: String, val text: String, val url: String?) {
        /** Its address under HMFin's [base]; null for none, and for one that leaves this HMC. */
        fun page(base: URI): URI? {
            if (url.isNullOrEmpty()) return null
            val root = if (base.toString().endsWith("/")) base else URI("$base/")
            val page = runCatching { root.resolve(url) }.getOrNull() ?: return null
            return page.takeIf { it.scheme == base.scheme && it.host == base.host && it.port == base.port && it.userInfo == null }
        }
        /** Statements are a fold of the native Investments. */
        val opensInvestments get() = url?.substringBefore('#') == "portfolio"
    }

    /** Which months an account's accepted statements cover (2.35.0). */
    data class Coverage(val id: Long, val short: String, val role: String, val years: List<Int>, val months: Map<String, String>) {
        /** A month outside the account's first to this one is not counted. */
        fun word(month: YearMonth) = when (months[month.toString()]) { "ok" -> FinanceWord.COMPLETE; "gap" -> FinanceWord.MISSING; else -> FinanceWord.NOT_COUNTED }
        val roleWord get() = when (role) { "spending" -> FinanceWord.ROLE_SPENDING; "credit" -> FinanceWord.ROLE_CREDIT; "investment" -> FinanceWord.ROLE_INVESTMENT; else -> null }
    }
    /** [missing] counts the months with a day no statement covers, over all accounts. */
    data class Completeness(val accounts: List<Coverage>, val missing: Long)

    data class Depot(val id: Long, val short: String?, val name: String)
    data class Security(val id: Long, val isin: String?, val name: String) { val title get() = name + if (isin.isNullOrEmpty()) "" else " ($isin)" }
    data class Holding(val account: Long, val accountName: String?, val security: Long, val isin: String?, val name: String, val currency: String,
        val micro: Long, val priceE4: Long?, val priceOn: String?, val priceSource: String?, val value: Long?, val gain: Long?)
    data class Award(val name: String, val account: Long?, val accountName: String, val micro: Long, val vestsOn: String?, val value: Long?)
    data class Statement(val document: Long, val account: Long?, val name: String, val from: String?, val to: String,
        val opening: Long, val plus: Long, val minus: Long, val closing: Long, val ok: Boolean)
    data class Year(val year: String, val currency: String, val realised: Long, val dividends: Long, val interest: Long, val tax: Long)
    data class Portfolio(val holdings: List<Holding>, val years: List<Year>, val value: Long, val cost: Long, val unpriced: List<String>,
        val awards: List<Award>, val statements: List<Statement>) {
        /** A share sold in full keeps its trades and is no longer held. */
        val held get() = holdings.filter { it.micro != 0L }
    }
    /** [document] is the paper the trade was read from; only one typed in can be removed. */
    data class Trade(val id: Long, val kind: String, val name: String, val on: String, val micro: Long, val cents: Long, val document: Long?)
    /** [at] is null before the first fetch ended. */
    data class Fetch(val running: Boolean, val at: Double?, val held: Long, val pricedOn: List<String>, val failed: List<String>) {
        /** [dateTime] writes seconds since 1970 as the app writes a time. */
        fun note(lang: String, dateTime: (Long) -> String): String? {
            val ended = at ?: return null
            val day = day(pricedOn.maxOrNull())?.let { FinanceWord.FETCH_DAY.text(lang, "day" to text(it)) }.orEmpty()
            return FinanceWord.FETCH_NOTE.text(lang, "when" to dateTime(ended.toLong()), "priced" to pricedOn.size.toString(), "held" to held.toString()) + day +
                if (failed.isEmpty()) "." else FinanceWord.FETCH_BAD.text(lang, "venues" to failed.joinToString(", "))
        }
    }

    // Figures.

    /** Units are kept in millionths: `12.5`, without trailing zeros. */
    fun units(micro: Long, locale: Locale = Locale.getDefault()): String =
        NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 0; maximumFractionDigits = 6 }.format(BigDecimal.valueOf(micro, 6))
    fun money(cents: Long, currency: String = "EUR", plus: Boolean = false, locale: Locale = Locale.getDefault()): String {
        val text = currency(currency, locale, 2).format(BigDecimal.valueOf(cents, 2))
        return if (plus && cents > 0) "+$text" else text
    }
    /** A price per unit has two to four decimals. */
    fun price(e4: Long, currency: String = "EUR", locale: Locale = Locale.getDefault()): String = currency(currency, locale, 4).format(BigDecimal.valueOf(e4, 4))
    /** Whole euros beside a gridline. */
    fun axis(cents: Long, locale: Locale = Locale.getDefault()): String = NumberFormat.getIntegerInstance(locale).format(cents / 100)
    private fun currency(code: String, locale: Locale, most: Int) = (NumberFormat.getCurrencyInstance(locale) as DecimalFormat).apply {
        runCatching { currency = Currency.getInstance(code) }.onFailure { decimalFormatSymbols = decimalFormatSymbols.apply { currencySymbol = "$code " } }
        minimumFractionDigits = 2; maximumFractionDigits = most
    }

    /** A number typed "1500", "1.500,00" or "1500.00", as HMFin's own forms read it; null for anything else. */
    fun number(typed: String): BigDecimal? {
        var text = typed.filterNot { it.isWhitespace() }
        if (',' in text) text = text.replace(".", "").replace(',', '.')
        return if (text.matches(Regex("[0-9]{1,12}(\\.[0-9]{0,6})?"))) BigDecimal(text.trimEnd('.')) else null
    }
    /** Euros typed in a form, as cents; null when they have more than two decimals. */
    fun cents(typed: String): Long? = number(typed)?.let { runCatching { it.movePointRight(2).longValueExact() }.getOrNull() }

    /** Twelve characters with their check digit (ISO 6166). */
    fun validIsin(isin: String): Boolean {
        if (!isin.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) return false
        val digits = isin.map { if (it in '0'..'9') it - '0' else it - 'A' + 10 }.joinToString("")
        return digits.reversed().mapIndexed { i, c -> (c - '0').let { if (i % 2 == 1) it * 2 else it } }.sumOf { it / 10 + it % 10 } % 10 == 0
    }

    // Charts.

    /** About three round gridlines in cents across `lo..hi`, zero among them when the range crosses it. */
    fun ticks(lo: Long, hi: Long): List<Long> {
        val span = maxOf(hi - lo, 100L)
        var step = 1L
        while (step * 10 <= span / 3) step *= 10
        listOf(1, 2, 5, 10).firstOrNull { span.toDouble() / (step * it) <= 4 }?.let { step *= it }
        val first = -Math.floorDiv(-lo, step) * step
        return if (first <= hi) (first..hi step step).toList() else emptyList()
    }

    /** The time axis under a line: every third month up to a year; then January as its year with the
     *  quarters (to two years) or July (to three) between; then years alone. */
    fun marks(months: List<YearMonth>, lang: String): List<Pair<YearMonth, String>> {
        val n = months.size
        if (n <= 12) return months.filterIndexed { i, _ -> i % 3 == 0 }.map { it to short(it, lang) }
        val between = if (n <= 24) listOf(4, 7, 10) else if (n <= 36) listOf(7) else emptyList()
        val step = (n + 131) / 132
        return months.mapNotNull { m ->
            if (m.monthValue == 1 && m.year % step == 0) m to m.year.toString() else if (m.monthValue in between) m to short(m, lang) else null
        }
    }

    data class Dot(val day: Int, val cents: Long)
    data class Run(val dotted: Boolean, val points: List<Dot>)
    /** Days count from the chart's first one; [tone] says which of the five tones draws it. */
    class StepLine(val name: String, val tone: Int, val points: List<Dot>, val gaps: List<IntRange>) {
        val last get() = points.lastOrNull()?.cents ?: 0
        /** Before its first figure a line has no value, which is not zero. */
        fun value(day: Int): Long? = points.lastOrNull { it.day <= day }?.cents
        fun open(day: Int) = gaps.any { day in it }
        /** The drawn pieces: dotted where a step touches days no statement covers. */
        fun runs(days: Int): List<Run> {
            val runs = mutableListOf<Pair<Boolean, MutableList<Dot>>>()
            points.forEachIndexed { i, p ->
                val next = points.getOrNull(i + 1); val end = next?.day ?: days
                val dotted = gaps.any { it.first <= end && p.day <= it.last }
                if (runs.lastOrNull()?.first != dotted) runs += dotted to mutableListOf(p)
                runs.last().second += Dot(end, p.cents)
                if (next != null) runs.last().second += next
            }
            return runs.map { Run(it.first, it.second) }
        }
    }

    /** Balances or values as steps: a line keeps its level until its next point. */
    class StepChart private constructor(val from: LocalDate, val days: Int, val lo: Long, val hi: Long, val marks: List<Pair<Int, String>>,
        /** Where a year starts, once the range is longer than one. */
        val years: List<Int>, val lines: List<StepLine>) {
        val ticks = ticks(lo, hi)
        val dotted = lines.any { line -> line.runs(days).any { it.dotted } }
        companion object {
            /** null when no account has a figure in the range. */
            fun of(series: Series, names: Map<Long, String>, lang: String): StepChart? {
                val drawn = series.euro.filter { it.points.isNotEmpty() }
                val start = day(series.from) ?: return null; val end = day(series.to) ?: return null
                if (drawn.isEmpty()) return null
                fun at(day: LocalDate) = ChronoUnit.DAYS.between(start, day).toInt()
                val lines = drawn.mapIndexed { i, l ->
                    StepLine(l.account?.let(names::get) ?: l.name ?: l.key, i % 5, l.points.mapNotNull { p -> day(p.period)?.let { Dot(at(it), p.cents) } },
                        l.gaps.mapNotNull { (a, z) -> val first = day(a); val last = day(z); if (first != null && last != null && first <= last) at(first)..at(last) else null })
                }
                val values = drawn.flatMap { it.points }.map { it.cents }
                val lo = minOf(values.min(), 0L); val top = maxOf(values.max(), 0L)
                val first = YearMonth.from(start)
                val found = marks(List(maxOf(count(first, YearMonth.from(end)), 0)) { first.plusMonths(it.toLong()) }, lang)
                return StepChart(start, maxOf(at(end), 1), lo, if (top > lo) top else lo + 100, found.map { at(it.first.atDay(1)) to it.second },
                    if (at(end) > 366) found.map { it.first }.filter { it.monthValue == 1 && it.atDay(1) > start }.map { at(it.atDay(1)) } else emptyList(), lines)
            }
        }
    }

    enum class Grain { MONTH, QUARTER, YEAR }
    /** [axis] is empty where a label would crowd the next. */
    data class Bar(val name: String, val axis: String, val from: YearMonth, val to: YearMonth, val moneyIn: Long, val moneyOut: Long) { val left get() = moneyIn - moneyOut }
    /** Money in and out as pairs of bars: a month each up to two years, a quarter up to five, a year beyond. */
    class FlowChart private constructor(val grain: Grain, val bars: List<Bar>, val top: Long) {
        val ticks = ticks(0, top)
        companion object {
            /** [peak] is the monthly scale: a month keeps its height whichever range is shown. null when nothing was booked. */
            fun of(series: Series, months: List<YearMonth>, peak: Long, lang: String): FlowChart? {
                if (months.isEmpty()) return null
                val n = months.size
                val grain = if (n <= 24) Grain.MONTH else if (n <= 60) Grain.QUARTER else Grain.YEAR
                val sums = mutableMapOf<Pair<String, YearMonth>, Long>()
                series.euro.forEach { l -> l.points.forEach { p -> month(p.period)?.let { sums.merge(l.key to it, p.cents, Long::plus) } } }
                val groups = months.groupBy { when (grain) { Grain.MONTH -> it.toString(); Grain.QUARTER -> "${it.year} ${(it.monthValue - 1) / 3}"; Grain.YEAR -> it.year.toString() } }.values
                val step = (groups.size + 10) / 11
                val bars = groups.mapIndexed { i, group ->
                    val m = group.first()
                    fun total(key: String) = group.sumOf { sums[key to it] ?: 0L }
                    val (name, axis) = when (grain) {
                        Grain.MONTH -> title(m, lang) to if (n <= 12) short(m, lang) else if (m.monthValue == 1) m.year.toString() else if (m.monthValue % 3 == 1) short(m, lang) else ""
                        Grain.QUARTER -> FinanceWord.QUARTER_OF.text(lang, "q" to ((m.monthValue + 2) / 3).toString(), "y" to m.year.toString()) to if (m.monthValue <= 3) m.year.toString() else ""
                        Grain.YEAR -> m.year.toString() to if (i % step == 0) m.year.toString() else ""
                    }
                    Bar(name, axis, m, group.last(), total("in"), -total("out"))
                }
                val largest = bars.maxOf { maxOf(it.moneyIn, it.moneyOut) }
                return if (largest <= 0) null else FlowChart(grain, bars, if (grain == Grain.MONTH) maxOf(largest, peak) else largest)
            }

            /** The largest month in or out of every month booked, rounded up to half a gridline. */
            fun peak(all: Series): Long {
                val top = all.euro.flatMap { it.points }.maxOfOrNull { Math.abs(it.cents) } ?: 0
                if (top <= 0) return 0
                val step = maxOf((ticks(0, top).getOrNull(1) ?: top) / 2, 1L)
                return (top + step - 1) / step * step
            }
        }
    }

    data class Group(val id: String, val name: String, val cents: Long, val tone: Int)
    /** Money out over the range per budget group, largest first. Names come from HMFin. */
    fun groups(series: Series): List<Group> = series.euro.map { l -> l to -l.points.sumOf { it.cents } }.filter { it.second > 0 }
        .sortedByDescending { it.second }.mapIndexed { i, (l, cents) -> Group(l.key, l.name ?: l.key, cents, i % 5) }
}

/** HMFin's routes behind Accounts and Investments. They are live: nothing here is carried. */
class FinanceClient(private val app: AppClient) {
    enum class Page(val path: String) { ACCOUNTS("api/trends/accounts"), INVESTMENTS("api/invest/accounts") }
    val base: URI get() = app.base

    /** The chips of a page and the first year of its range. 404 on Investments is an HMFin before 2.34.0. */
    fun accounts(page: Page): Finance.Accounts = get(page.path).let { answer ->
        Finance.Accounts(answer.objects("accounts").map {
            Finance.Account(it.whole("id"), it.must("short"), it.must("name"), it.text("kind"), (it["bookings"] as? JsonPrimitive)?.booleanOrNull, it.flag("shown"))
        }, answer.whole("since").toInt())
    }
    /** Shows an account on a page or leaves it out, for this person, on the phone and the web. */
    fun show(page: Page, id: Long, shown: Boolean) { app.request("PUT", "${page.path}/$id", buildJsonObject { put("shown", shown) }) }

    fun series(name: String, from: LocalDate, to: LocalDate, accounts: List<Long>): Finance.Series =
        series(get("api/series/${routeSegment(name)}", mapOf("from" to from.toString(), "to" to to.toString(), "accounts" to list(accounts))))
    fun needs(): List<Finance.Need> = get("api/attention").objects("items").map { Finance.Need(it.must("id"), it.must("text"), it.text("url")) }
    /** null from an HMFin before 2.35.0, which has no such route. */
    fun completeness(): Finance.Completeness? = try {
        get("api/trends/completeness").let { answer -> Finance.Completeness(answer.objects("accounts").map { row ->
            Finance.Coverage(row.whole("id"), row.must("short"), row.must("role"), row.getValue("years").jsonArray.map { it.jsonPrimitive.int },
                row.getValue("months").jsonObject.mapValues { it.value.jsonPrimitive.content })
        }, answer.whole("missing")) }
    } catch (failure: HttpException) { if (failure.status == 404) null else throw failure }
    /** The depots a trade can be added to, whatever the chips leave out. */
    fun depots(): List<Finance.Depot> = get("api/accounts").objects("accounts").filter { it.text("kind") == "depot" }
        .map { Finance.Depot(it.whole("id"), it.text("short"), it.must("name")) }
    /** Every share known, in HMFin's order, to pick one a price is typed for. */
    fun securities(): List<Finance.Security> = get("api/portfolio/securities").objects("securities")
        .map { Finance.Security(it.whole("id"), it.text("isin"), it.must("name")) }
    /** The bookings behind a bar or a group: these filters are HMFin's own (2.34.0) and always live. */
    fun bookings(path: String, from: YearMonth, to: YearMonth, accounts: List<Long>, way: String, group: String?, after: String?): JsonObject =
        get(path, buildMap { put("from", from.toString()); put("to", to.toString()); put("accounts", list(accounts)); put("way", way)
            group?.let { put("group", it) }; after?.let { put("after", it) } })

    fun portfolio(accounts: List<Long>): Finance.Portfolio = get("api/portfolio", mapOf("accounts" to list(accounts))).let { p ->
        Finance.Portfolio(p.objects("holdings").map { Finance.Holding(it.whole("account_id"), it.text("account"), it.whole("security"), it.text("isin"), it.must("name"),
                it.must("currency"), it.whole("quantity_micro"), it.integer("price_e4"), it.text("price_on"), it.text("price_source"), it.integer("value_cents"), it.integer("unrealised_cents")) },
            p.objects("years").map { Finance.Year(it.must("year"), it.must("currency"), it.whole("realised"), it.whole("dividends"), it.whole("interest"), it.whole("tax")) },
            p.whole("value_cents"), p.whole("cost_cents"), p.getValue("unpriced").jsonArray.map { it.jsonPrimitive.content },
            p.objects("awards").map { Finance.Award(it.must("name"), it.integer("account_id"), it.must("account"), it.whole("quantity_micro"), it.text("vests_on"), it.integer("value_cents")) },
            p.objects("statements").map { Finance.Statement(it.whole("document_id"), it.integer("account_id"), it.must("name"), it.text("from"), it.must("to"),
                it.whole("opening_micro"), it.whole("in_micro"), it.whole("out_micro"), it.whole("closing_micro"), it.flag("ok")) })
    }
    fun trades(accounts: List<Long>): List<Finance.Trade> = get("api/portfolio/trades", mapOf("accounts" to list(accounts))).objects("trades")
        .map { Finance.Trade(it.whole("id"), it.must("kind"), it.must("name"), it.must("on_date"), it.whole("quantity_micro"), it.whole("amount_cents"), it.integer("document_id")) }
    fun addTrade(body: JsonObject) { app.request("POST", "api/portfolio/trades", body) }
    fun removeTrade(id: Long) { app.request("DELETE", "api/portfolio/trades/$id") }
    fun addPrice(security: Long, day: LocalDate, price: String) {
        app.request("POST", "api/portfolio/prices", buildJsonObject { put("security", security); put("on_date", day.toString()); put("price", price) })
    }
    fun priceFetch(start: Boolean = false): Finance.Fetch = answer(app.request(if (start) "POST" else "GET", "api/portfolio/prices/fetch")).let { state ->
        val last = state["last"] as? JsonObject
        Finance.Fetch(state.flag("running"), last?.get("at")?.jsonPrimitive?.doubleOrNull, last?.integer("held") ?: 0, last?.objects("priced").orEmpty().map { it.must("on_date") },
            last?.objects("venues").orEmpty().filter { !it.text("error").isNullOrEmpty() }.map { it.must("venue") })
    }

    private fun get(path: String, parameters: Map<String, String> = emptyMap()) = answer(app.request("GET", path, parameters = parameters))
    private fun answer(value: JsonObject?) = value ?: throw ProtocolException("Missing answer")

    companion object {
        /** `accounts` is always sent: an empty list asks for none, and leaving it out would ask for all. */
        internal fun list(ids: List<Long>) = ids.sorted().joinToString(",")
        internal fun series(answer: JsonObject) = Finance.Series(answer.must("from"), answer.must("to"), answer.objects("lines").map { l ->
            Finance.Line(l.must("key"), l.text("name"), l.integer("account"), l.must("currency"),
                l.getValue("points").jsonArray.map { p -> p.jsonArray.let { Finance.Point(it[0].jsonPrimitive.content, it[1].jsonPrimitive.long) } },
                (l["gaps"] as? JsonArray).orEmpty().mapNotNull { g -> (g as? JsonArray)?.takeIf { it.size == 2 }?.let { it[0].jsonPrimitive.content to it[1].jsonPrimitive.content } })
        })
        private fun JsonObject.must(key: String) = text(key) ?: throw ProtocolException("Missing $key")
        private fun JsonObject.whole(key: String) = integer(key) ?: throw ProtocolException("Missing $key")
    }
}
