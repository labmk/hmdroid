package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

data class SyncBoardSave(val saved: Boolean, val board: JsonObject)

fun HmcClient.syncBoard(): JsonObject = requireNotNull(api("GET", "sync-board"))

fun HmcClient.saveSyncBoard(revision: Long, values: JsonObject): SyncBoardSave = try {
    SyncBoardSave(true, hmcWrite("PUT", "sync-board", values, mapOf("If-Match" to "\"$revision\"")))
} catch (error: HttpException) {
    if (error.status != 412) throw error
    val current = parseObject(error.responseBody)["current"] as? JsonObject ?: throw ProtocolException("Missing current sync board")
    SyncBoardSave(false, current)
}

fun HmcClient.reportPhotoSync(device: String, name: String, lastRun: JsonElement? = null): JsonObject {
    if (!device.matches(Regex("[A-Za-z0-9._-]{1,64}")) || device in setOf(".", "..")) throw HttpException(400, ByteArray(0))
    return hmcWrite("PUT", "sync-board/devices/$device", buildJsonObject {
        put("name", name)
        lastRun?.let { put("last_run", it) }
    })
}

sealed interface PhotoSyncWrite {
    data class Applied(val reply: JsonObject) : PhotoSyncWrite
    data class BoardChanged(val revision: Long) : PhotoSyncWrite
    data class ConfirmationRequired(val count: Long) : PhotoSyncWrite
}

fun AppClient.photoProof(path: String, items: JsonArray): JsonObject =
    requireNotNull(request("POST", photoRoute(path, "proof"), buildJsonObject { put("items", items) }))

fun AppClient.binnedPhotos(path: String, after: String?, limit: Int?): JsonObject = photoPage(path, "bin", after, limit)

fun AppClient.photoDeletionFeed(path: String, after: String?, limit: Int?): JsonObject = photoPage(path, "deletes", after, limit)

fun AppClient.restoreBinnedPhotos(path: String, uris: JsonArray, key: String): JsonObject = parseObject(
    exchange("POST", photoRoute(path, "bin/restore"), buildJsonObject { put("uris", uris) },
        headers = mapOf("Idempotency-Key" to key)).success().body
)

fun AppClient.binPhotos(path: String, items: JsonArray, device: String, revision: Long, key: String, confirmed: Boolean): PhotoSyncWrite =
    photoWrite(path, "bin", revision, key, buildJsonObject {
        put("items", items); put("device", device); put("confirmed", confirmed)
    })

fun AppClient.writePhotoAlbums(path: String, operations: JsonArray, device: String, revision: Long, key: String): PhotoSyncWrite =
    photoWrite(path, "albums", revision, key, buildJsonObject { put("ops", operations); put("device", device) })

private fun photoRoute(path: String, route: String) = path.trimEnd('/') + "/" + route

private fun AppClient.photoPage(path: String, route: String, after: String?, limit: Int?): JsonObject =
    requireNotNull(request("GET", photoRoute(path, route), parameters = buildMap {
        after?.let { put("after", it) }
        limit?.let { put("limit", it.toString()) }
    }))

private fun AppClient.photoWrite(path: String, route: String, revision: Long, key: String, body: JsonObject): PhotoSyncWrite {
    val response = exchange("POST", photoRoute(path, route), body,
        headers = mapOf("Idempotency-Key" to key, "X-HM-Board" to revision.toString()))
    if (response.status != 409) return PhotoSyncWrite.Applied(parseObject(response.success().body))
    val reply = parseObject(response.body)
    reply.integer("revision")?.let { return PhotoSyncWrite.BoardChanged(it) }
    if (route == "bin" && reply.text("error") == "burst") {
        reply.integer("count")?.let { return PhotoSyncWrite.ConfirmationRequired(it) }
    }
    throw HttpException(response.status, response.body, response.headers)
}

sealed interface ReceiptRecovery {
    data class Linked(val original: Long, val by: Long, val state: String) : ReceiptRecovery
    data class Refused(val reason: String) : ReceiptRecovery
}

fun HmcClient.recoverReceipt(original: Long, copy: Long): ReceiptRecovery = try {
    val reply = hmcWrite("POST", "receipts/$original/recovery", buildJsonObject { put("by", copy) })
    ReceiptRecovery.Linked(reply.integer("original") ?: throw ProtocolException("Missing original receipt"),
        reply.integer("by") ?: throw ProtocolException("Missing copy receipt"),
        reply.text("state") ?: throw ProtocolException("Missing recovery state"))
} catch (error: HttpException) {
    if (error.status != 409) throw error
    ReceiptRecovery.Refused(parseObject(error.responseBody).text("error") ?: throw ProtocolException("Missing refusal reason"))
}
