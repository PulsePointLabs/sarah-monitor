package com.pulsepointlabs.sarahmonitor.audio

/**
 * 0.52: Sarah can text him an emoji now and then; her voice never reads one out ("face with tears of joy"). Everything
 * spoken goes through [plain]. Pure; unit-tested.
 */
object SpokenText {
    // Pictographs, emoticons, transport and flags; misc symbols and dingbats; stars and arrows blocks used as emoji;
    // keycaps, variation selectors, joiners, skin tones and tag characters. Leaves letters, digits, °, ©-style text.
    private val EMOJI = Regex(
        "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{231A}-\\x{23FF}\\x{2190}-\\x{21FF}" +
            "\\x{FE0E}\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}]"
    )

    /** [text] without emoji, with the spacing and punctuation they leave behind tidied up. */
    fun plain(text: String): String {
        if (EMOJI.find(text) == null) return text
        return text.replace(EMOJI, " ")
            .replace(Regex("[ \\t]+([.,!?;:])"), "$1")
            .replace(Regex("[ \\t]{2,}"), " ")
            .trim()
    }
}
