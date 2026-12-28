package com.arzumani.hmdroid

import android.database.sqlite.SQLiteDatabase
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What of the device's own photo library this app may see now. Null when it cannot see all of it. */
internal interface PhotoLibrary {
    /** Changes when ids may mean something else: another volume, a rebuilt database, another permission. */
    fun continuity(): String?
    /** Every photo and video that is neither pending nor in the system trash. */
    fun present(): Set<String>
    fun favourites(): Set<String>
    /** Whether the bytes of [media] are still exactly those that were uploaded. */
    fun matches(media: String, sha: String, bytes: Long): Boolean
}

internal enum class PhotoRunKind(val word: String) { SYNC("sync"), FORCE("force"), CHECK("check") }
internal data class PhotoCleanup(val owner: String, val media: List<DeviceDeleteProof>, val bytes: Long)

/**
 * This device's part of the account's photo policy: deletes seen here go to HMFoto's bin, deletes made in HMFoto
 * are offered here, and originals HMFoto has proved may free space. It acts only on receipts of its own uploads,
 * and only while it can see the whole library; whenever it cannot, it starts from a new baseline and deletes nothing.
 */
internal class PhotoLibrarySync(private val db: SQLiteDatabase, private val library: PhotoLibrary, private val now: () -> Instant = Instant::now) {
    init {
        for (table in listOf(
            // Uploaded originals last seen in the library; one missing from it later was deleted on this device.
            "board_present(owner TEXT NOT NULL, media TEXT NOT NULL, PRIMARY KEY(owner,media))",
            "board_baseline(owner TEXT PRIMARY KEY, mark TEXT NOT NULL)",
            // Originals this app itself took away. Their absence is never the person's delete.
            // While the system still asks the person they are only `asked`, and seeing them present means nothing yet.
            "board_removed(owner TEXT NOT NULL, media TEXT NOT NULL, asked INTEGER NOT NULL, PRIMARY KEY(owner,media))",
            "board_gone(owner TEXT NOT NULL, item TEXT NOT NULL, media TEXT NOT NULL, sha TEXT NOT NULL, seen TEXT NOT NULL, PRIMARY KEY(owner,item))",
            // The exact batch and its key are kept before it is sent, so a lost answer is asked for again, not repeated.
            "board_batch(owner TEXT PRIMARY KEY, id TEXT NOT NULL, revision INTEGER NOT NULL, confirmed INTEGER NOT NULL, items TEXT NOT NULL)",
            "board_feed(owner TEXT PRIMARY KEY, since TEXT NOT NULL, cursor TEXT)",
            "board_delete(owner TEXT NOT NULL, request INTEGER NOT NULL, media TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(owner,request))",
            "board_run(owner TEXT PRIMARY KEY, uploaded INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, freed INTEGER NOT NULL DEFAULT 0, freed_bytes INTEGER NOT NULL DEFAULT 0, failed INTEGER NOT NULL DEFAULT 0)"
        )) db.execSQL("CREATE TABLE IF NOT EXISTS $table")
        db.execSQL("UPDATE board_removed SET asked=0") // A question does not outlive its process.
    }

    private data class Original(val item: String, val media: String, val sha: String, val bytes: Long)
    private fun originals(owner: String): List<Original> = db.rawQuery("SELECT item,media,sha,bytes FROM hmf_original WHERE owner=?", arrayOf(owner)).use {
        buildList { while (it.moveToNext()) add(Original(it.getString(0), it.getString(1), it.getString(2), it.getLong(3))) }
    }
    private fun media(table: String, owner: String): Set<String> = db.rawQuery("SELECT media FROM $table WHERE owner=?", arrayOf(owner)).use {
        buildSet { while (it.moveToNext()) add(it.getString(0)) }
    }
    private fun forget(owner: String, vararg tables: String) = tables.forEach { db.delete(it, "owner=?", arrayOf(owner)) }

    // Deletes made on this device

