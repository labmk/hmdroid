package com.arzumani.hmdroid.sdk

import com.sun.net.httpserver.HttpServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

class TransportTest {
    @Test fun resourceDownloadStreamsBeyondJsonLimitAndEnforcesDeclaredLength() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val block = ByteArray(64 * 1024) { (it % 251).toByte() }
        val blocks = 160
        val size = block.size.toLong() * blocks
        server.createContext("/original") { exchange ->
            exchange.sendResponseHeaders(200, size)
            try { exchange.responseBody.use { output -> repeat(blocks) { output.write(block) } } }
            catch (_: java.io.IOException) { /* The deliberately short declared bound closes this exchange. */ }
            finally { exchange.close() }
        }
        server.start()
        val destination = java.nio.file.Files.createTempFile("invented-original-", ".pdf").toFile()
        try {
            val wire = HttpTransport()
            val uri = URI("http://127.0.0.1:${server.address.port}/original")
            val response = wire.execute(WireRequest("GET", uri, download = ResourceDownload(destination, size)))
            assertTrue(response.body.isEmpty()); assertEquals(size, destination.length())
            val expected = java.security.MessageDigest.getInstance("SHA-256").apply { repeat(blocks) { update(block) } }.digest()
            val actual = java.security.MessageDigest.getInstance("SHA-256")
            destination.inputStream().use { input -> val buffer = ByteArray(64*1024); while (true) { val n=input.read(buffer); if(n<0)break; actual.update(buffer,0,n) } }
            assertArrayEquals(expected, actual.digest())
            assertThrows(ProtocolException::class.java) { wire.execute(WireRequest("GET", uri, download = ResourceDownload(destination, size - 1))) }
            assertThrows(ProtocolException::class.java) { wire.execute(WireRequest("GET", uri, download = ResourceDownload(destination, size + 1))) }
        } finally { destination.delete(); server.stop(0) }
    }
    @Test fun redirectDoesNotForwardCredentials() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val followed = AtomicInteger()
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/target")
            exchange.sendResponseHeaders(302, -1); exchange.close()
        }
        server.createContext("/target") { exchange -> followed.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close() }
        server.start()
        try {
            val response = HttpTransport().execute(WireRequest("GET", URI("http://127.0.0.1:${server.address.port}/redirect"), "synthetic-token"))
            assertEquals(302, response.status); assertEquals(0, followed.get())
        } finally { server.stop(0) }
    }

    @Test fun cookiesAreNeverStoredOrSent() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val cookies = mutableListOf<String?>()
        server.createContext("/") { exchange ->
            cookies += exchange.requestHeaders.getFirst("Cookie")
            exchange.responseHeaders.add("Set-Cookie", "hm_refresh=synthetic; Path=/")
            exchange.sendResponseHeaders(200, -1); exchange.close()
        }
        server.start()
        try {
            val wire = HttpTransport(); val request = WireRequest("GET", URI("http://127.0.0.1:${server.address.port}/"))
            wire.execute(request); wire.execute(request)
            assertEquals(listOf(null, null), cookies)
        } finally { server.stop(0) }
    }
    @Test fun modelActionOutlivesNormalReadDeadline() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = pool
        val calls = AtomicInteger()
        server.createContext("/") { exchange ->
            calls.incrementAndGet()
            try {
                Thread.sleep(250)
                val bytes = "{}".toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
            } catch (_: java.io.IOException) { /* The ordinary read deliberately times out. */ }
            finally { exchange.close() }
        }
        server.start()
        try {
            val client = AppClient.standalone(URI("http://127.0.0.1:${server.address.port}/"),
                "synthetic-device-token", HttpTransport(java.time.Duration.ofMillis(75)))
            assertThrows(java.io.IOException::class.java) { client.request("GET", "slow") }
            assertEquals(kotlinx.serialization.json.JsonObject(emptyMap()), client.request("POST", "describe", kotlinx.serialization.json.JsonObject(emptyMap())))
            assertEquals(2, calls.get())
        } finally { server.stop(0); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) }
    }


    /** [answer] sends the first half, waits for [rest], then sends the other half or ends the answer short. */
    private fun halfway(length: Long, sent: Int, rest: CountDownLatch, finish: Boolean, body: (java.net.URI, java.io.File) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            runCatching {
                exchange.sendResponseHeaders(200, length)
                val half = ByteArray(sent) { 7 }
                exchange.responseBody.write(half); exchange.responseBody.flush()
                rest.await(10, TimeUnit.SECONDS)
                if (finish) exchange.responseBody.write(half)
            }
            exchange.close()
        }
        server.start()
        val file = java.io.File.createTempFile("hmdroid", ".part")
        try { body(java.net.URI("http://127.0.0.1:${server.address.port}/file"), file) }
        finally { rest.countDown(); server.stop(0); (server.executor as java.util.concurrent.ExecutorService).shutdownNow(); file.delete() }
    }

    @Test fun aDownloadReportsProgressAndTheServersLength() = halfway(200_000, 100_000, CountDownLatch(0), true) { uri, file ->
        val seen = mutableListOf<Pair<Long, Long?>>()
        HttpTransport().execute(WireRequest("GET", uri, download = ResourceDownload(file, null, 1_000_000) { done, total -> seen += done to total }))
        assertEquals(200_000L, file.length()); assertEquals(0L to 200_000L, seen.first()); assertEquals(200_000L to 200_000L, seen.last())
        assertThrows(ProtocolException::class.java) { HttpTransport().execute(WireRequest("GET", uri, download = ResourceDownload(file, null, 150_000))) }
    }

    @Test fun aShortAnswerFails() = halfway(200_000, 100_000, CountDownLatch(0), false) { uri, file ->
        assertThrows(java.io.IOException::class.java) { HttpTransport().execute(WireRequest("GET", uri, download = ResourceDownload(file, 200_000))) }
    }

    @Test fun cancellingEndsATransferThatWaitsForItsNextByte() = halfway(200_000, 100_000, CountDownLatch(1), true) { uri, file ->
        val control = DownloadControl(); val halfway = CountDownLatch(1); var failure: Throwable? = null
        val worker = Thread { failure = runCatching { HttpTransport().execute(WireRequest("GET", uri, download = ResourceDownload(file, 200_000, control = control) { done, _ -> if (done == 100_000L) halfway.countDown() })) }.exceptionOrNull() }
        worker.start(); assertTrue(halfway.await(5, TimeUnit.SECONDS))
        control.cancel(); worker.join(5_000)
        assertFalse(worker.isAlive); assertTrue(failure is java.io.IOException)
        val before = DownloadControl().apply { cancel() }
        assertThrows(java.io.IOException::class.java) { HttpTransport().execute(WireRequest("GET", uri, download = ResourceDownload(file, 200_000, control = before))) }
    }

    @Test fun aSilentTransferEndsBeforeItsWholeTime() = halfway(200_000, 100_000, CountDownLatch(1), true) { uri, file ->
        val began = System.nanoTime()
        assertThrows(java.io.IOException::class.java) { HttpTransport(silence = java.time.Duration.ofMillis(300)).execute(WireRequest("GET", uri, timeout = java.time.Duration.ofMinutes(5), download = ResourceDownload(file, 200_000))) }
        assertTrue(System.nanoTime() - began < 5_000_000_000)
    }
}
