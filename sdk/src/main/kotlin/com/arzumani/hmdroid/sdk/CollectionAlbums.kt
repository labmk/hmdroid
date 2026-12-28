package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.io.InputStream
import java.math.BigInteger
import java.security.MessageDigest

data class AlbumMember(val uri: String, val resource: JsonObject)
data class CollectionAlbum(val uri: String, val title: String, val members: List<AlbumMember>)

/** HMFoto's public collection shape, carried by pinned §16. No device writes. */
object CollectionAlbums {
    fun read(store: CarriedStore, memberKind: String): List<CollectionAlbum> {
        require(store.app == "hmfoto" && memberKind !in setOf("collection", "place", "person") && memberKind.isNotBlank())
        val contract = store.metadata()?.get("contract")?.jsonObject ?: return emptyList()
        require(contract["sync"]?.jsonObject?.array("kinds") == listOf(JsonPrimitive("collection")))
        val publication = store.publication() ?: return emptyList()
        val byMember = mutableMapOf<String, JsonObject>()
        val byPath = mutableMapOf<String, JsonObject>()
        val byHash = mutableMapOf<String, Pair<Long?, String?>>()
        return publication["rows"]!!.jsonObject.map { (uri, raw) ->
            val change = raw.jsonObject
            require(change.text("uri") == uri && uri.matches(Regex("hm://hmfoto/collection/[0-9]+")))
            require(change.integer("rev")!! <= publication.integer("as_of")!! && !change.flag("deleted"))
            val item = change["item"]!!.jsonObject
            require(item.text("id") == uri.substringAfterLast('/') && item["items"] is JsonArray)
            val title = item.text("title")?.takeIf { it.isNotBlank() } ?: throw ProtocolException("Album title missing")
            val members = item.array("items")
            val resources = change.objects("resources")
            require(item.integer("count") == members.size.toLong() && resources.size == members.size)
            val mapped = members.zip(resources).map { (value, resource) ->
                val member = value.jsonPrimitive.content
                require(member.matches(Regex("hm://hmfoto/${Regex.escape(memberKind)}/[A-Za-z0-9._-]{1,64}")))
                require(resource.flag("optional") && resource.text("mime").orEmpty().let { it.startsWith("image/") || it.startsWith("video/") })
                require(byMember.put(member, resource).let { it == null || it == resource })
                require(byPath.put(resource.text("path")!!, resource).let { it == null || it == resource })
                val shape = resource.integer("bytes") to resource.text("mime")
                require(byHash.put(resource.text("sha256")!!, shape).let { it == null || it == shape })
                AlbumMember(member, resource)
            }
            require(mapped.map { it.uri }.distinct().size == mapped.size)
            CollectionAlbum(uri, title, mapped)
        }.sortedByDescending { BigInteger(it.uri.substringAfterLast('/')) } // Published collection list order, independent of revision order.
    }
}

/** Exact original identity, never a name, timestamp or visual similarity match. */
object AlbumOriginals {
    fun matches(resource: JsonObject, input: () -> InputStream): Boolean = runCatching {
        val hash = MessageDigest.getInstance("SHA-256")
        var count = 0L
        input().use { source ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val n = source.read(buffer); if (n < 0) break
                count += n; if (count > resource.integer("bytes")!!) return false
                hash.update(buffer, 0, n)
            }
        }
        count == resource.integer("bytes") && hash.digest().joinToString("") { "%02x".format(it) } == resource.text("sha256")
    }.getOrDefault(false)
}
