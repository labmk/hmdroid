package com.arzumani.hmdroid.sdk

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.URI

class MemeMakerTest {
    private var seen: WireRequest? = null
    private fun client(answer: String) = MemeMakerClient(AppClient(URI("https://fixture.invalid/hmeme/"), Transport { error("Unexpected") }, { request -> seen = request; WireResponse(200, answer.toByteArray()) }))

    @Test fun backgroundsKeepWhatTheyKnowAndSavedOnesReadFromTheApp() {
        val found = client("""{"backgrounds":[{"kind":"colour","name":"White","colour":"#fff"},{"kind":"mine","id":7,"name":"Our cat"},{"kind":"photo","name":"Sea","url":"https://pictures.invalid/1","licence":"CC BY","creator":"A. Example"},{"kind":"later"},{"kind":"photo","name":"No address"}]}""").backgrounds(" sea ")
        assertEquals(listOf("mine", "photo"), found.map { it.kind })
        assertEquals("api/create/templates/7/file", found[0].file)
        assertNull(found[1].file); assertEquals("CC BY · A. Example", found[1].credit)
        assertTrue(seen!!.uri.toString().endsWith("api/create/backgrounds?q=sea"))
    }
    @Test fun aLinkedPictureComesAsDataAndAnEmptyOneIsRefused() {
        assertArrayEquals("abc".toByteArray(), client("""{"data_url":"data:image/png;base64,YWJj"}""").picture("https://pictures.invalid/1"))
        assertThrows(ProtocolException::class.java) { client("""{"data_url":""}""").picture("https://pictures.invalid/1") }
    }
    @Test fun savingSendsThePictureWithItsWords() {
        assertEquals(MadeMeme("12", true), client("""{"id":12,"duplicate":true}""").save("PNG".toByteArray(), "one more\nepisode"))
        val sent = seen!!.body!!.toString(Charsets.UTF_8)
        assertTrue("name=\"caption\"\r\n\r\none more\nepisode" in sent && "filename=\"created.png\"" in sent && "PNG" in sent)
        assertTrue(seen!!.contentType.startsWith("multipart/form-data"))
    }
}
