package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Instant
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

class SessionTest {
    @Test fun loginIdentityAppsLogout(): Unit = MockHmc().use { mock ->
        val client = HmcClient(mock.origin)
        assertEquals(401, assertThrows(HttpException::class.java) { client.me() }.status)
        assertEquals(401, assertThrows(HttpException::class.java) { client.login("alice", "wrong") }.status)
        client.login("alice", "alice-pass")
        assertTrue(client.session.signedIn)
        assertEquals("alice", client.me().text("sub"))
        assertTrue(client.apps()["apps"]!!.jsonArray.isNotEmpty())
        assertTrue(client.keys()["keys"]!!.jsonArray.isNotEmpty())
        client.logout(); assertFalse(client.session.signedIn)
        assertEquals(401, assertThrows(HttpException::class.java) { client.me() }.status)
    }

    @Test fun persistent401StopsAndClearsSession(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val requests = AtomicInteger(); val refreshes = AtomicInteger()
        val client = HmcClient(mock.origin, Transport { request ->
            if (request.uri.path.endsWith("/refresh")) refreshes.incrementAndGet()
            if (request.uri.path.endsWith("/me")) { requests.incrementAndGet(); WireResponse(401, "{}".toByteArray()) }
            else wire.execute(request)
        })
        client.login("alice", "alice-pass")
        assertEquals(401, assertThrows(HttpException::class.java) { client.me() }.status)
        assertEquals(2, requests.get()); assertEquals(1, refreshes.get()); assertFalse(client.session.signedIn)
    }

    @Test fun concurrent401sAcrossClientsShareOneRefresh(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val refreshes = AtomicInteger(); val barrier = CyclicBarrier(5)
        val firstCalls = ConcurrentHashMap.newKeySet<Long>()
        val store = SessionStore()
        val transport = Transport { request ->
            if (request.uri.path.endsWith("/refresh")) refreshes.incrementAndGet()
            if (request.uri.path.endsWith("/me") && firstCalls.add(Thread.currentThread().id)) {
                barrier.await(5, TimeUnit.SECONDS); WireResponse(401, "{}".toByteArray())
            } else wire.execute(request)
        }
        val clients = List(5) { HmcClient(mock.origin, transport, store) }
        clients.first().login("alice", "alice-pass")
        val pool = Executors.newFixedThreadPool(5)
        try {
            val results = clients.map { client -> pool.submit(Callable { client.me().text("sub") }) }
            results.forEach { assertEquals("alice", it.get(10, TimeUnit.SECONDS)) }
            assertEquals(1, refreshes.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun inFlightRequestCannotRetryAsAnotherAccount(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val store = SessionStore(); val gate = CountDownLatch(1); val resume = CountDownLatch(1)
        val client = HmcClient(mock.origin, Transport { request ->
            if (request.uri.path.endsWith("/me")) {
                gate.countDown(); check(resume.await(5, TimeUnit.SECONDS)); WireResponse(401, "{}".toByteArray())
            } else wire.execute(request)
        }, store)
        client.login("alice", "alice-pass")
        val pool = Executors.newSingleThreadExecutor()
        try {
            val task = pool.submit(Callable { assertThrows(HttpException::class.java) { client.me() }.status })
            assertTrue(gate.await(5, TimeUnit.SECONDS)); client.login("bob", "bob-pass"); resume.countDown()
            assertEquals(401, task.get(5, TimeUnit.SECONDS)); assertTrue(store.signedIn)
        } finally { resume.countDown(); pool.shutdownNow() }
    }

    @Test fun lostRefreshResponseKeepsCredentialUntilServerRefuses(): Unit = MockHmc().use { mock ->
        val wire = HttpTransport(); val refreshes = AtomicInteger()
        val client = HmcClient(mock.origin, Transport { request ->
            val response = wire.execute(request)
            if (request.uri.path.endsWith("/refresh")) {
                refreshes.incrementAndGet()
                if (response.status == 200) throw java.io.IOException("Invented lost response after rotation")
            }
            response
        })
        client.login("alice", "alice-pass")
        val previous = client.session.readRefreshToken()
        assertThrows(java.io.IOException::class.java) { client.refresh() }
        assertTrue(client.session.signedIn)
        assertEquals(previous, client.session.readRefreshToken())
        assertEquals(401, assertThrows(HttpException::class.java) { client.refresh() }.status)
        assertFalse(client.session.signedIn)
        assertEquals(2, refreshes.get())
    }

    @Test fun genericApiCannotBypassSessionLifecycle() {
        val client = HmcClient(URI("https://test.invalid"), Transport { error("Must not send") })
        listOf("login", "%6cogin", "account/passphrase", "account/%70assphrase").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { client.api("POST", path) }
        }
    }

    @Test fun credentialsStayWithinBoundOrigin() {
        val store = SessionStore()
        HmcClient(URI("https://one.example"), session = store)
        assertThrows(IllegalArgumentException::class.java) { HmcClient(URI("https://two.example"), session = store) }
        assertThrows(IllegalArgumentException::class.java) { HmcClient(URI("https://user:pass@one.example")) }
        assertThrows(IllegalArgumentException::class.java) { HmcClient(URI("https://one.example/path")) }
    }

    @Test fun forbiddenIsNotRefreshed() {
        val store = SessionStore(); val calls = AtomicInteger()
        val client = HmcClient(URI("https://test.invalid"), Transport { calls.incrementAndGet(); WireResponse(403, "{}".toByteArray()) }, store)
        store.grant = Grant("invented", "invented", Instant.now().epochSecond + 900)
        assertEquals(403, assertThrows(HttpException::class.java) { client.me() }.status)
        assertEquals(1, calls.get()); assertTrue(store.signedIn)
    }
}
