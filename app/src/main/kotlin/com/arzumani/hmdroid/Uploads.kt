package com.arzumani.hmdroid

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import androidx.work.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
internal fun uploadOwner(origin: String, user: String) = digest(origin + "\u0000" + user)
internal data class UploadRow(val id: String, val source: String, val name: String, val mime: String,
    val sha: String, val bytes: Long, val state: String, val progress: Long, val targets: String? = null, val destination: String? = null, val receipt: String? = null,
    val delivery: String? = null, val original: String? = null, val resend: Boolean = false)
internal class OriginalAccessNeeded : SecurityException()
internal class OriginalUnavailable : SecurityException()
internal class UploadStopped : IOException("Upload paused")

/** One app process owns this private ledger. No credentials, public paths or real media in logs. */
internal class Uploads(private val context: Context) {
    val deliveryLock = Any()
    private val directory = context.noBackupFilesDir.resolve("uploads").apply { check(mkdirs() || isDirectory) }
    private val db = SQLiteDatabase.openOrCreateDatabase(directory.resolve("queue.db"), null).apply {
        execSQL("CREATE TABLE IF NOT EXISTS queue(id TEXT PRIMARY KEY, owner TEXT NOT NULL, source TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, state TEXT NOT NULL, progress INTEGER NOT NULL DEFAULT 0)")
        val hasTargets = rawQuery("PRAGMA table_info(queue)", null).use { c -> var found = false; while (c.moveToNext()) if (c.getString(1) == "targets") found = true; found }
        if (!hasTargets) execSQL("ALTER TABLE queue ADD COLUMN targets TEXT")
        val hasDestination = rawQuery("PRAGMA table_info(queue)", null).use { c -> var found = false; while (c.moveToNext()) if (c.getString(1) == "destination") found = true; found }
        if (!hasDestination) execSQL("ALTER TABLE queue ADD COLUMN destination TEXT")
        val hasReceipt = rawQuery("PRAGMA table_info(queue)", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == "receipt" }
        }
        if (!hasReceipt) execSQL("ALTER TABLE queue ADD COLUMN receipt TEXT")
        val columns = rawQuery("PRAGMA table_info(queue)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        if ("delivery" !in columns) execSQL("ALTER TABLE queue ADD COLUMN delivery TEXT")
        if ("original" !in columns) execSQL("ALTER TABLE queue ADD COLUMN original TEXT")
        if ("resend" !in columns) execSQL("ALTER TABLE queue ADD COLUMN resend INTEGER NOT NULL DEFAULT 0")
        execSQL("CREATE INDEX IF NOT EXISTS queue_owner ON queue(owner, state)")
        execSQL("CREATE TABLE IF NOT EXISTS media(owner TEXT NOT NULL, uri TEXT NOT NULL, stamp TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(owner,uri))")
        execSQL("CREATE TABLE IF NOT EXISTS owners(owner TEXT PRIMARY KEY, enabled INTEGER NOT NULL DEFAULT 0, notice TEXT NOT NULL DEFAULT '')")
        execSQL("CREATE TABLE IF NOT EXISTS hmf_original(owner TEXT NOT NULL, item TEXT NOT NULL, media TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(owner,item,media,sha))")
        execSQL("CREATE TABLE IF NOT EXISTS hmf_delete_cursor(owner TEXT PRIMARY KEY, cursor INTEGER NOT NULL)")
        execSQL("CREATE TABLE IF NOT EXISTS hmf_delete_pending(owner TEXT NOT NULL, request INTEGER NOT NULL, media TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(owner,request))")
        execSQL("CREATE TABLE IF NOT EXISTS recovery_failures(owner TEXT NOT NULL, root TEXT NOT NULL, app TEXT NOT NULL, receipt INTEGER NOT NULL, PRIMARY KEY(owner,root,app))")
        execSQL("CREATE TABLE IF NOT EXISTS recovery_pairs(owner TEXT NOT NULL, root TEXT NOT NULL, copy TEXT NOT NULL, original INTEGER NOT NULL, replacement INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(owner,original,replacement))")
    }
    internal val corrections = PhotoCorrectionStore(context, db, ::openOriginal)
    internal val board = PhotoLibrarySync(db, DevicePhotoLibrary(context) { media, sha, bytes ->
        mediaStoreOriginal(media)?.let { deviceOriginalMatches(DeviceDeleteProof(0, it, sha, bytes)) } == true
    })
    @Synchronized fun enabled(owner: String): Boolean = db.rawQuery("SELECT enabled FROM owners WHERE owner=?", arrayOf(owner)).use { it.moveToFirst() && it.getInt(0) == 1 }
    @Synchronized fun enable(owner: String, value: Boolean) {
        db.execSQL("INSERT OR IGNORE INTO owners(owner) VALUES(?)", arrayOf(owner))
        db.execSQL("UPDATE owners SET enabled=? WHERE owner=?", arrayOf<Any>(if (value) 1 else 0, owner))
    }
    @Synchronized fun notice(owner: String, text: String) {
        db.execSQL("INSERT OR IGNORE INTO owners(owner) VALUES(?)", arrayOf(owner))
        db.execSQL("UPDATE owners SET notice=? WHERE owner=?", arrayOf(text, owner))
    }
    @Synchronized fun notice(owner: String): String = db.rawQuery("SELECT notice FROM owners WHERE owner=?", arrayOf(owner)).use { if (it.moveToFirst()) it.getString(0) else "" }
    /** How many queued files are in each state, for Home. */
    @Synchronized fun counts(owner: String): Map<String, Int> = db.rawQuery("SELECT state,COUNT(*) FROM queue WHERE owner=? GROUP BY state", arrayOf(owner)).use {
        buildMap { while (it.moveToNext()) put(it.getString(0), it.getInt(1)) }
    }
    @Synchronized fun rows(owner: String): List<UploadRow> = db.rawQuery("SELECT id,source,name,mime,sha,bytes,state,progress,targets,destination,receipt,delivery,original,resend FROM queue WHERE owner=? ORDER BY rowid DESC", arrayOf(owner)).use { c ->
        buildList { while (c.moveToNext()) add(UploadRow(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5), c.getString(6), c.getLong(7), c.getString(8), c.getString(9), c.getString(10), c.getString(11), c.getString(12), c.getInt(13) != 0)) }
    }
    @Synchronized fun albumSources(owner: String, sha: String): List<String> = db.rawQuery(
        "SELECT uri FROM media WHERE owner=? AND sha=? UNION SELECT substr(source,15) FROM queue WHERE owner=? AND sha=? AND source LIKE 'android-media:%'",
        arrayOf(owner, sha, owner, sha)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    @Synchronized fun pending(owner: String): List<UploadRow> = db.rawQuery("SELECT id,source,name,mime,sha,bytes,state,progress,targets,destination,receipt,delivery,original,resend FROM queue WHERE owner=? AND state IN ('queued','sending') ORDER BY rowid", arrayOf(owner)).use { c ->
        buildList { while (c.moveToNext()) add(UploadRow(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5), c.getString(6), c.getLong(7), c.getString(8), c.getString(9), c.getString(10), c.getString(11), c.getString(12), c.getInt(13) != 0)) }
    }
    @Synchronized private fun hasPendingSource(owner: String, source: String): Boolean = db.rawQuery("SELECT 1 FROM queue WHERE owner=? AND source=? AND state IN ('queued','sending','failed','confirming') LIMIT 1", arrayOf(owner, source)).use { it.moveToFirst() }
    @Synchronized fun state(id: String, value: String, progress: Long = 0, receipt: JsonObject? = null) {
        db.execSQL("UPDATE queue SET state=?,progress=?,receipt=COALESCE(?,receipt) WHERE id=?", arrayOf<Any?>(value, progress, receipt?.toString(), id))
        if (value in listOf("sent", "known")) {
            val owner = db.rawQuery("SELECT owner FROM queue WHERE id=?", arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else null }
            if (owner != null) db.execSQL("DELETE FROM queue WHERE owner=? AND state IN ('sent','known') AND rowid NOT IN (SELECT rowid FROM queue WHERE owner=? AND state IN ('sent','known') ORDER BY rowid DESC LIMIT 200)", arrayOf(owner, owner))
        }
    }
    @Synchronized fun storeScanReceipt(owner: String, row: UploadRow, value: JsonObject) {
        if (row.state == "confirming") {
            if (completeDelivery(owner, row, listOf(value))) file(row).delete()
        } else {
            db.execSQL("UPDATE queue SET receipt=? WHERE id=? AND owner=? AND source=? AND state='sent'",
                arrayOf(value.toString(), row.id, owner, row.source))
        }
    }
    fun resend(owner: String, id: String? = null): List<String> = rows(owner)
        .filter { it.state == "failed" && (id == null || it.id == id) }
        .mapNotNull { row ->
            try {
                if (file(row).isFile) {
                    val updated = row.copy(id = UUID.randomUUID().toString(), state = "queued", progress = 0,
                        receipt = null, delivery = null, resend = true)
                    val target = file(updated)
                    try {
                        try { android.system.Os.link(file(row).path, target.path) }
                        catch (_: android.system.ErrnoException) {
                            file(row).inputStream().use { input ->
                                target.outputStream().use { output -> input.copyTo(output); output.fd.sync() }
                            }
                        }
                        replaceFailed(owner, row, updated)
                    } catch (failure: Exception) {
                        target.delete()
                        throw failure
                    }
                } else {
                    val uri = row.original ?: row.source.takeIf { it.startsWith("android-media:") }
                        ?.removePrefix("android-media:")
                    if (uri == null) return@mapNotNull row.name
                    stage(owner, uri.toUri(), row.source, review = false, targets = row.targets,
                        destination = row.destination, nameOverride = row.name, mimeOverride = row.mime, replacing = row)
                }
                null
            } catch (_: Exception) { row.name }
        }

    fun previewFailure(owner: String, id: String): android.graphics.Bitmap =
        withExactFailure(owner, id) { row, original -> FailedMedia.preview(original, row.mime) }

    fun convertFailure(owner: String, id: String) {
        withExactFailure(owner, id) { row, original ->
            require(row.canConvertMedia)
            val attempt = UUID.randomUUID().toString()
            val photo = row.mime.startsWith("image/")
            val name = row.name.substringBeforeLast('.', row.name).take(175).ifBlank { "Media" } +
                if (photo) " (compatible).jpg" else " (compatible).mp4"
            val mime = if (photo) "image/jpeg" else "video/mp4"
            val target = directory.resolve("$attempt.original")
            try {
                FailedMedia.convert(original, row.mime, target)
                java.io.RandomAccessFile(target, "rw").use { it.fd.sync() }
                val bytes = target.length()
                require(bytes in 1..MAX_BYTES)
                val sha = hash(target)
                require(sha != row.sha)
                synchronized(this) {
                    check(rows(owner).any { it.id == row.id && it.sha == row.sha && it.canReviewMedia })
                    check(rows(owner).none { it.compatibleParent == id && it.state in setOf("queued", "sending", "confirming") })
                    check(id !in waitingRecoveryRoots(owner))
                    db.insertOrThrow("queue", null, ContentValues().apply {
                        put("id", attempt); put("owner", owner); put("source", compatibleSource(row, attempt))
                        put("name", name); put("mime", mime); put("sha", sha); put("bytes", bytes)
                        put("state", "queued"); put("targets", row.targets); put("destination", row.destination); put("resend", 1)
                    })
                }
            } catch (failure: Exception) {
                target.delete()
                throw failure
            }
        }
    }

    private fun <T> withExactFailure(owner: String, id: String, read: (UploadRow, File) -> T): T {
        val row = rows(owner).firstOrNull { it.id == id && it.canReviewMedia } ?: throw OriginalUnavailable()
        val staged = file(row)
        if (staged.isFile && staged.length() == row.bytes && hash(staged) == row.sha) return read(row, staged)
        val uri = (row.original ?: row.source.takeIf { it.startsWith("android-media:") }?.removePrefix("android-media:"))
            ?.toUri()?.takeIf { it.scheme == "content" } ?: throw OriginalUnavailable()
        val temporary = File.createTempFile("failed-original-", ".tmp", context.cacheDir)
        try {
            openOriginal(uri).use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > row.bytes || Thread.currentThread().isInterrupted) throw OriginalUnavailable()
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (temporary.length() != row.bytes || hash(temporary) != row.sha) throw OriginalUnavailable()
            return read(row, temporary)
        } finally { temporary.delete() }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Synchronized private fun replaceFailed(owner: String, old: UploadRow, updated: UploadRow) {
        val values = ContentValues().apply {
            put("id", updated.id); put("state", "queued"); put("progress", 0)
            putNull("receipt"); putNull("delivery"); put("resend", 1)
        }
        check(db.update("queue", values, "id=? AND owner=? AND state='failed'", arrayOf(old.id, owner)) == 1)
        file(old).delete()
    }

    /** Fetch only the receipt ledger when there is a pending delivery or an unchecked older row. */
    fun refreshDelivery(owner: String, client: HmcClient) {
        val candidates = rows(owner).filter { it.state == "confirming" || it.state == "sent" && it.delivery == null }
        if (candidates.isEmpty()) { refreshRecovery(owner, client); return }
        val ids = candidates.flatMap { deliveryIds(it) }.toSet()
        val oldest = ids.minOrNull()
        val found = mutableMapOf<Long, JsonObject>()
        val latest = mutableMapOf<Pair<String, String>, JsonObject>()
        var cursor: Long? = null
        do {
            val (items, next) = client.uploadReceiptPage(cursor, 500)
            for (receipt in items.filter { it["parent"] == null || it["parent"] == JsonNull }) {
                val receiptId = receipt["id"]?.jsonPrimitive?.longOrNull ?: continue
                if (receiptId in ids) found[receiptId] = receipt
                val source = receipt.word("source") ?: continue
                val hash = receipt.word("sha256") ?: continue
                latest.putIfAbsent(source to hash, receipt)
            }
            if (next != null && cursor != null && next >= cursor) throw ProtocolException("Repeated receipt cursor")
            cursor = next
        } while (oldest != null && cursor != null && cursor > oldest && found.size < ids.size)

        for (row in candidates) {
            val expected = deliveryIds(row)
            val receipts = if (expected.isEmpty()) listOfNotNull(latest[row.source to row.sha]) else expected.mapNotNull(found::get)
            if (receipts.isEmpty() || expected.isNotEmpty() && receipts.size != expected.size) continue
            synchronized(this) {
                val value = completeDelivery(owner, row, receipts)
                if (value) file(row).delete()
            }
        }
        refreshRecovery(owner, client)
    }

    private fun deliveryIds(row: UploadRow): List<Long> = row.delivery?.let { value ->
        (Json.parseToJsonElement(value) as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull }
    }.orEmpty()

    /** Returns true when the attempt is confirmed and the staged original can be removed. */
    @Synchronized private fun completeDelivery(owner: String, row: UploadRow, receipts: List<JsonObject>): Boolean {
        val failures = receipts.filter { it.word("result") in setOf("refused", "failed") }
        val pending = receipts.any { it.word("result") !in setOf("refused", "failed", "delivered", "duplicate", "undone") }
        val value = ContentValues().apply {
            put("state", when { pending -> "confirming"; failures.isNotEmpty() -> "failed"; else -> "sent" })
            put("delivery", JsonArray(receipts.map { requireNotNull(it["id"]) }).toString())
            put("progress", row.bytes)
            if (row.source.startsWith("android-scan:")) put("receipt", receipts.singleOrNull()?.toString())
            if (!pending && failures.isNotEmpty()) {
                val targets = row.targets?.let(Json::parseToJsonElement) as? JsonArray
                put("targets", JsonArray(failures.distinctBy { it.word("app") }.map { receipt ->
                    targets?.firstOrNull { (it as? JsonObject)?.word("app") == receipt.word("app") }
                        ?: buildJsonObject {
                            put("app", receipt.word("app"))
                            receipt.word("hint")?.let { put("hint", it) }
                        }
                }).toString())
            }
        }
        val parent = row.compatibleParent?.takeIf { id -> runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false) }
        val attached = db.transaction {
            val current = update("queue", value, "id=? AND owner=? AND state=?", arrayOf(row.id, owner, row.state)) == 1
            if (current) {
                rememberHmFotoOriginal(owner, row, receipts)
                rememberRecoveryReceipts(owner, row, receipts)
            }
            if (current && !pending && failures.isNotEmpty()) notice(owner, context.getString(R.string.upload_destination_refused))
            if (current && !pending && failures.isEmpty()) {
                if (parent != null && receipts.all { it.word("result") in setOf("delivered", "duplicate") }) {
                    val original = rows(owner).firstOrNull { it.id == parent }
                    if (original != null && deliveryIds(original).isEmpty()) setRecoveryRoot(owner, parent, "recovered")
                }
                db.execSQL("DELETE FROM queue WHERE owner=? AND state IN ('sent','known') AND rowid NOT IN (SELECT rowid FROM queue WHERE owner=? AND state IN ('sent','known') ORDER BY rowid DESC LIMIT 200)", arrayOf(owner, owner))
            }
            current
        }
        return attached && !pending && failures.isEmpty()
    }
    private fun rememberRecoveryReceipts(owner: String, row: UploadRow, receipts: List<JsonObject>) {
        val root = row.compatibleParent
        if (root == null) {
            if (!(row.mime.startsWith("image/") || row.mime == "video/3gpp")) return
            receipts.filter { it.word("result") in setOf("failed", "refused") }.forEach { receipt ->
                val app = receipt.word("app") ?: return@forEach
                val id = receipt["id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: return@forEach
                db.execSQL("""INSERT INTO recovery_failures(owner,root,app,receipt) VALUES(?,?,?,?)
                    ON CONFLICT(owner,root,app) DO UPDATE SET receipt=MAX(receipt,excluded.receipt)""",
                    arrayOf<Any>(owner, row.id, app, id))
            }
            return
        }
        val original = rows(owner).firstOrNull { it.id == root && it.state in setOf("failed", "recovered") } ?: return
        for (receipt in receipts) {
            if (receipt.word("result") !in setOf("pending", "delivered", "duplicate")) continue
            val app = receipt.word("app") ?: continue
            val by = receipt["id"]?.jsonPrimitive?.longOrNull ?: continue
            val exactFailure = db.rawQuery("SELECT receipt FROM recovery_failures WHERE owner=? AND root=? AND app=?",
                arrayOf(owner, root, app)).use { if (it.moveToFirst()) it.getLong(0) else null }
            val id = exactFailure ?: deliveryIds(original).singleOrNull() ?: continue
            if (id > 0 && by > id) {
                db.execSQL("INSERT OR IGNORE INTO recovery_pairs(owner,root,copy,original,replacement,state) VALUES(?,?,?,?,?,'pending')",
                    arrayOf<Any>(owner, root, row.id, id, by))
            }
        }
    }

    @Synchronized fun waitingRecoveryRoots(owner: String): Set<String> = db.rawQuery(
        "SELECT DISTINCT root FROM recovery_pairs WHERE owner=? AND state IN ('pending','waiting')", arrayOf(owner)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private data class RecoveryPair(val root: String, val copy: String, val original: Long, val by: Long)

    private fun refreshRecovery(owner: String, client: HmcClient) {
        val pairs = synchronized(this) {
            db.rawQuery("SELECT root,copy,original,replacement FROM recovery_pairs WHERE owner=? AND state IN ('pending','waiting') ORDER BY replacement LIMIT 40",
                arrayOf(owner)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(RecoveryPair(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3))) }
            }
        }
        if (pairs.isEmpty()) return
        for (pair in pairs) {
            val state = when (val link = client.recoverReceipt(pair.original, pair.by)) {
                is ReceiptRecovery.Linked -> {
                    if (link.original != pair.original || link.by != pair.by || link.state !in setOf("waiting", "resolved", "lapsed")) {
                        throw ProtocolException("Incompatible recovery link")
                    }
                    link.state
                }
                is ReceiptRecovery.Refused -> "refused"
            }
            finishRecovery(owner, pair, state)
        }
    }

    @Synchronized fun recoveredReceiptUndone(owner: String, receipt: Long) {
        val pairs = db.rawQuery("SELECT root,copy,original,replacement FROM recovery_pairs WHERE owner=? AND replacement=?",
            arrayOf(owner, receipt.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(RecoveryPair(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3))) }
        }
        pairs.forEach { finishRecovery(owner, it, "lapsed") }
    }

    @Synchronized private fun finishRecovery(owner: String, pair: RecoveryPair, state: String) {
        db.transaction {
            execSQL("UPDATE recovery_pairs SET state=? WHERE owner=? AND original=? AND replacement=? AND state!='lapsed'",
                arrayOf<Any>(state, owner, pair.original, pair.by))
            val failures = rawQuery("SELECT COUNT(*) FROM recovery_failures WHERE owner=? AND root=?", arrayOf(owner, pair.root))
                .use { it.moveToFirst(); it.getInt(0) }.coerceAtLeast(1)
            val linked = rawQuery("SELECT COUNT(DISTINCT original) FROM recovery_pairs WHERE owner=? AND root=? AND state='resolved'",
                arrayOf(owner, pair.root)).use { it.moveToFirst(); it.getInt(0) }
            setRecoveryRoot(owner, pair.root, if (linked >= failures) "recovered" else "failed")
        }
    }

    private fun setRecoveryRoot(owner: String, root: String, state: String) {
        db.execSQL("UPDATE queue SET state=? WHERE owner=? AND id=? AND state IN ('failed','recovered')", arrayOf(state, owner, root))
    }

    private fun rememberHmFotoOriginal(owner: String, row: UploadRow, receipts: List<JsonObject>) {
        val media = row.source.takeIf { it.startsWith("android-media:") }?.removePrefix("android-media:")
            ?.let(::mediaStoreOriginal) ?: row.original?.let(::mediaStoreOriginal) ?: return
        if (row.compatibleParent != null) return
        for (receipt in receipts) {
            val item = receipt.word("uri")?.takeIf(::isHmFotoUri) ?: continue
            if (receipt.word("app") == "hmfoto" && receipt.word("sha256") == row.sha &&
                receipt.word("result") in setOf("delivered", "duplicate")) {
                db.execSQL("INSERT OR IGNORE INTO hmf_original(owner, item, media, sha, bytes) VALUES(?,?,?,?,?)",
                    arrayOf<Any>(owner, item, media.toString(), row.sha, row.bytes))
            }
        }
    }

    @Synchronized fun deviceDeleteCursor(owner: String): Long = db.rawQuery(
        "SELECT cursor FROM hmf_delete_cursor WHERE owner=?", arrayOf(owner)
    ).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    @Synchronized fun queueDeviceDeletes(owner: String, after: Long, page: DeviceDeletePage) {
        db.transaction {
            if (deviceDeleteCursor(owner) != after) return@transaction
            for (request in page.requests) {
                val proof = rawQuery("SELECT media,sha,bytes FROM hmf_original WHERE owner=? AND item=? LIMIT 2",
                    arrayOf(owner, request.archiveUri)).use {
                    if (!it.moveToFirst()) null else {
                        val row = Triple(it.getString(0), it.getString(1), it.getLong(2))
                        if (it.moveToNext()) null else row
                    }
                } ?: continue
                execSQL("INSERT OR IGNORE INTO hmf_delete_pending(owner,request,media,sha,bytes) VALUES(?,?,?,?,?)",
                    arrayOf<Any>(owner, request.id, proof.first, proof.second, proof.third))
            }
            execSQL("INSERT OR REPLACE INTO hmf_delete_cursor(owner,cursor) VALUES(?,?)", arrayOf<Any>(owner, page.next))
        }
    }

    @Synchronized fun deviceDeleteCount(owner: String): Int = db.rawQuery(
        "SELECT COUNT(DISTINCT media) FROM hmf_delete_pending WHERE owner=?", arrayOf(owner)
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun deviceDeletePending(owner: String): List<DeviceDeleteProof> = synchronized(this) {
        db.rawQuery("SELECT request,media,sha,bytes FROM hmf_delete_pending WHERE owner=? ORDER BY request LIMIT 100",
            arrayOf(owner)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val media = mediaStoreOriginal(cursor.getString(1)) ?: continue
                    add(DeviceDeleteProof(cursor.getLong(0), media, cursor.getString(2), cursor.getLong(3)))
                }
            }
        }
    }

    /** [followed] are the deletes the board lets follow from HMFoto, its policy read just now. */
    fun prepareDeviceDeletes(owner: String, followed: List<DeviceDeleteProof> = emptyList()): DeviceDeleteReview {
        val reviewable = mutableListOf<DeviceDeleteProof>()
        var unverified = 0
        for ((_, requests) in (deviceDeletePending(owner) + followed).groupBy { it.media }) {
            val first = requests.first()
            when {
                requests.any { it.sha != first.sha || it.bytes != first.bytes } -> unverified++
                deviceOriginalExists(first) == false -> markDeviceDeleteDone(owner, requests)
                deviceOriginalMatches(first) -> reviewable.addAll(requests)
                else -> unverified++
            }
        }
        return DeviceDeleteReview(owner, reviewable, unverified)
    }

    fun completeDeviceDeletes(review: DeviceDeleteReview) {
        val media = review.originals.map { it.media.toString() }.toSet()
        val gone = review.originals.filter { deviceOriginalExists(it) == false }
        markDeviceDeleteDone(review.owner, gone)
        board.removed(review.owner, media, gone.map { it.media.toString() }.toSet())
        board.add(review.owner, deleted = gone.distinctBy { it.media }.size)
    }
    /** Called whether or not the person agreed: what is gone was freed by this app, the rest stays theirs. */
    fun completeCleanup(cleanup: PhotoCleanup) {
        val gone = cleanup.media.filter { deviceOriginalExists(it) == false }
        board.removed(cleanup.owner, cleanup.media.map { it.media.toString() }.toSet(), gone.map { it.media.toString() }.toSet())
        board.add(cleanup.owner, freed = gone.size, freedBytes = gone.sumOf { it.bytes })
    }

    private fun deviceOriginalExists(proof: DeviceDeleteProof): Boolean? {
        val readPermission = if (proof.media.pathSegments[1] == "images") Manifest.permission.READ_MEDIA_IMAGES
            else Manifest.permission.READ_MEDIA_VIDEO
        if (ContextCompat.checkSelfPermission(context, readPermission) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            // Asked for by its own address, Android answers for a picture in the trash too.
            context.contentResolver.query(proof.media, arrayOf(MediaStore.MediaColumns.IS_TRASHED), null, null, null)
                ?.use { it.moveToFirst() && it.getInt(0) == 0 }
        }.getOrNull()
    }

    private fun deviceOriginalMatches(proof: DeviceDeleteProof): Boolean {
        if (deviceOriginalExists(proof) != true) return false
        // With this app's own correction on it, it is still the photograph that was uploaded.
        if (runCatching { corrections.original(proof.media) }.getOrNull() == proof.sha to proof.bytes) return true
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            openOriginal(proof.media).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    bytes += read
                    if (bytes > proof.bytes || Thread.currentThread().isInterrupted) return false
                    digest.update(buffer, 0, read)
                }
            }
            bytes == proof.bytes && digest.digest().joinToString("") { "%02x".format(it) } == proof.sha
        }.getOrDefault(false)
    }

    @Synchronized private fun markDeviceDeleteDone(owner: String, confirmedAbsent: List<DeviceDeleteProof>) {
        board.receivedDone(owner, confirmedAbsent.map { it.media.toString() })
        db.transaction {
            for (proof in confirmedAbsent) {
                delete("hmf_delete_pending", "owner=? AND request=? AND media=? AND sha=?",
                    arrayOf(owner, proof.id.toString(), proof.media.toString(), proof.sha))
            }
        }
    }

    @Synchronized fun approve(owner: String) { db.execSQL("UPDATE queue SET state='queued' WHERE owner=? AND state='review'", arrayOf(owner)) }
    @Synchronized fun discardReview(owner: String) {
        rows(owner).filter { it.state == "review" }.forEach { file(it).delete(); db.delete("queue", "id=? AND owner=?", arrayOf(it.id, owner)) }
    }
    @Synchronized fun discardFailed(owner: String) {
        rows(owner).filter { it.state == "failed" }.forEach { file(it).delete(); db.delete("queue", "id=? AND owner=?", arrayOf(it.id, owner)) }
        notice(owner, "")
    }
    fun file(row: UploadRow) = directory.resolve(row.id + ".original")
    @Synchronized private fun cached(owner: String, uri: String, stamp: String): Pair<String, Long>? = db.rawQuery("SELECT sha,bytes FROM media WHERE owner=? AND uri=? AND stamp=?", arrayOf(owner, uri, stamp)).use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null }
    @Synchronized private fun cache(owner: String, uri: String, stamp: String, sha: String, bytes: Long) {
        db.insertWithOnConflict("media", null, ContentValues().apply { put("owner", owner); put("uri", uri); put("stamp", stamp); put("sha", sha); put("bytes", bytes) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    init {
        val ids = db.rawQuery("SELECT id FROM queue", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0) + ".original") } }
        directory.listFiles()?.filter { it.name.endsWith(".original") && it.name !in ids }?.forEach { it.delete() }
    }
    fun stage(owner: String, uri: Uri, source: String = "android-share:" + UUID.randomUUID(), review: Boolean = true, targets: String? = null, destination: String? = null, nameOverride: String? = null, mimeOverride: String? = null, replacing: UploadRow? = null, stopped: () -> Boolean = { false }): UploadRow {
        require(uri.scheme == "content" || uri.scheme == "file" && java.io.File(uri.path.orEmpty()).canonicalFile.parentFile == context.cacheDir.canonicalFile) { "Choose a shared content file" }
        val resolver = context.contentResolver
        var name = "Shared file"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) name = it.getString(0) }
        nameOverride?.let { name = it }
        name = name.map { if (it.isISOControl() || it in "\"\\/") '_' else it }.joinToString("").take(200).ifBlank { "Shared file" }
        val mime = (mimeOverride ?: resolver.getType(uri))?.takeIf { it.matches(Regex("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+")) } ?: "application/octet-stream"
        val id = UUID.randomUUID().toString(); val target = directory.resolve(id + ".original")
        val hash = MessageDigest.getInstance("SHA-256"); var size = 0L
        val storage = requireNotNull(context.getSystemService(android.os.storage.StorageManager::class.java))
        val volume = storage.getUuidForPath(directory)
        var nextStorageCheck = 0L
        try {
            val opened = try { openOriginal(uri) }
                catch (failure: Exception) { android.util.Log.w("HMC", "Upload source open failed (${failure.javaClass.simpleName})"); throw failure }
            opened.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (stopped() || Thread.currentThread().isInterrupted) throw UploadStopped()
                        val n = input.read(buffer); if (n < 0) break
                        size += n
                        if (size > MAX_BYTES) throw IOException("File exceeds 2 GiB")
                        if (size >= nextStorageCheck) {
                            if (storage.getAllocatableBytes(volume) < RESERVE_BYTES) throw IOException("Not enough space")
                            try { storage.allocateBytes(volume, minOf(16L * 1024 * 1024, MAX_BYTES - size) + RESERVE_BYTES) }
                            catch (failure: Exception) { android.util.Log.w("HMC", "Upload space allocation failed (${failure.javaClass.simpleName})"); throw failure }
                            nextStorageCheck = size + 16L * 1024 * 1024
                        }
                        hash.update(buffer, 0, n); output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            val original = uri.toString().takeIf {
                context.contentResolver.persistedUriPermissions.any { permission -> permission.isReadPermission && permission.uri == uri }
            }
            val row = UploadRow(id, source, name, mime, hash.digest().joinToString("") { "%02x".format(it) }, size,
                if (review) "review" else "queued", 0, targets, destination, original = original)
            if (replacing != null) {
                check(replacing.sha == row.sha && replacing.bytes == row.bytes)
                replaceFailed(owner, replacing, row)
                return row
            }
            synchronized(this) {
                db.insertOrThrow("queue", null, ContentValues().apply {
                    put("id", id); put("owner", owner); put("source", source); put("name", name); put("mime", mime); put("sha", row.sha); put("bytes", size); put("state", row.state); put("targets", targets); put("destination", destination); put("original", original)
                })
            }
            return row
        } catch (failure: Exception) { target.delete(); throw failure }
    }
    private fun openOriginal(uri: Uri): java.io.InputStream {
        val resolver = context.contentResolver
        if (!requiresMetadata(context, uri)) {
            return requireNotNull(resolver.openInputStream(uri)) { "This file is unavailable" }
        }
        if (isPicker(uri)) throw OriginalUnavailable()
        if (!originalAllowed(context)) throw OriginalAccessNeeded()
        val original = if (uri.authority == MediaStore.AUTHORITY) MediaStore.setRequireOriginal(uri) else uri
        val options = android.os.Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
        val descriptor = requireNotNull(resolver.openTypedAssetFileDescriptor(original, "*/*", options))
        return try { descriptor.createInputStream() }
        catch (failure: Exception) { descriptor.close(); throw failure }
    }

    fun run(owner: String, client: HmcClient, stopped: () -> Boolean, newItems: Boolean = true, everything: Boolean = false, changed: () -> Unit) {
        fun check() { if (stopped() || Thread.currentThread().isInterrupted) throw UploadStopped() }
        check()
        // SDK follows every opaque cursor, including after a reinstall or ambiguous prior POST.
        val ready = pending(owner).sortedBy { !it.source.startsWith("android-scan:") }
        val known = mutableMapOf<String, JsonObject>()
        var knownLoaded = false
        fun ensureKnown() {
            if (knownLoaded) return
            client.sources().forEach {
                val sha = it.word("sha256") ?: throw ProtocolException("Missing source hash")
                known.putIfAbsent(sha, it)
            }
            knownLoaded = true
        }
        fun held(sha: String, bytes: Long): Boolean {
            val item = known[sha] ?: return false
            val remoteBytes = item["bytes"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.long
            return (item["result"]?.jsonPrimitive?.content == "live") && (remoteBytes == null || remoteBytes == bytes)
        }
        fun deliver(row: UploadRow) {
            check()
            if (row.source.startsWith("android-media:") && !enabled(owner)) return
            if (!file(row).isFile) { state(row.id, "failed"); notice(owner, context.getString(R.string.upload_file_missing)); changed(); return }
            // A content claim cannot prove delivery into the explicitly selected item.
            if (row.targets == null && !row.resend) ensureKnown()
            if (row.targets == null && !row.resend && held(row.sha, row.bytes)) {
                val claim = client.claim(listOf(buildJsonObject { put("sha256", row.sha); put("source", row.source) }))
                if ((claim["claimed"] as? JsonArray)?.any { it.jsonPrimitive.content == row.sha } == true) {
                    state(row.id, "known", row.bytes); file(row).delete(); changed(); return
                }
            }
            state(row.id, "sending"); changed()
            try {
                var lastProgress = 0L
                val response = client.ingestFile(file(row), row.name, row.mime, row.source, targets = row.targets?.let { Json.parseToJsonElement(it) } ?: JsonPrimitive("auto")) { sent, _ -> check(); if (row.source.startsWith("android-media:") && !enabled(owner)) throw UploadStopped()
                    val now = System.nanoTime()
                    if (sent == row.bytes || now - lastProgress > 200_000_000) { lastProgress = now; state(row.id, "sending", sent); changed() } }
                val receipts = (response["receipts"] as? JsonArray)?.map { it.jsonObject }
                    ?.filter { it["parent"] == null || it["parent"] == JsonNull }
                    ?: throw ProtocolException("Missing upload receipts")
                if (receipts.isEmpty() || receipts.any {
                    it.word("sha256") != row.sha || it.word("app").isNullOrEmpty() ||
                        it["id"]?.jsonPrimitive?.longOrNull == null || it.word("result") == null
                } || row.source.startsWith("android-scan:") && receipts.singleOrNull()?.let(row::matchesScanReceipt) != true) {
                    throw ProtocolException("Invalid upload receipts")
                }
                if (completeDelivery(owner, row.copy(state = "sending"), receipts)) {
                    file(row).delete()
                    board.add(owner, uploaded = 1)
                    known[row.sha] = buildJsonObject { put("sha256", row.sha); put("bytes", row.bytes); put("result", "live") }
                }
                changed()
            } catch (failure: Exception) {
                if (failure is HttpException && failure.status in 400..499 && failure.status != 401 && failure.status != 429) {
                    state(row.id, "failed"); board.add(owner, failed = 1)
                    notice(owner, if (failure.status == 413) context.getString(R.string.upload_too_large)
                        else context.getString(R.string.upload_http_error, failure.status))
                    changed()
                } else {
                    state(row.id, "queued")
                    changed()
                    throw failure
                }
            }
        }
        for (row in ready) deliver(row)
        refreshRecovery(owner, client)
        if (enabled(owner) && !newItems) { notice(owner, context.getString(R.string.photo_sync_new_items_off)); changed(); return }
        if (enabled(owner)) {
            if (!mediaAllowed(context)) { notice(owner, context.getString(R.string.upload_media_needed)); changed(); return }
            if (!originalAllowed(context)) { notice(owner, context.getString(R.string.upload_original_needed)); changed(); return }
            ensureKnown()
            for (volume in MediaStore.getExternalVolumeNames(context)) {
                val mediaVersion = MediaStore.getVersion(context, volume)
                val selectedOnly = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
                val collections = listOf(MediaStore.Images.Media.getContentUri(volume) to Manifest.permission.READ_MEDIA_IMAGES,
                    MediaStore.Video.Media.getContentUri(volume) to Manifest.permission.READ_MEDIA_VIDEO)
                for ((collection, permission) in collections) {
                    if (!selectedOnly && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) continue
                    val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE)
                    context.contentResolver.query(collection, projection, "is_pending=0 AND is_trashed=0", null, "_id ASC")?.use { cursor ->
                        while (cursor.moveToNext()) {
                            check()
                            if (!enabled(owner)) throw UploadStopped()
                            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                            val stamp = "$mediaVersion:${cursor.getLong(1)}:${cursor.getLong(2)}:${cursor.getLong(3)}"
                            val previous = cached(owner, uri.toString(), stamp)
                            if (!everything && previous != null && held(previous.first, previous.second)) continue
                            // Failed files require an explicit retry, rather than being recreated each scan.
                            if (hasPendingSource(owner, "android-media:$uri")) continue
                            val corrected = corrections.original(uri)
                            if (corrected != null) { cache(owner, uri.toString(), stamp, corrected.first, corrected.second); continue }
                            val row = stage(owner, uri, "android-media:$uri", review = false, stopped = stopped)
                            cache(owner, uri.toString(), stamp, row.sha, row.bytes); deliver(row)
                        }
                    }
                }
            }
        }
        if (rows(owner).none { it.state == "failed" }) notice(owner, "")
        changed()
    }
    companion object {
        const val MAX_BYTES = 2L * 1024 * 1024 * 1024
        private const val RESERVE_BYTES = 64L * 1024 * 1024
        fun mediaPermissions() = arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION)
        fun requiresMetadata(context: Context, uri: Uri): Boolean {
            if (uri.authority !in setOf(MediaStore.AUTHORITY, "com.android.providers.media.documents")) return false
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            return mime.isEmpty() || mime.startsWith("image/") || mime.startsWith("video/")
        }
        fun isPicker(uri: Uri) = uri.authority == MediaStore.AUTHORITY && uri.pathSegments.firstOrNull() == "picker"
        fun originalAllowed(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        fun mediaAllowed(context: Context) = listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        fun schedule(context: Context, owner: String, periodic: Boolean, kind: PhotoRunKind = PhotoRunKind.SYNC) {
            val manager = WorkManager.getInstance(context)
            val data = workDataOf("owner" to owner)
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            if (periodic) manager.enqueueUniquePeriodicWork("media-$owner", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<UploadWorker>(15, TimeUnit.MINUTES).setInputData(data).setConstraints(constraints).build())
            manager.enqueueUniqueWork("upload-$owner", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<UploadWorker>().setInputData(workDataOf("owner" to owner, "kind" to kind.name)).setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
        fun cancel(context: Context, owner: String) {
            WorkManager.getInstance(context).cancelUniqueWork("media-$owner")
            WorkManager.getInstance(context).cancelUniqueWork("upload-$owner")
        }
    }
}

class UploadWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val model = (applicationContext as HmcApplication).session
        val owner = inputData.getString("owner") ?: return Result.failure()
        return try { model.deliverUploads(owner, inputData.getString("kind")?.let(PhotoRunKind::valueOf) ?: PhotoRunKind.SYNC) { isStopped }; Result.success() }
        catch (_: UploadStopped) { Result.success() }
        catch (_: OriginalAccessNeeded) { model.uploadNotice(owner, applicationContext.getString(R.string.upload_original_needed)); Result.success() }
        catch (_: SecurityException) { model.uploadNotice(owner, applicationContext.getString(R.string.upload_media_changed)); Result.success() }
        catch (failure: HttpException) {
            model.uploadNotice(owner, when (failure.status) {
                401 -> applicationContext.getString(R.string.upload_sign_in_again)
                413 -> applicationContext.getString(R.string.upload_too_large)
                else -> applicationContext.getString(R.string.upload_http_error, failure.status)
            })
            if (failure.status == 429 || failure.status >= 500) Result.retry() else Result.success()
        }
        catch (_: Exception) { model.uploadNotice(owner, applicationContext.getString(R.string.upload_interrupted)); Result.retry() }
    }
}
