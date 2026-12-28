package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class TokenException(val verdict: String) : Exception("Access token rejected: $verdict")
data class TokenClaims(val subject: String, val issuedAt: Long, val expiresAt: Long)

/** Implements the ordered verdicts of contract §3; never includes a token in errors. */
class AccessTokenVerifier(jwks: JsonObject, private val audience: String, private val leeway: Long = 30) {
    private val keys: Map<String, PublicKey>
    init {
        require(leeway >= 0 && leeway <= 900)
        val entries = (jwks["keys"] as? JsonArray).orEmpty().mapNotNull { value ->
            val key = value as? JsonObject ?: return@mapNotNull null
            if (key.text("kty") != "OKP" || key.text("crv") != "Ed25519") return@mapNotNull null
            val kid = key.text("kid") ?: return@mapNotNull null
            val raw = runCatching { decode(key.text("x") ?: "") }.getOrNull()
                ?.takeIf { it.size == 32 } ?: return@mapNotNull null
            val prefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)
            kid to KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(prefix + raw))
        }
        require(entries.map { it.first }.distinct().size == entries.size) { "Duplicate JWKS key ids" }
        keys = entries.toMap()
    }

    fun verify(token: String, now: Long): TokenClaims {
        val parts = token.split('.')
        if (parts.size != 3) reject("malformed")
        val decoded = try { parts.map(::decode) } catch (_: Exception) { reject("malformed") }
        val header = try { parseObject(decoded[0]) } catch (_: Exception) { reject("malformed") }
        val claims = try { parseObject(decoded[1]) } catch (_: Exception) { reject("malformed") }
        if (header.text("alg") != "EdDSA") reject("alg")
        val key = keys[header.text("kid")] ?: reject("kid")
        val valid = runCatching {
            Signature.getInstance("Ed25519").run {
                initVerify(key)
                update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
                verify(decoded[2])
            }
        }.getOrDefault(false)
        if (!valid) reject("signature")
        if (claims.text("iss") != "hmc") reject("iss")
        if (audience.isEmpty() || claims.text("aud") != audience) reject("aud")
        val subject = claims.text("sub")?.takeIf { it.isNotEmpty() } ?: reject("sub")
        val issued = claims.integer("iat") ?: reject("exp")
        val expires = claims.integer("exp") ?: reject("exp")
        // BigInteger comparisons avoid overflow from hostile signed integer claims.
        val i = issued.toBigInteger(); val e = expires.toBigInteger(); val n = now.toBigInteger()
        if (e - i > 900.toBigInteger()) reject("ttl")
        if (n > e + leeway.toBigInteger()) reject("expired")
        if (i > n + leeway.toBigInteger()) reject("iat")
        return TokenClaims(subject, issued, expires)
    }

    private fun reject(verdict: String): Nothing = throw TokenException(verdict)
    private fun decode(value: String): ByteArray {
        require(value.isNotEmpty() && value.matches(Regex("[A-Za-z0-9_-]+")))
        return Base64.getUrlDecoder().decode(value)
    }
}
