package com.pulsepointlabs.sarahhome

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.RequestOptions
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.BetaThinkingConfigDisabled
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolChoiceNone
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Sarah thinking on the home base: the phone sends what it always built (her instructions and the moment: what he
 * said, live readings, tonight's notes) and the PC answers with her key, her whole memory and every session on
 * record. Her look_back reaches the whole archive here, not just the phone's 90 days.
 */
class Brain(private val archive: Archive, private val keyFile: File) {
    @Volatile private var client: AnthropicClient? = null
    private var clientKey = ""
    @Volatile var chats = 0; private set
    @Volatile var lastChatAt: Long? = null; private set
    @Volatile var lastModel: String? = null; private set
    @Volatile var lastProblem: String? = null; private set

    fun key(): String = keyFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
    val hasKey: Boolean get() = key().isNotBlank()

    fun setKey(k: String) {
        keyFile.parentFile.mkdirs()
        keyFile.writeText(k.trim())
    }

    @Synchronized
    private fun client(k: String): AnthropicClient {
        if (client == null || clientKey != k) {
            client = AnthropicOkHttpClient.builder().apiKey(k).timeout(Duration.ofSeconds(45)).maxRetries(1).build()
            clientKey = k
        }
        return client!!
    }

    /**
     * 0.63.3: where the time went, for homebase.log and the phone: each Claude call's seconds, how much look_back
     * brought in, and the size of what was sent. Replies took 40 to 60 s on Dec 10 and nothing said why.
     */
    data class Timing(val callsMs: List<Long> = emptyList(), val lookBackChars: List<Int> = emptyList(), val inChars: Int = 0, val outTokens: Long = 0) {
        val totalMs: Long get() = callsMs.sum()
        /** "chat 12.4 s · 2 calls (4.1 + 8.3 s) · look_back 41k chars · sent 38k chars · 210 tokens out". Pure; unit-tested. */
        fun line(model: String): String {
            fun sec(ms: Long) = "%.1f".format(java.util.Locale.US, ms / 1000.0)
            fun k(n: Int) = if (n >= 1000) "${n / 1000}k" else "$n"
            val calls = if (callsMs.size == 1) "1 call" else "${callsMs.size} calls (${callsMs.joinToString(" + ") { sec(it) }} s)"
            val back = if (lookBackChars.isEmpty()) "no look_back" else "look_back ${lookBackChars.joinToString(" + ") { k(it) }} chars"
            return "chat ${sec(totalMs)} s · $calls · $back · sent ${k(inChars)} chars · $outTokens tokens out · $model"
        }
    }

    data class Reply(val text: String?, val lookedBack: Boolean, val problem: String?, val timing: Timing = Timing())

    /** 0.76.7: one call, no tools, quick model: nothing but [system] and [user] reach Claude. */
    fun plain(system: String, user: String, maxTokens: Long, model: String = "claude-haiku-5-5"): Reply {
        val k = key()
        if (k.isBlank()) return Reply(null, false, "no Anthropic key on the home base")
        return runCatching {
            val b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxOf(maxTokens, 1_000L))
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).build()))
                .addUserMessage(user)
                .thinking(BetaThinkingConfigDisabled.builder().build())
            val response = client(k).beta().messages().create(b.build(), RequestOptions.builder().timeout(Duration.ofSeconds(20)).build())
            if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) return@runCatching Reply(null, false, "declined")
            val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim().ifBlank { null }
            Reply(text, false, if (text == null) "empty reply" else null)
        }.getOrElse { Reply(null, false, it.message?.take(160) ?: it.javaClass.simpleName) }
    }

    /** One reply: [system] and [user] as the phone built them; she may look back (up to 3 times) before answering. */
    fun chat(system: String, user: String, model: String, maxTokens: Long, now: Long = System.currentTimeMillis()): Reply {
        val k = key()
        if (k.isBlank()) return Reply(null, false, "no Anthropic key on the home base")
        var lookedBack = false
        val callsMs = ArrayList<Long>(); val backChars = ArrayList<Int>(); var outTokens = 0L
        return runCatching {
            val b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxOf(maxTokens, 1_500L))
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system + "\n\n" + HOME_NOTE).cacheControl(BetaCacheControlEphemeral.builder().build()).build()))
                .addUserMessage(user)
                .addTool(LOOK_BACK)
                .addTool(APP_CHANGES)
            if (model.contains("haiku", ignoreCase = true)) b.thinking(BetaThinkingConfigDisabled.builder().build())
            var round = 0
            while (true) {
                if (round == 3) b.toolChoice(BetaToolChoiceNone.builder().build())
                val started = System.nanoTime()
                val response = client(k).beta().messages().create(b.build(), RequestOptions.builder().timeout(Duration.ofSeconds(60)).build())
                callsMs += (System.nanoTime() - started) / 1_000_000L
                outTokens += runCatching { response.usage().outputTokens() }.getOrDefault(0L)
                val stop = response.stopReason().orElse(null)
                if (stop == BetaStopReason.REFUSAL) return@runCatching Reply(null, lookedBack, "declined")
                val uses = response.content().filter { it.isToolUse() }.map { it.asToolUse() }
                if (uses.isEmpty() || round == 3) {
                    val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim().ifBlank { null }
                    return@runCatching Reply(text, lookedBack, if (text == null) "empty reply ($stop)" else null)
                }
                b.addMessage(response)
                b.addUserMessageOfContentBlockParams(uses.map { u ->
                    @Suppress("UNCHECKED_CAST")
                    val input = runCatching { JSONObject(u._input().convert(Map::class.java) as Map<String, Any?>) }.getOrDefault(JSONObject())
                    lookedBack = true
                    val result = if (u.name() == APP_CHANGES.name().toString()) AppChanges.fetch(input.optInt("count", 8))
                        else runCatching { lookBack(input, now) }.getOrElse { "Couldn't read that: ${it.message?.take(80)}" }
                    backChars += result.length
                    BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder().toolUseId(u.id()).content(result).build())
                })
                round++
            }
            @Suppress("UNREACHABLE_CODE") Reply(null, lookedBack, "no reply")
        }.getOrElse { Reply(null, lookedBack, it.message?.take(160) ?: it.javaClass.simpleName) }
            .copy(timing = Timing(callsMs, backChars, system.length + user.length, outTokens))
            .also { r -> lastProblem = r.problem; if (r.text != null) { chats++; lastChatAt = now; lastModel = model } }
    }

    fun lookBack(input: JSONObject, now: Long): String {
        val to = LookBackPc.parseLocal(input.optString("end").ifBlank { null }) ?: now
        val from = LookBackPc.parseLocal(input.optString("start").ifBlank { null }) ?: return "I need a start time, like 2026-11-30T21:00."
        var out = LookBackPc(archive).gather(from, to, input.optString("detail") == "full").toString()
        if (out.length > 60_000) out = LookBackPc(archive).gather(from, to, false).toString().take(60_000)
        return out
    }

    companion object {
        /** Same name and shape as the phone's tool, so her instructions read the same either way. */
        val LOOK_BACK: BetaTool = BetaTool.builder().name("look_back")
            .description("Look back over any stretch of time in Ben's records, all the way back to his first session: his sessions of every type " +
                "(with his notes), his strap readings minute by minute whenever he wore it (recording or not), glucose, blood pressure, weigh-ins, SpO2, and everything you and he have said to each other. Use it when he asks " +
                "about a time that isn't already in front of you (last night, Sunday, last week, last month, a past session) or wants more detail. " +
                "Times are his local time. A day and a half or less comes back in full detail; longer stretches day by day unless you ask for full detail (up to a week).")
            .inputSchema(BetaTool.InputSchema.builder()
                .properties(BetaTool.InputSchema.Properties.builder()
                    .putAdditionalProperty("start", JsonValue.from(mapOf("type" to "string", "description" to "Local start, like 2026-11-30T21:00 (or a date, 2026-11-30, for midnight).")))
                    .putAdditionalProperty("end", JsonValue.from(mapOf("type" to "string", "description" to "Local end, same format. Leave out for now.")))
                    .putAdditionalProperty("detail", JsonValue.from(mapOf("type" to "string", "enum" to listOf("overview", "full"), "description" to "overview (default) or full.")))
                    .build())
                .required(listOf("start")).build())
            .build()

        /** 0.70.7: same as the phone's app_changes. */
        val APP_CHANGES: BetaTool = BetaTool.builder().name("app_changes")
            .description(AppChanges.TOOL_DESCRIPTION)
            .inputSchema(BetaTool.InputSchema.builder()
                .properties(BetaTool.InputSchema.Properties.builder()
                    .putAdditionalProperty("count", JsonValue.from(mapOf("type" to "integer", "description" to "How many recent releases (1 to 25, default 8).")))
                    .build())
                .build())
            .build()

        const val HOME_NOTE = "You are running on Ben's home base PC: look_back reaches every session and every conversation on record, not just the last 90 days."
    }
}

