package com.pulsepointlabs.sarahmonitor.core

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/** Small, quick Claude calls (tidying dictation, reading spoken commands). Uses the saved Anthropic key. */
object ClaudeText {
    /** Fast model for short text jobs. */
    const val FAST_MODEL = "claude-haiku-5-5"
    private var client: AnthropicClient? = null
    private var clientKey = ""

    val available: Boolean get() = ResponseSettings.apiKey.value.isNotBlank()
    /** Why the last call returned nothing (shown in status lines instead of failing silently). */
    @Volatile var lastProblem: String? = null
        private set

    @Synchronized
    private fun client(key: String): AnthropicClient {
        if (client == null || clientKey != key) {
            client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(15)).maxRetries(1).build()
            clientKey = key
        }
        return client!!
    }

    /**
     * Short mechanical jobs skip thinking (so it can't eat the token budget), but only Haiku accepts "thinking:
     * disabled": Opus 5.5 answers that with a 400 ("thinking.type.disabled is not supported"), which silently broke
     * her Opus replies and the "Hear how she sounds" sample. Other models just get low effort.
     */
    private fun MessageCreateParams.Builder.noThinking(model: String) {
        if (allowsDisabledThinking(model)) thinking(com.anthropic.models.beta.messages.BetaThinkingConfigDisabled.builder().build())
    }

    /** Pure; unit-tested. */
    fun allowsDisabledThinking(model: String) = model.contains("haiku", ignoreCase = true)

    /** One system + user turn; returns the text, or null on no key / refusal / error. */
    suspend fun ask(system: String, user: String, maxTokens: Long = 1_500L, model: String = FAST_MODEL): String? = withContext(Dispatchers.IO) {
        val key = ResponseSettings.apiKey.value
        if (key.isBlank()) { lastProblem = "no Anthropic key"; return@withContext null }
        runCatching {
            val params = MessageCreateParams.builder()
                .model(model)
                // Room for the answer even if the model writes more than expected (short jobs, so it stays cheap).
                .maxTokens(maxOf(maxTokens, 1_500L))
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).cacheControl(BetaCacheControlEphemeral.builder().build()).build()))
                .addUserMessage(user)
                .apply { noThinking(model) }
                .build()
            val response = client(key).beta().messages().create(params)
            val stop = response.stopReason().orElse(null)
            if (stop == BetaStopReason.REFUSAL) { lastProblem = "declined"; return@runCatching null }
            val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim().ifBlank { null }
            lastProblem = if (text == null) "empty reply ($stop)" else null
            text
        }.onFailure { lastProblem = it.message?.take(120) ?: it.javaClass.simpleName }.getOrNull()
    }

    /** A tool Claude may call: [properties] is the JSON-schema "properties" map (plain Kotlin maps and lists). */
    data class Tool(val name: String, val description: String, val properties: Map<String, Any>, val required: List<String> = emptyList())

    /** [Tool] as the SDK's tool definition (name, description, JSON-schema input). Unit-tested for its wire shape. */
    fun betaTool(t: Tool): com.anthropic.models.beta.messages.BetaTool =
        com.anthropic.models.beta.messages.BetaTool.builder().name(t.name).description(t.description)
            .inputSchema(com.anthropic.models.beta.messages.BetaTool.InputSchema.builder()
                .properties(com.anthropic.models.beta.messages.BetaTool.InputSchema.Properties.builder().apply {
                    t.properties.forEach { (k, v) -> putAdditionalProperty(k, com.anthropic.core.JsonValue.from(v)) }
                }.build())
                .required(t.required).build())
            .build()

    /**
     * Like [ask], but Claude may call [tools] first (up to [maxRounds] times): each call runs [run] with the tool's
     * name and input and its result goes back, then she answers. The last round forbids tools so there's always text.
     */
    suspend fun askWithTools(
        system: String, user: String, tools: List<Tool>, run: suspend (String, org.json.JSONObject) -> String,
        maxTokens: Long = 1_500L, model: String = FAST_MODEL, maxRounds: Int = 3
    ): String? = withContext(Dispatchers.IO) {
        val key = ResponseSettings.apiKey.value
        if (key.isBlank()) { lastProblem = "no Anthropic key"; return@withContext null }
        runCatching {
            val b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxOf(maxTokens, 1_500L))
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).cacheControl(BetaCacheControlEphemeral.builder().build()).build()))
                .addUserMessage(user)
                .apply { noThinking(model) }
            tools.forEach { b.addTool(betaTool(it)) }
            var round = 0
            while (true) {
                if (round == maxRounds) b.toolChoice(com.anthropic.models.beta.messages.BetaToolChoiceNone.builder().build())
                // Looking back over a long stretch is a bigger read than a quick reply: more time per call.
                val response = client(key).beta().messages().create(b.build(), com.anthropic.core.RequestOptions.builder().timeout(Duration.ofSeconds(45)).build())
                val stop = response.stopReason().orElse(null)
                if (stop == BetaStopReason.REFUSAL) { lastProblem = "declined"; return@runCatching null }
                val uses = response.content().filter { it.isToolUse() }.map { it.asToolUse() }
                if (uses.isEmpty() || round == maxRounds) {
                    val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim().ifBlank { null }
                    lastProblem = if (text == null) "empty reply ($stop)" else null
                    return@runCatching text
                }
                b.addMessage(response)
                b.addUserMessageOfContentBlockParams(uses.map { u ->
                    @Suppress("UNCHECKED_CAST")
                    val input = runCatching { org.json.JSONObject(u._input().convert(Map::class.java) as Map<String, Any?>) }.getOrDefault(org.json.JSONObject())
                    val result = runCatching { run(u.name(), input) }.getOrElse { "Couldn't read that: ${it.message?.take(80)}" }
                    com.anthropic.models.beta.messages.BetaContentBlockParam.ofToolResult(
                        com.anthropic.models.beta.messages.BetaToolResultBlockParam.builder().toolUseId(u.id()).content(result).build()
                    )
                })
                round++
            }
            @Suppress("UNREACHABLE_CODE") null
        }.onFailure { lastProblem = it.message?.take(120) ?: it.javaClass.simpleName }.getOrNull()
    }

    /**
     * One turn with photos: [images] are JPEG bytes (already downscaled), sent before [text]. Uses [model] (Sarah's own
     * brain, for looking at gear). Returns the text, or null (see [lastProblem]).
     */
    suspend fun askWithImages(
        system: String, text: String, images: List<ByteArray>, model: String, maxTokens: Long = 2_000L,
        // 0.54: photo replies can look back too ("here's my evening, how did my body do from five thirty to ten?").
        tools: List<Tool> = emptyList(), run: (suspend (String, org.json.JSONObject) -> String)? = null, maxRounds: Int = 3,
        timeoutSec: Long = 60L
    ): String? = withContext(Dispatchers.IO) {
        val key = ResponseSettings.apiKey.value
        if (key.isBlank()) { lastProblem = "no Anthropic key"; return@withContext null }
        runCatching {
            val blocks = images.map { bytes ->
                com.anthropic.models.beta.messages.BetaContentBlockParam.ofImage(
                    com.anthropic.models.beta.messages.BetaImageBlockParam.builder().source(
                        com.anthropic.models.beta.messages.BetaBase64ImageSource.builder()
                            .data(android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                            .mediaType(com.anthropic.models.beta.messages.BetaBase64ImageSource.MediaType.IMAGE_JPEG)
                            .build()
                    ).build()
                )
            } + com.anthropic.models.beta.messages.BetaContentBlockParam.ofText(text)
            val b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).build()))
                .addUserMessageOfContentBlockParams(blocks)
                .apply { noThinking(model) }
            if (run != null) tools.forEach { b.addTool(betaTool(it)) }
            val client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(timeoutSec)).maxRetries(1).build()
            var round = 0
            while (true) {
                if (run != null && tools.isNotEmpty() && round == maxRounds) b.toolChoice(com.anthropic.models.beta.messages.BetaToolChoiceNone.builder().build())
                val response = client.beta().messages().create(b.build())
                if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) { lastProblem = "declined"; return@runCatching null }
                val uses = response.content().filter { it.isToolUse() }.map { it.asToolUse() }
                if (uses.isEmpty() || run == null || round == maxRounds) {
                    return@runCatching response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim().ifBlank { null }
                        .also { lastProblem = if (it == null) "empty reply" else null }
                }
                b.addMessage(response)
                b.addUserMessageOfContentBlockParams(uses.map { u ->
                    @Suppress("UNCHECKED_CAST")
                    val input = runCatching { org.json.JSONObject(u._input().convert(Map::class.java) as Map<String, Any?>) }.getOrDefault(org.json.JSONObject())
                    val result = runCatching { run(u.name(), input) }.getOrElse { "Couldn't read that: ${it.message?.take(80)}" }
                    com.anthropic.models.beta.messages.BetaContentBlockParam.ofToolResult(
                        com.anthropic.models.beta.messages.BetaToolResultBlockParam.builder().toolUseId(u.id()).content(result).build()
                    )
                })
                round++
            }
            @Suppress("UNREACHABLE_CODE") null
        }.onFailure { lastProblem = it.message?.take(120) ?: it.javaClass.simpleName }.getOrNull()
    }
}

