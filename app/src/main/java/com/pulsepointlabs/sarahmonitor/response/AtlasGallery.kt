package com.pulsepointlabs.sarahmonitor.response

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Every photo on Head to toe for one part of the exam (head to toe, or pelvic & genital), grouped by the day it was
 * taken, so he can see all of it in one place. 0.69: Head to toe is self-contained: only photos sent from its own Add
 * photo (and, from before 0.69, ones Sarah filed findings on), never photos sent in the chat; he can take one out.
 * Exact copies show once. Pure; unit-tested.
 */
object AtlasGallery {
    data class Photo(
        val name: String, val taken: Long, val regions: List<String>, val findings: List<AnatomyLog.Finding>, val copies: Int,
        val copyNames: List<String> = listOf(name),
        /** 0.79.1: Sarah has gone over it (a photo with nothing worth filing is reviewed too, not "not reviewed yet"). */
        val reviewed: Boolean = findings.isNotEmpty()
    ) {
        /** Waiting on her: nothing filed and never gone over. */
        val waiting: Boolean get() = findings.isEmpty() && !reviewed
        /** What the tile leads with: the finding most worth seeing (a concern, then new or changed, then the first). */
        val top: AnatomyLog.Finding? get() = findings.sortedWith(compareByDescending<AnatomyLog.Finding> { it.concern }.thenBy { rank(it.status) }.thenBy { it.n ?: 99 }).firstOrNull()
        val concern: Boolean get() = findings.any { it.concern }
    }
    data class Day(val date: LocalDate, val photos: List<Photo>)
    /** One reviewed area for the filter: its region key ("" = not reviewed yet), label and how many photos. */
    data class Area(val key: String, val label: String, val photos: Int, val concern: Boolean)

    const val UNREVIEWED = ""

    private fun rank(s: AnatomyLog.Status) = when (s) {
        AnatomyLog.Status.New, AnatomyLog.Status.Changed -> 0
        AnatomyLog.Status.Resolved -> 1
        else -> 2
    }

    /** Which part of the exam a note was for ("For the pelvic & genital exam: foreskin."), or null when it doesn't say. */
    fun scopeOfNote(text: String?): AnatomyLog.Scope? {
        val t = text?.lowercase() ?: return null
        if ("pelvic" in t || "genital" in t) return AnatomyLog.Scope.Pelvic
        if ("head to toe" in t) return AnatomyLog.Scope.Body
        return AnatomyLog.regionFor(t)?.scope
    }

    /**
     * Whether a photo belongs on Head to toe: sent from there; or, from before 0.69 (unmarked), Sarah filed a finding
     * on it. Never one he took out. Pure; unit-tested.
     */
    fun belongs(name: String, info: Map<String, PhotoInfo.Info>, hasFindings: Boolean): Boolean = when (info[name]?.atlas) {
        true -> true
        false -> false
        null -> hasFindings
    }

    /** Sarah files findings only for photos sent from Head to toe (0.69). Pure; unit-tested. */
    fun filesFindings(names: List<String>, info: Map<String, PhotoInfo.Info>): Boolean = names.isNotEmpty() && names.all { info[it]?.atlas == true }

    /** Findings Head to toe shows: not removed, and not on a photo he took out. Pure; unit-tested. */
    fun shown(all: List<AnatomyLog.Finding>, info: Map<String, PhotoInfo.Info>): List<AnatomyLog.Finding> =
        all.filter { it.removed == null && (it.pin == null || info[it.pin.photo]?.atlas != false) }

    /**
     * The photos for [scope] by day, newest day first. [area]: only photos with a finding in that region
     * ([UNREVIEWED]: only photos with none yet); null for all.
     */
    fun days(
        scope: AnatomyLog.Scope, live: List<AnatomyLog.Finding>, lines: List<SarahMemory.Line>, info: Map<String, PhotoInfo.Info>,
        dateOf: (String) -> Long, zone: ZoneId = ZoneId.systemDefault(), area: String? = null
    ): List<Day> = byDay(filter(photos(scope, live, lines, info, dateOf), area), zone)

