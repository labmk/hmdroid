package com.arzumani.hmdroid

import android.net.Uri
import androidx.core.net.toUri
import android.provider.MediaStore
import com.arzumani.hmdroid.sdk.AppClient
import com.arzumani.hmdroid.sdk.ProtocolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URI

internal data class DeviceDelete(val id: Long, val archiveUri: String)
internal data class DeviceDeletePage(val requests: List<DeviceDelete>, val next: Long)
internal data class DeviceDeleteProof(val id: Long, val media: Uri, val sha: String, val bytes: Long)
internal data class DeviceDeleteReview(val owner: String, val originals: List<DeviceDeleteProof>, val unverified: Int)

internal fun AppClient.deviceDeletes(after: Long): DeviceDeletePage {
    val reply = request("GET", "api/memes/device-delete-requests",
        parameters = mapOf("after" to after.toString(), "limit" to "100"))
        ?: throw ProtocolException("Missing HMFoto device deletion page")
    var cursor = after
    val values = (reply["requests"] as? JsonArray) ?: throw ProtocolException("Missing HMFoto device deletions")
    if (values.size > 100) throw ProtocolException("Too many HMFoto device deletions")
    val rows = values.map { entry ->
        val item = entry as? JsonObject ?: throw ProtocolException("Invalid HMFoto device deletion")
        val id = item["id"]?.jsonPrimitive?.longOrNull ?: throw ProtocolException("Missing HMFoto device deletion ID")
        val address = item.word("uri") ?: throw ProtocolException("Missing HMFoto deletion URI")
        if (id <= cursor) throw ProtocolException("Invalid HMFoto device deletion order")
        cursor = id
        DeviceDelete(id, address)
    }
    val next = reply["next"]?.jsonPrimitive?.longOrNull
    if (next != cursor) throw ProtocolException("Invalid HMFoto device deletion cursor")
    return DeviceDeletePage(rows, cursor)
}

internal fun isHmFotoUri(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "hm" && uri.host == "hmfoto" && uri.rawAuthority == "hmfoto" &&
        uri.rawQuery == null && uri.rawFragment == null &&
        uri.rawPath.orEmpty().split('/').let { it.size == 3 && it[1].isNotBlank() && it[2].isNotBlank() }
}.getOrDefault(false)

internal fun mediaStoreOriginal(text: String): Uri? {
    val uri = text.toUri()
    val path = uri.pathSegments
    return uri.takeIf {
        it.scheme == "content" && it.authority == MediaStore.AUTHORITY &&
            it.query == null && it.fragment == null && path.size == 4 &&
            path[0] != "picker" && path[1] in setOf("images", "video") && path[2] == "media" &&
            (path[3].toLongOrNull() ?: 0) > 0
    }
}

/** The device's library through MediaStore. Only full access to photos and videos counts as seeing it. */
internal class DevicePhotoLibrary(private val context: android.content.Context, private val same: (String, String, Long) -> Boolean) : PhotoLibrary {
    private fun granted(permission: String) = androidx.core.content.ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    override fun continuity(): String? {
        if (!granted(android.Manifest.permission.READ_MEDIA_IMAGES) || !granted(android.Manifest.permission.READ_MEDIA_VIDEO)) return null
        return MediaStore.getExternalVolumeNames(context).sorted().joinToString(",") { it + "=" + MediaStore.getVersion(context, it) }
    }
    override fun present() = ids("is_pending=0 AND is_trashed=0")
    override fun favourites() = ids("is_pending=0 AND is_trashed=0 AND is_favorite=1")
    override fun matches(media: String, sha: String, bytes: Long) = same(media, sha, bytes)
    private fun ids(where: String): Set<String> = buildSet {
        for (volume in MediaStore.getExternalVolumeNames(context)) for (collection in listOf(MediaStore.Images.Media.getContentUri(volume), MediaStore.Video.Media.getContentUri(volume))) {
            // No answer is not an empty library: everything would look deleted.
            val rows = context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), where, null, null) ?: throw java.io.IOException("Photo library unavailable")
            rows.use { while (it.moveToNext()) add(android.content.ContentUris.withAppendedId(collection, it.getLong(0)).toString()) }
        }
    }
}
