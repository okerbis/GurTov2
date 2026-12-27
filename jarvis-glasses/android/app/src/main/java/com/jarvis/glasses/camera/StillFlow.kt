package com.jarvis.glasses.camera

import com.jarvis.glasses.core.CcAction
import com.jarvis.glasses.core.Scheduler

/**
 * One shutter and one pending picture. Each picture has an opaque id from the shutter until it is saved or deleted;
 * every callback, button and answer carries that id, so nothing can act on another picture.
 *
 * What happens to a picture, in order: cancel or lost permission, an explicit instruction for this picture, the
 * one-shot purpose, the active album, and only then one question. Runs on one thread with injected timers.
 */
internal class StillFlow(private val now: () -> Long, private val timer: Scheduler, private val newId: () -> String, private val io: Io) {
    enum class Signal { ACCEPTED, READY, SAVED, FAILED }

    interface Io {
        /** Starts one capture. Null when the shutter was accepted, otherwise the reason. Never waits for the camera. */
        fun shoot(id: String): String?
        /** Runs [action] on exactly this picture, then calls [done]. */
        fun perform(id: String, action: PhotoAction, albumId: String?)
        /** Ask what to do with the picture. The microphone opens once, and only when it is allowed. */
        fun ask(id: String)
        /** Ask before the picture leaves the phone. */
        fun askSend(id: String)
        /** Forget the picture. Also called for a late picture nobody wants. */
        fun discard(id: String)
        fun signal(s: Signal)
        fun tell(text: String)
        fun changed()
    }

    enum class Phase { TRANSFER, SPEECH, ACTING, ASK, SEND, HOLD }
    data class Collection(val albumId: String, val name: String, val count: Int, val paused: Boolean = false)
    private class Shot(val id: String, val album: Collection?, val purpose: PhotoAction?) {
        var phase = Phase.TRANSFER
        var instruction: PhotoAction? = null
        var until = 0L
        var expiryDelayed = false
        var taken = false
    }

    private var shot: Shot? = null
    private var shotTimer: Any? = null
    private var armedAction: PhotoAction? = null
    private var armedUntil = 0L
    private var armedTimer: Any? = null
    private var idleTimer: Any? = null
    private var speaking = false
    var collection: Collection? = null; private set

    val current: String? get() = shot?.id
    val phase: Phase? get() = shot?.phase
    val armed: PhotoAction? get() = armedAction

    // -------------------------------------------------------------------------------------- shutter
    /** One press, one picture. A press that cannot be taken now is refused and never kept for later. */
    fun shoot(purpose: PhotoAction? = null): Boolean {
        val s = shot
        val busy = when (s?.phase) {
            null -> null
            Phase.TRANSFER -> "התמונה הקודמת עדיין עוברת. חכה לסימן המוכן."
            Phase.SPEECH, Phase.ACTING -> "עדיין מטפל בתמונה הקודמת."
            Phase.ASK, Phase.SEND -> "יש תמונה שמחכה להחלטה. שמור או מחק אותה, ואז צלם שוב."
            Phase.HOLD -> { drop(s); null }          // its request was already done
        }
        if (busy != null) { io.signal(Signal.FAILED); io.tell(busy); return false }
        val c = collection?.takeUnless { it.paused }
        val next = Shot(newId(), c, purpose ?: armedAction)
        shot = next
        val refused = io.shoot(next.id)
        if (shot !== next) return refused == null     // finished or stopped while starting
        if (refused != null) { shot = null; io.signal(Signal.FAILED); io.tell(refused); io.changed(); return false }
        disarm()
        if (c != null) touch()
        window(next, TRANSFER_MS) { failed(next.id, "התמונה לא הגיעה בזמן.") }
        io.changed()
        return true
    }

    /** The camera reported that picture [id] was taken. Only now is the shutter signalled. */
    fun taken(id: String) {
        val s = mine(id)?.takeIf { it.phase == Phase.TRANSFER && !it.taken } ?: return
        s.taken = true
        io.signal(Signal.ACCEPTED)
        io.changed()
    }

