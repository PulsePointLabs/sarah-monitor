package com.pulsepointlabs.sarahmonitor.response

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.70.7: Sarah's window on how Sarah Monitor is being built. Her app_changes tool reads the latest release notes
 * (the commit messages on the release branch of the public repo), so when Ben asks her how the app's going, what
 * changed or how to get better work out of Claude, she answers from what actually shipped. Called only when he asks;
 * no key needed (the repo is public). Same code on the phone and the home base.
 */
object AppChanges {
    const val REPO = "PulsePointLabs/sarah-monitor"
    const val BRANCH = "rc/0.25-research-integrity"

    const val TOOL_DESCRIPTION = "Read the latest Sarah Monitor releases: the plain release notes Claude writes with every change to the app " +
        "(what changed, what was tested, what wasn't, where to look if something broke), newest first, from the public repo github.com/$REPO. " +
        "Use it when Ben asks about the app itself: what changed lately, whether something he asked for got built, how the build is going, " +
        "or what you think he or Claude should do better. Read before you give an opinion."

    const val RULES = "The app and its builder: Ben builds Sarah Monitor with Claude (the coding assistant). Its source is public at github.com/$REPO " +
        "and every release comes with plain notes; app_changes reads them. When he asks how the app is going, whether something got fixed, or what you " +
        "think he or Claude should do better, read app_changes first, then answer like his research partner who uses the app every day: honest and " +
        "specific, naming what you've seen work or fail in your own conversations with him and in your notebook flags, and what's still open. If " +
        "something he asked for isn't in the notes, say so plainly and name it (never a vague \"a few things still aren't in\"). Say which device runs which " +
        "version: the phone and the home base PC can differ, and the fixes he feels live on the phone. Never invent what a release contains. Only a published release is something he has; changes not released yet aren't on his phone."

    /** 0.71.1: what's installed here ("phone 0.71.1", "home base 0.71.1"), set at start-up, shown beside the latest release. */
    @Volatile var installed: String? = null

    private fun getJson(path: String): String? {
        val c = (java.net.URL("https://api.github.com/repos/$REPO/$path").openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "sarah-monitor-app")
        }
        return if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
    }

    /**
     * The newest [count] published releases, plus any commits on the branch after the newest one, labeled as not
     * released (0.71.1, audit finding 11: she read branch commits, so a staged fix sounded shipped before any APK had
     * it). Never throws; says why when it can't.
     */
    fun fetch(count: Int = 8): String = runCatching {
        val n = count.coerceIn(1, 25)
        val releases = JSONArray(getJson("releases?per_page=$n") ?: return "Couldn't reach the repo's releases right now.")
        val newest = (0 until releases.length()).map { releases.getJSONObject(it) }.firstOrNull { !it.optBoolean("draft") }
        val ahead = newest?.optString("tag_name")?.takeIf { it.isNotBlank() }?.let { tag ->
            getJson("compare/" + java.net.URLEncoder.encode(tag, "UTF-8") + "..." + java.net.URLEncoder.encode(BRANCH, "UTF-8"))
                ?.let { JSONObject(it).optJSONArray("commits") }
        } ?: JSONArray()
        format(releases, ahead, installed)
    }.getOrElse { "Couldn't reach the repo right now (${it.message?.take(80) ?: "no connection"})." }

    /** GitHub's releases and the commits after the newest one → what she reads. Pure; unit-tested. */
    fun format(releases: JSONArray, notReleased: JSONArray = JSONArray(), installedHere: String? = null): String {
        val out = JSONArray()
        for (i in 0 until releases.length()) {
            val r = releases.optJSONObject(i) ?: continue
            if (r.optBoolean("draft")) continue
            val body = notes(r.optString("body"))
            out.put(JSONObject()
                .put("version", r.optString("name").ifBlank { r.optString("tag_name") })
                .put("published", r.optString("published_at").take(10))
                .put("release", body.lineSequence().firstOrNull()?.take(200) ?: "")
                .put("notes", body.lineSequence().drop(1).joinToString("\n").trim().take(3_000)))
        }
        val pending = JSONArray()
        // GitHub lists compare commits oldest first; newest first here like the releases.
        for (i in notReleased.length() - 1 downTo 0) {
            val c = notReleased.optJSONObject(i)?.optJSONObject("commit") ?: continue
            val msg = notes(c.optString("message"))
            if (msg.isBlank()) continue
            pending.put(JSONObject().put("date", c.optJSONObject("author")?.optString("date")?.take(10) ?: "")
                .put("change", msg.lineSequence().first().take(200)).put("notes", msg.lineSequence().drop(1).joinToString("\n").trim().take(1_500)))
        }
        return JSONObject().put("repo", "github.com/$REPO").put("branch", BRANCH)
            .put("installed_here", installedHere ?: "unknown")
            .put("published_releases_newest_first", out)
            .put("not_released_yet", pending)
            .put("how_to_read", "Only published_releases are in an app he can install. not_released_yet is work committed after the newest release: it isn't on his phone, so never call it shipped or fixed for him.")
            .toString()
    }

    /** A commit message minus the co-author line. Pure. */
    fun notes(message: String): String = message.lines().filterNot { it.startsWith("Co-Authored-By:", ignoreCase = true) }.joinToString("\n").trim()
}
