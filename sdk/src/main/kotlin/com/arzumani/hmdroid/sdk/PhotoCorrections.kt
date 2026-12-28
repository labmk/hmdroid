package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

/** §17 Corrections: a device reviews its person's findings and reads corrected versions. */
sealed interface PhotoVersionImage {
    class Png(val bytes: ByteArray) : PhotoVersionImage
    /** The item moved on since that digest was read: read the versions again. */
    data object Changed : PhotoVersionImage
}

private val DIGEST = Regex("[0-9a-f]{64}")
private val PNG = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

fun AppClient.photoFindings(path: String, state: String? = null, uri: String? = null, after: String? = null, limit: Int? = null): JsonObject =
    requireNotNull(request("GET", route(path, "corrections"), parameters = buildMap {
        state?.let { put("state", it) }; uri?.let { put("uri", it) }
        after?.let { put("after", it) }; limit?.let { put("limit", it.toString()) }
    }))

fun AppClient.photoPreview(path: String, id: Long, after: Boolean): ByteArray {
    require(id > 0) { "Invalid finding" }
    return png(exchange("GET", route(path, "corrections/$id/preview"), parameters = mapOf("side" to if (after) "after" else "before")).success())
}

fun AppClient.decidePhotos(path: String, decisions: JsonArray, key: String): JsonObject =
    keyed(route(path, "corrections/decide"), buildJsonObject { put("decisions", decisions) }, key)

fun AppClient.acceptPhotosAbove(path: String, confidence: Double, uris: JsonArray?, key: String): JsonObject {
    require(confidence in 0.0..1.0) { "Invalid confidence" }
    return keyed(route(path, "corrections/accept-above"), buildJsonObject { put("min_confidence", confidence); uris?.let { put("uris", it) } }, key)
}

fun AppClient.photoVersions(path: String, after: String? = null, limit: Int? = null): JsonObject =
    requireNotNull(request("GET", route(path, "versions"), parameters = buildMap {
        after?.let { put("after", it) }; limit?.let { put("limit", it.toString()) }
    }))

fun AppClient.photoVersionImage(path: String, uri: String, corrected: String): PhotoVersionImage {
    require(DIGEST.matches(corrected)) { "Invalid digest" }
    val response = try { exchange("GET", route(path, "versions/file"), parameters = mapOf("uri" to uri, "corrected" to corrected)).success() }
    catch (error: HttpException) {
        if (error.status == 404 && runCatching { parseObject(error.responseBody).text("error") }.getOrNull() == "changed") return PhotoVersionImage.Changed
        throw error
    }
    val bytes = png(response)
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    // The bytes prove the version; a proxy may weaken or drop the tag (hmobile#443).
    if (digest != corrected) throw ProtocolException("Corrected image does not match its version")
    return PhotoVersionImage.Png(bytes)
}

private fun route(path: String, route: String) = path.trimEnd('/') + "/" + route
private fun AppClient.keyed(route: String, body: JsonObject, key: String): JsonObject =
    parseObject(exchange("POST", route, body, headers = mapOf("Idempotency-Key" to key)).success().body)
private fun png(response: WireResponse): ByteArray {
    if (response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() != "image/png" ||
        response.body.size < PNG.size || !response.body.copyOf(PNG.size).contentEquals(PNG)) throw ProtocolException("Expected a PNG")
    return response.body
}