    /** The bytes of picture [id] arrived and were checked. */
    fun captured(id: String) {
        val s = mine(id)
        if (s == null || s.phase != Phase.TRANSFER) { if (s == null) io.discard(id); return }
        io.signal(Signal.READY)
        if (speaking) {
            // The user is talking: the end of the sentence may be the instruction for this picture.
            s.phase = Phase.SPEECH
            window(s, SPEECH_MS) { settle(s) }
            io.changed()
        } else settle(s)
    }

    fun failed(id: String, why: String) {
        val s = mine(id)?.takeIf { it.phase == Phase.TRANSFER } ?: return
        end(s)
        io.signal(Signal.FAILED)
        io.tell("$why לא נשמרה תמונה." + if (s.instruction != null || s.purpose != null) " ההוראה לתמונה הזו בוטלה." else "")
        io.changed()
    }

    private fun settle(s: Shot) {
        if (shot !== s) return
        val a = s.instruction ?: s.purpose
        when {
            a != null -> act(s, a)
            s.album != null -> act(s, PhotoAction.Album(s.album.name), s.album.albumId)
            else -> { s.phase = Phase.ASK; window(s, ASK_MS) { expire(s) }; io.changed(); io.ask(s.id) }
        }
    }

    // --------------------------------------------------------------------------------- instructions
    /** An instruction by voice or touch for the current picture. False when there is no picture it could mean. */
    fun instruct(a: PhotoAction, id: String? = null): Boolean {
        val s = shot ?: return false
        if (id != null && id != s.id) return false
        when (s.phase) {
            Phase.TRANSFER -> when (a) {
                PhotoAction.Discard -> cancel()
                PhotoAction.Retake -> io.tell("התמונה עדיין עוברת. אפשר לומר בטל.")
                else -> { s.instruction = a; io.tell("הבנתי, ${a.he} כשהתמונה תגיע."); io.changed() }
            }
            Phase.SPEECH -> { s.instruction = a; settle(s) }
            Phase.ACTING -> io.tell("רגע, מסיים את הפעולה הקודמת.")
            Phase.ASK, Phase.SEND, Phase.HOLD -> act(s, a)
        }
        return true
    }

    private fun act(s: Shot, a: PhotoAction, albumId: String? = null) {
        stopTimer()
        when (a) {
            PhotoAction.Discard -> { drop(s); io.tell("מחקתי את התמונה. לא נשמר דבר."); io.changed() }
            PhotoAction.Retake -> { drop(s); shoot() }
            PhotoAction.Describe -> { s.phase = Phase.SEND; window(s, SEND_MS) { send(s.id, false) }; io.changed(); io.askSend(s.id) }
            else -> run(s, a, albumId)
        }
    }

    private fun run(s: Shot, a: PhotoAction, albumId: String?) {
        s.phase = Phase.ACTING
        window(s, ACT_MS) { done(s.id, false, "הפעולה לא הסתיימה בזמן.") }
        io.changed()
        io.perform(s.id, a, albumId)
    }

    /** The answer to "send this picture to the PC?". Only this picture, only while it is being asked. */
    fun send(id: String, yes: Boolean) {
        val s = mine(id)?.takeIf { it.phase == Phase.SEND } ?: return
        if (yes) run(s, PhotoAction.Describe, null)
        else { hold(s); io.tell("התמונה לא נשלחה. היא עדיין בטלפון לזמן קצר."); io.changed() }
    }

    /** [kept] is true when the picture now has a permanent place, so the temporary copy can go. [count] is what the
     * album [albumId] really holds on disk. */
    fun done(id: String, ok: Boolean, text: String, kept: Boolean = false, albumId: String? = null, count: Int = 0) {
        val s = mine(id)?.takeIf { it.phase == Phase.ACTING } ?: return
        when {
            ok && kept -> {
                drop(s)
                io.signal(Signal.SAVED)
                collection?.takeIf { it.albumId == albumId }?.let { collection = it.copy(count = count) }
            }
            ok -> hold(s)
            // Nothing was lost: the picture waits for another choice, without asking aloud again.
            else -> { s.phase = Phase.ASK; window(s, HOLD_MS) { expire(s) }; io.signal(Signal.FAILED) }
        }
        if (text.isNotEmpty()) io.tell(text + if (ok) "" else " התמונה עדיין כאן. בחר פעולה אחרת.")
        io.changed()
    }

