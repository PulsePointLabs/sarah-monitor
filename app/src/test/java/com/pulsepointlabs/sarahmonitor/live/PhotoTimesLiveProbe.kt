package com.pulsepointlabs.sarahmonitor.live

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.pulsepointlabs.sarahmonitor.response.CoachModel
import com.pulsepointlabs.sarahmonitor.response.PhotoInfo
import com.pulsepointlabs.sarahmonitor.response.PhotoTimes
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * 0.68 live check (a few cents): with the photo times the app now sends, does she place a photo before something he
 * did since? Skipped unless SARAH_LIVE_KEY_FILE is set. Neutral pictures only (a drawn arm); writes build/live-probe/photo-times.txt.
 */
class PhotoTimesLiveProbe {
    private val z = ZoneOffset.UTC
    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 11, h, m).toInstant(z).toEpochMilli()

    /** A drawn forearm with hair (made by the probe's runner into build/live-probe/arm.jpg; no real photos). */
    private fun arm(): ByteArray = File("build/live-probe/arm.jpg").readBytes()

    @Test fun sheGoesByWhenThePhotoWasTaken() {
        val keyFile = System.getenv("SARAH_LIVE_KEY_FILE")
        assumeTrue("set SARAH_LIVE_KEY_FILE to run", keyFile != null && File(keyFile).exists() && File("build/live-probe/arm.jpg").exists())
        val client = AnthropicOkHttpClient.builder().apiKey(File(keyFile!!).readText().trim()).timeout(Duration.ofSeconds(90)).maxRetries(1).build()
        val system = "You are Sarah, his warm, clinically literate partner in a health app. Plain English, no markdown.\n" + SarahChat.PHOTO_JSON
        val out = StringBuilder()

        // 1. New photo, sent after he shaved his forearm: the photo itself is from before.
        val sent = at(18, 35)
        val dates = PhotoTimes.lines(listOf("a.jpg"), { PhotoInfo.Info(it, at(16, 49), "photo") }, sent, z)
        val ctx = JSONObject().put("kind", "photo").put("photo_kind", "anatomical").put("photo_count", 1).put("local_time", "6:35 PM")
            .put("he_said", "Showered and shaved my forearm at 5:30 for the baseline.").put("photo_dates", JSONArray(dates))
            .put("anatomy_on_file", JSONObject()).put("examined", "adult male")
        val blocks = listOf(
            BetaContentBlockParam.ofImage(BetaImageBlockParam.builder().source(BetaBase64ImageSource.builder()
                .data(java.util.Base64.getEncoder().encodeToString(arm())).mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG).build()).build()),
            BetaContentBlockParam.ofText(ctx.toString())
        )
        val r1 = client.beta().messages().create(MessageCreateParams.builder().model(CoachModel.Opus.id).maxTokens(2_000L)
            .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).build())).addUserMessageOfContentBlockParams(blocks).build())
            .content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        val reply1 = runCatching { JSONObject(r1.substring(r1.indexOf('{'), r1.lastIndexOf('}') + 1)).optString("reply") }.getOrDefault(r1)
        out.append("NEW PHOTO (taken 4:49, shaved 5:30, sent 6:35)\nphoto_dates: $dates\nreply: $reply1\n\n")

        // 2. Text follow-up: only the conversation line (what the app now writes for a photo message).
        val summary = PhotoTimes.summary((0 until 6).map { "p$it.jpg" }, { PhotoInfo.Info(it, at(16, 49), "photo") }, sent, z)
        val chat = JSONObject().put("kind", "chat").put("local_time", "6:40 PM").put("recent_conversation", JSONArray()
            .put(JSONObject().put("minutes_ago", 5).put("ben", "[Sent you 6 photos, anatomical; $summary] For my baseline."))
            .put(JSONObject().put("minutes_ago", 4).put("sarah", "Got all six, they're on file.")))
            .put("he_said", "I shaved in the shower at 5:30. Do those six show me before or after the shave?")
        val r2 = client.beta().messages().create(MessageCreateParams.builder().model(CoachModel.Opus.id).maxTokens(600L)
            .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text("You are Sarah, his warm partner in a health app. Answer his newest message in plain words, 1 to 3 sentences.").build()))
            .addUserMessage(chat.toString()).build())
            .content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        out.append("FOLLOW-UP (history line only)\nline: [Sent you 6 photos, anatomical; $summary]\nreply: $r2\n")

        File("build/live-probe").mkdirs(); File("build/live-probe/photo-times.txt").writeText(out.toString())
        println(out)
        val l1 = reply1.lowercase()
        assertTrue("she should place the photo before the shave: $reply1", Regex("before (your|the) (shower|shave)|taken before|earlier|4:49|pre-shave|before you shaved").containsMatchIn(l1))
        assertTrue("she shouldn't call it freshly shaved: $reply1", !Regex("freshly shaved|fresh shave|smooth now|just shaved").containsMatchIn(l1))
        assertTrue("follow-up should say before: $r2", r2.lowercase().contains("before"))
    }
}
