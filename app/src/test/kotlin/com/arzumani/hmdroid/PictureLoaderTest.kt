package com.arzumani.hmdroid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

class PictureLoaderTest {
    private fun key(path: String, edge: Int = 256, generation: String = "g") = PictureLoader.Key(generation, path, edge)

    @Test fun equalRequestsShareOneDecodeAndTheCacheStaysBounded() = runBlocking {
        val loader = PictureLoader<ByteArray>(300, 2, { it.size.toLong() }) { ByteArray(100) }
        val same = (1..20).map { async(Dispatchers.Default) { loader.get(key("a")) } }.awaitAll()
        assertTrue(same.all { it === same.first() }); assertEquals(1, loader.loads)
        for (path in listOf("b", "c", "d", "e")) loader.get(key(path))
        assertEquals(300, loader.heldBytes()); assertNull(loader.held(key("a"))); assertNotNull(loader.held(key("e")))
        loader.get(key("e", generation = "newer")); loader.get(key("e", edge = 640)); assertEquals(7, loader.loads)
        loader.close(); assertEquals(0, loader.heldBytes())
    }

    @Test fun theNewestRequestRunsFirstAndAnAbandonedOneNever() = runBlocking {
        val release = CountDownLatch(1); val order = CopyOnWriteArrayList<String>()
        val loader = PictureLoader<String>(1000, 1, { 1 }) { if (it.path == "busy") release.await(); order += it.path; it.path }
        val busy = launch(Dispatchers.Default) { loader.get(key("busy")) }
        while (loader.loads == 0) delay(5)
        val early = async(Dispatchers.Default) { loader.get(key("early")) }; delay(30)
        val abandoned = launch(Dispatchers.Default) { loader.get(key("abandoned")) }; delay(30)
        val late = async(Dispatchers.Default) { loader.get(key("late")) }; delay(30)
        abandoned.cancelAndJoin(); release.countDown()
        busy.join(); early.await(); late.await()
        assertEquals(listOf("busy", "late", "early"), order.toList())
        loader.close()
    }

    @Test fun aFailureReachesEveryWaiterAndIsNotKept() = runBlocking {
        var fail = true
        val loader = PictureLoader<String>(1000, 1, { 1 }) { if (fail) error("Invented") else "ok" }
        assertTrue(runCatching { loader.get(key("a")) }.isFailure)
        fail = false; assertEquals("ok", loader.get(key("a"))); loader.close()
    }
}