/**
 * look_back over the home base's archive: the same shape the phone's gives (sessions with his notes, readings, what
 * the two of them said), reaching back to the first session. Short stretches in full; long ones day by day.
 */
class LookBackPc(private val archive: Archive) {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dayFmt = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private fun at(ms: Long, f: DateTimeFormatter) = Instant.ofEpochMilli(ms).atZone(zone).format(f)

    fun gather(from: Long, to: Long, full: Boolean): JSONObject {
        val detailed = to - from <= DETAIL_MAX_MS || (full && to - from <= FULL_MAX_MS)
        val sessions = archive.ids().mapNotNull { archive.readJson(it, "session.json") }
            .filter { !SessionKindPc.synthetic(it) }
            .filter { s -> val st = s.optLong("startTimeMs"); val en = s.optLong("endTimeMs", st).takeIf { it > 0 } ?: st; en >= from && st <= to }
            .sortedBy { it.optLong("startTimeMs") }
        val talk = archive.memory.between(from, to)
        val bp = rows(archive.record("bp_readings.json"), from, to)
        val glucose = rows(archive.record("glucose_readings.json"), from, to)
        val body = rows(archive.record("body_readings.json"), from, to)
        val spo2 = rows(archive.record("spo2_readings.json"), from, to)
        val strap = runCatching { archive.strap(from, to) }.getOrDefault(emptyList())
        val o = JSONObject().put("from", at(from, stamp)).put("to", at(to, stamp)).put("length", span(to - from))
            .put("level", if (detailed) "full detail" else "day by day")
        if (sessions.isEmpty() && talk.isEmpty() && bp.isEmpty() && glucose.isEmpty() && body.isEmpty() && spo2.isEmpty() && strap.isEmpty())
            return o.put("nothing_recorded", "No recordings, readings or conversation in this stretch, and the strap wasn't on.")
        if (strap.isEmpty()) o.put("strap", "The strap wasn't on his skin in this stretch (or this was before the strap log began in 0.54), so there are no heart readings outside any recordings.")
        if (detailed) {
            o.put("sessions", JSONArray(sessions.mapIndexed { i, it -> sessionJson(it, withNotes = true, from, to, readings = i >= sessions.size - 4) }))
            strapJson(strap, from, to)?.let { o.put("strap_readings", it) }
            if (glucose.isNotEmpty()) o.put("glucose_mg_dl", JSONArray(glucose.takeLast(24).map { "${at(it.getLong("t"), clock)} ${it.optDouble("mgdl").roundToInt()}" }))
            if (bp.isNotEmpty()) o.put("blood_pressure", JSONArray(bp.takeLast(16).map { "${at(it.getLong("t"), clock)} ${it.optInt("sys")}/${it.optInt("dia")}" + (if (it.isNull("pulse")) "" else " pulse ${it.optInt("pulse")}") }))
            if (body.isNotEmpty()) o.put("weigh_ins", JSONArray(body.map { "${at(it.getLong("t"), clock)} ${lb(it.optDouble("kg"))} lb" }))
            if (spo2.isNotEmpty()) o.put("spo2", JSONObject().put("readings", spo2.size).put("avg", spo2.map { it.optInt("spo2") }.average().roundToInt()).put("low", spo2.minOf { it.optInt("spo2") }))
            if (talk.isNotEmpty()) o.put("you_and_him", JSONArray(talk.takeLast(TALK_LINES).map { l ->
                JSONObject().put("at", at(l.t, clock)).put(if (l.who == "sarah") "you" else "him", l.text.take(240)).apply { l.tag?.let { put("filed_as", it) } }
            })).also { if (talk.size > TALK_LINES) o.put("earlier_lines_not_shown", talk.size - TALK_LINES) }
        } else {
            val days = JSONArray()
            var day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
            val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
            while (!day.isAfter(last)) {
                val a = day.atStartOfDay(zone).toInstant().toEpochMilli(); val b = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                val d = JSONObject().put("day", day.format(dayFmt))
                sessions.filter { it.optLong("startTimeMs") in a..b }.takeIf { it.isNotEmpty() }?.let { ss -> d.put("sessions", JSONArray(ss.map { sessionJson(it, withNotes = false) })) }
                glucose.filter { it.getLong("t") in a..b }.takeIf { it.isNotEmpty() }?.let { g ->
                    val v = g.map { it.optDouble("mgdl") }
                    d.put("glucose", if (g.size == 1) "${v[0].roundToInt()} mg/dL" else "${g.size} readings, avg ${v.average().roundToInt()}, low ${v.min().roundToInt()}, high ${v.max().roundToInt()} mg/dL")
                }
                bp.filter { it.getLong("t") in a..b }.takeIf { it.isNotEmpty() }?.let { l -> d.put("blood_pressure", JSONArray(l.takeLast(4).map { "${it.optInt("sys")}/${it.optInt("dia")}" })) }
                body.lastOrNull { it.getLong("t") in a..b }?.let { w -> d.put("weight_lb", lb(w.optDouble("kg"))) }
                com.pulsepointlabs.sarahmonitor.core.ReadingTrend.wornSummary(strap.filter { it.t in a..b })?.let { d.put("strap", it) }
                talk.filter { it.t in a..b }.let { t -> if (t.isNotEmpty()) d.put("talked_with_you", "${t.size} lines, ${at(t.first().t, clock)} to ${at(t.last().t, clock)}") }
                if (d.length() == 1) d.put("nothing_recorded", true)
                days.put(d)
                day = day.plusDays(1)
            }
            o.put("days", days)
            o.put("for_more", "Look at a single day or a few hours with look_back for every note, reading and what you two said.")
        }
        return o
    }

