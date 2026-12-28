package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ScanDeclarationTest {
    @Test fun declaredScanIsOptionalAndPreservesItsHint() {
        fun decode(value: String) = ScanDeclaration.from(Json.parseToJsonElement(value).jsonObject)
        assertNull(decode("{}")); assertNull(decode("""{"scan":null}"""))
        assertEquals(ScanDeclaration("Scan a bill", "invoice"), decode("""{"scan":{"label":"Scan a bill","hint":"invoice"}}"""))
        assertEquals(ScanDeclaration("Scan", null), decode("""{"scan":{"label":"Scan"}}"""))
        for (invalid in listOf("true", "{}", """{"label":12}""", """{"label":"Scan","hint":false}"""))
            assertThrows(ProtocolException::class.java) { decode("""{"scan":$invalid}""") }
    }
}
