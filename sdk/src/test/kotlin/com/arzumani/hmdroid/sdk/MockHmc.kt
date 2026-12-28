package com.arzumani.hmdroid.sdk

import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Own one isolated loopback mock; never accept an external server URL. */
class MockHmc(testControl: Boolean = false) : AutoCloseable {
    val origin: URI
    private val process: Process

    init {
        val kit = requireNotNull(System.getenv("HMKIT_DIR")) { "Run scripts/test: HMKIT_DIR is required" }
        val mock = Path.of(kit, "tools", "mock-hmc").toFile()
        require(mock.isFile) { "Pinned mock-hmc missing" }
        val port = ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        origin = URI("http://127.0.0.1:$port")
        process = ProcessBuilder(listOf("python3", mock.absolutePath, "--host", "127.0.0.1", "--port", "$port")
            + (if (testControl) listOf("--test-control") else emptyList()))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            var ready = false
            while (System.nanoTime() < deadline && process.isAlive) {
                if (runCatching { health() == 200 }.getOrDefault(false)) { ready = true; break }
                Thread.sleep(25)
            }
            check(ready) { "Pinned mock-hmc failed to start" }
        } catch (error: Throwable) { close(); throw error }
    }

    fun health(): Int {
        val connection = origin.resolve("/_hmc/healthz").toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 500
        connection.readTimeout = 500
        return try { connection.responseCode } finally { connection.disconnect() }
    }

    val running: Boolean get() = process.isAlive

    override fun close() {
        // A case timeout interrupts this thread. Still reap its child before restoring the flag.
        var interrupted = Thread.interrupted()
        fun awaitExit(): Boolean {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (process.isAlive) {
                val left = deadline - System.nanoTime()
                if (left <= 0) return false
                try { if (process.waitFor(left, TimeUnit.NANOSECONDS)) return true }
                catch (_: InterruptedException) { interrupted = true }
            }
            return true
        }
        try {
            process.destroy()
            if (!awaitExit()) {
                process.destroyForcibly()
                check(awaitExit()) { "Mock process did not stop" }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt() }
    }
}