    private fun hold(s: Shot) { s.phase = Phase.HOLD; window(s, HOLD_MS) { drop(s); io.changed() } }

    private fun expire(s: Shot) {
        if (speaking && !s.expiryDelayed) { s.expiryDelayed = true; window(s, SPEECH_MS) { expire(s) }; return }
        drop(s)
        io.tell("עבר הזמן לבחירה. התמונה נמחקה ולא נשמרה.")
        io.changed()
    }

    /** Cancel the current picture. A late arrival is deleted without being used. */
    fun cancel(): Boolean {
        val s = shot ?: return false
        if (s.phase == Phase.ACTING) { io.tell("רגע, מסיים את הפעולה הקודמת."); return true }
        drop(s)
        io.tell("ביטלתי. התמונה לא נשמרה.")
        io.changed()
        return true
    }

    // ----------------------------------------------------------------------------------------- voice
    fun speechStarted() { speaking = true }
    /** Call after the transcript was handled. A short pause lets a transcript that is still on its way arrive. */
    fun speechEnded() {
        speaking = false
        val s = shot?.takeIf { it.phase == Phase.SPEECH } ?: return
        window(s, AFTER_SPEECH_MS) { settle(s) }
    }

    // -------------------------------------------------------------------------------------- one-shot
    fun arm(a: PhotoAction) {
        require(PhotoCommand.armable(a))
        disarm()
        armedAction = a; armedUntil = now() + ARM_MS
        armedTimer = timer.after(ARM_MS) { armedTimer = null; armedAction = null; io.tell("ההוראה לתמונה הבאה פגה."); io.changed() }
        io.tell("התמונה הבאה בלבד: ${a.he}. יש לך ${ARM_MS / 60_000} דקות.")
        io.changed()
    }
    fun disarm(): Boolean {
        armedTimer?.let(timer::cancel); armedTimer = null
        return (armedAction != null).also { armedAction = null }
    }

    // ------------------------------------------------------------------------------------ collection
    fun collect(albumId: String, name: String, count: Int) { collection = Collection(albumId, name, count); touch(); io.changed() }
    fun pause(): Boolean = collection?.takeUnless { it.paused }?.let { collection = it.copy(paused = true); io.changed() } != null
    fun resume(): Boolean = collection?.takeIf { it.paused }?.let { collection = it.copy(paused = false); touch(); io.changed() } != null
    /** Back to asking. The album itself is never touched here. */
    fun finish(): Collection? = collection.also { collection = null; idleTimer?.let(timer::cancel); idleTimer = null; if (it != null) io.changed() }
    fun recount(albumId: String, count: Int) { collection?.takeIf { it.albumId == albumId }?.let { collection = it.copy(count = count); io.changed() } }

    private fun touch() {
        idleTimer?.let(timer::cancel)
        idleTimer = timer.after(IDLE_MS) {
            idleTimer = null
            finish()?.let { io.tell("לא צולמו תמונות ${IDLE_MS / 60_000} דקות, אז סיימתי את האיסוף. אלבום ${it.name} שמור עם ${it.count} תמונות.") }
        }
    }

    // ----------------------------------------------------------------------------------------- stops
    /** The glasses are gone: nothing more can arrive. A picture that is already on the phone keeps its choice. */
    fun disconnected() {
        disarm()
        val ended = finish()
        shot?.takeIf { it.phase == Phase.TRANSFER }?.let { failed(it.id, "החיבור למשקפיים נותק.") }
        if (ended != null) io.tell("האיסוף נעצר. אלבום ${ended.name} שמור עם ${ended.count} תמונות.")
        io.changed()
    }

    /** Vision was switched off or the service was stopped: forget everything that is pending. */
    fun stopAll() { disarm(); finish(); shot?.let(::drop); io.changed() }