/** Claude tidies dictated text: punctuation and capitals only, the same words in the same order. */
object TranscriptTidy {
    private const val SYSTEM = """You fix the punctuation and capitalization of dictated notes from a physiology lab (a paramedic logging his own body during sessions).
The text was transcribed in pieces at every pause, so it has full stops and capitals where the speaker only paused for breath. Punctuate it the way the speaker meant it, as natural flowing speech: join pieces that belong to one thought into one sentence; start a new sentence only where a new thought starts.
Rules: keep every word and their order; you may remove only filler sounds (um, uh, er); fix obvious split-word errors; keep "…" only for a real trailing-off or hesitation; use commas, full stops and question marks naturally; keep medical and device terms (Foley, French, glans, meatus, sphincter, HRV, Howl, OBS) as written.
Reply with the corrected text only. No quotes, no comments."""

    private val FILLERS = setOf("um", "uh", "er", "erm", "hmm")
    private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9']+")).filter { it.isNotBlank() && it !in FILLERS }

    /** True when [tidied] keeps the same words (allowing small fixes), so a bad reply never replaces the note. */
    fun sameWords(original: String, tidied: String): Boolean {
        val a = words(original); val b = words(tidied)
        if (a.isEmpty()) return false
        if (b.size < a.size * 0.9 || b.size > a.size * 1.1 + 1) return false
        val bag = b.groupingBy { it }.eachCount().toMutableMap()
        val kept = a.count { w -> (bag[w] ?: 0).let { if (it > 0) { bag[w] = it - 1; true } else false } }
        return kept >= a.size * 0.9
    }

    suspend fun tidy(text: String): String? {
        if (text.isBlank() || !ClaudeText.available) return null
        val out = ClaudeText.ask(SYSTEM, text, maxTokens = (text.length / 2 + 200).toLong()) ?: return null
        return out.trim().trim('"').takeIf { sameWords(text, it) }
    }
}
