package com.arzumani.hmdroid.sdk

import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** HMFin's Accounts and Investments. The expected ticks, labels and scales are what hmfin/web.py
 *  gives for the same input, as in hmobile's FinanceTests; every account and amount is invented. */
class FinanceTest {
    private val now = YearMonth.of(2026, 12)
    private fun months(start: String, n: Int) = List(n) { YearMonth.parse(start).plusMonths(it.toLong()) }
    private fun series(json: String) = FinanceClient.series(parseObject(json.toByteArray()))

    @Test fun rangesAndTheirNames() {
        val year = Finance.Range.of(Finance.Preset.MONTHS12, now)
        assertEquals("2026-01", year.lo.toString()); assertEquals("Last 12 months", year.label("en")); assertEquals("Letzte 12 Monate", year.label("de"))
        val before = year.moved(-1, now)
        assertEquals("2025-01" to "2025-12", before.lo.toString() to before.hi.toString()); assertEquals(Finance.Preset.LAST_YEAR, before.preset)
        assertEquals(Finance.Range.of(YearMonth.of(2026, 1), now, now), before.moved(1, now))
        val pinned = Finance.Range.of(YearMonth.of(2025, 5), YearMonth.of(2025, 2), now)!!
        assertNull(pinned.preset); assertEquals("February 2025 to May 2025", pinned.label("en")); assertEquals("Februar 2025 bis Mai 2025", pinned.label("de"))
        assertEquals("2025-06", pinned.moved(1, now).lo.toString())
        assertEquals("December 2026", Finance.Range.of(Finance.Preset.MONTH, now).label("en"))
        assertNotNull(Finance.Range.of(YearMonth.of(1997, 1), now, now)); assertNull(Finance.Range.of(YearMonth.of(1996, 12), now, now))
        val today = LocalDate.of(2026, 12, 24)
        assertEquals(today, Finance.Range.of(Finance.Preset.YEAR, now).days(today).second)
        assertEquals("2025-12-31", Finance.Range.of(Finance.Preset.LAST_YEAR, now).days(today).second.toString())
        Finance.Range.of(YearMonth.of(2027, 2), YearMonth.of(2027, 3), now)!!.days(today).let { assertEquals(it.first, it.second) }
        assertEquals("24.12.2026", Finance.text(today))
    }

    @Test fun gridlinesMatchTheWeb() {
        assertEquals(listOf(0L), Finance.ticks(0, 0))
        assertEquals(listOf(0L, 50_000, 100_000), Finance.ticks(0, 123_456))
        assertEquals(listOf(0L, 100_000, 200_000), Finance.ticks(-50_000, 250_000))
        assertEquals(listOf(-1_000_000L, -500_000, 0), Finance.ticks(-1_234_567, 0))
        assertEquals(listOf(0L, 500_000, 1_000_000), Finance.ticks(0, 1_000_000))
        assertEquals(listOf(0L, 100, 200, 300), Finance.ticks(0, 300))
        assertEquals(listOf(0L, 5_000_000), Finance.ticks(-7, 8_000_000))
    }

    @Test fun timeAxisMatchesTheWeb() {
        fun marks(start: String, n: Int) = Finance.marks(months(start, n), "en").map { "${it.first}:${it.second}" }
        assertEquals(listOf("2026-01:Jan", "2026-04:Apr", "2026-07:Jul", "2026-10:Oct"), marks("2026-01", 12))
        assertEquals(listOf("2025-04:Apr", "2025-07:Jul", "2025-10:Oct", "2026-01:2026", "2026-04:Apr"), marks("2025-03", 15))
        assertEquals(listOf("2024-07:Jul", "2025-01:2025", "2025-07:Jul", "2026-01:2026", "2026-07:Jul"), marks("2024-02", 30))
        assertEquals(listOf("2024-01:2024", "2025-01:2025", "2026-01:2026"), marks("2023-02", 37))
        assertEquals((2001..2025 step 3).map(Int::toString), marks("2000-05", 300).map { it.takeLast(4) })
    }

