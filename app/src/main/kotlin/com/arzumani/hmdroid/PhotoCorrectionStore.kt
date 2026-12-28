package com.arzumani.hmdroid

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal class PhotoCorrectionResult {
    var written = 0; var reverted = 0; var leftAlone = 0
}
/** What waits for the person's yes: the system asks before another app's picture is changed. */
internal data class PhotoCorrectionReview(val owner: String, val items: Map<String, Uri>)

/**
 * Corrected versions accepted in HMFoto, written over this device's own copy (§17 Corrections).
 * Android has no edit that keeps the original, so the exact original bytes are kept here first and a write is
 * only ever made over bytes this app knows: the uploaded original, or its own earlier correction.
 */
internal class PhotoCorrectionStore(private val context: Context, private val db: SQLiteDatabase, private val open: (Uri) -> InputStream) {
    private val directory = context.noBackupFilesDir.resolve("corrections").apply { mkdirs() }

    init {
        for (table in listOf(
            "correction_feed(owner TEXT PRIMARY KEY, cursor TEXT NOT NULL)",
            "correction_pending(owner TEXT NOT NULL, item TEXT NOT NULL, sha TEXT NOT NULL, corrected TEXT, PRIMARY KEY(owner,item))",
            // `done` 0 is an announced write: after a crash the picture may be the original, the correction or half of it.
            "correction_active(media TEXT PRIMARY KEY, owner TEXT NOT NULL, item TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, corrected TEXT NOT NULL, written TEXT NOT NULL, done INTEGER NOT NULL)",
        )) db.execSQL("CREATE TABLE IF NOT EXISTS $table")
    }

    private data class Source(val media: Uri, val sha: String, val bytes: Long)
    private data class Active(val item: String, val sha: String, val bytes: Long, val corrected: String, val written: String, val done: Boolean)
    private data class Pending(val item: String, val sha: String, val corrected: String?)

    /** This device's one original of [item]. Two copies of the same photograph leave no single picture to write. */
    private fun source(owner: String, item: String): Source? = db.rawQuery("SELECT media,sha,bytes FROM hmf_original WHERE owner=? AND item=?", arrayOf(owner, item)).use {
        if (it.count == 1 && it.moveToFirst()) mediaStoreOriginal(it.getString(0))?.takeIf { media -> media.pathSegments[1] == "images" }
            ?.let { media -> Source(media, it.getString(1), it.getLong(2)) } else null
    }
    private fun active(media: Uri): Active? = db.rawQuery("SELECT item,sha,bytes,corrected,written,done FROM correction_active WHERE media=?", arrayOf(media.toString())).use {
        if (it.moveToFirst()) Active(it.getString(0), it.getString(1), it.getLong(2), it.getString(3), it.getString(4), it.getInt(5) == 1) else null
    }
    private fun pending(owner: String): List<Pending> = db.rawQuery("SELECT item,sha,corrected FROM correction_pending WHERE owner=? ORDER BY item", arrayOf(owner)).use {
        buildList { while (it.moveToNext()) add(Pending(it.getString(0), it.getString(1), it.getString(2))) }
    }
    @Synchronized fun pendingCount(owner: String): Int = pending(owner).size

    /** The upload this picture still is, while it carries exactly what this app wrote. Null when it is the person's again. */
    @Synchronized fun original(media: Uri): Pair<String, Long>? {
        val active = active(media) ?: return null
        // An unfinished write is never taken for a new photograph; [apply] settles it first.
        return if (!active.done || digest(media) == active.written) active.sha to active.bytes else null
    }

