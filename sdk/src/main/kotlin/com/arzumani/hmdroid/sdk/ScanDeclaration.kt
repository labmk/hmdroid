package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*

/** Optional public GET apps capability, never inferred from an app's name. */
data class ScanDeclaration(val label: String, val hint: String?) {
    companion object {
        fun from(app: JsonObject): ScanDeclaration? {
            val value = app["scan"]?.takeUnless { it == JsonNull } ?: return null
            val fields = value as? JsonObject ?: throw ProtocolException("Invalid scan capability")
            val label = (fields["label"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.isNotBlank() } ?: throw ProtocolException("Missing scan label")
            val hint = fields["hint"]?.takeUnless { it == JsonNull }?.let {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                    ?: throw ProtocolException("Invalid scan hint")
            }
            return ScanDeclaration(label, hint)
        }
    }
}