    /** Notices what went since the last look. Without a full, continuous view of the library it only starts afresh. */
    @Synchronized fun observe(owner: String, since: Instant?) {
        val continuity = library.continuity()
        if (since == null || continuity == null) { forget(owner, "board_baseline", "board_present", "board_gone", "board_batch"); return }
        val mark = "$since|$continuity"
        val present = library.present()
        val originals = originals(owner)
        db.inTransaction {
            val known = rawQuery("SELECT mark FROM board_baseline WHERE owner=?", arrayOf(owner)).use { if (it.moveToFirst()) it.getString(0) else null }
            val before = media("board_present", owner)
            if (known != mark) {
                forget(owner, "board_present", "board_gone", "board_batch")
                execSQL("INSERT OR REPLACE INTO board_baseline(owner,mark) VALUES(?,?)", arrayOf<Any>(owner, mark))
            } else {
                val removed = media("board_removed", owner)
                for (media in before - present) {
                    delete("board_present", "owner=? AND media=?", arrayOf(owner, media))
                    if (media in removed) continue
                    for (original in originals.filter { it.media == media }) {
                        // The same photograph may be in the library twice; HMFoto's item goes with the last of them.
                        if (originals.any { it.item == original.item && it.media != media && it.media in present }) continue
                        execSQL("INSERT OR IGNORE INTO board_gone(owner,item,media,sha,seen) VALUES(?,?,?,?,?)",
                            arrayOf<Any>(owner, original.item, media, original.sha, now().toString()))
                    }
                }
            }
            for (media in originals.map { it.media }.toSet() intersect present) {
                execSQL("INSERT OR IGNORE INTO board_present(owner,media) VALUES(?,?)", arrayOf<Any>(owner, media))
                // Back from the system trash before it was sent: nothing to send, and it is the person's again.
                delete("board_gone", "owner=? AND media=?", arrayOf(owner, media))
                delete("board_removed", "owner=? AND media=? AND asked=0", arrayOf(owner, media))
            }
        }
    }

    @Synchronized fun goneCount(owner: String): Int = count("board_gone", owner)
    /** More than a hundred, or more than a tenth of what this device uploaded, is asked about first. */
    @Synchronized fun needsConfirmation(owner: String): Boolean = goneCount(owner).let { gone -> gone > 100 || gone > (gone + count("board_present", owner)) / 10 }
    private fun count(table: String, owner: String) = db.rawQuery("SELECT COUNT(*) FROM $table WHERE owner=?", arrayOf(owner)).use { it.moveToFirst(); it.getInt(0) }

    /** The person keeps these in HMFoto after all: they are gone from this device only. */
    @Synchronized fun keepInHmFoto(owner: String) = forget(owner, "board_gone", "board_batch")

    /** Sends what went to HMFoto's bin. Returns false while the person has to be asked. [board] is read just before. */
    fun sendGone(owner: String, app: AppClient, declaration: PhotoSyncDeclaration, board: SyncBoard, device: String, confirmed: Boolean): Boolean {
        if (board.since("deleted_items", SyncBoard.TO_HMFOTO, declaration) == null) return true
        repeat(20) {
            val batch = synchronized(this) {
                val kept = db.rawQuery("SELECT id,revision,confirmed,items FROM board_batch WHERE owner=?", arrayOf(owner)).use {
                    if (it.moveToFirst()) Batch(it.getString(0), it.getLong(1), it.getInt(2) == 1, Json.parseToJsonElement(it.getString(3)).jsonArray) else null
                }
                // A batch decided under an older policy is not sent under a newer one.
                if (kept != null && kept.revision == board.revision) return@synchronized kept
                forget(owner, "board_batch")
                if (goneCount(owner) == 0) return true
                if (!confirmed && needsConfirmation(owner)) return false
                val items = db.rawQuery("SELECT item,sha,seen FROM board_gone WHERE owner=? ORDER BY seen,item LIMIT 500", arrayOf(owner)).use {
                    buildJsonArray { while (it.moveToNext()) addJsonObject { put("uri", it.getString(0)); put("sha256", it.getString(1)); put("deleted", it.getString(2)) } }
                }
                Batch(UUID.randomUUID().toString(), board.revision, confirmed, items).also {
                    db.execSQL("INSERT OR REPLACE INTO board_batch(owner,id,revision,confirmed,items) VALUES(?,?,?,?,?)",
                        arrayOf<Any>(owner, it.id, it.revision, if (it.confirmed) 1 else 0, it.items.toString()))
                }
            }
            when (val reply = app.binPhotos(declaration.path, batch.items, device, batch.revision, batch.id, batch.confirmed)) {
                is PhotoSyncWrite.BoardChanged -> { synchronized(this) { forget(owner, "board_batch") }; return true } // The next run reads the new policy.
                is PhotoSyncWrite.ConfirmationRequired -> { synchronized(this) { forget(owner, "board_batch") }; return false }
                is PhotoSyncWrite.Applied -> synchronized(this) {
                    val answers = reply.reply.objects("items")
                    if (answers.map { it.word("uri") } != batch.items.map { it.jsonObject.word("uri") }) throw ProtocolException("Invalid photo bin answer")
                    db.inTransaction {
                        // Every answer is final: a refused one is not HMFoto's to delete.
                        for (answer in answers) delete("board_gone", "owner=? AND item=?", arrayOf(owner, answer.word("uri")!!))
                        forget(owner, "board_batch")
                        add(owner, deleted = answers.count { it.word("result") == "binned" })
                    }
                }
            }
        }
        return true
    }
    private data class Batch(val id: String, val revision: Long, val confirmed: Boolean, val items: JsonArray)

