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
        "something he asked for isn't in the notes, say so plainly. Never invent what a release contains."

    /** The newest [count] releases as JSON (fetched from GitHub). Never throws; says why when it can't. */
    fun fetch(count: Int = 8): String = runCatching {
        val n = count.coerceIn(1, 25)
        val url = java.net.URL("https://api.github.com/repos/$REPO/commits?sha=" + java.net.URLEncoder.encode(BRANCH, "UTF-8") + "&per_page=$n")
        val c = (url.openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "sarah-monitor-app")
        }
        if (c.responseCode != 200) return "Couldn't reach the repo right now (GitHub said ${c.responseCode})."
        val body = c.inputStream.bufferedReader().use { it.readText() }
        format(JSONArray(body))
    }.getOrElse { "Couldn't reach the repo right now (${it.message?.take(80) ?: "no connection"})." }

    /** GitHub's commit list → what she reads. Pure; unit-tested. */
    fun format(commits: JSONArray): String {
        val out = JSONArray()
        for (i in 0 until commits.length()) {
            val o = commits.optJSONObject(i) ?: continue
            val commit = o.optJSONObject("commit") ?: continue
            val msg = notes(commit.optString("message"))
            if (msg.isBlank()) continue
            out.put(JSONObject()
                .put("date", commit.optJSONObject("author")?.optString("date")?.take(10) ?: "")
                .put("release", msg.lineSequence().first().take(200))
                .put("notes", msg.lineSequence().drop(1).joinToString("\n").trim().take(3_000)))
        }
        return JSONObject().put("repo", "github.com/$REPO").put("branch", BRANCH).put("newest_first", out).toString()
    }

    /** A commit message minus the co-author line. Pure. */
    fun notes(message: String): String = message.lines().filterNot { it.startsWith("Co-Authored-By:", ignoreCase = true) }.joinToString("\n").trim()
}