    /** A session's readings over [a]..[b] in rows of a few minutes, or null when there are none. */
    private fun trend(f: java.io.File, a: Long, b: Long): Pair<Int, List<String>>? {
        if (b <= a || !f.exists()) return null
        val t = runCatching { Csv.table(f) }.getOrNull() ?: return null
        val samples = t.rows.mapNotNull { r ->
            val ts = t.l(r, "timestampMs") ?: return@mapNotNull null
            if (ts !in a until b) return@mapNotNull null
            com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Sample(ts, t.d(r, "bpm")?.roundToInt(), t.d(r, "rmssdMs"), t.d(r, "stress")?.roundToInt(),
                t.d(r, "breathsPerMin"), t.d(r, "motionMg"), t.b(r, "contact"))
        }
        val rows = com.pulsepointlabs.sarahmonitor.core.ReadingTrend.rows(com.pulsepointlabs.sarahmonitor.core.ReadingTrend.buckets(samples, a, b), { at(it, clock) })
        return rows.takeIf { it.isNotEmpty() }?.let { com.pulsepointlabs.sarahmonitor.core.ReadingTrend.bucketMinutes(b - a) to it }
    }

    private fun sessionJson(s: JSONObject, withNotes: Boolean, from: Long = 0L, to: Long = 0L, readings: Boolean = false): JSONObject {
        val start = s.optLong("startTimeMs"); val end = s.optLong("endTimeMs", 0L).takeIf { it > 0 }
        val o = JSONObject().put("started", at(start, stamp)).put("ended", end?.let { at(it, clock) } ?: "still recording")
            .put("type", Views.category(s)).put("minutes", ((end ?: start) - start) / 60_000L)
        SessionKindPc.describe(o, s)
        s.optString("title").takeIf { it.isNotBlank() && !it.startsWith("Session ·") }?.let { o.put("title", it) }
        if (!s.isNull("averageHr")) o.put("avg_hr", s.optDouble("averageHr").roundToInt())
        if (!s.isNull("rmssdMs")) o.put("rmssd_ms", (s.optDouble("rmssdMs") * 10).roundToInt() / 10.0)
        s.optString("notes").takeIf { it.isNotBlank() }?.let { o.put("his_written_notes", it.take(400)) }
        val id = s.optString("id")
        archive.readJson(id, "report.json")?.optJSONObject("breathing")?.let { b -> if (!b.isNull("reReadAvg")) o.put("breathing_per_min", b.optDouble("reReadAvg")) }
        // 0.51: how his readings went through the stretch, a few minutes at a time (the last four sessions in it).
        if (withNotes && readings) archive.folder(id)?.let { trend(java.io.File(it, "hr.csv.gz"), maxOf(from, start), minOf(to, end ?: start)) }?.let { (min, rows) ->
            o.put("readings_every_${min}_min", JSONArray(rows)); o.put("readings_key", com.pulsepointlabs.sarahmonitor.core.ReadingTrend.KEY)
        }
        val markers = archive.readArray(id, "markers.json").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.sortedBy { it.optLong("timestampMs") }
        o.put("notes_count", markers.size)
        if (withNotes && markers.isNotEmpty()) {
            val kept = if (markers.size <= NOTES_PER_SESSION) markers else markers.take(NOTES_PER_SESSION / 2) + markers.takeLast(NOTES_PER_SESSION / 2)
            o.put("notes", JSONArray(kept.map { m ->
                JSONObject().put("at", at(m.optLong("timestampMs"), clock)).put("filed_as", m.optString("label"))
                    .put("said", m.optString("note").ifBlank { m.optString("label") }.take(220))
                    .apply { if (!m.isNull("wellbeing") && m.has("wellbeing")) put("feeling_1_5", m.optInt("wellbeing")); if (!m.isNull("selfStress") && m.has("selfStress")) put("stress_0_10", m.optInt("selfStress")) }
            }))
            if (markers.size > kept.size) o.put("notes_skipped_in_middle", markers.size - kept.size)
        } else if (markers.isNotEmpty()) {
            o.put("some_of_his_notes", JSONArray(markers.filter { it.optString("note").isNotBlank() }.take(2).map { "${at(it.optLong("timestampMs"), clock)} ${it.optString("note").take(140)}" }))
        }
        return o
    }

