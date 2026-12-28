package com.arzumani.hmdroid

import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.*

class GalleryPagerTest {
    private val executor = Executors.newFixedThreadPool(2)
    private val posted = LinkedBlockingQueue<() -> Unit>()
    private val pager = GalleryPager(executor, posted::add) {}
    private val query = GalleryPager.Query("photo", emptyMap(), emptyMap())
    @After fun stop() { executor.shutdownNow() }
    private fun settle() { checkNotNull(posted.poll(5, TimeUnit.SECONDS)).invoke() }
    private fun settleAll() { while (true) (posted.poll(400, TimeUnit.MILLISECONDS) ?: return).invoke() }
    private fun rows(range: IntRange) = range.map { buildJsonObject { put("id", "$it"); put("taken", "2026-01-%02d".format(1 + it / 100)) } }
    private fun page(range: IntRange, next: String?) = buildJsonObject { put("items", JsonArray(rows(range))); put("next", next?.let(::JsonPrimitive) ?: JsonNull) }

    @Test fun aFailedPageResumesAtItsCursor() {
        val asked = mutableListOf<String?>(); val outcomes = mutableListOf<GalleryPager.Outcome>()
        var fail = true
        val read = { _: GalleryPager.Query, cursor: String? -> asked += cursor
            when (cursor) { null -> page(1..50, "50"); else -> if (fail) { fail = false; throw java.io.IOException() } else page(51..100, "100") } }
        pager.first(query, read) { outcomes += it }; settle()
        val first = (outcomes.last() as GalleryPager.Outcome.Rows)
        pager.next(query, first.next!!, first.rows, read) { outcomes += it }; assertTrue(pager.reading); settle()
        assertTrue(outcomes.last() is GalleryPager.Outcome.Failed); assertEquals("50", pager.failedCursor)
        pager.next(query, pager.failedCursor!!, first.rows, read) { outcomes += it }; settle()
        val resumed = outcomes.last() as GalleryPager.Outcome.Rows
        assertEquals(100, resumed.rows.rows.size); assertEquals(99, resumed.rows.position("100"))
        assertEquals(listOf(null, "50", "50"), asked); assertNull(pager.failedCursor)
    }

    @Test fun anObsoleteAnswerIsNeverApplied() {
        val release = CountDownLatch(1); val outcomes = mutableListOf<String>()
        pager.first(query, { _, _ -> try { release.await() } catch (_: InterruptedException) {}; page(1..1, null) }) { outcomes += "old" }
        pager.first(query, { _, _ -> page(2..2, null) }) { outcomes += "new" }
        release.countDown(); settleAll()
        assertEquals(listOf("new"), outcomes)
        pager.first(query, { _, _ -> page(3..3, null) }) { outcomes += "cancelled" }
        pager.cancel(); assertFalse(pager.reading); settleAll()
        assertEquals(listOf("new"), outcomes)
    }

    @Test fun repeatedAndEmptyPagesStop() {
        val held = GalleryRows(rows(1..50))
        for (answer in listOf(page(51..60, "50"), page(1..50, "60"), page(1..0, "60"))) {
            var outcome: GalleryPager.Outcome? = null
            pager.next(query, "50", held.let { GalleryRows(it.rows) }, { _, _ -> answer }) { outcome = it }; settle()
            assertTrue("$answer", outcome is GalleryPager.Outcome.Repeated)
        }
    }

    @Test fun headingRunsCoverEveryRowOnce() {
        val all = rows(0..9999); val runs = headingRuns(all) { it.word("taken") }
        assertEquals(100, runs.size); assertEquals(0, runs.first().start); assertEquals(all.size, runs.last().end)
        assertTrue(runs.zipWithNext().all { (a, b) -> a.end == b.start && a.key != b.key })
        assertEquals(emptyList<HeadingRun>(), headingRuns(emptyList()) { it.word("taken") })
    }

    @Test fun anEntryNamedTwiceStandsOnce() {
        fun row(id: String) = kotlinx.serialization.json.buildJsonObject { put("id", kotlinx.serialization.json.JsonPrimitive(id)) }
        org.junit.Assert.assertEquals(listOf("a", "b"), listOf(row("a"), row("b"), row("a")).once().map { it.word("id") })
    }
}
