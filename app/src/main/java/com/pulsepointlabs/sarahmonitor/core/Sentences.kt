package com.pulsepointlabs.sarahmonitor.core

/**
 * 0.76.8: splits text into sentences without breaking at a title or abbreviation. Dec 16 her reply to his long note
 * stopped at "Dr." because the cut-to-length step took "Dr." for the end of a sentence and dropped Dr. Fina's name
 * and everything after it. Pure; unit-tested.
 */
object Sentences {
    private val BOUNDARY = Regex("(?<!\\b(?:Dr|Mr|Mrs|Ms|Mx|St|Jr|Sr|Mt|Ft|Lt|Sgt|Capt|Prof|vs|etc|approx|No|Inc|Co)\\.)(?<!\\b[A-Z]\\.)(?<!\\b[ap]\\.m\\.)(?<=[.!?][\"')\\]]?)\\s+")

    fun split(text: String): List<String> = BOUNDARY.split(text.trim()).filter { it.isNotBlank() }
}
