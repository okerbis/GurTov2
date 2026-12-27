package com.jarvis.glasses.camera

import kotlin.math.abs

/** A detected printed code. Position is normalised to the source picture. [turned] when it is not upright. */
internal data class Target(val x: Float, val y: Float, val turned: Boolean = false)

/**
 * Turns detections of one supported printed target into short movement cues. It reports only what was detected:
 * with no detection it never says "centred" and never guesses which way to turn.
 */
internal class FramingGuide(private val aim: Aim = Aim.CENTRE) {
    enum class State { SEARCHING, CENTRED, OFF_CENTRE, MISSING, MULTIPLE, DARK, TURNED, STALE }
    data class View(val state: State = State.SEARCHING, val text: String = "מחפש קוד מודפס בתמונה")

    var view = View(); private set
    private var candidate: View? = null
    private var candidateSince = 0L
    private var candidateCount = 0
    private var lastFrame = Long.MIN_VALUE
    private var lastSpoken: String? = null
    private var lastSpokenAt = 0L
    private var centredX = false
    private var centredY = false

    /** One decoded picture. Returns a line to speak now, or null. */
    fun frame(now: Long, targets: List<Target>, brightness: Int): String? {
        lastFrame = now
        val seen = when {
            targets.size > 1 -> View(State.MULTIPLE, "אני רואה כמה מטרות. השאר רק אחת בתמונה")
            targets.size == 1 -> place(targets.single())
            brightness < DARK_LEVEL -> View(State.DARK, "חשוך מדי. $LOST")
            else -> View(State.MISSING, LOST)
        }
        if (targets.size != 1) { centredX = false; centredY = false }
        if (candidate != seen) { candidate = seen; candidateSince = now; candidateCount = 0 }
        candidateCount++
        // A code can fail to read in single pictures, so losing it needs longer than seeing it.
        val hold = if (seen.state == State.MISSING || seen.state == State.DARK) LOST_MS else STABLE_MS
        if (candidateCount >= STABLE_FRAMES && now - candidateSince >= hold) view = seen
        else if (view.state == State.CENTRED && seen.state != State.CENTRED) view = View()   // stop claiming it at once
        return speak(now)
    }

    /** Call regularly: without new pictures the last position is no longer true. */
    fun tick(now: Long): String? {
        if (lastFrame == Long.MIN_VALUE || now - lastFrame <= STALE_MS) return null
        candidate = null; centredX = false; centredY = false
        view = View(State.STALE, "התמונה לא מתעדכנת. $LOST")
        return speak(now)
    }

    fun fresh(now: Long) = lastFrame != Long.MIN_VALUE && now - lastFrame <= STALE_MS

    private fun place(t: Target): View {
        if (t.turned) return View(State.TURNED, "הקוד מסובב או הפוך בתמונה. יישר אותו קודם")
        val dx = t.x - 0.5f - aim.x; val dy = t.y - 0.5f - aim.y
        // Dead band: easier to stay centred than to become centred, so small head movements are quiet.
        centredX = abs(dx) <= if (centredX) LEAVE else ENTER
        centredY = abs(dy) <= if (centredY) LEAVE else ENTER
        if (centredX && centredY) return View(State.CENTRED, "המטרה במרכז")
        val where = mutableListOf<String>(); val move = mutableListOf<String>()
        if (!centredX) { if (dx > 0) { where += "מימין"; move += "סובב מעט ימינה" } else { where += "משמאל"; move += "סובב מעט שמאלה" } }
        if (!centredY) { if (dy < 0) { where += "למעלה"; move += "הרם מעט את הראש" } else { where += "למטה"; move += "הורד מעט את הראש" } }
        return View(State.OFF_CENTRE, "המטרה ${where.joinToString(" ו")} בפריים, ${move.joinToString(" ו")}")
    }

    private fun speak(now: Long): String? {
        val v = view
        if (v.state == State.SEARCHING) return null
        val gap = if (v.text == lastSpoken) (if (v.state == State.CENTRED) Long.MAX_VALUE else REPEAT_MS) else CHANGE_MS
        if (lastSpoken != null && now - lastSpokenAt < gap) return null
        lastSpoken = v.text; lastSpokenAt = now
        return v.text
    }

    companion object {
        const val LOST = "לא זיהיתי את המטרה, נסה לכוון מחדש"
        const val ENTER = 0.10f
        const val LEAVE = 0.16f
        const val STABLE_FRAMES = 3
        const val STABLE_MS = 300L
        const val LOST_MS = 2_000L
        const val STALE_MS = 1_000L
        const val CHANGE_MS = 1_500L
        const val REPEAT_MS = 7_000L
        const val DARK_LEVEL = 28
    }
}

/** What will be done after the user confirms the framing. */
enum class FramingPurpose(val he: String) {
    CHECK("בדיקת כיוון"), PHOTO("צילום תמונה"), VIDEO("צילום וידאו"), COLOUR("זיהוי צבע"), SCAN("סריקת ברקוד")
}

/**
 * The approval for exactly one capture. It has its own words and lives only inside one framing check; it is not a
 * PC approval and a PC approval cannot satisfy it.
 */
internal class FramingSession(val purpose: FramingPurpose, private val startedMs: Long) {
    enum class Result { GO, STALE, CLOSED }
    enum class Say { CONFIRM, RETRY, CANCEL }
    var open = true; private set
    var reason = ""; private set

    fun secondsLeft(now: Long) = ((startedMs + TIMEOUT_MS - now + 999) / 1000).coerceAtLeast(0).toInt()

    fun expired(now: Long): Boolean {
        if (open && now - startedMs >= TIMEOUT_MS) close("הזמן לבדיקת הכיוון הסתיים")
        return !open
    }

    /** GO at most once, and only while the picture on the screen is current. */
    fun confirm(now: Long, pictureFresh: Boolean, pcApprovalPending: Boolean): Result {
        if (expired(now)) return Result.CLOSED
        if (pcApprovalPending) { close("הגיעה בקשת אישור מהמחשב"); return Result.CLOSED }
        if (!pictureFresh) return Result.STALE
        close("")
        return Result.GO
    }

    fun close(why: String) { if (open) { open = false; reason = why } }

    companion object {
        const val TIMEOUT_MS = 60_000L
        fun parse(text: String): Say? = when (com.jarvis.glasses.voice.Hebrew.normalize(text)) {
            "כן", "מאשר", "אישור", "צלם", "תצלם", "אשר צילום", "אפשר לצלם", "התחל", "תתחיל", "yes", "confirm" -> Say.CONFIRM
            "שוב", "נסה שוב", "עוד פעם", "לכוון שוב", "retry" -> Say.RETRY
            "לא", "בטל", "ביטול", "עצור", "תעצור", "סגור", "no", "cancel", "stop" -> Say.CANCEL
            else -> null
        }
    }
}
