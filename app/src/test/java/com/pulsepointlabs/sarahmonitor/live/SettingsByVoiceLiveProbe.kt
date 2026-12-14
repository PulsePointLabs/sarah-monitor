package com.pulsepointlabs.sarahmonitor.live

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaThinkingConfigDisabled
import com.anthropic.models.beta.messages.MessageCreateParams
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import com.pulsepointlabs.sarahmonitor.core.SarahControls
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Duration

/**
 * Live (a fraction of a cent; skipped unless SARAH_LIVE_KEY_FILE is set): the real settings prompt on the real model.
 * Dec 14, 1 AM: a long update that said he'd turn off his own time announcements and keep watching stress in the
 * corner made her hide the overlays. Paraphrased here; his own words stay out of the repo.
 */
class SettingsByVoiceLiveProbe {
    private val catalog = """
overlays | Overlays (master switch for every floating overlay on this screen; off = hide them all) | on/off | now on
overlay_stress | The stress overlay (whether this overlay is one of those shown) | on/off | now on
overlay_heart_rate | The heart rate overlay (whether this overlay is one of those shown) | on/off | now on
stress_announce | Stress announcements | on/off | now on
stress_relax | Relaxation cues | on/off | now on
heartbeat_beep | The heartbeat beep | on/off | now off
""".trim()

    private fun ask(said: String, cat: String = catalog): String {
        val key = File(System.getenv("SARAH_LIVE_KEY_FILE")).readText().trim()
        val client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(30)).maxRetries(1).build()
        val r = client.beta().messages().create(MessageCreateParams.builder().model(ClaudeText.FAST_MODEL).maxTokens(1500)
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .system(SarahControls.SYSTEM).addUserMessage("Settings:\n$cat\n\nHe said: $said")
            .thinking(BetaThinkingConfigDisabled.builder().build()).build())
        return r.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
    }
    private fun ids(json: String) = SarahControls.parseClaude(json)?.first?.map { "${it.id}=${it.value}" }?.sorted() ?: emptyList()

    @Test fun onlyRealRequestsChangeSettings() {
        assumeTrue(System.getenv("SARAH_LIVE_KEY_FILE")?.let { File(it).exists() } == true)
        val out = StringBuilder()
        fun check(name: String, said: String, want: List<String>, cat: String = catalog) {
            val a = ask(said, cat); out.appendLine("$name: $a")
            val got = ids(a)
            // Turning the master switch back on along with the overlay he asked for is right too.
            assertEquals(name, want, got.filterNot { it == "overlays=on" && "overlay_stress=on" in want })
        }
        check("his own plan", "I'm trying to relax and keep giving you updates. The stress bump was mostly moving around and thinking " +
            "about the time. I'm going to turn off my time announcements that just went off and hide any evidence of time. I'm going to " +
            "keep watching my stress in the corner while I listen to music. A little more of a snack and a protein shake. I'll check in later.", emptyList())
        check("asked plainly in a long note", "Just trying to find how to turn off stress announcements because they'll annoy me. " +
            "Disable stress announcements. Keep everything else as is. Also disable relaxation coaching. Thanks.", listOf("stress_announce=off", "stress_relax=off"))
        check("put it back", "No, you got that wrong. Put the stress overlay back. I did not ask you to hide it.", listOf("overlay_stress=on"),
            catalog.replace("overlays | Overlays (master switch for every floating overlay on this screen; off = hide them all) | on/off | now on",
                "overlays | Overlays (master switch for every floating overlay on this screen; off = hide them all) | on/off | now off")
                .replace("overlay_stress | The stress overlay (whether this overlay is one of those shown) | on/off | now on",
                "overlay_stress | The stress overlay (whether this overlay is one of those shown) | on/off | now off"))
        File("build/live-probe").mkdirs(); File("build/live-probe/settings.txt").writeText(out.toString())
    }
}
