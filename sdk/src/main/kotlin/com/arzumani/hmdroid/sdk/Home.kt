package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

private fun supports(doc: JsonObject, minor: Int): Boolean {
    val v = ContractVersion.parse(doc.text("contract") ?: "0.0")
    return v.major > 1 || v.major == 1 && v.minor >= minor
}
fun HmcClient.home(): JsonObject {
    val doc = apps()
    if (!supports(doc, 52)) return buildJsonObject { put("available", false) }
    val home = doc["home"] as? JsonObject ?: throw ContractException("Missing Home")
    val order = home["order"] as? JsonArray ?: throw ContractException("Missing Home order")
    val rows = doc.objects("apps")
    val keys = order.map { it.jsonPrimitive.content }
    val ids = rows.map { it.text("app")!! }
    val default = home["default"]
    if (keys.distinct().size != keys.size || keys.size > 500 || keys.any { it.isEmpty() || it.toByteArray().size > 128 } ||
        default == null || default != JsonNull && default.jsonPrimitive.content !in ids ||
        rows.any { it.flag("default") != (default != JsonNull && it["app"] == default) } ||
        ids != ids.sortedWith(compareBy<String> { keys.indexOf(it).let { n -> if (n < 0) Int.MAX_VALUE else n } }.thenBy { it }))
        throw ContractException("Invalid Home")
    return JsonObject(home + mapOf("available" to JsonPrimitive(true), "apps" to JsonArray(ids.map(::JsonPrimitive))))
}
fun HmcClient.putHome(values: JsonObject): JsonObject = api("PUT", "home", values)!!
fun HmcClient.badges(): JsonObject = badges(apps())

/** Reuses GET apps from this Home refresh to avoid a second discovery request. */
fun HmcClient.badges(launcher: JsonObject): JsonObject {
    if (!supports(launcher, 51)) return buildJsonObject { put("available", false) }
    val b = api("GET", "badges")!!
    fun invalid(): Nothing = throw ContractException("Invalid badge snapshot")
    fun count(o: JsonObject, key: String): Long = o.integer(key)?.takeIf { it >= 0 } ?: invalid()
    val rows = b["apps"] as? JsonArray ?: invalid()
    var total = count(b["hmc"] as? JsonObject ?: invalid(), "attention")
    val ids = mutableSetOf<String>(); var complete = true
    rows.forEach { raw ->
        val row = raw as? JsonObject ?: invalid()
        if (!ids.add(row.text("app") ?: invalid())) invalid()
        val state = row.text("state")
        if (state !in setOf("ok", "stale", "failed")) invalid()
        if (state != "ok") complete = false
        val attention = count(row, "attention"); val n = count(row, "count")
        if (state == "failed") {
            if (row["incoming"] != JsonNull || row["as_of"] != JsonNull || n != attention) invalid()
        } else if (n != Math.addExact(attention, count(row, "incoming")) || row.text("as_of") == null) invalid()
        total = Math.addExact(total, n)
    }
    if (count(b, "total") != total || b["complete"] != JsonPrimitive(complete)) invalid()
    return JsonObject(b + ("available" to JsonPrimitive(true)))
}
fun HmcClient.attentionUpdate(key: String): JsonObject {
    val item = personApi().attention().objects("items").firstOrNull { it.text("key") == key }
    val update = item?.get("update") as? JsonObject ?: throw HttpException(404, ByteArray(0))
    val action = update.text("action")
    val started: JsonElement = when (action) {
        null, "update", "refresh" -> personApi().opsRun(update.text("app")!!, action ?: "update", update.text("tag")!!).let {
            buildJsonObject { put("op", it["op"] ?: JsonNull) }
        }
        "hmc" -> personApi().updateHmc(update.text("tag")!!).let { buildJsonObject { put("tag", it["tag"]!!) } }
        else -> JsonNull
    }
    return buildJsonObject { put("action", action?.let(::JsonPrimitive) ?: JsonNull); put("started", started) }
}
