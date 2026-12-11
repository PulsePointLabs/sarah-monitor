package com.pulsepointlabs.sarahmonitor.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 0.65.1: the fetches for her live-number clips. Urgent ones (the line's words, the readings she's about to say) go
 * straight out; spares wait for one of [slots]. A clip asked for urgently while its fetch is still waiting in the queue
 * goes straight out instead, and the queued one then uses that rather than fetching it twice. Two asks for the same
 * clip share one fetch. Unit-tested with fake fetches.
 */
class ClipQueue(private val scope: CoroutineScope, slots: Int) {
    private val fetching = ConcurrentHashMap<String, Deferred<File>>()
    private val queued: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val urgentRuns = ConcurrentHashMap<String, Deferred<File>>()
    private val permits = Semaphore(slots)

    /** [file] if it's there, else a fetch of it (already going, or a new one through [fetch], which writes it). */
    fun get(file: File, urgent: Boolean, fetch: suspend () -> File): Deferred<File> {
        if (file.length() > 0) return CompletableDeferred(file)
        val name = file.absolutePath
        val made = AtomicReference<Deferred<File>?>()
        val d = fetching.compute(name) { _, old ->
            if (old != null && !old.isCompleted && !(urgent && name in queued)) old
            else scope.async(start = CoroutineStart.LAZY) {
                if (urgent) fetch()
                else {
                    queued += name
                    try {
                        permits.withPermit {
                            queued -= name
                            if (file.length() > 0) file else urgentRuns[name]?.await() ?: fetch()
                        }
                    } finally { queued -= name }
                }
            }.also { made.set(it) }
        }!!
        made.get()?.let { m ->
            if (urgent) urgentRuns[name] = m
            m.invokeOnCompletion { fetching.remove(name, m); urgentRuns.remove(name, m) }
            m.start()
        }
        return d
    }
}