    @Test fun barsMatchTheWeb() {
        fun bars(start: String, n: Int): Finance.FlowChart {
            val points = months(start, n).joinToString(",") { "[\"$it\", 100]" }
            return Finance.FlowChart.of(series("""{"from":"$start-01","to":"x","lines":[{"key":"in","currency":"EUR","points":[$points]}]}"""), months(start, n), 0, "en")!!
        }
        val month = bars("2025-03", 15)
        assertEquals(Finance.Grain.MONTH, month.grain); assertEquals(listOf("Apr", "Jul", "Oct", "2026", "Apr"), month.bars.map { it.axis }.filter(String::isNotEmpty))
        val quarter = bars("2024-02", 30)
        assertEquals(Finance.Grain.QUARTER, quarter.grain); assertEquals(11, quarter.bars.size)
        assertEquals("Q1 2024" to "Q3 2026", quarter.bars.first().name to quarter.bars.last().name)
        assertEquals(200L to 300L, quarter.bars[0].moneyIn to quarter.bars[1].moneyIn); assertEquals("2024-04", quarter.bars[1].from.toString())
        assertEquals(listOf("2024", "", "", "", "2025", "", "", "", "2026", "", ""), quarter.bars.map { it.axis })
        val year = bars("1997-01", 360)
        assertEquals(30, year.bars.size); assertEquals((1997..2024 step 3).map(Int::toString), year.bars.map { it.axis }.filter(String::isNotEmpty))
    }

    @Test fun monthlyScaleIsTheLargestMonthEver() {
        fun peak(cents: Long) = Finance.FlowChart.peak(series("""{"from":"a","to":"b","lines":[{"key":"out","currency":"EUR","points":[["2026-01",${-cents}]]}]}"""))
        assertEquals(listOf(125_000L, 100, 800_000, 1_250_000), listOf(123_456L, 99, 800_000, 1_000_001).map(::peak))
        val flow = series("""{"from":"2026-11-01","to":"2026-12-24","lines":[
            {"key":"in","currency":"EUR","points":[["2026-11",250000],["2026-12",0]]},{"key":"out","currency":"EUR","points":[["2026-11",-90000],["2026-12",-30050]]},
            {"key":"in","currency":"USD","points":[["2026-11",99999900]]}]}""")
        val chart = Finance.FlowChart.of(flow, months("2026-11", 2), 400_000, "de")!!
        assertEquals(400_000L, chart.top); assertEquals(listOf("November 2026", "Dezember 2026"), chart.bars.map { it.name })
        assertEquals(160_000L, chart.bars[0].left); assertEquals(30_050L, chart.bars[1].moneyOut); assertEquals(-30_050L, chart.bars[1].left)
        assertNull(Finance.FlowChart.of(series("""{"from":"a","to":"b","lines":[]}"""), months("2026-11", 2), 9, "en"))
    }

    @Test fun balanceStepsAndGaps() {
        val c = Finance.StepChart.of(series("""{"from":"2026-01-01","to":"2026-01-31","lines":[
            {"key":"Invented Bank","name":"Bank ..12","account":4,"currency":"EUR","points":[["2026-01-01",10000],["2026-01-11",-5000],["2026-01-21",20000]],"gaps":[["2026-01-12","2026-01-20"]]},
            {"key":"Dollar","account":5,"currency":"USD","points":[["2026-01-01",1]],"gaps":[]},
            {"key":"Late","account":6,"currency":"EUR","points":[["2026-01-15",0]],"gaps":[]}]}"""), mapOf(6L to "Late chip"), "en")!!
        assertEquals(listOf("Bank ..12", "Late chip"), c.lines.map { it.name }); assertEquals(30, c.days); assertEquals(-5000L to 20000L, c.lo to c.hi)
        val bank = c.lines[0]
        assertEquals(listOf(10000L, -5000, 20000), listOf(9, 10, 30).map(bank::value)); assertEquals(listOf(false, true, true, false), listOf(10, 11, 19, 20).map(bank::open))
        assertNull(c.lines[1].value(3)); assertEquals(0L, c.lines[1].value(14))
        val runs = bank.runs(c.days)
        assertEquals(listOf(false, true, false), runs.map { it.dotted }); assertTrue(c.dotted)
        assertEquals(listOf(10000L, 10000, -5000), runs[0].points.map { it.cents }); assertEquals(30, runs[2].points.last().day)
        assertEquals(listOf("Jan"), c.marks.map { it.second }); assertTrue(c.years.isEmpty())
    }

