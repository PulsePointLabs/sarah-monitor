package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.63: Sarah's full write-up of one finding (the View button on Head to toe): what an examining physician would
 * document about that structure, how it compares with typical anatomy at the user's age, and how it compares with
 * the baseline and earlier findings on file. She sees the whole photo and a close-up of the spot. Saved on the
 * finding, so it's written once (Rewrite asks again).
 */
object AnatomyExam {
    var problem: String? = null
        private set

    private const val SYSTEM = """You write the physical-exam documentation for one finding in a personal health record, the way a careful physician documents an external exam. The reader is the person in the photo, reading about their own body: use a neutral clinical voice or "you"/"your", never "he", "his", "him" or a name. Use correct anatomical terms with a plain word in parentheses where it helps. Use US units (inches). Describe what is visible; don't diagnose beyond what the picture supports, and say plainly when something can't be judged from a photo. Reply with JSON only, no code fences."""

    suspend fun writeUp(c: Context, f: AnatomyLog.Finding, model: String): AnatomyLog.Finding? {
        val photo = f.pin?.photo ?: run { problem = "this finding isn't on a photo"; return null }
        val full = PhotoPlacement.plain(c, photo) ?: run { problem = "the photo isn't on this phone or your PC"; return null }
        val close = PhotoPlacement.closeUp(c, f)
        val region = AnatomyLog.region(f.region)
        val earlier = AnatomyLog.live().filter { it.region == f.region && it.id != f.id }.sortedBy(AnatomyLog::seen)
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US)
        val ctx = JSONObject()
            .put("finding", JSONObject().put("label", f.label).put("detail", f.detail).put("status", f.status.key)
                .put("seen", java.time.Instant.ofEpochMilli(AnatomyLog.seen(f)).atZone(zone).format(day)).put("region", region?.label ?: f.region))
            .put("examined", who())
            .put("on_file_for_this_region", JSONArray(earlier.takeLast(12).map { e ->
                JSONObject().put("when", java.time.Instant.ofEpochMilli(AnatomyLog.seen(e)).atZone(zone).format(day)).put("finding", e.label).put("detail", e.detail).put("status", e.status.key)
            }))
            .put("pictures", if (close != null) "Picture 1 is the whole photo; picture 2 is a close-up of where this finding is circled." else "Picture 1 is the whole photo.")
            .put("answer_format", """{"exam": 3 to 6 sentences: location (anatomical left/right; clock position for perianal findings, 12 o'clock anterior), approximate size in inches, shape, color, surface and texture, borders, and the pertinent negatives a physician would note, "typical": 2 or 3 sentences on how this compares with typical anatomy for the age and sex in "examined" (normal variant, common at this age, or unusual, and why), "versus": 1 or 2 sentences comparing with on_file_for_this_region (name the dates), or "First documented for this region." when it's empty, "detail": one plain-sentence summary, "watch": what would be worth watching for or getting looked at, or "" if nothing}""")
        val out = ClaudeText.askWithImages(SYSTEM, ctx.toString(), listOfNotNull(full, close), model, maxTokens = 1_600L, timeoutSec = 120L)
            ?: run { problem = ClaudeText.lastProblem ?: "no answer"; return null }
        val o = SarahChat.parseAnyJson(out) ?: run { problem = "her answer couldn't be read"; return null }
        val exam = AnatomyLog.youText(o.optString("exam").trim()).ifBlank { problem = "she didn't write it"; return null }
        val watch = o.optString("watch").trim()
        AnatomyLog.edit(f.id) {
            it.copy(
                exam = exam + if (watch.isNotBlank()) " Worth watching: " + AnatomyLog.youText(watch) else "",
                typical = AnatomyLog.youText(o.optString("typical").trim().take(900)),
                versus = AnatomyLog.youText(o.optString("versus").trim().take(900)),
                detail = AnatomyLog.youText(o.optString("detail").trim().ifBlank { it.detail }.take(400))
            )
        }
        problem = null
        return AnatomyLog.live().firstOrNull { it.id == f.id }
    }

    private fun who(): String {
        val age = com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.age()
        val sex = if (com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.male.value) "male" else "female"
        return if (age != null) "$age-year-old $sex" else "adult $sex"
    }
}
