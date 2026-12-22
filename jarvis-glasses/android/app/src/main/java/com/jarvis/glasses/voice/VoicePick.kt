package com.jarvis.glasses.voice

/**
 * Picks the phone's English voice for lines George (the PC voice) does not speak: British English, installed,
 * offline, and preferably one of Google's male en-GB voices (best effort: Android does not report a voice's gender,
 * so this relies on Google's voice ids and is UNVERIFIED on the Z Flip 5). The user can always change the voice in
 * Android's text-to-speech settings.
 */
object VoicePick {
    data class Candidate(val name: String, val locale: String, val network: Boolean, val notInstalled: Boolean,
                         val quality: Int)

    /** Google TTS en-GB voices believed to be male, most natural first. */
    val MALE_EN_GB = listOf("en-gb-x-rjs", "en-gb-x-gbd", "en-gb-x-gbb")

    fun british(voices: List<Candidate>): String? = voices
        .filter { it.locale.equals("en-GB", true) || it.locale.equals("en_GB", true) }
        .filter { !it.notInstalled }
        .maxWithOrNull(compareBy<Candidate>(
            { c -> MALE_EN_GB.indexOfFirst { c.name.startsWith(it) }.let { if (it < 0) 0 else MALE_EN_GB.size - it } },
            { c -> if (c.network) 0 else 1 },
            { c -> c.quality },
        ))?.name
}