    @Test fun groupsLargestFirstWithTheirServerNames() {
        val s = series("""{"from":"a","to":"b","lines":[{"key":"taxes","name":"Taxes","currency":"EUR","points":[["2026-01",-100],["2026-02",-50]]},
            {"key":"other","name":"Everything else","currency":"EUR","points":[["2026-01",-900]]},{"key":"back","currency":"EUR","points":[["2026-01",70]]}]}""")
        assertEquals(listOf("Everything else" to 900L, "Taxes" to 150L), Finance.groups(s).map { it.name to it.cents })
    }

    @Test fun typedFigures() {
        assertEquals(listOf<Long?>(150_000, 150_000, 150_050, 150), listOf("1500", "1.500,00", "1500.5", "1.500").map(Finance::cents))
        assertTrue(listOf("12,345", "-3", "", "abc").all { Finance.cents(it) == null })
        assertEquals("0.000001", Finance.number("0,000001")!!.toPlainString())
        assertTrue(Finance.validIsin("US0378331005")); assertFalse(Finance.validIsin("US0378331006")); assertFalse(Finance.validIsin("US03"))
        val en = Locale.UK
        assertEquals("12.5" to "3", Finance.units(12_500_000, en) to Finance.units(3_000_000, en))
        assertEquals("-€1,234.56", Finance.money(-123_456, locale = en)); assertEquals("+€0.05", Finance.money(5, plus = true, locale = en))
        assertEquals("€101.2345", Finance.price(1_012_345, locale = en)); assertEquals("50,000", Finance.axis(5_000_000, en))
    }

    @Test fun completenessPerMonth() {
        val row = Finance.Coverage(4, "House", "spending", listOf(2024, 2025), mapOf("2024-12" to "ok", "2025-01" to "gap"))
        assertEquals(listOf(FinanceWord.NOT_COUNTED, FinanceWord.COMPLETE, FinanceWord.MISSING), months("2024-11", 3).map(row::word))
        assertEquals(FinanceWord.ROLE_SPENDING, row.roleWord)
    }

    @Test fun needOpensOnlyThisHmc() {
        val base = URI("https://hmc.example/hmfin")
        fun page(url: String?) = Finance.Need("a", "b", url).page(base)?.toString()
        assertEquals("https://hmc.example/hmfin/documents/7", page("documents/7"))
        assertEquals("https://hmc.example/hmfin/search?from=2026-01&group=home", page("search?from=2026-01&group=home"))
        assertEquals("https://hmc.example/_hmc/registry/hmfin/menu/securities", page("/_hmc/registry/hmfin/menu/securities"))
        assertTrue(listOf("//elsewhere.example/a", "https://elsewhere.example", "https://hmc.example@elsewhere.example/", "javascript:alert(1)", null, "").all { page(it) == null })
        assertTrue(Finance.Need("a", "b", "portfolio#statements").opensInvestments); assertFalse(Finance.Need("a", "b", "documents/7").opensInvestments)
    }

    @Test fun wordsAndAccountLists() {
        FinanceWord.entries.forEach { assertTrue(listOf("en", "de", "ru").all { lang -> it.text(lang).isNotEmpty() }) }
        assertEquals("3 Stück", FinanceWord.UNITS.text("de", "qty" to "3"))
        assertEquals("Группа: Дом", FinanceWord.GROUP.text("ru", "name" to "Дом")); assertEquals("Май 2026", Finance.title(YearMonth.of(2026, 5), "ru"))
        assertEquals("", FinanceClient.list(emptyList())); assertEquals("2,11", FinanceClient.list(listOf(11, 2)))
    }

    @Test fun fetchNoteNamesWhatWasNotReached() {
        assertNull(Finance.Fetch(true, null, 0, emptyList(), emptyList()).note("en") { "" })
        assertEquals("Last fetch then: 1 of 2 held securities priced, trading day 23.12.2026. Not reached: Xetra.",
            Finance.Fetch(false, 5.0, 2, listOf("2026-12-23"), listOf("Xetra")).note("en") { "then" })
    }
}
