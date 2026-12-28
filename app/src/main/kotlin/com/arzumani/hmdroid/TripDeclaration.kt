package com.arzumani.hmdroid

import com.arzumani.hmdroid.sdk.ViewsDocument
import kotlinx.serialization.json.*

/** Capabilities come from the public declaration and current trip, never guessed URLs. */
internal class TripDeclaration(val views: ViewsDocument) {
    val entity = views.entity("trip")
    fun entity(kind: String) = views.entities.firstOrNull { it.word("kind") == kind }
    fun filtered(kind: String) = entity(kind)?.get("list")?.jsonObject?.objects("filters")?.any { it.word("key") == "trip" } == true
    fun searchable(kind: String) = filtered(kind) && entity(kind)?.get("list")?.jsonObject?.flag("search") == true
    fun files(trip: JsonObject, key: String): List<JsonObject> {
        if (entity.objects("fields").none { it.word("key") == key && it.word("type") == "file" }) return emptyList()
        return when (val value = trip[key]) { is JsonArray -> value.filterIsInstance<JsonObject>(); is JsonObject -> listOf(value); else -> emptyList() }
    }
    fun actions(trip: JsonObject) = views.offered("trip", trip).filter(::supportsTripForm)
    fun action(trip: JsonObject, id: String) = actions(trip).firstOrNull { it.word("id") == id }
    val start get() = entity.objects("actions").firstOrNull { it.word("id") == "start" && "{id}" !in it.word("path").orEmpty() && supportsNativeForm(it) }
    fun archive(trip: JsonObject) = actions(trip).firstOrNull { it.word("id") == "edit" && it.objects("form").any { f -> f.word("key") == "archived" && f.word("type") == "bool" } }
    fun map(records: List<JsonObject>) = entity("record")?.let { e ->
        val geo = e.objects("fields").firstOrNull { it.word("role") == "geo" }?.word("key")
        "map" in e.words("layouts") && records.any { it[geo] is JsonObject }
    } == true
    fun importTarget(contract: JsonObject, trip: JsonObject): JsonArray? {
        val ingest = contract["ingest"] as? JsonObject ?: return null
        if ("trip" !in ingest.words("into") || "booking" !in ingest.words("hints")) return null
        return JsonArray(listOf(buildJsonObject { put("app", views.app!!); put("hint", "booking"); put("into", "hm://${views.app}/trip/${trip.word("id")!!}") }))
    }
    fun passIds(trip: JsonObject): List<String> {
        val pass = entity("pass") ?: return emptyList()
        if (entity.objects("fields").none { it.word("key") == "pass_cards" && it.word("type") == "ref" && it.word("of") == "pass" && it.flag("many") })
            return emptyList()
        val fields = pass.objects("fields").associate { it.word("key") to it.word("type") }
        if (fields["title"] != "text" || fields["who"] != "text" || fields["symbol"] != "image" || fields["original"] != "file")
            return emptyList()
        return references(trip, "pass_cards", "pass").distinct()
    }

    fun references(trip: JsonObject, key: String, kind: String) = trip.words(key).mapNotNull { uri ->
        val prefix = "hm://${views.app}/$kind/"
        uri.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }
    }
}
internal data class TripSnapshot(val trip: JsonObject, val records: List<JsonObject>, val gaps: List<JsonObject>,
    val notes: List<JsonObject>, val photos: List<JsonObject>, val documents: List<JsonObject>)
internal data class TripResult(val kind: String, val item: JsonObject)

internal fun supportsTripForm(action: JsonObject) = action.objects("form").all { it.word("type") == "file" || supportsNativeForm(buildJsonObject { put("form", JsonArray(listOf(it))) }) }