    // Deletes made in HMFoto while the board had them follow to devices

    fun receiveDeletes(owner: String, app: AppClient, declaration: PhotoSyncDeclaration, board: SyncBoard) {
        val since = board.since("deleted_items", SyncBoard.TO_DEVICE, declaration)
        if (since == null) { synchronized(this) { forget(owner, "board_feed", "board_delete") }; return }
        for (page in 0 until 50) {
            val (known, cursor) = synchronized(this) {
                db.rawQuery("SELECT since,cursor FROM board_feed WHERE owner=?", arrayOf(owner)).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null to null }
            }
            if (known != null && known != since.toString()) synchronized(this) { forget(owner, "board_delete") }
            val answer = app.photoDeletionFeed(declaration.path, cursor, 100)
            val rows = answer.objects("deletes")
            val ids = rows.map { it["id"]?.jsonPrimitive?.longOrNull ?: throw ProtocolException("Missing photo delete ID") }
            if (ids != ids.sorted() || cursor?.toLongOrNull()?.let { after -> ids.any { it <= after } } == true) throw ProtocolException("Invalid photo delete order")
            synchronized(this) {
                val originals = originals(owner).groupBy { it.item }
                db.inTransaction {
                    rows.forEachIndexed { at, row ->
                        val made = row.word("at")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: throw ProtocolException("Missing photo delete time")
                        // Explicit requests come with their own confirmation, whatever the board says.
                        if (row.word("kind") != "item" || row.word("origin") != "board" || made < since) return@forEachIndexed
                        for (original in originals[row.word("uri")].orEmpty()) execSQL("INSERT OR IGNORE INTO board_delete(owner,request,media,sha,bytes) VALUES(?,?,?,?,?)",
                            arrayOf<Any>(owner, ids[at], original.media, original.sha, original.bytes))
                    }
                    execSQL("INSERT OR REPLACE INTO board_feed(owner,since,cursor) VALUES(?,?,?)", arrayOf<Any?>(owner, since.toString(), ids.lastOrNull()?.toString() ?: cursor))
                }
            }
            if (answer["next"].let { it == null || it == JsonNull } || rows.isEmpty()) return
        }
    }
    @Synchronized fun receivedDeletes(owner: String): List<DeviceDeleteProof> = db.rawQuery("SELECT request,media,sha,bytes FROM board_delete WHERE owner=? ORDER BY request LIMIT 100", arrayOf(owner)).use {
        buildList { while (it.moveToNext()) mediaStoreOriginal(it.getString(1))?.let { media -> add(DeviceDeleteProof(it.getLong(0), media, it.getString(2), it.getLong(3))) } }
    }
    @Synchronized fun receivedCount(owner: String): Int = db.rawQuery("SELECT COUNT(DISTINCT media) FROM board_delete WHERE owner=?", arrayOf(owner)).use { it.moveToFirst(); it.getInt(0) }
    @Synchronized fun receivedDone(owner: String, media: Collection<String>) = media.forEach { db.delete("board_delete", "owner=? AND media=?", arrayOf(owner, it)) }

    /** This app took [media] away on the person's word; HMFoto must not take it for their delete. Call before asking the system. */
    @Synchronized fun removing(owner: String, media: Collection<String>) = media.forEach {
        db.execSQL("INSERT OR REPLACE INTO board_removed(owner,media,asked) VALUES(?,?,1)", arrayOf<Any>(owner, it))
    }
    /** The question ended: [gone] this app took away, the rest was refused or left in place and is the person's. */
    @Synchronized fun removed(owner: String, asked: Set<String>, gone: Set<String>) = asked.forEach {
        if (it in gone) {
            db.execSQL("INSERT OR REPLACE INTO board_removed(owner,media,asked) VALUES(?,?,0)", arrayOf<Any>(owner, it))
            db.delete("board_gone", "owner=? AND media=?", arrayOf(owner, it))
        } else db.delete("board_removed", "owner=? AND media=?", arrayOf(owner, it))
    }

    // Free up space

    /** Which originals HMFoto proves it has held long enough, asked now and never from memory. */
    fun freeable(owner: String, app: AppClient, declaration: PhotoSyncDeclaration, board: SyncBoard, limit: Int = 500): PhotoCleanup? {
        val days = board.cleanupDays
        if (!board.cleans || days == null || library.continuity() == null) return null
        val present = library.present()
        val favourites = if (board.keepFavourites) library.favourites() else emptySet()
        val cutoff = now().minus(Duration.ofDays(days.toLong()))
        val groups = synchronized(this) {
            val gone = media("board_removed", owner)
            originals(owner).filter { it.media in present && it.media !in favourites && it.media !in gone }.groupBy { it.media }
        }
        val proofs = mutableListOf<DeviceDeleteProof>()
        for (chunk in groups.entries.chunked(200)) {
            val asked = chunk.flatMap { it.value }.distinctBy { it.item to it.sha }
            val answers = asked.chunked(500).flatMap { part ->
                val reply = app.photoProof(declaration.path, buildJsonArray { part.forEach { addJsonObject { put("uri", it.item); put("sha256", it.sha) } } }).objects("items")
                if (reply.map { it.word("uri") to it.word("sha256") } != part.map { it.item to it.sha }) throw ProtocolException("Invalid photo proof answer")
                reply
            }
            val live = answers.filter { row ->
                row.word("state") == "live" && row.word("part") == "original" &&
                    row.word("delivered")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }?.let { it <= cutoff } == true
            }.map { it.word("uri") to it.word("sha256") }.toSet()
            for ((media, uploads) in chunk) {
                if (proofs.size >= limit) break
                val address = mediaStoreOriginal(media) ?: continue
                // An edited original has other bytes than HMFoto holds, and stays.
                val proof = uploads.firstOrNull { (it.item to it.sha) in live && library.matches(media, it.sha, it.bytes) } ?: continue
                proofs += DeviceDeleteProof(0, address, proof.sha, proof.bytes)
            }
        }
        return PhotoCleanup(owner, proofs, proofs.sumOf { it.bytes })
    }

    // What this device reports

    @Synchronized fun add(owner: String, uploaded: Int = 0, deleted: Int = 0, freed: Int = 0, freedBytes: Long = 0, failed: Int = 0) {
        if (uploaded == 0 && deleted == 0 && freed == 0 && freedBytes == 0L && failed == 0) return
        db.execSQL("INSERT OR IGNORE INTO board_run(owner) VALUES(?)", arrayOf<Any>(owner))
        db.execSQL("UPDATE board_run SET uploaded=uploaded+?,deleted=deleted+?,freed=freed+?,freed_bytes=freed_bytes+?,failed=failed+? WHERE owner=?",
            arrayOf<Any>(uploaded, deleted, freed, freedBytes, failed, owner))
    }
    /** Tells the account what this device did. The counters fall only by what the server took. */
    fun report(owner: String, client: HmcClient, device: String, name: String, kind: PhotoRunKind) {
        val columns = listOf("uploaded", "deleted", "freed", "freed_bytes", "failed")
        val counted = synchronized(this) {
            db.rawQuery("SELECT ${columns.joinToString()} FROM board_run WHERE owner=?", arrayOf(owner)).use { row -> if (row.moveToFirst()) columns.indices.map(row::getLong) else null }
        }
        // A quiet run says nothing, except the first: the account then knows this device.
        if (kind == PhotoRunKind.SYNC && counted?.all { it == 0L } == true) return
        client.reportPhotoSync(device, name.take(80), buildJsonObject {
            put("kind", kind.word); put("finished", now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString())
            columns.forEachIndexed { at, column -> put(column, counted?.get(at) ?: 0L) }
        })
        synchronized(this) {
            if (counted == null) db.execSQL("INSERT OR IGNORE INTO board_run(owner) VALUES(?)", arrayOf<Any>(owner))
            else db.execSQL("UPDATE board_run SET ${columns.joinToString { "$it=$it-?" }} WHERE owner=?", (counted + owner).toTypedArray<Any>())
        }
    }

    private fun SQLiteDatabase.inTransaction(work: SQLiteDatabase.() -> Unit) {
        beginTransaction()
        try { work(); setTransactionSuccessful() } finally { endTransaction() }
    }
}
