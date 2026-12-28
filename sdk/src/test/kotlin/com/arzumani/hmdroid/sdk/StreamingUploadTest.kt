package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class StreamingUploadTest {
    @Test fun renewalReopensTheExactMultipartOriginal(): Unit = MockHmc().use { mock ->
        val file = Files.createTempFile("invented-upload", ".txt").toFile()
        val bytes = "Invented streaming note\n".repeat(12000).toByteArray()
        file.writeBytes(bytes)
        val wire = HttpTransport(); val attempts = AtomicInteger(); val bodies = mutableListOf<ByteArray>()
        val transport = Transport { request ->
            if (request.stream != null) {
                assertNull(request.body)
                val output = ByteArrayOutputStream(); request.stream.writeTo(output)
                assertEquals(request.stream.length, output.size().toLong()); bodies += output.toByteArray()
                if (attempts.incrementAndGet() == 1) WireResponse(401, "{}".toByteArray()) else wire.execute(request)
            } else wire.execute(request)
        }
        try {
            val client = HmcClient(mock.origin, transport); client.login("alice", "alice-pass")
            val progress = mutableListOf<Long>()
            val result = client.ingestFile(file, "invented.txt", "text/plain", "android-media:invented") { sent, total ->
                assertEquals(bytes.size.toLong(), total); progress += sent
            }
            assertEquals(2, attempts.get()); assertArrayEquals(bodies[0], bodies[1])
            assertTrue(bodies[1].toString(Charsets.UTF_8).contains("Invented streaming note"))
            assertTrue(progress.count { it == 0L } >= 2)
            assertEquals(bytes.size.toLong(), progress.last())
            val receipt = result["receipts"]!!.jsonArray.first().jsonObject
            assertEquals("delivered", receipt["result"]!!.jsonPrimitive.content)
            assertEquals("android-media:invented", receipt["source"]!!.jsonPrimitive.content)
            assertEquals(bytes.size.toLong(), receipt["bytes"]!!.jsonPrimitive.long)
            assertEquals(1, client.sources(mapOf("limit" to "1")).size)
        } finally { file.delete() }
    }
    @Test fun changedSourceIsRefusedBeforeReplay(): Unit = MockHmc().use { mock ->
        val file = Files.createTempFile("invented-change", ".txt").toFile().apply { writeText("Invented original") }
        val wire = HttpTransport(); var count = 0
        val client = HmcClient(mock.origin, Transport { request ->
            if (request.stream == null) wire.execute(request)
            else {
                request.stream.writeTo(ByteArrayOutputStream())
                count++; file.appendText(" changed")
                WireResponse(401, "{}".toByteArray())
            }
        })
        try {
            client.login("alice", "alice-pass")
            assertThrows(IOException::class.java) { client.ingestFile(file, "invented.txt", "text/plain", "android-media:change") }
            assertEquals(1, count)
        } finally { file.delete() }
    }
    @Test fun cancellationStopsBeforeTheMultipartIsSent(): Unit = MockHmc().use { mock ->
        val file = Files.createTempFile("invented-cancel", ".txt").toFile().apply { writeText("Invented content") }
        try {
            val client = HmcClient(mock.origin); client.login("alice", "alice-pass")
            assertThrows(IOException::class.java) { client.ingestFile(file, "invented.txt", "text/plain", "android-media:cancel") { _, _ -> throw IOException("Invented stop") } }
            assertTrue(client.sources().isEmpty())
        } finally { file.delete() }
    }
}
