package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.URI
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

class PersonApiTest {
    @Test fun malformedPartialWriteFailsWithoutPrintingBody(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport()
        var body = ""
        val client = HmcClient(mock.origin, Transport { r ->
            if (r.method == "PATCH") WireResponse(502, body.toByteArray()) else wire.execute(r)
        })
        client.login("alice", "alice-pass")
        for (bad in listOf("not json", """{"error":"fixture-private"}""", """{"error":"fixture-private","diagnostic":"not a person"}""", """{"error":"fixture-private","handle":7}""")) {
            body = bad
            val failure = assertThrows(HttpException::class.java) { AdminApi(client).updatePerson("bob", jsonBody("display" to "B")) }
            assertEquals(502, failure.status)
            assertFalse(failure.toString().contains("fixture-private"))
        }
        assertTrue(client.session.signedIn)
    }
    @Test fun shownCredentialsDoNotHavePrintableRepresentations(): Unit = MockHmc().use { mock ->
        val client = HmcClient(mock.origin); client.login("alice", "alice-pass")
        val api = AdminApi(client)
        val passphrase = api.resetPassphrase("bob")
        assertTrue(passphrase.reveal().isNotEmpty())
        assertFalse(passphrase.toString().contains(passphrase.reveal()))
        val token = api.createToken("fixture", listOf("audit.read"))
        assertTrue(token.text.reveal().isNotEmpty())
        assertFalse(token.toString().contains(token.text.reveal()))
        assertFalse(token.metadata.toString().contains(token.text.reveal()))
        assertFalse(token.text.toString().contains(token.text.reveal()))
        val other = HmcClient(mock.origin)
        other.login("bob", passphrase.reveal()); assertEquals("bob", other.me().text("sub"))
    }
    @Test fun operationsAreBoundedWhenServerNeverFinishes(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val polls = AtomicInteger()
        val client = HmcClient(mock.origin, Transport { r ->
            if ("/operations/" in r.uri.path) { polls.incrementAndGet(); WireResponse(200, """{"finished":null}""".toByteArray()) }
            else wire.execute(r)
        })
        client.login("alice", "alice-pass")
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertThrows(IOException::class.java) { AdminApi(client).opsWait("demo", 1, Duration.ofMillis(100), Duration.ofMillis(10)) }
        }
        assertTrue(polls.get() in 1..20)
    }
    @Test fun operationPollingPreservesInterruption(): Unit = MockHmc().use { mock ->
        val client = HmcClient(mock.origin); client.login("alice", "alice-pass")
        try {
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) { AdminApi(client).opsWait("demo", 1) }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
    }
    @Test fun stale401CannotRetryAfterPassphraseChange(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val started = CountDownLatch(1); val release = CountDownLatch(1)
        val meRequests = AtomicInteger(); val refreshes = AtomicInteger()
        val client = HmcClient(mock.origin, Transport { r ->
            if (r.uri.path.endsWith("/refresh")) refreshes.incrementAndGet()
            if (r.uri.path.endsWith("/me") && meRequests.incrementAndGet() == 1) {
                started.countDown(); check(release.await(5, TimeUnit.SECONDS)); WireResponse(401, ByteArray(0))
            } else wire.execute(r)
        })
        client.login("alice", "alice-pass")
        val pool = Executors.newSingleThreadExecutor()
        try {
            val old = pool.submit(Callable { runCatching { client.me() }.exceptionOrNull() })
            assertTrue(started.await(5, TimeUnit.SECONDS))
            client.changePassphrase("alice-pass", "fixture-new-long-passphrase")
            release.countDown()
            assertTrue(old.get(5, TimeUnit.SECONDS) is HttpException)
            assertEquals(0, refreshes.get())
            assertEquals("alice", client.me().text("sub")); assertTrue(client.session.signedIn)
        } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)) }
    }
}
