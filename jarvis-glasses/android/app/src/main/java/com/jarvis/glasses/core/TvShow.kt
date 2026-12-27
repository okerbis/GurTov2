package com.jarvis.glasses.core

import com.jarvis.glasses.camera.PhotoCommand.Slide.Op
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.SlideshowInfo
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64

/**
 * The phone side of one album slideshow on the PC. The pictures, their order and the screen are frozen before the
 * PC asks for approval. Nothing is retried or resumed: any loss ends the show and the album stays on the phone.
 */
internal class TvShow(private val timer: Scheduler, private val io: Io) {
    interface Io {
        /** Sends once, never queued. False when there is no live link. */
        fun send(name: String, args: JSONObject, answer: (Incoming) -> Unit): Boolean
        fun tell(text: String)
        fun changed()
    }
    class Picture(val id: String, val jpeg: ByteArray)
    data class Screen(val index: Int, val name: String, val primary: Boolean)
    enum class State { ASKING, LOADING, PLAYING, PAUSED }

    var state: State? = null; private set
    var album = ""; private set
    private var pictures = emptyList<Picture>()
    private var sent = 0
    private var show = ""
    private var run = 0          // answers from an earlier show are ignored
    private var deadline: Any? = null
    val active get() = state != null

    /** Returns the reason when it cannot start. */
    fun begin(name: String, frozen: List<Picture>, screen: Screen, limits: SlideshowInfo?): String? {
        if (active) return "כבר יש מצגת פעילה. עצור אותה קודם."
        if (limits == null) return "המחשב עוד לא תומך במצגת אלבום. עדכן את ג׳רוויס במחשב. האלבום שמור בטלפון."
        if (frozen.isEmpty()) return "לא נבחרו תמונות."
        if (frozen.size > limits.maxImages) return "אפשר להציג עד ${limits.maxImages} תמונות בפעם אחת. בחר פחות."
        if (frozen.any { it.jpeg.size > limits.maxImageBytes }) return "אחת התמונות גדולה מדי להצגה."
        val items = JSONArray(frozen.map { JSONObject().put("id", it.id).put("sha256", sha(it.jpeg)).put("size", it.jpeg.size) })
        val mine = ++run
        state = State.ASKING; album = name; pictures = frozen; sent = 0; show = ""
        val ok = io.send("slideshow.begin", JSONObject().put("album", name.filter { it.category != CharCategory.FORMAT }.ifBlank { "אלבום" }).put("items", items).put("screen", screen.index)
            .put("monitor", screen.name)) { if (mine == run) started(it) }
        if (!ok) { clear(); return "אין חיבור למחשב. האלבום שמור בטלפון." }
        limit(ASK_MS, "לא התקבל אישור בזמן. לא הוצג דבר.")
        io.changed()
        return null
    }

    private fun started(m: Incoming) {
        show = (m as? Incoming.Reply)?.data?.optString("show").orEmpty()
        if (show.isEmpty()) { finish(reason(m, "ההצגה בטלוויזיה בוטלה. האלבום שמור בטלפון.")); return }
        state = State.LOADING
        next()
    }

    private fun next() {
        val p = pictures.getOrNull(sent) ?: return
        val mine = run
        io.changed()
        val ok = io.send("slideshow.image", JSONObject().put("show", show).put("id", p.id)
            .put("jpeg_b64", Base64.getEncoder().encodeToString(p.jpeg))) { m ->
            if (mine != run) return@send
            if (m !is Incoming.Reply) { finish(reason(m, "העברת התמונות נעצרה.")); return@send }
            if (++sent < pictures.size) next()
            else {
                pictures = emptyList()
                state = State.PLAYING
                io.tell("האלבום $album מוצג. אפשר לומר התמונה הבאה או עצור מצגת.")
                io.changed(); poll()
            }
        }
        if (!ok) finish("החיבור למחשב נותק. המצגת נעצרה.") else limit(IMAGE_MS, "העברת התמונות נעצרה.")
    }

    /** False when there is no show to control. */
    fun control(op: Op): Boolean {
        if (!active) return false
        if (op == Op.STOP) { stop(); return true }
        if (state != State.PLAYING && state != State.PAUSED) { io.tell("התמונות עדיין עוברות למחשב."); return true }
        ask(op.name.lowercase())
        return true
    }

    /** Stopping never waits for the PC: whatever it answers, this phone sends nothing more. */
    fun stop(say: Boolean = true) {
        if (!active) return
        val asking = state == State.ASKING
        if (show.isNotEmpty()) io.send("slideshow.control", JSONObject().put("show", show).put("op", "stop")) {}
        finish(if (!say) null else if (asking) "ביטלתי. לא הוצג דבר." else "עצרתי את המצגת. האלבום שמור בטלפון.")
    }

    fun linkLost() { if (active) finish("החיבור למחשב נותק. המצגת נעצרה, והאלבום שמור בטלפון.") }

    private fun ask(op: String) {
        val mine = run
        val ok = io.send("slideshow.control", JSONObject().put("show", show).put("op", op)) { m ->
            if (mine != run) return@send
            if (m !is Incoming.Reply) { finish(reason(m, "המצגת הסתיימה.")); return@send }
            state = if (m.data.optString("state") == "paused") State.PAUSED else State.PLAYING
            io.changed(); poll()
        }
        if (!ok) linkLost() else limit(CONTROL_MS, "המחשב לא מגיב. המצגת נחשבת עצורה.")
    }

    /** The PC can end the show by itself, for example when the screen is unplugged. */
    private fun poll() {
        deadline?.let(timer::cancel)
        deadline = timer.after(POLL_MS) { deadline = null; ask("status") }
    }

    private fun limit(ms: Long, text: String) {
        deadline?.let(timer::cancel)
        deadline = timer.after(ms) {
            deadline = null
            if (show.isNotEmpty()) io.send("slideshow.control", JSONObject().put("show", show).put("op", "stop")) {}
            finish(text)
        }
    }

    private fun finish(text: String?) { clear(); if (text != null) io.tell(text); io.changed() }
    private fun clear() {
        run++; state = null; pictures = emptyList(); show = ""
        deadline?.let(timer::cancel); deadline = null
    }

    private fun reason(m: Incoming, otherwise: String) = (m as? Incoming.Error)?.messageHe?.takeIf { it.isNotBlank() } ?: otherwise

    val line: String get() = when (state) {
        State.ASKING -> "מחכה לאישור להצגת אלבום $album"
        State.LOADING -> "מעביר למחשב תמונה ${sent + 1} מתוך ${pictures.size}"
        State.PLAYING -> "אלבום $album מוצג"
        State.PAUSED -> "אלבום $album מושהה"
        null -> ""
    }

    companion object {
        const val ASK_MS = 90_000L
        const val IMAGE_MS = 45_000L
        const val CONTROL_MS = 15_000L
        const val POLL_MS = 10_000L
        fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
