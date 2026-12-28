package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * What HMeme's Make a meme reads and writes (`api/create/`, the app's own routes, not the app contract's):
 * backgrounds to write on, the household's saved ones, and the finished picture. The words are drawn on the phone.
 */
data class MemeBackground(val kind: String, val name: String, val template: Int?, val url: String?, val thumb: String?, val credit: String?) {
    val id get() = kind + "/" + (template ?: url ?: name)
    /** A saved template is read from this app, never through the link fetcher, which refuses the household's network. */
    val file get() = template?.takeIf { kind == "mine" }?.let { "api/create/templates/$it/file" }

    companion object {
        /** One it does not know is left out; the rest still draw. */
        fun parse(value: JsonElement): MemeBackground? {
            val item = value as? JsonObject ?: return null
            fun word(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
            val kind = word("kind")?.takeIf { it in setOf("mine", "template", "photo") } ?: return null
            val template = (item["id"] as? JsonPrimitive)?.intOrNull
            if (kind == "mine" && template == null || kind != "mine" && word("url") == null) return null
            return MemeBackground(kind, word("name").orEmpty(), template, word("url"), word("thumb"), listOfNotNull(word("licence"), word("creator")).joinToString(" · ").ifEmpty { null })
        }
    }
}

/** `duplicate`: the same picture was there already, and nothing new was stored. */
data class MadeMeme(val id: String, val duplicate: Boolean)

class MemeMakerClient(private val app: AppClient) {
    fun backgrounds(words: String): List<MemeBackground> = words.trim().let { q ->
        app.request("GET", "api/create/backgrounds", parameters = if (q.isEmpty()) emptyMap() else mapOf("q" to q)).list("backgrounds") }
    fun templates(): List<MemeBackground> = app.request("GET", "api/create/templates").list("templates")
    private fun JsonObject?.list(key: String) = (this?.get(key) as? JsonArray ?: throw ProtocolException("Missing $key")).mapNotNull(MemeBackground::parse)

    /** A picture elsewhere on the internet, fetched by the app: it checks the address and the file. */
    fun picture(link: String): ByteArray {
        val data = form("api/create/background", mapOf("url" to link)).let { (it["data_url"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return runCatching { Base64.getDecoder().decode(data.substringAfter(",", "")) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: throw ProtocolException("The app returned no picture")
    }
    /** The words go with the picture: the app searches what was typed. */
    fun save(png: ByteArray, words: String): MadeMeme = form("api/create/", mapOf("caption" to words), png).let {
        MadeMeme((it["id"] as? JsonPrimitive)?.contentOrNull ?: throw ProtocolException("Missing meme id"), (it["duplicate"] as? JsonPrimitive)?.booleanOrNull == true) }

    private fun form(path: String, fields: Map<String, String>, file: ByteArray? = null): JsonObject {
        val boundary = "hmdroid-${UUID.randomUUID()}"
        val body = java.io.ByteArrayOutputStream()
        fields.forEach { (key, value) -> body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n".toByteArray()) }
        if (file != null) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"created.png\"\r\nContent-Type: image/png\r\n\r\n".toByteArray())
            body.write(file); body.write("\r\n".toByteArray())
        }
        body.write("--$boundary--\r\n".toByteArray())
        val answer = app.exchange("POST", path, bytes = body.toByteArray(), contentType = "multipart/form-data; boundary=$boundary", timeout = Duration.ofSeconds(120))
        if (answer.status !in 200..299) throw HttpException(answer.status, answer.body)
        return Json.parseToJsonElement(answer.body.toString(Charsets.UTF_8)).jsonObject
    }
}
