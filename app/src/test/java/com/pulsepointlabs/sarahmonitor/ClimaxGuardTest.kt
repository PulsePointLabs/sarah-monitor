package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.VoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1 of the master fix plan: no false climaxes from what he says, and a false one can't wreck the session. */
class ClimaxGuardTest {
    private val sexual = MarkerTypes.all.filter { it.group in SessionCategory.Sexual.groups }.map { it.id }.toSet() + "event"
    private val climax = setOf("orgasm", "ejaculation")

    private fun local(said: String) = VoiceCommand.parseLocal(said, sexual, emptyList()).types

    /** What Claude claimed, after the same rules. */
    private fun claude(said: String, claimed: Set<String>) = VoiceCommand.guardClimax(said, claimed, sexual)

    @Test fun nearPhrasesAreNeverAClimax() {
        listOf(
            "near climax", "close to orgasm", "almost cumming", "not cumming yet", "backing off",
            "getting close to orgasm now", "I'm about to cum", "near-climax, backing off now", "I'm nearly climaxing",
            "I don't want to cum yet"
        ).forEach { said ->
            val t = local(said)
            assertTrue("$said -> $t", t.none { it in climax })
            val c = claude(said, setOf("near", "orgasm"))
            assertTrue("claude: $said -> $c", c.none { it in climax })
        }
        assertTrue("near" in local("near climax"))
        assertTrue("near" in local("not cumming yet"))
    }

    @Test fun talkingAboutNearClimaxesIsANote() {
        val said = "I'm not edging, I have near-climax episodes"
        val t = local(said)
        assertTrue(t.none { it in climax })
        // The 11-28 case: Claude filed this as near + orgasm and the app counted a climax.
        val c = claude(said, setOf("near", "orgasm"))
        assertTrue("$c", c.none { it in climax })
        assertFalse("near" in c)
    }

    @Test fun erectionIsNotNearClimax() {
        val c = claude("near full erection", setOf("near"))
        assertFalse("near" in c)
        assertTrue(c.none { it in climax })
        assertTrue(local("near full erection").none { it in climax || it == "near" })
    }

    @Test fun aRealClimaxStillCounts() {
        listOf("I'm cumming", "orgasm now", "ejaculating", "I came", "I just had an orgasm", "I'm coming right now").forEach { said ->
            assertTrue(said, VoiceCommand.explicitClimax(said))
            assertTrue("claude: $said", claude(said, setOf("orgasm")).any { it in climax })
        }
        assertTrue(local("I'm cumming").any { it in climax })
        assertTrue(local("orgasm now").any { it in climax })
        assertTrue(local("ejaculating").any { it in climax })
    }

    @Test fun onlyPlainWordsSkipTheConfirm() {
        listOf("near climax", "not cumming yet", "that was a big orgasm", "gonna cum", "almost cumming").forEach {
            assertFalse(it, VoiceCommand.explicitClimax(it))
        }
    }

    // ---- The engine ----

    private fun feed(e: ArousalEngine, from: Long, seconds: Int, hr: (Int) -> Int) {
        for (i in 0 until seconds) e.onHeart(from + i * 1000L, hr(i), 20.0, null)
    }

    @Test fun aNewBuildAfterAClimaxLeavesRecovery() {
        val e = ArousalEngine()
        val t0 = 1_000_000L
        feed(e, t0, 300) { 84 }                                       // rest
        feed(e, t0 + 300_000L, 240) { 84 + it * 46 / 240 }            // build to ~130
        val climaxAt = t0 + 540_000L
        e.onMarker(climaxAt, setOf("orgasm"))                       // a (false) climax
        assertEquals(ResponsePhase.Climax, e.current().phase)
        feed(e, climaxAt, 90) { 128 - it / 10 }                       // eases a little (~119)
        assertEquals(ResponsePhase.Recovery, e.current().phase)
        feed(e, climaxAt + 90_000L, 90) { 119 + it * 20 / 90 }        // and builds again
        val s = e.current()
        assertNotEquals(ResponsePhase.Recovery, s.phase)
        assertFalse(s.refractory)
    }

