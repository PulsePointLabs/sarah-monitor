package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.core.PelvicSignal
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.PelvicSampleEntity
import com.pulsepointlabs.sarahmonitor.session.PhaseSpan
import com.pulsepointlabs.sarahmonitor.session.PressureReview
import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import com.pulsepointlabs.sarahmonitor.session.ProcedureReports
import com.pulsepointlabs.sarahmonitor.session.SensorPlacement
import com.pulsepointlabs.sarahmonitor.session.SessionAnalysis
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionReports
import com.pulsepointlabs.sarahmonitor.session.ReportWords
import com.pulsepointlabs.sarahmonitor.session.SessionStory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 0.55: the Dec 7 masturbation session's report, fixed at the source. Synthetic data only; the phrases are the ones
 * he used that day.
 */
class SessionReportRebuildTest {
    private val t0 = 1_000_000_000L
    private val masturbation = MarkerTypes.offered(listOf(MarkerTypes.Group.Sexual)).map { it.id }.toSet()

    // --- Putting the sensor in and out is not a sensor problem --------------------------------------------------

    @Test fun placementPhrasesReadAsPlacement() {
        assertEquals(SensorPlacement.Kind.In, SensorPlacement.kind("Sarah, inserting the sensor."))
        assertEquals(SensorPlacement.Kind.In, SensorPlacement.kind("Sarah, sensor fully inserted and inflated."))
        assertEquals(SensorPlacement.Kind.Out, SensorPlacement.kind("deflating and removing the sensor"))
        assertEquals(SensorPlacement.Kind.Out, SensorPlacement.kind("taking the probe out now"))
    }

    @Test fun realProblemsStayProblems() {
        assertNull(SensorPlacement.kind("the probe slipped out again"))
        assertNull(SensorPlacement.kind("the balloon deflated on its own"))
        assertNull(SensorPlacement.kind("the sensor deflated"))
        assertNull(SensorPlacement.kind("re-seating the sensor"))
        assertNull(SensorPlacement.kind("I think the sensor moved"))
        assertNull(SensorPlacement.kind("stroking faster now"))
    }

    @Test fun claudesSensorProblemForAPlacementNoteIsFixed() {
        assertEquals(setOf("sensor_placement"), SensorPlacement.fix(setOf("sensor_issue"), "Sarah, inserting the sensor.", masturbation))
        assertEquals(setOf("sensor_placement"), SensorPlacement.fix(setOf("event"), "sensor fully inserted and inflated", masturbation))
        assertEquals(setOf("sensor_issue"), SensorPlacement.fix(setOf("sensor_issue"), "the probe slipped out again", masturbation))
        // Not about the sensor: left alone.
        assertEquals(setOf("stimulation"), SensorPlacement.fix(setOf("stimulation"), "starting to stroke", masturbation))
    }

    @Test fun oldPlacementNotesAreReadAgainOnLoad() {
        val old = MarkerEntity("a", "s", t0, "sensor_issue", "Sensor problem", "Sarah, inserting the sensor.")
        val fixed = SensorPlacement.normalize(old)
        assertEquals("sensor_placement", fixed.types)
        assertEquals("Sensor in / out", fixed.label)
        val real = MarkerEntity("b", "s", t0, "sensor_issue", "Sensor problem", "the probe slipped out again")
        assertEquals(real, SensorPlacement.normalize(real))
    }

    private fun pressure(seconds: Int, quality: (Int) -> String = { PressureQuality.Valid.name }) =
        (0 until seconds * 10).map { i -> PelvicSampleEntity(sessionId = "s", timestampMs = t0 + i * 100L, pressureKpa = 20.0, aboveRestKpa = 0.1, holding = false, quality = quality(i)) }

