package com.arzumani.hmdroid

import com.arzumani.hmdroid.sdk.BrowserPolicy
import com.arzumani.hmdroid.sdk.PersonApi
import com.arzumani.hmdroid.sdk.ProtocolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.net.URI

internal data class AttentionSnapshot(val items: List<AttentionItem>) {
    val open = items.filter { it.isOpen }
    val history = items.filter { it.ack != null }
    val urgent = open.any { it.severity == "red" }

    companion object {
        fun from(response: JsonObject): AttentionSnapshot {
            if (response["items"] !is JsonArray) throw ProtocolException("Missing Attention items")
            return AttentionSnapshot(response.objects("items").map(::AttentionItem)
                .filterNot { it.ack?.flag("dismissed") == true }
                .distinctBy { it.key })
        }
    }
}

internal class AttentionItem(private val record: JsonObject) {
    val key = record.word("key")?.takeIf(String::isNotBlank) ?: throw ProtocolException("Missing Attention key")
    val severity = record.word("severity").orEmpty()
    val text = record.word("text").orEmpty()
    val needsReason = severity == "red"
    fun allowsAttentionReason(reason: String) = !needsReason || reason.isNotBlank()
    val subject = record.word("subject")
    val status = record.word("status")
    val reason = record.word("reason")
    val facts = record.objects("facts")
    val ack = record["ack"] as? JsonObject
    // Unknown severities stay visible for inspection without increasing the actionable count.
    val isOpen = (record["ack"] == null || record["ack"] == JsonNull) && severity in setOf("red", "yellow")
    private val update = record["update"] as? JsonObject
    private val app = update?.word("app")
    private val action = update?.word("action") ?: "update"
    val tag = update?.word("tag")
    val running = update?.word("running")
    val updateBusy = update?.flag("busy") == true
    val canUpdate = isOpen && !tag.isNullOrBlank() && !app.isNullOrBlank() &&
        action in setOf("hmc", "update", "refresh")

    fun matchesOffer(other: AttentionItem): Boolean =
        canUpdate && other.canUpdate && !other.updateBusy && app == other.app && action == other.action && tag == other.tag

    fun startUpdate(api: PersonApi) {
        require(canUpdate && !updateBusy)
        if (action == "hmc") api.updateHmc(requireNotNull(tag))
        else api.opsRun(requireNotNull(app), action, tag)
    }

    fun destination(origin: URI): URI? = record.word("href")?.takeIf(String::isNotBlank)?.let { href ->
        runCatching { origin.resolve(href) }.getOrNull()?.takeIf(BrowserPolicy(origin)::allows)
    }
}