    @Test fun aRealClimaxStaysInRecovery() {
        val e = ArousalEngine()
        val t0 = 1_000_000L
        feed(e, t0, 300) { 84 }
        feed(e, t0 + 300_000L, 240) { 84 + it * 46 / 240 }
        val climaxAt = t0 + 540_000L
        e.onMarker(climaxAt, setOf("orgasm"))
        feed(e, climaxAt, 180) { maxOf(100, 130 - it / 2) }           // drops ~26 bpm in a minute and settles
        assertEquals(ResponsePhase.Recovery, e.current().phase)
        assertTrue(e.current().refractory)
    }

    @Test fun restNeverRatchetsUpWhileAroused() {
        val e = ArousalEngine()
        val t0 = 1_000_000L
        feed(e, t0, 100) { 80 }
        feed(e, t0 + 100_000L, 600) { 120 }
        assertEquals(80.0, e.restNow()!!, 1.0)
    }

    @Test fun aSessionThatStartsArousedUsesHisUsualRest() {
        // The restarted 11-28 session learned 106 bpm as "rest".
        val e = ArousalEngine()
        e.setRest(captured = null, history = 95.0)
        feed(e, 1_000_000L, 180) { 106 }
        assertTrue(e.restNow()!! <= 95.0 + ArousalEngine.HISTORY_MARGIN)
        assertEquals("history", e.current().restSource)
    }

    @Test fun undoPutsTheEngineBack() {
        val e = ArousalEngine()
        val t0 = 1_000_000L
        feed(e, t0, 120) { 84 }
        val before = e.undoPoint()
        e.onMarker(t0 + 120_000L, setOf("orgasm"))
        assertEquals(1, e.current().climaxes)
        e.restore(before)
        assertEquals(0, e.current().climaxes)
        feed(e, t0 + 121_000L, 5) { 84 }
        assertFalse(e.current().refractory)
    }

    @Test fun undoByVoice() {
        listOf("undo", "scratch that", "delete that", "undo that please", "remove the last one", "cancel that").forEach { assertTrue(it, VoiceCommand.undoes(it)) }
        listOf("cancel", "never mind", "undo the catheter", "I scratched it").forEach { assertFalse(it, VoiceCommand.undoes(it)) }
    }

    @Test fun unconfirmedSpokenClimaxesDontReplay() {
        assertTrue(com.pulsepointlabs.sarahmonitor.session.SessionRecorder.climaxCounts(null))
        assertTrue(com.pulsepointlabs.sarahmonitor.session.SessionRecorder.climaxCounts("""{"climax_status":"confirmed"}"""))
        assertFalse(com.pulsepointlabs.sarahmonitor.session.SessionRecorder.climaxCounts("""{"climax_status":"unconfirmed"}"""))
        assertFalse(com.pulsepointlabs.sarahmonitor.session.SessionRecorder.climaxCounts("""{"climax_status":"rejected"}"""))
    }

    @Test fun joiningKeepsTheSetupAndAddsTheWrapUp() {
        val j = org.json.JSONObject(com.pulsepointlabs.sarahmonitor.session.SessionRecorder.mergeDetails(
            """{"gear":[{"id":"g1"}],"wrapUp":{}}""", """{"gear":[],"wrapUp":{"outcome":"climax"}}"""
        )!!)
        assertEquals(1, j.getJSONArray("gear").length())
        assertEquals("climax", j.getJSONObject("wrapUp").getString("outcome"))
    }

    @Test fun afterTheFactOffersTheWrapUp() {
        listOf("I reached orgasm", "I just came", "that was a big orgasm", "I've cum").forEach { assertTrue(it, VoiceCommand.afterTheFact(it)) }
        listOf("I'm cumming", "near climax", "orgasm now").forEach { assertFalse(it, VoiceCommand.afterTheFact(it)) }
    }
}
