package com.arzumani.hmdroid

import kotlinx.coroutines.CompletableDeferred

/**
 * Decoded pictures of one open app. Equal requests share one read and one decode. The newest request runs first,
 * because it is the one on screen, and a request nobody waits for any more is dropped before it starts.
 * What is kept is bounded by [budget] bytes, the least recently shown leaving first.
 */
internal class PictureLoader<T : Any>(private val budget: Long, workers: Int, private val sizeOf: (T) -> Long, private val load: (Key) -> T) {
    data class Key(val generation: String, val path: String, val edge: Int)
    private class Request<T>(val key: Key) { val result = CompletableDeferred<T>(); var waiting = 0; var started = false }
    private val gate = Object()
    private val kept = LinkedHashMap<Key, T>(16, .75f, true)
    private val requests = HashMap<Key, Request<T>>()
    private val queue = ArrayDeque<Request<T>>()
    private var bytes = 0L
    private var closed = false
    var loads = 0; private set

    init { repeat(workers) { number -> Thread({ work() }, "hmc-picture-$number").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1; start() } } }

    fun held(key: Key): T? = synchronized(gate) { kept[key] }
    fun heldBytes(): Long = synchronized(gate) { bytes }

    suspend fun get(key: Key): T {
        val request = synchronized(gate) {
            check(!closed)
            kept[key]?.let { return it }
            val shared = requests.getOrPut(key) { Request<T>(key) }
            shared.waiting++
            if (!shared.started) { queue.remove(shared); queue.addLast(shared); gate.notify() }
            shared
        }
        try { return request.result.await() }
        finally {
            synchronized(gate) {
                if (--request.waiting == 0 && !request.started) { queue.remove(request); requests.remove(key) }
            }
        }
    }

    fun close() = synchronized(gate) {
        closed = true
        queue.clear(); kept.clear(); bytes = 0
        requests.values.forEach { it.result.completeExceptionally(IllegalStateException("The app was closed")) }
        requests.clear(); gate.notifyAll()
    }

    private fun work() {
        while (true) {
            val request = synchronized(gate) {
                while (queue.isEmpty() && !closed) gate.wait()
                if (closed) return
                queue.removeLast().also { it.started = true; loads++ }
            }
            val result = runCatching { load(request.key) }
            synchronized(gate) {
                if (closed) return
                requests.remove(request.key)
                result.onSuccess { value ->
                    kept.put(request.key, value)?.let { bytes -= sizeOf(it) }
                    bytes += sizeOf(value)
                    val oldest = kept.entries.iterator()
                    while (bytes > budget && oldest.hasNext()) { bytes -= sizeOf(oldest.next().value); oldest.remove() }
                }
            }
            result.fold(request.result::complete, request.result::completeExceptionally)
        }
    }
}
