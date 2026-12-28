package com.jarvis.glasses.voice

/** One recognizer turn. Only a final recognizer result may become a command. */
internal class ListenWindow {
    enum class Step { WAIT, STOP, EXPIRE }
    private var start = 0L
    private var changed: Long? = null
    private var finalBy: Long? = null
    private var partial = ""
    private var generation = 0L
    private var active = false
    fun begin(now: Long): Long {
        start = now; changed = null; finalBy = null; partial = ""; active = true
        return ++generation
    }
    fun current(id: Long) = active && id == generation
    fun finish() { active = false; partial = ""; changed = null }
    fun heard(text: String, now: Long) {
        if (text.isNotBlank() && partial != text) { partial = text; changed = now }
    }
    fun ended(now: Long) { if (finalBy == null) finalBy = now + 3500 }
    fun step(now: Long, manual: Boolean = false): Step {
        if (!active) return Step.WAIT
        finalBy?.let { return if (now >= it) Step.EXPIRE else Step.WAIT }
        if (!manual && now - start < 15000 && changed?.let { now - it >= 2500 } != true) return Step.WAIT
        ended(now)
        return Step.STOP
    }
}
