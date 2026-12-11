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
 * 0.65.1: the fetches for her live-number clips, in three lanes:
 *  - [Lane.Now]: the line's words and a clip she needs this moment. Straight out, no waiting.
 *  - [Lane.Soon]: the readings she's likely to say (now and close by). At most [soonSlots] at once: a whole line's
 *    worth, so overlapping lines can't pile up.
 *  - [Lane.Spare]: the far readings, [spareSlots] at once.
 * A clip asked for in [Lane.Now] while its fetch is still waiting in a lane goes straight out instead, and the waiting
 * one then uses that rather than fetching it twice. Two asks for the same clip share one fetch. Unit-tested with fake
 * fetches.
 */
class ClipQueue(private val scope: CoroutineScope, soonSlots: Int, spareSlots: Int) {
    enum class Lane { Now, Soon, Spare }

    private val fetching = ConcurrentHashMap<String, Deferred<File>>()
    private val queued: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val nowRuns = ConcurrentHashMap<String, Deferred<File>>()
    private val soon = Semaphore(soonSlots)
    private val spare = Semaphore(spareSlots)

    /** [file] if it's there, else a fetch of it (already going, or a new one through [fetch], which writes it). */
    fun get(file: File, lane: Lane, fetch: suspend () -> File): Deferred<File> {
        if (file.length() > 0) return CompletableDeferred(file)
        val name = file.absolutePath
        val made = AtomicReference<Deferred<File>?>()
        val d = fetching.compute(name) { _, old ->
            if (old != null && !old.isCompleted && !(lane == Lane.Now && name in queued)) old
            else scope.async(start = CoroutineStart.LAZY) {
                if (lane == Lane.Now) fetch()
                else {
                    queued += name
                    try {
                        (if (lane == Lane.Soon) soon else spare).withPermit {
                            queued -= name
                            if (file.length() > 0) file else nowRuns[name]?.await() ?: fetch()
                        }
                    } finally { queued -= name }
                }
            }.also { made.set(it) }
        }!!
        made.get()?.let { m ->
            if (lane == Lane.Now) nowRuns[name] = m
            m.invokeOnCompletion { fetching.remove(name, m); nowRuns.remove(name, m) }
            m.start()
        }
        return d
    }
}
