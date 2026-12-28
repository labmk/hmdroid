package com.arzumani.hmdroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PrivateFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val revoked = mutableListOf<File>()
    private fun files() = PrivateFiles(File(folder.root, "private"), listOf(File(folder.root, "downloads"))) { revoked += it }
    private fun kept() = folder.root.walk().filter { it.isFile }.toList()

    @Test fun aWriterThatFinishesAfterTheSessionLeavesNothing() {
        val files = files(); val a = files.lease("a")
        val started = CountDownLatch(1); val release = CountDownLatch(1); val pool = Executors.newSingleThreadExecutor()
        try {
            val late = pool.submit<File> { a.write("downloads", "same.pdf") { target ->
                target.outputStream().use { it.write(1); started.countDown(); release.await(); it.write(ByteArray(4096)) }
            } }
            started.await()
            files.retire()
            val b = files.lease("b")
            val own = b.write("downloads", "same.pdf") { it.writeText("B") }
            release.countDown()
            assertThrows(ExecutionException::class.java) { late.get(5, TimeUnit.SECONDS) }
            assertEquals(listOf(own), kept())
            assertThrows(IllegalStateException::class.java) { a.write("downloads", "next.pdf") { it.writeText("A") } }
            assertFalse(a.live); assertTrue(b.live)
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun endingTheSessionTakesBackGrantsAndLaunchesNothingLater() {
        val files = files(); val a = files.lease("a"); var launches = 0
        val file = a.write("downloads", "a.pdf") { it.writeText("A") }
        assertTrue(a.handOver(file) { launches++ })
        files.retire()
        assertEquals(listOf(file), revoked)
        assertFalse(a.handOver(file) { launches++ }); assertEquals(1, launches)
        assertEquals(emptyList<File>(), kept())
    }

    @Test fun theSameOwnerKeepsItsSessionAndARestartPurgesEverything() {
        val files = files(); val a = files.lease("a")
        val file = a.write("staging", "a.pdf") { it.writeText("A") }
        assertSame(a, files.lease("a")); assertTrue(file.isFile)
        File(folder.root, "downloads").mkdirs(); File(folder.root, "downloads/old.pdf").writeText("old")
        files().purge()
        assertEquals(emptyList<File>(), kept())
    }

    @Test fun clearingDeletesFilesAndTheSessionGoesOn() {
        val files = files(); val a = files.lease("a")
        val file = a.write("downloads", "a.pdf") { it.writeText("four") }
        a.handOver(file) {}
        assertEquals(4, files.bytes())
        files.clear()
        assertEquals(0, files.bytes()); assertEquals(listOf(file), revoked); assertTrue(a.live)
        assertTrue(a.write("downloads", "b.pdf") { it.writeText("B") }.isFile)
    }
}
