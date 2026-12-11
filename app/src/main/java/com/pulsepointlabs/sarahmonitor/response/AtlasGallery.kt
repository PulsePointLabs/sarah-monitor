package com.pulsepointlabs.sarahmonitor.response

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 0.66.1: every photo sent for one part of the exam (head to toe, or pelvic & genital), grouped by the day it was taken,
 * so he can see all of it in one place (and spot a repeat before sending it). Exact copies show once. Pure; unit-tested.
 */
object AtlasGallery {
    data class Photo(val name: String, val taken: Long, val regions: List<String>, val findings: Int, val copies: Int)
    data class Day(val date: LocalDate, val photos: List<Photo>)

    /** Which part of the exam a note was for ("For the pelvic & genital exam: foreskin."), or null when it doesn't say. */
    fun scopeOfNote(text: String?): AnatomyLog.Scope? {
        val t = text?.lowercase() ?: return null
        if ("pelvic" in t || "genital" in t) return AnatomyLog.Scope.Pelvic
        if ("head to toe" in t) return AnatomyLog.Scope.Body
        return AnatomyLog.regionFor(t)?.scope
    }

    /**
     * The photos for [scope]: any with a finding in one of its regions; and anatomical photos with no finding yet,
     * placed by the note they were sent with (shown in both parts when the note doesn't say).
     */
    fun days(
        scope: AnatomyLog.Scope, live: List<AnatomyLog.Finding>, lines: List<SarahMemory.Line>, info: Map<String, PhotoInfo.Info>,
        dateOf: (String) -> Long, zone: ZoneId = ZoneId.systemDefault()
    ): List<Day> {
        val byPhoto = live.filter { it.removed == null && it.pin != null }.groupBy { it.pin!!.photo }
        val inScope = LinkedHashSet<String>()
        byPhoto.forEach { (photo, fs) -> if (fs.any { AnatomyLog.region(it.region)?.scope == scope }) inScope += photo }
        lines.filter { it.who == "ben" && it.photos.isNotEmpty() && it.tag?.contains("Anatomical") == true }.forEach { l ->
            val s = scopeOfNote(l.text)
            l.photos.forEach { p -> if (p !in byPhoto && (s == null || s == scope)) inScope += p }
        }
        val groups = PhotoInfo.copies(inScope.toList(), info)
        val photos = groups.map { g ->
            val fs = g.flatMap { byPhoto[it].orEmpty() }
            Photo(g.first(), dateOf(g.first()),
                fs.mapNotNull { AnatomyLog.region(it.region)?.takeIf { r -> r.scope == scope }?.label }.distinct(), fs.size, g.size)
        }
        return photos.groupBy { Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() }
            .map { (d, ps) -> Day(d, ps.sortedBy { it.taken }) }
            .sortedByDescending { it.date }
    }
}
