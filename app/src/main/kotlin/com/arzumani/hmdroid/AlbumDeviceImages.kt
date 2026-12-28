package com.arzumani.hmdroid

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.arzumani.hmdroid.sdk.AlbumOriginals
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/** Read-only resolver. Never asks permission, changes a row, or trusts an old URI's bytes. */
internal class AlbumDeviceImages(private val context: Context, private val owner: String) {
    private val uploads get() = (context.applicationContext as HmcApplication).session.uploads
    private var stamp = ""
    private val hashes = mutableMapOf<String, List<Uri>>()
    private fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    @Synchronized fun resolve(resource: JsonObject): Uri? {
        if (!allowed() || !resource.word("mime").orEmpty().startsWith("image/")) { hashes.clear(); stamp = ""; return null }
        val sha = resource.word("sha256") ?: return null
        fun verified(uri: Uri) = uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
            AlbumOriginals.matches(resource) { requireNotNull(context.contentResolver.openInputStream(uri)) }
        val sources = uploads.albumSources(owner, sha).map(Uri::parse)
        sources.firstOrNull(::verified)?.let { return it }
        val freshStamp = MediaStore.getExternalVolumeNames(context).sorted().joinToString { volume ->
            "$volume:${MediaStore.getVersion(context, volume)}:${MediaStore.getGeneration(context, volume)}"
        }
        if (freshStamp != stamp) {
            hashes.clear()
            for (volume in MediaStore.getExternalVolumeNames(context)) {
                val collection = MediaStore.Images.Media.getContentUri(volume)
                context.contentResolver.query(collection, arrayOf("_id"), "is_pending=0 AND is_trashed=0", null, "_id ASC")?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                        runCatching {
                            val hash = MessageDigest.getInstance("SHA-256")
                            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                                    val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n)
                                }
                            }
                            val key = hash.digest().joinToString("") { "%02x".format(it) }
                            hashes[key] = hashes[key].orEmpty() + uri
                        }
                    }
                }
            }
            stamp = freshStamp
        }
        return hashes[sha].orEmpty().firstOrNull(::verified)
    }
    fun read(resource: JsonObject): ByteArray? = runCatching {
        val uri = resolve(resource) ?: return null
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
        bytes.takeIf { AlbumOriginals.matches(resource) { bytes.inputStream() } }
    }.getOrNull()
}
