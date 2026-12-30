package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import com.pulsepointlabs.sarahmonitor.core.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 0.79.1: Sarah going over Head to toe photos on her own, outside the chat.
 *
 * Review: photos on Head to toe she never filed anything on ("Not reviewed yet") go to her in batches, the same exam
 * she does when they're sent, and her findings are filed and circled. Nothing is added to the chat or said out loud.
 *
 * Write-ups: every new finding gets her full close-up write-up (what Rewrite asks for) as soon as it's filed, one at a
 * time in the background, so the first pass is as thorough as asking again.
 */
object AtlasReview {
    data class Progress(val done: Int, val total: Int)

    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val reviewLock = Mutex()
    private val writeLock = Mutex()

    private val _reviewing = MutableStateFlow<Progress?>(null)
    /** Photos she's going over now (null when she isn't). */
    val reviewing: StateFlow<Progress?> = _reviewing

    private val _queued = MutableStateFlow<Set<String>>(emptySet())
    /** Photos waiting for or in her review. */
    val queued: StateFlow<Set<String>> = _queued

    private val _writing = MutableStateFlow<Set<String>>(emptySet())
    /** Findings waiting for or getting their full write-up. */
    val writing: StateFlow<Set<String>> = _writing

    private val _problem = MutableStateFlow<String?>(null)
    /** Why the last review or write-up didn't go through, in plain words (null when it did). */
    val problem: StateFlow<String?> = _problem

    fun clearProblem() { _problem.value = null }

    /** Has her go over [names] (Head to toe photos), [SarahThread.MAX_PHOTOS] at a time. */
    fun review(c: Context, names: List<String>) {
        val fresh = names.distinct().filter { it !in _queued.value }
        if (fresh.isEmpty()) return
        _queued.value = _queued.value + fresh
        _problem.value = null
        val app = c.applicationContext
        work.launch {
            reviewLock.withLock {
                val batches = groups(fresh, SarahMemory.all())
                var done = 0
                _reviewing.value = Progress(0, fresh.size)
                for (batch in batches) {
                    val names = batch.names
                    try {
                        val prepared = PhotoPlacement.prepare(app, names)
                        if (prepared.size != names.size) { _problem.value = "some photos couldn't be opened"; continue }
                        // Her usual photo exam, findings filed by the photo path; the spoken reply isn't used.
                        val said = SarahChat.replyWithPhotos(
                            prepared.map { it.jpeg }, "anatomical", note(batch.caption), names = names, sentAt = batch.sentAt,
                            file = true, prepared = prepared, context = app, quiet = true
                        )
                        if (said == null) _problem.value = "Couldn't review them: " + (SarahChat.noReplyReason(SarahChat.problem) ?: SarahChat.problem ?: "no answer")
                        DiagLog.add("atlas", "reviewed", "photos" to names.size, "ok" to (said != null))
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        _problem.value = "Couldn't review them: ${e.message ?: "something went wrong"}"
                    } finally {
                        done += names.size
                        _reviewing.value = Progress(done, fresh.size)
                        _queued.value = _queued.value - names.toSet()
                    }
                }
                _reviewing.value = null
            }
        }
    }

    /** One batch for her: the photos, what he wrote when he sent them, and when that was. */
    data class Batch(val names: List<String>, val caption: String, val sentAt: Long?)

    /**
     * Splits [names] into batches she can take in one pass, keeping photos sent together with their note together so
     * each batch carries what he said about it. Pure; unit-tested.
     */
    fun groups(names: List<String>, lines: List<SarahMemory.Line>, max: Int = SarahThread.MAX_PHOTOS): List<Batch> {
        val home = names.associateWith { n -> lines.lastOrNull { it.who == "ben" && n in it.photos } }
        return names.groupBy { home[it]?.t }.flatMap { (_, ns) ->
            val line = home[ns.first()]
            ns.chunked(max).map { Batch(it, line?.text.orEmpty(), line?.t) }
        }
    }

    /** What goes with a review: why she's seeing them now, and his words from when he sent them. Pure; unit-tested. */
    fun note(caption: String): String {
        val his = caption.replace(Regex("""\(?Photos \d+.\d+ of \d+[^):]*[):]?"""), "").trim().trimEnd('.', ' ')
        return "Going over these for your Head to toe record; they were sent earlier and nothing was filed on them yet." +
            if (his.isNotBlank()) " When you sent them you wrote: \"$his\"" else ""
    }

    /** Queues the full close-up write-up for each of [ids] (findings just filed). */
    fun writeUps(c: Context, ids: List<String>) {
        val fresh = ids.distinct().filter { it !in _writing.value }
        if (fresh.isEmpty()) return
        _writing.value = _writing.value + fresh
        val app = c.applicationContext
        work.launch {
            writeLock.withLock {
                for (id in fresh) {
                    try {
                        val f = AnatomyLog.live().firstOrNull { it.id == id } ?: continue
                        if (AnatomyExam.writeUp(app, f, ResponseSettings.model.value.id) == null) {
                            _problem.value = "Couldn't finish a write-up: ${AnatomyExam.problem}"
                            DiagLog.add("atlas", "write-up failed", "why" to AnatomyExam.problem)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        _problem.value = "Couldn't finish a write-up: ${e.message ?: "something went wrong"}"
                    } finally {
                        _writing.value = _writing.value - id
                    }
                }
            }
        }
    }
}
