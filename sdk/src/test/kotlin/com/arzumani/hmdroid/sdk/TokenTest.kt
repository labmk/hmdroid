package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.nio.file.Path
import java.util.Base64

class TokenTest {
    private val vectors = parseObject(Path.of(System.getProperty("hmdroid.root"), "contract/2.30/vectors.json").toFile().readBytes())
    private val verifier = AccessTokenVerifier(vectors["jwks"]!!.jsonObject, vectors.text("aud")!!, vectors.integer("leeway")!!)
    private val now = vectors.integer("now")!!

    @TestFactory fun pinnedVectors() = vectors["cases"]!!.jsonArray.map { it.jsonObject }.map { case ->
        dynamicTest(case.text("name")!!) {
            val verdict = try { verifier.verify(case.text("token")!!, now); "valid" }
                catch (error: TokenException) { error.verdict }
            assertEquals(case.text("expect"), verdict)
        }
    }

    @Test fun verifiedClaimsAreReturnedOnlyAfterSignature() {
        val claims = verifier.verify(vectors["cases"]!!.jsonArray.first().jsonObject.text("token")!!, now)
        assertEquals("alice", claims.subject)
        assertEquals(900, claims.expiresAt - claims.issuedAt)
    }
    @Test fun emptyKeySetRejectsToken() {
        val off = AccessTokenVerifier(buildJsonObject { put("keys", JsonArray(emptyList())) }, vectors.text("aud")!!)
        assertEquals("kid", assertThrows(TokenException::class.java) {
            off.verify(vectors["cases"]!!.jsonArray.first().jsonObject.text("token")!!, now)
        }.verdict)
    }
    @TestFactory fun malformedTokens() = listOf("", "a.b", "a+b.c.d", "=.x.y", "a.b.c.d").map { token ->
        dynamicTest("reject malformed shape ${token.length}") {
            assertEquals("malformed", assertThrows(TokenException::class.java) { verifier.verify(token, now) }.verdict)
        }
    }
    @Test fun errorDoesNotDiscloseToken() {
        val token = "sensitive-test-value"
        assertFalse(assertThrows(TokenException::class.java) { verifier.verify(token, now) }.toString().contains(token))
    }
}
