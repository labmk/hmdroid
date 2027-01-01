package com.arzumani.hmdroid

import kotlinx.serialization.json.JsonObject

internal fun JsonObject.treeReferences(key: String, kind: String): List<String> {
    val prefix = "hm://hmtree/$kind/"
    return words(key).filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.distinct()
}

internal data class TreePersonChoice(val id: String, val name: String, val detail: String = "") {
    val label get() = if (detail.isEmpty()) name else "$name\n$detail"
}

internal class TreePersonForm private constructor(val subject: String, val relatives: Map<String, List<String>>?) {
    fun accepts(relation: String?, person: String?): Boolean =
        !person.isNullOrBlank() && person != subject && (relatives == null || person in relatives[relation].orEmpty())

    companion object {
        fun of(action: JsonObject, item: JsonObject): TreePersonForm? {
            val name = action.word("id").orEmpty()
            if (name != "detach" && !name.startsWith("attach_")) return null
            if (action.objects("form").none { it.word("key") == "person" && it.word("type") == "item" && it.word("of") == "person" }) return null
            val id = item.word("id") ?: return null
            val relatives = if (name == "detach") mapOf("parent" to "parents", "child" to "children", "spouse" to "partners")
                .mapValues { (_, key) -> item.treeReferences(key, "person").filterNot { it == id } } else null
            return TreePersonForm(id, relatives)
        }
    }
}