    fun filter(photos: List<Photo>, area: String?): List<Photo> = photos.filter { p ->
        when (area) {
            null -> true
            UNREVIEWED -> p.waiting
            else -> p.findings.any { it.region == area }
        }
    }

    fun byDay(photos: List<Photo>, zone: ZoneId = ZoneId.systemDefault()): List<Day> =
        photos.groupBy { Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() }
            .map { (d, ps) -> Day(d, ps.sortedBy { it.taken }) }
            .sortedByDescending { it.date }

    /**
     * The photos for [scope]: any on Head to toe with a finding in one of its regions; and ones sent from Head to toe
     * with no finding yet, placed by the note they were sent with (shown in both parts when the note doesn't say).
     */
    fun photos(scope: AnatomyLog.Scope, live: List<AnatomyLog.Finding>, lines: List<SarahMemory.Line>, info: Map<String, PhotoInfo.Info>, dateOf: (String) -> Long): List<Photo> {
        val byPhoto = live.filter { it.removed == null && it.pin != null }.groupBy { it.pin!!.photo }
        val inScope = LinkedHashSet<String>()
        byPhoto.forEach { (photo, fs) -> if (belongs(photo, info, true) && fs.any { AnatomyLog.region(it.region)?.scope == scope }) inScope += photo }
        lines.filter { it.who == "ben" && it.photos.isNotEmpty() }.forEach { l ->
            val s = scopeOfNote(l.text)
            l.photos.forEach { p -> if (p !in byPhoto && info[p]?.atlas == true && (s == null || s == scope)) inScope += p }
        }
        return PhotoInfo.copies(inScope.toList(), info).map { g ->
            val fs = g.flatMap { byPhoto[it].orEmpty() }.filter { AnatomyLog.region(it.region)?.scope == scope }
            Photo(g.first(), dateOf(g.first()), fs.mapNotNull { AnatomyLog.region(it.region)?.label }.distinct(), fs, g.size, g,
                reviewed = fs.isNotEmpty() || g.any { info[it]?.reviewed != null })
        }
    }

    /** The reviewed areas among [photos], ones worth watching first, then most photos, then "not reviewed yet" when any are. Pure; unit-tested. */
    fun areas(photos: List<Photo>): List<Area> {
        val keys = photos.flatMap { p -> p.findings.map { it.region }.distinct() }.groupingBy { it }.eachCount()
        val reviewed = keys.mapNotNull { (k, n) ->
            val r = AnatomyLog.region(k) ?: return@mapNotNull null
            Area(k, r.label, n, photos.any { p -> p.findings.any { it.region == k && it.concern } })
        }.sortedWith(compareByDescending<Area> { it.concern }.thenByDescending { it.photos }.thenBy { it.label })
        val none = photos.count { it.waiting }
        return reviewed + if (none > 0) listOf(Area(UNREVIEWED, "Not reviewed yet", none, false)) else emptyList()
    }

    /**
     * The details view: findings worth a look in [scope] (may need care, new, changed or resolved), concerns first then
     * newest; and the baseline at a glance (each region's latest finding that has a photo). Pure; unit-tested.
     */
    fun noteworthy(scope: AnatomyLog.Scope, shown: List<AnatomyLog.Finding>): Pair<List<AnatomyLog.Finding>, List<AnatomyLog.Finding>> {
        val mine = shown.filter { AnatomyLog.region(it.region)?.scope == scope }
        val worth = mine.filter { it.concern || it.status in setOf(AnatomyLog.Status.New, AnatomyLog.Status.Changed, AnatomyLog.Status.Resolved) }
            .sortedWith(compareByDescending<AnatomyLog.Finding> { it.concern }.thenByDescending { AnatomyLog.seen(it) })
        val baseline = mine.filter { it.pin != null && it !in worth }.groupBy { it.region }
            .mapNotNull { (_, fs) -> fs.maxByOrNull { AnatomyLog.seen(it) } }
            .sortedBy { AnatomyLog.region(it.region)?.let { r -> AnatomyLog.REGIONS.indexOf(r) } ?: 999 }
        return worth to baseline
    }
}
