package com.jarvis.glasses.voice

data class WakeResult(val detected: Boolean, val phrase: String = "", val score: Double = 0.0,
                      val remainder: String = "")

/**
 * Fuzzy wake-word match on recogniser transcripts (port of TranscriptWakeWord in
 * jarvis/voice/wakeword.py). The phrase must occur within the first [searchWindow] words; the rest
 * of the utterance is returned as the command, so "ג'רוויס מה הצבע" works in one breath.
 */
class WakeWord(phrases: List<String>, val threshold: Double = 0.78, private val searchWindow: Int = 3) {
    val phrases: List<String> = phrases.map { it.trim() }.filter { it.isNotEmpty() }

    init {
        require(this.phrases.isNotEmpty()) { "at least one wake phrase is required" }
    }

    fun detect(transcript: String): WakeResult {
        val words = Hebrew.normalize(transcript).split(" ").filter { it.isNotEmpty() }
        var best = WakeResult(false)
        for (phrase in phrases) {
            val n = maxOf(1, Hebrew.normalize(phrase).split(" ").count { it.isNotEmpty() })
            val upper = minOf(searchWindow, maxOf(1, words.size - n + 1))
            for (start in 0 until upper) {
                val candidate = words.drop(start).take(n).joinToString(" ")
                val score = Hebrew.similarity(candidate, phrase)
                if (score > best.score) {
                    best = WakeResult(score >= threshold, phrase, score, words.drop(start + n).joinToString(" "))
                }
            }
        }
        return if (best.detected) best else best.copy(remainder = "")
    }
}