    @Test fun placementIsNotAFaultAndDoesNotCutUsablePressure() {
        val samples = pressure(600)
        val marks = listOf(
            MarkerEntity("a", "s", t0 + 5_000L, "sensor_issue", "Sensor problem", "Sarah, inserting the sensor."),
            MarkerEntity("b", "s", t0 + 40_000L, "sensor_issue", "Sensor problem", "Sarah, sensor fully inserted and inflated."),
            MarkerEntity("c", "s", t0 + 590_000L, "sensor_issue", "Sensor problem", "removing the sensor")
        )
        val q = PressureReview.qualities(samples, marks)
        assertTrue(q.none { it == PressureQuality.ReportedProblem })
        assertEquals(PressureQuality.Placement, q[(20_000 / 100)])
        assertEquals(PressureQuality.Valid, q[(120_000 / 100)])
        val summary = SessionAnalysis.pelvic(samples, marks, q)
        assertTrue(summary.faults.isEmpty())
        // Placement isn't "logged pressure lost": everything outside it is usable.
        assertEquals(1.0, summary.usableFraction!!, 1e-9)
        assertNull(SessionAnalysis.pressureQualityLine(summary))
    }

    @Test fun aRealSensorProblemStillCountsNextToPlacement() {
        val samples = pressure(300)
        val marks = listOf(
            MarkerEntity("a", "s", t0 + 5_000L, "sensor_placement", "Sensor in / out", "inserting the sensor"),
            MarkerEntity("b", "s", t0 + 200_000L, "sensor_issue", "Sensor problem", "the probe slipped out again")
        )
        val q = PressureReview.qualities(samples, marks)
        assertEquals(PressureQuality.ReportedProblem, q[(210_000 / 100)])
        assertEquals(PressureQuality.Placement, q[(10_000 / 100)])
    }

    @Test fun aLiveStopCausedByAPlacementNoteIsReopened() {
        // 0.54 stopped analysis live at "sensor fully inserted and inflated" (filed as a problem) until the end.
        val samples = pressure(300) { i -> if (i >= 400) PressureQuality.ReportedProblem.name else PressureQuality.Valid.name }
        val marks = listOf(MarkerEntity("b", "s", t0 + 40_000L, "sensor_issue", "Sensor problem", "Sarah, sensor fully inserted and inflated."))
        val q = PressureReview.qualities(samples, marks)
        assertEquals(PressureQuality.Placement, q[(50_000 / 100)])
        assertEquals(PressureQuality.Valid, q[(120_000 / 100)])
        assertTrue(q.none { it.fault })
    }

    // --- No urethral landmarks in a masturbation session -------------------------------------------------------

    @Test fun theAnalSphincterAndTheProbeAreNotUrethralLandmarks() {
        assertNull(ProcedureLog.landmarkIn("my sphincter clamped down on the probe"))
        assertNull(ProcedureLog.landmarkIn("the tip of the sensor is in"))
        assertEquals("external sphincter", ProcedureLog.landmarkIn("at the sphincter now, a little tight"))
    }

    private fun mSession(markers: List<MarkerEntity>, details: String = """{"v":1,"activities":["Masturbation"]}""") = SessionData(
        SessionEntity("s", "t", t0, t0 + 1_800_000L, category = "Masturbation", details = details), emptyList(), emptyList(), emptyList(),
        markers, emptyList(), emptyList(), false
    )

    private fun voice(id: String, sec: Int, types: String, raw: String, measures: String) =
        MarkerEntity(id, "s", t0 + sec * 1000L, types, types, raw, snapshot = """{"voice":{"raw":"$raw","measures":$measures}}""")

    @Test fun noLandmarksOrProcedureTabInAMasturbationSession() {
        val d = mSession(listOf(
            voice("a", 60, "sensation", "Sarah, a lot of sensation at the tip", """{"landmark":"meatus","stim_site":"glans"}"""),
            voice("b", 300, "sensation", "my sphincter is clenching", """{"landmark":"external sphincter"}""")
        ))
        val p = ProcedureReports.compute(d)
        assertTrue(p.landmarks.isEmpty())
        assertFalse(p.hasProcedure)
        val r = SessionReports.compute(d)
        assertTrue(r.moments.flatMap { it.fields }.none { it.first == "Landmark" })
    }

    @Test fun landmarksStillCountInCatheterWork() {
        val d = mSession(listOf(voice("a", 60, "landmark", "at the bulb", """{"landmark":"bulbar urethra"}""")), """{"v":1,"activities":["Foley","Masturbation"]}""")
        assertEquals(listOf("bulbar urethra"), ProcedureReports.compute(d).landmarks.map { it.name })
        assertTrue(ProcedureReports.compute(d).hasProcedure)
    }

