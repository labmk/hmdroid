package com.arzumani.hmdroid.sdk

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.URI

class CredentialBoundaryTest {
    @Test fun rotationsPersistBeforePublicSuccess(): Unit = MockHmc().use { mock ->
        var saved: String? = null
        val store = SessionStore(persist = { saved = it })
        val client = HmcClient(mock.origin, session = store)
        client.login("alice", "alice-pass")
        val first = saved; assertNotNull(first)
        client.refresh(); assertNotEquals(first, saved); assertEquals(saved, store.readRefreshToken())
        val restored = HmcClient(mock.origin, session = SessionStore(saved) { saved = it })
        restored.me(); assertEquals(saved, restored.session.readRefreshToken())
        restored.logout(); assertNull(saved); assertFalse(restored.session.signedIn)
    }
    @Test fun failedPersistenceCannotLeaveAnOldFamilyInUse(): Unit = MockHmc().use { mock ->
        var refuse = false; var saved: String? = null
        val store = SessionStore(persist = { token -> if (refuse && token != null) error("invented storage failure") else saved = token })
        val client = HmcClient(mock.origin, session = store)
        client.login("alice", "alice-pass"); refuse = true
        assertThrows(CredentialPersistenceException::class.java) { client.refresh() }
        assertNull(saved); assertNull(store.readRefreshToken()); assertFalse(store.signedIn)
        assertEquals(401, assertThrows(HttpException::class.java) { client.me() }.status)
    }
    @Test fun addressAndBrowserBoundaries() {
        assertEquals("https://hmc.example.test/", ClientAddress.parse(" hmc.example.test/ ")?.toString())
        assertEquals("http://127.0.0.1:8790/", ClientAddress.parse("http://127.0.0.1:8790")?.toString())
        for (raw in listOf("", "ftp://hmc.test", "https://alice:secret@hmc.test", "hmc.test/path", "hmc.test?q=1", "hmc.test#x", "hmc test", "hmc.test:0", "https:hmc.test")) assertNull(ClientAddress.parse(raw))
        val policy = BrowserPolicy(URI("https://hmc.test/"))
        assertTrue(policy.allows(URI("https://hmc.test:443/demo/#item")))
        for (raw in listOf("https://hmc.test:444/demo/", "http://hmc.test/demo/", "https://hmc.test.evil/demo/", "https://alice@hmc.test/demo/", "javascript:alert(1)", "file:///x", "https://hmc.test/_hmc/api/refresh")) assertFalse(policy.allows(URI(raw)))
    }
    @Test fun resourceBytesUseNativeSessionAndRefuseForeignOrigins(): Unit = MockHmc().use { mock ->
        val client = HmcClient(mock.origin); client.login("alice", "alice-pass")
        assertTrue(client.resource(mock.origin.resolve("/demo/api/v1/notes")).isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { client.resource(URI("https://foreign.example.test/demo/")) }
        assertThrows(IllegalArgumentException::class.java) { client.resource(mock.origin.resolve("/_hmc/api/refresh")) }
    }
}
