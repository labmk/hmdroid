package com.arzumani.hmdroid.sdk

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Actual declaration shapes, not a copy of server behavior. Provenance accompanies the fixtures. */
class ServerDeclarationTest {
    private fun read(app: String) = ViewsDocument.parse(requireNotNull(javaClass.getResourceAsStream("/server-declarations/$app.json")).use { it.readBytes() }, "ru", app)
    @Test fun tripDeclarationKeepsItsGenericFallbackAndTypedFileFields() {
        val document = read("hmtrip")
        assertEquals("trip", document.home)
        assertEquals("list", document.layout("trip"))
        assertTrue(document.entities.flatMap { it.objects("fields") }.any { it.text("type") == "file" })
        assertEquals("Поездки", document.text(document.entity("trip")["title"]))
    }
    @Test fun treeDeclarationPreservesDeclaredMapFallbackAndNativeManagementEntity() {
        val document = read("hmtree")
        assertEquals("person", document.home)
        assertEquals("map", document.layout("person"))
        assertTrue(document.entities.any { it.text("kind") != "person" && document.layout(it.text("kind")!!) == "list" })
    }
}