    @Test fun lubeAndSensorNotesDoNotStartAStimulationStretch() {
        val d = mSession(listOf(
            voice("a", 30, "event", "putting lube on the sensor with my hand", """{"stim_method":"hand","activity":"lube"}"""),
            voice("b", 400, "stimulation", "starting to stroke with my hand", """{"stim_method":"hand"}""")
        ))
        val stim = ProcedureReports.compute(d).stimulation
        assertEquals(1, stim.size)
        assertEquals(t0 + 400_000L, stim.single().startMs)
    }

    // --- The expulsion is the climax, not the stroking ripple ---------------------------------------------------

    /** The fixture's climax, with a steady stroking ripple (small pulses 0.6 s apart) for the 90 s before it. */
    private fun rippleThenClimax(): Triple<LongArray, DoubleArray, Long> {
        val (t, v, first) = PelvicFixtures.climax(buildS = 100)
        val out = v.copyOf()
        var k = first - 90_000L
        while (k < first - 1_000L) {
            for (i in t.indices) { val dt = (t[i] - k) / 1000.0; if (abs(dt) < 0.5) out[i] += 0.45 * kotlin.math.exp(-dt * dt / (2 * 0.1 * 0.1)) }
            k += 600L
        }
        return Triple(t, out, first)
    }

    @Test fun aSteadyRippleIsNotAnExpulsion() {
        val n = 1_200
        val t = LongArray(n) { it * 100L }
        // Raised, slowly falling tone with stroking ripple every 0.6 s, all the same size.
        val v = DoubleArray(n) { i -> val ms = t[i]; val ph = ((ms % 600) - 300) / 1000.0; 2.5 - ms / 120_000.0 + 0.5 * kotlin.math.exp(-ph * ph / (2 * 0.1 * 0.1)) }
        val p = PelvicSignal.pulses(t, v)
        assertTrue(p.size >= 50)
        assertTrue(PelvicSignal.expulsions(t, PelvicSignal.tone(t, v), p).isEmpty())
    }

    @Test fun theClimaxTrainIsFoundAfterTheRipple() {
        val (t, v, first) = rippleThenClimax()
        val trains = PelvicSignal.expulsions(t, PelvicSignal.tone(t, v), PelvicSignal.pulses(t, v))
        assertEquals(1, trains.size)
        val train = trains.single()
        assertTrue("first pulse ${(train.firstPulseMs - first) / 1000.0} s from the climax", abs(train.firstPulseMs - first) <= 800)
        assertTrue(train.count in 8..PelvicSignal.MAX_TRAIN_PULSES)
        assertTrue(train.durationS <= PelvicSignal.MAX_TRAIN_MS / 1000.0)
    }

    @Test fun aClimaxMarkAnchoredToTheRippleMovesToTheRealExpulsion() {
        val (t, v, first) = rippleThenClimax()
        val trains = PelvicSignal.expulsions(t, PelvicSignal.tone(t, v), PelvicSignal.pulses(t, v))
        // 0.54 anchored the mark 80 s early (the ripple); he said it 6 s after the first real pulse.
        val mark = MarkerEntity("m", "s", first - 80_000L, "orgasm", "Orgasm", "I'm cumming",
            snapshot = """{"climax_status":"confirmed","reported_at":${first + 6_000L},"anchored_to":"expulsion"}""")
        val (at, train) = SessionReports.climaxPlace(mark, trains)
        assertNotNull(train)
        assertTrue(abs(at - first) <= 800)
        // No expulsion found at all: back to when he said it.
        assertEquals(first + 6_000L, SessionReports.climaxPlace(mark, emptyList()).first)
    }

    // --- The phase ribbon ----------------------------------------------------------------------------------------