    /** 0.54: the strap log over the stretch, the same shape the phone gives. */
    private fun strapJson(strap: List<com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Minute>, from: Long, to: Long): JSONObject? {
        if (strap.isEmpty()) return null
        val rt = com.pulsepointlabs.sarahmonitor.core.ReadingTrend
        val buckets = rt.minuteBuckets(strap, from, to).takeIf { it.isNotEmpty() } ?: return null
        val m = strap.size
        return JSONObject()
            .put("worn", "${at(strap.first().t, clock)} to ${at(strap.last().t + 60_000L, clock)}, on his skin " + (if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min") + " of it")
            .put("whole_stretch", rt.wornSummary(strap))
            .put("every_${buckets.first().minutes}_min", JSONArray(rt.rows(buckets, { at(it, clock) }, maxRows = 72)))
            .put("key", rt.KEY + " Rows are left out where the strap was off.")
    }

    private fun rows(a: JSONArray, from: Long, to: Long) = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optLong("t") in from..to }.sortedBy { it.getLong("t") }
    private fun lb(kg: Double) = (kg * 2.20462 * 10).roundToInt() / 10.0

    companion object {
        const val DETAIL_MAX_MS = 36 * 3_600_000L
        const val FULL_MAX_MS = 7 * 86_400_000L
        private const val NOTES_PER_SESSION = 30
        private const val TALK_LINES = 40

        /** The category's label as the phone shows it ("SoloSexual" -> "Solo sexual"). */
        fun label(category: String?): String = category?.takeIf { it.isNotBlank() && it != "null" }
            ?.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "General"

        fun span(ms: Long): String {
            val m = ms / 60_000L
            return when { m < 90 -> "$m minutes"; m < 48 * 60 -> "${(m / 6) / 10.0} hours"; else -> "${m / 1440} days" }
        }

        /** "2026-11-30T21:00" or "2026-11-30" as local time; null if it doesn't parse. */
        fun parseLocal(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            val z = ZoneId.systemDefault()
            return runCatching { LocalDateTime.parse(s.trim().take(16)).atZone(z).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDate.parse(s.trim().take(10)).atStartOfDay(z).toInstant().toEpochMilli() }.getOrNull()
        }
    }
}