    /** Walks the versions feed. Nothing is written here: that needs the person. */
    @Synchronized fun follow(owner: String, app: AppClient, declaration: PhotoSyncDeclaration) {
        var cursor = db.rawQuery("SELECT cursor FROM correction_feed WHERE owner=?", arrayOf(owner)).use { if (it.moveToFirst()) it.getString(0) else null }
        repeat(20) {
            val page = app.photoVersions(declaration.path, cursor)
            var last = cursor?.toLong() ?: 0
            val versions = (page["versions"] as? JsonArray ?: throw ProtocolException("Missing photo versions")).map { value ->
                val row = value as? JsonObject ?: throw ProtocolException("Invalid photo version")
                val id = (row["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > last } ?: throw ProtocolException("Photo versions did not advance")
                last = id
                val corrected = if (row["corrected"] == JsonNull) null else row.word("corrected") ?: throw ProtocolException("Invalid photo version")
                Pending(row.word("uri") ?: throw ProtocolException("Invalid photo version"), row.word("sha256") ?: throw ProtocolException("Invalid photo version"), corrected)
            }
            val next = page.word("next")
            if (next != null && (next != last.toString() || versions.isEmpty())) throw ProtocolException("Photo versions did not advance")
            db.transaction {
                for (version in versions) {
                    val source = source(owner, version.item)?.takeIf { it.sha == version.sha } ?: continue
                    // The last entry is the item's state; one this device already shows is no work.
                    db.delete("correction_pending", "owner=? AND item=?", arrayOf(owner, version.item))
                    val active = active(source.media)
                    if (active?.corrected == version.corrected && active?.done != false) continue
                    db.execSQL("INSERT INTO correction_pending(owner,item,sha,corrected) VALUES(?,?,?,?)", arrayOf<Any?>(owner, version.item, version.sha, version.corrected))
                }
                if (versions.isNotEmpty()) db.execSQL("INSERT OR REPLACE INTO correction_feed(owner,cursor) VALUES(?,?)", arrayOf<Any>(owner, last.toString()))
            }
            cursor = last.toString()
            if (next == null) return
        }
    }

    @Synchronized fun review(owner: String): PhotoCorrectionReview = PhotoCorrectionReview(owner, buildMap {
        for (row in pending(owner)) {
            val source = source(owner, row.item)
            if (source == null || !exists(source.media)) drop(owner, row.item) else put(row.item, source.media)
        }
    })

    /** After the person agreed for exactly these pictures. */
    @Synchronized fun apply(review: PhotoCorrectionReview, app: AppClient, declaration: PhotoSyncDeclaration, current: () -> Boolean): PhotoCorrectionResult {
        val result = PhotoCorrectionResult()
        val rows = pending(review.owner).associateBy { it.item }
        for ((item, media) in review.items) {
            if (!current()) throw UploadStopped()
            val row = rows[item] ?: continue
            val source = source(review.owner, item)?.takeIf { it.media == media && it.sha == row.sha } ?: continue
            settle(source.media)
            val active = active(media); val now = digest(media)
            val ours = active != null && now == active.written
            when {
                row.corrected == null -> {
                    if (ours) { restore(media, active!!); result.reverted++ } else if (active != null && now != active.sha) result.leftAlone++
                    forget(media)
                }
                ours && active?.corrected == row.corrected -> Unit
                ours || now == source.sha -> when (val image = app.photoVersionImage(declaration.path, item, row.corrected)) {
                    PhotoVersionImage.Changed -> continue // A newer version is in the feed.
                    is PhotoVersionImage.Png -> if (write(review.owner, item, source, row.corrected, image.bytes, current)) result.written++ else result.leftAlone++
                }
                else -> result.leftAlone++ // The person edited it since.
            }
            drop(review.owner, item)
        }
        return result
    }

    private fun drop(owner: String, item: String) { db.delete("correction_pending", "owner=? AND item=?", arrayOf(owner, item)) }
    private fun forget(media: Uri) {
        val sha = active(media)?.sha
        db.delete("correction_active", "media=?", arrayOf(media.toString()))
        if (sha != null && db.rawQuery("SELECT 1 FROM correction_active WHERE sha=?", arrayOf(sha)).use { !it.moveToFirst() }) kept(sha).delete()
    }

    /** An interrupted write ends as one of the two pictures it was between. */
    private fun settle(media: Uri) {
        val active = active(media)?.takeIf { !it.done } ?: return
        when (digest(media)) {
            active.written -> db.execSQL("UPDATE correction_active SET done=1 WHERE media=?", arrayOf(media.toString()))
            active.sha -> forget(media)
            else -> { restore(media, active); forget(media) }
        }
    }
    private fun restore(media: Uri, active: Active) {
        val original = kept(active.sha)
        if (!original.isFile || original.inputStream().use(::digest) != active.sha) throw IOException("The kept original is damaged")
        db.execSQL("UPDATE correction_active SET done=0 WHERE media=?", arrayOf(media.toString()))
        replace(media, original)
        if (digest(media) != active.sha) throw IOException("The original could not be restored")
    }

    private fun write(owner: String, item: String, source: Source, corrected: String, png: ByteArray, current: () -> Boolean): Boolean {
        val original = kept(source.sha)
        if (!original.isFile || original.inputStream().use(::digest) != source.sha) keep(source, original)
        val prepared = File.createTempFile("correction-", ".tmp", directory)
        try {
            if (!encode(original, png, prepared)) return false
            val written = prepared.inputStream().use(::digest)
            if (!current()) throw UploadStopped()
            db.execSQL("INSERT OR REPLACE INTO correction_active(media,owner,item,sha,bytes,corrected,written,done) VALUES(?,?,?,?,?,?,?,0)",
                arrayOf<Any>(source.media.toString(), owner, item, source.sha, source.bytes, corrected, written))
            replace(source.media, prepared)
            settle(source.media)
            return active(source.media)?.done == true
        } finally { prepared.delete() }
    }

    private fun keep(source: Source, target: File) {
        val temporary = File.createTempFile("original-", ".tmp", directory)
        try {
            open(source.media).use { input -> temporary.outputStream().use { input.copyTo(it); it.fd.sync() } }
            if (temporary.inputStream().use(::digest) != source.sha || !temporary.renameTo(target)) throw IOException("The original could not be kept")
        } finally { temporary.delete() }
    }
    private fun replace(media: Uri, from: File) {
        val descriptor = context.contentResolver.openFileDescriptor(media, "rwt") ?: throw IOException("The picture is unavailable")
        descriptor.use { java.io.FileOutputStream(it.fileDescriptor).use { output -> from.inputStream().use { input -> input.copyTo(output) }; output.fd.sync() } }
    }

    /** False when this picture cannot carry the correction as it is: another size, another format, or a moving photo. */
    private fun encode(original: File, png: ByteArray, output: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(original.path, it) }
        val turned = ExifInterface(original.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 5..8
        val (width, height) = if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        val shown = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(png, 0, png.size, it) }
        if (shown.outWidth != width || shown.outHeight != height) return false
        if (bounds.outMimeType == "image/png") { output.outputStream().use { it.write(png); it.fd.sync() }; return true }
        if (bounds.outMimeType != "image/jpeg") return false
        val head = original.inputStream().use(::jpegHead) ?: return false
        if (head.moving) return false
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(png))) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
        } catch (_: OutOfMemoryError) { return false }
        val jpeg = try { ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, it)) }.toByteArray() } finally { bitmap.recycle() }
        // Date, place and camera stay with the picture; the encoder wrote its colour profile already.
        output.outputStream().use { it.write(jpeg, 0, 2); head.exif?.let(it::write); it.write(jpeg, 2, jpeg.size - 2) }
        if (head.exif != null) ExifInterface(output.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "1"); saveAttributes() }
        java.io.RandomAccessFile(output, "rw").use { it.fd.sync() }
        return true
    }

    private fun kept(sha: String) = directory.resolve("$sha.original")
    private fun exists(media: Uri) = context.contentResolver.query(media, arrayOf("_id"), null, null, null)?.use { it.moveToFirst() } ?: throw IOException("Photo library unavailable")
    private fun digest(media: Uri): String = open(media).use(::digest)
    private fun digest(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(64 * 1024)
        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

internal class JpegHead(val exif: ByteArray?, val moving: Boolean)
/** The metadata segments before a JPEG's picture, or null when they cannot be read. */
internal fun jpegHead(input: InputStream): JpegHead? {
    val data = java.io.DataInputStream(input.buffered())
    var exif: ByteArray? = null; var moving = false
    return try {
        if (data.readUnsignedShort() != 0xffd8) return null
        while (true) {
            if (data.readUnsignedByte() != 0xff) return null
            var marker = data.readUnsignedByte(); while (marker == 0xff) marker = data.readUnsignedByte()
            if (marker == 0xda) return JpegHead(exif, moving)
            val length = data.readUnsignedShort(); if (length < 2) return null
            val body = ByteArray(length - 2).also(data::readFully)
            if (marker == 0xe1) {
                if (exif == null && body.size > 6 && String(body, 0, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000")
                    exif = byteArrayOf(-1, 0xe1.toByte(), (length shr 8).toByte(), length.toByte()) + body
                else if (Regex("(MotionPhoto|MicroVideo)(=\"|>)1").containsMatchIn(String(body, Charsets.ISO_8859_1))) moving = true
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    } catch (_: java.io.EOFException) { null }
}
