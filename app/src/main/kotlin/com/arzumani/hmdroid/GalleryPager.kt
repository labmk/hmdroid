package com.arzumani.hmdroid

import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** The rows a gallery has read, with what a long scroll asks of them, each extended by one page and never rebuilt. */
internal class GalleryRows private constructor(val rows: List<JsonObject>, private val index: HashMap<String, Int>, val seen: Set<String>) {
    constructor(rows: List<JsonObject>) : this(rows, HashMap(rows.size * 2), emptySet()) {
        rows.forEachIndexed { at, row -> row.word("id")?.let { index[it] = at } }
    }
    fun position(id: String): Int = index[id] ?: -1
    fun append(page: List<JsonObject>, cursor: String): GalleryRows {
        val fresh = page.filter { row -> row.word("id")?.let { it !in index } == true }.distinctBy { it.word("id") }
        fresh.forEachIndexed { at, row -> index[row.word("id")!!] = rows.size + at }
        return GalleryRows(rows + fresh, index, seen + cursor)
    }
}

/** Runs of neighbouring rows under one date heading. */
internal data class HeadingRun(val key: String?, val start: Int, val end: Int)
internal fun headingRuns(rows: List<JsonObject>, key: (JsonObject) -> String?): List<HeadingRun> = buildList {
    if (rows.isEmpty()) return@buildList
    var start = 0; var current = key(rows[0])
    for (at in 1..rows.size) {
        val next = if (at < rows.size) key(rows[at]) else null
        if (at == rows.size || next != current) { add(HeadingRun(current, start, at)); start = at; current = next }
    }
}

/**
 * The one owner of a gallery's metadata reads. A newer read, or [cancel], makes every earlier answer obsolete.
 * All state is read and written on the thread [post] runs on. [changed] is called there after each change.
 */
internal class GalleryPager(private val executor: ExecutorService, private val post: (() -> Unit) -> Unit, private val changed: () -> Unit) {
    data class Query(val kind: String, val parameters: Map<String, String>, val filters: Map<String, String>)
    sealed interface Outcome {
        data class Rows(val rows: GalleryRows, val next: String?) : Outcome
        /** The server named a cursor it had already answered, or a page without anything new. */
        data class Repeated(val rows: GalleryRows) : Outcome
        data class Failed(val failure: Throwable) : Outcome
    }

    var reading = false; private set
    /** Where a transient failure stopped. An explicit refresh forgets it. */
    var failedCursor: String? = null; private set
    private var revision = 0L
    private var running: Future<*>? = null

    fun cancel() {
        revision++
        running?.cancel(true); running = null
        if (reading || failedCursor != null) { reading = false; failedCursor = null; changed() }
    }

    fun first(query: Query, read: (Query, String?) -> JsonObject, done: (Outcome) -> Unit) = start(query, null, null, read, done)
    fun next(query: Query, cursor: String, rows: GalleryRows, read: (Query, String?) -> JsonObject, done: (Outcome) -> Unit) = start(query, cursor, rows, read, done)

    private fun start(query: Query, cursor: String?, held: GalleryRows?, read: (Query, String?) -> JsonObject, done: (Outcome) -> Unit) {
        cancel()
        val stamp = revision
        reading = true; changed()
        running = executor.submit {
            val result = runCatching { read(query, cursor) }
            post {
                if (stamp != revision) return@post
                reading = false; running = null
                val outcome = result.fold({ answer ->
                    val items = answer.objects("items"); val next = answer.word("next")
                    if (cursor == null || held == null) Outcome.Rows(GalleryRows(items), next)
                    else held.append(items, cursor).let { rows ->
                        if (next != null && (next in rows.seen || rows.rows.size == held.rows.size)) Outcome.Repeated(rows) else Outcome.Rows(rows, next)
                    }
                }, { failure -> failedCursor = cursor; Outcome.Failed(failure) })
                done(outcome); changed()
            }
        }
    }
}