    @Test fun phasesGetReadyThenLoseTheFlicker() {
        fun span(p: ResponsePhase, from: Int, to: Int) = PhaseSpan(p, t0 + from * 1000L, t0 + to * 1000L)
        val raw = listOf(
            span(ResponsePhase.Baseline, 0, 60), span(ResponsePhase.Warming, 60, 70), span(ResponsePhase.Baseline, 70, 200),
            span(ResponsePhase.Building, 200, 400), span(ResponsePhase.Plateau, 400, 405), span(ResponsePhase.Building, 405, 600),
            span(ResponsePhase.Climax, 600, 610), span(ResponsePhase.Recovery, 610, 800)
        )
        val out = SessionReports.smoothPhases(raw, t0 + 180_000L)
        assertEquals(listOf("Getting ready", "Baseline", "Building", "Climax", "Recovery"), out.map { it.label })
        assertEquals(t0 + 180_000L, out[1].startMs)
        assertTrue(out.zipWithNext().all { (a, b) -> a.endMs == b.startMs })
        assertTrue(out.filter { it.phase != ResponsePhase.Climax }.all { it.durationMs >= SessionReports.MIN_PHASE_MS })
    }

    // --- Times in minutes and seconds, on screen and out loud ---------------------------------------------------

    @Test fun durationsAreMinutesAndSeconds() {
        assertEquals("50 s", ReportWords.dur(50_000L))
        assertEquals("1 min 23 s", ReportWords.dur(83_000L))
        assertEquals("4 min 28 s", ReportWords.dur(268_000L))
        assertEquals("12 min", ReportWords.dur(720_000L))
        assertEquals("1 h 4 min", ReportWords.dur(3_840_000L))
        assertEquals("5.3 s", ReportWords.dur(5_300L, tenths = true))
        assertEquals("1 minute and 23 seconds", ReportWords.spoken(83_000L))
        assertEquals("45 seconds", ReportWords.spoken(45_000L))
        assertEquals("1 second", ReportWords.spoken(1_000L))
        assertEquals("2 hours and 1 minute", ReportWords.spoken(7_260_000L))
    }

    @Test fun textForSpeechHasNoSecondCountsOrSymbols() {
        val t = ReportWords.forSpeech("Heart rate rose 22 bpm over 83 s, RMSSD fell to 4.2 ms; tone peaked at 18 mmHg → eased in 245 seconds.")
        assertFalse(t, t.contains("83 s"))
        assertTrue(t, t.contains("1 minute and 23 seconds"))
        assertTrue(t, t.contains("4 minutes and 5 seconds"))
        assertTrue(t, t.contains("beats per minute"))
        assertTrue(t, t.contains("4.2 milliseconds"))
        assertTrue(t, t.contains("millimeters of mercury"))
        assertFalse(t, t.contains("→"))
    }

    // --- Sarah's session summary ----------------------------------------------------------------------------------

    @Test fun summaryFactsCarryTimesInWordsAndPlacementNotProblems() {
        // As loaded (SessionRepository.load re-reads old placement notes).
        val d = mSession(SensorPlacement.normalize(listOf(
            MarkerEntity("a", "s", t0 + 30_000L, "sensor_issue", "Sensor problem", "Sarah, inserting the sensor."),
            voice("b", 200, "stimulation", "starting to stroke with the sleeve", """{"stim_method":"silicone sleeve"}""")
        )))
        val r = SessionReports.compute(d)
        val f = SessionStory.facts(r, d, ProcedureReports.compute(d)).toString()
        assertTrue(f, f.contains("\"length\":\"30 minutes\""))
        assertTrue(f, f.contains("Sensor in / out"))
        assertFalse(f, f.contains("Sensor problem"))
        assertFalse(f, Regex("\\b\\d{3,} s\\b").containsMatchIn(f))
    }

    @Test fun summaryReplyParsesIntoOrderedSections() {
        val reply = """Here it is: {"sections":[{"title":"The climax","text":"**Your** climax came at 3:09 PM."},{"title":"The short version","text":"- A 30 minute session.\n\n\n\nOne build."}]}"""
        val s = SessionStory.parse(reply)!!
        assertEquals(listOf("The short version", "The climax"), s.map { it.title })
        assertEquals("A 30 minute session.\n\nOne build.", s[0].text)
        assertEquals("Your climax came at 3:09 PM.", s[1].text)
        assertEquals(s, SessionStory.fromSaved(SessionStory.toSaved(s)))
        assertNull(SessionStory.parse("sorry, no"))
    }
}