    /** A PC approval owns the next yes or no, so a question about sending a picture ends now. */
    fun pcApprovalArrived() {
        val s = shot ?: return
        when (s.phase) {
            Phase.SEND -> hold(s)
            Phase.ASK -> window(s, HOLD_MS) { expire(s) }     // more time, because the PC question comes first
            else -> return
        }
        io.changed()
    }

    /** The user is choosing an album on the screen for picture [id]. */
    fun keep(id: String): Boolean {
        val s = mine(id) ?: return false
        if (s.phase == Phase.ASK || s.phase == Phase.HOLD) { window(s, HOLD_MS) { expire(s) }; io.changed() }
        return s.phase != Phase.ACTING
    }

    // ------------------------------------------------------------------------------------------ view
    data class View(val text: String, val secondsLeft: Int?, val actions: List<CcAction>)

    fun view(): View? {
        val s = shot
        fun left(until: Long) = ((until - now() + 999) / 1000).coerceAtLeast(0).toInt()
        fun b(name: String, label: String, danger: Boolean = false) = CcAction("photo.$name:${s!!.id}", label, danger)
        val c = collection
        if (s != null) return when (s.phase) {
            Phase.TRANSFER -> View((if (s.taken) "צולם. התמונה עוברת לטלפון" else "מצלם, החזק את הראש יציב") + ((s.instruction ?: s.purpose)?.let { ", ואז ${it.he}" } ?: ""), null,
                if (s.album != null) listOf(b("discard", "בטל", true))
                else listOf(b("save", "שמור בגלריה"), b("album", "לאלבום"), b("colour", "מה הצבע?"), b("discard", "בטל", true)))
            Phase.SPEECH -> View("התמונה הגיעה. מקשיב לסוף המשפט", null, listOf(b("discard", "בטל", true)))
            Phase.ACTING -> View("מטפל בתמונה", null, emptyList())
            Phase.SEND -> View("לשלוח את התמונה למחשב לתיאור? ייתכן שהמחשב ישתמש בשירות ראייה חיצוני.", left(s.until),
                listOf(b("send", "שלח למחשב"), b("keep", "אל תשלח")))
            Phase.ASK, Phase.HOLD -> View(if (s.phase == Phase.ASK) "התמונה מחכה להחלטה" else "התמונה עדיין זמינה", left(s.until),
                listOf(b("save", "שמור בגלריה"), b("album", "לאלבום"), b("describe", "תאר"), b("colour", "מה הצבע?"), b("show", "הצג"),
                    b("retake", "צלם שוב"), b("discard", "מחק", true)))
        }
        armedAction?.let { return View("התמונה הבאה: ${it.he}", left(armedUntil), listOf(CcAction("photo.shoot", "צלם"), CcAction("photo.disarm", "בטל הוראה", true))) }
        if (c != null) return View("אלבום ${c.name}: ${c.count} תמונות" + if (c.paused) ", מושהה" else ", אוסף", null,
            listOf(if (c.paused) CcAction("album.resume", "המשך איסוף") else CcAction("photo.shoot", "צלם"),
                CcAction("album.last", "הסר אחרונה", true), if (c.paused) CcAction("album.review", "סקירה") else CcAction("album.pause", "השהה"),
                CcAction("album.finish", "סיים איסוף")))
        return null
    }

    // --------------------------------------------------------------------------------------- helpers
    private fun mine(id: String) = shot?.takeIf { it.id == id }
    private fun stopTimer() { shotTimer?.let(timer::cancel); shotTimer = null }
    private fun window(s: Shot, ms: Long, then: () -> Unit) {
        stopTimer()
        s.until = now() + ms
        shotTimer = timer.after(ms) { shotTimer = null; if (shot === s) then() }
    }
    private fun end(s: Shot) { stopTimer(); if (shot === s) shot = null; io.discard(s.id) }
    private fun drop(s: Shot) = end(s)

    companion object {
        const val TRANSFER_MS = 120_000L
        const val SPEECH_MS = 10_000L
        const val AFTER_SPEECH_MS = 400L
        const val ASK_MS = 30_000L
        const val SEND_MS = 20_000L
        const val HOLD_MS = 60_000L
        const val ACT_MS = 75_000L
        const val ARM_MS = 120_000L
        const val IDLE_MS = 600_000L
    }
}
