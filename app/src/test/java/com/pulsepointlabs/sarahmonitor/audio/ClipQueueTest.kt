package com.pulsepointlabs.sarahmonitor.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 0.65.1: the real fetch queue behind her live numbers, with fake fetches that take [LATENCY] each. */
class ClipQueueTest {
    private val dir: File = Files.createTempDirectory("clips").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val calls = ConcurrentHashMap<String, AtomicInteger>()

    @After fun done() { scope.cancel(); dir.deleteRecursively() }

    private fun fetcher(f: File): suspend () -> File = {
        calls.getOrPut(f.name) { AtomicInteger() }.incrementAndGet()
        delay(LATENCY)
        f.writeBytes(byteArrayOf(1, 2)); f
    }

    private fun ask(q: ClipQueue, name: String, urgent: Boolean) = File(dir, name).let { q.get(it, urgent, fetcher(it)) }

    @Test fun aClipNeededNowJumpsTheQueue() = runBlocking {
        val q = ClipQueue(scope, 2)
        // Ten spares through two slots: the last would land after five rounds.
        val spares = (1..10).map { ask(q, "n$it", urgent = false) }
        delay(20)
        val t0 = System.currentTimeMillis()
        ask(q, "n10", urgent = true).await()
        val waited = System.currentTimeMillis() - t0
        assertTrue("waited $waited ms for a clip she needed now", waited < LATENCY * 2)
        spares.awaitAll()
        // The queued fetch used the one that jumped ahead rather than fetching it again.
        assertEquals(1, calls.getValue("n10").get())
    }

    @Test fun twoAsksShareOneFetch() = runBlocking {
        val q = ClipQueue(scope, 2)
        listOf(ask(q, "mild-end", true), ask(q, "mild-end", true), ask(q, "mild-end", false)).awaitAll()
        assertEquals(1, calls.getValue("mild-end").get())
    }

    @Test fun aClipAlreadyThereIsNotFetched() = runBlocking {
        val q = ClipQueue(scope, 2)
        File(dir, "23").writeBytes(byteArrayOf(1))
        assertTrue(ask(q, "23", true).isCompleted)
        assertEquals(null, calls["23"])
    }

    @Test fun urgentClipsDontWaitForSpares() = runBlocking {
        val q = ClipQueue(scope, 2)
        (1..10).forEach { ask(q, "s$it", urgent = false) }
        delay(20)
        val t0 = System.currentTimeMillis()
        listOf(ask(q, "stress-is-rising-now", true), ask(q, "elevated-end", true), ask(q, "54", true)).awaitAll()
        val waited = System.currentTimeMillis() - t0
        assertTrue("urgent clips waited $waited ms", waited < LATENCY * 2)
    }

    companion object { const val LATENCY = 200L }
}
