package com.jarvis.glasses.voice

import com.jarvis.glasses.protocol.Incoming

/**
 * One voice at a time.
 *
 * Each line is spoken by George (Kokoro `bm_george`, synthesised on the PC and streamed back as PCM) when the PC
 * offers its voice and the line is English; otherwise by the phone's own TTS, or not at all when the user chose a
 * silent fallback. Lines are spoken in order: a PC line never starts while the phone engine is still talking, and
 * the phone is "held" while PC audio plays, so the microphone stays closed and nothing else talks over it.
 *
 * If the PC sends no audio within [firstAudioTimeoutMs] (busy CPU, dropped link, engine not installed), the request
 * is cancelled on the PC and the line falls back, so the user is never left waiting in silence. Late frames of a
 * cancelled request are ignored.
 *
 * Main thread only. Plain Kotlin so it is unit-tested on the JVM; the Android parts are [AudioTrackSink] and the
 * adapters in JarvisCore.
 */
class VoiceRouter(
    private val phone: Phone,
    private val pc: Pc,
    private val sink: Sink,
    private val timer: Timer,
    private val events: Events = object : Events {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Engine { PC, PHONE }
    enum class Fallback { PHONE, SILENT }
    enum class Route { PC, PHONE, SILENT }

    interface Phone {
        fun canSpeak(text: String): Boolean
        /** Queues [text] on the phone engine; false when nothing will be heard. */
        fun speak(text: String): Boolean
        /** The phone engine itself has utterances outstanding (holds not counted). */
        val busy: Boolean
        /** Counts as speaking (microphone closed, nothing else starts) until [release]. */
        fun hold()
        fun release()
        /** Stops the phone engine and clears every hold. */
        fun stop()
    }

    interface Pc {
        /** Connected, and the PC's welcome advertised a working voice. */
        val available: Boolean
        /** Sends a speak request (never queued for later delivery); its id, or null when it could not be sent. */
        fun speak(text: String, personal: Boolean): String?
        fun cancel(id: String)
    }

    interface Sink {
        fun start(rate: Int): Boolean
        fun write(pcm: ByteArray)
        /** No more audio: call [VoiceRouter.onDrained] on the main thread once everything written has played. */
        fun finish()
        fun stop()
        /** Frames played so far in the current stream. */
        val playedFrames: Long
    }

    fun interface Timer { fun schedule(delayMs: Long, task: () -> Unit): () -> Unit }

    interface Events {
        fun onRoute(route: Route, reason: String?) {}
        fun onWord(word: Int) {}
    }

    var engine = Engine.PC
    var fallback = Fallback.PHONE
    var firstAudioTimeoutMs = 5_000L
    var tickMs = 120L

    // Diagnostics for the Settings page and HANDOFF benchmarks.
    var lastRoute: Route? = null; private set
    var lastReason: String? = null; private set
    var lastFirstAudioMs: Long? = null; private set
    var pcLines = 0; private set
    var fallbacks = 0; private set
    /** Set when the PC reported that its voice cannot work (engine missing); cleared by the next welcome. */
    var pcDown: String? = null; private set

    private class Line(val text: String, val personal: Boolean)

    private class Active(val line: Line, val id: String, val startedAt: Long) {
        var audio = false
        var ended = false
        var written = 0L
        var lastWord = 0
        val words = Words.count(line.text)
        val starts = ArrayList<Long>()      // frame offset where each sentence starts
        val wordStarts = ArrayList<Int>()   // words spoken before each sentence
        var cursor = 0
        var cancelTimeout: (() -> Unit)? = null
        var cancelTick: (() -> Unit)? = null
        fun clearTimers() { cancelTimeout?.invoke(); cancelTimeout = null; cancelTick?.invoke(); cancelTick = null }
    }

    private val queue = ArrayDeque<Line>()
    private var active: Active? = null

    /** A PC line is playing or lines are waiting their turn (the phone engine reports its own speech). */
    val busy: Boolean get() = active != null || queue.isNotEmpty()

    fun canSpeak(text: String): Boolean = text.isNotBlank() && (pcCan(text) || phoneAllowed() && phone.canSpeak(text))

    /** Says [text] after anything already queued. [personal] lines are never cached on the PC. */
    fun say(text: String, personal: Boolean = false): Boolean {
        if (!canSpeak(text)) { route(Route.SILENT, if (text.isBlank()) "blank" else reasonFor(text)); return false }
        val line = Line(text.trim(), personal)
        if (active != null || queue.isNotEmpty() || (pcCan(line.text) && phone.busy)) queue.addLast(line) else start(line)
        return true
    }

    /** The phone engine finished everything it was given; start whatever waited for it. */
    fun onPhoneIdle() = pump()

    /** A new welcome: the PC (re)announced its voice. */
    fun pcChanged() { pcDown = null }

    /** The link dropped: play what already arrived, fall back for a line that had no audio yet. */
    fun pcLost() {
        val a = active ?: return
        if (!a.audio) { pc.cancel(a.id); abandon(a, "pc-lost") } else if (!a.ended) { a.ended = true; sink.finish() }
    }

    fun onSpeech(f: Incoming.Speech) {
        val a = active ?: return
        if (a.id != f.inReplyTo || a.ended) return
        if (!a.audio) {
            a.cancelTimeout?.invoke(); a.cancelTimeout = null
            if (!sink.start(f.rate)) { pc.cancel(a.id); abandon(a, "audio-output"); return }
            a.audio = true
            lastFirstAudioMs = now() - a.startedAt
            a.cancelTick = ticker(a)
        }
        if (f.sentence >= a.starts.size) {
            a.starts.add(a.written)
            val at = f.text?.trim()?.takeIf { it.isNotEmpty() }?.let { a.line.text.indexOf(it, a.cursor) } ?: -1
            if (at >= 0) { a.wordStarts.add(Words.before(a.line.text, at)); a.cursor = at + f.text!!.trim().length }
            else a.wordStarts.add(a.wordStarts.lastOrNull() ?: 0)
        }
        sink.write(f.pcm)
        a.written += f.pcm.size / 2
    }

    fun onSpeechEnd(e: Incoming.SpeechEnd) {
        val a = active ?: return
        if (a.id != e.inReplyTo || a.ended) return
        a.cancelTimeout?.invoke(); a.cancelTimeout = null
        if (!e.ok && e.code == "TTS_UNAVAILABLE") pcDown = e.code
        when {
            a.audio -> { a.ended = true; sink.finish() }   // a failure mid-reply ends the line where the audio stops
            e.ok -> finish(a)
            else -> abandon(a, e.code.ifBlank { "pc-error" })
        }
    }

    /** The sink played everything it was given. */
    fun onDrained() {
        val a = active ?: return
        if (a.ended) finish(a)
    }

    /** Stop now: nothing queued, nothing playing, nothing more from the PC. */
    fun stop() {
        queue.clear()
        active?.let { a -> a.clearTimers(); if (!a.ended) pc.cancel(a.id) }
        active = null
        sink.stop()
        phone.stop()
    }

    // ------------------------------------------------------------------------------------------------ internals
    private fun phoneAllowed() = engine == Engine.PHONE || fallback == Fallback.PHONE

    private fun pcCan(text: String) = engine == Engine.PC && pcDown == null && pc.available && pcSpeakable(text)

    private fun reasonFor(text: String): String? = when {
        engine == Engine.PHONE -> null
        pcDown != null -> pcDown
        !pc.available -> "pc-unavailable"
        !pcSpeakable(text) -> "language"
        else -> null
    }

    private fun start(line: Line) {
        if (pcCan(line.text)) {
            val id = pc.speak(line.text, line.personal)
            if (id != null) {
                val a = Active(line, id, now())
                active = a
                phone.hold()
                a.cancelTimeout = timer.schedule(firstAudioTimeoutMs) { if (active === a && !a.audio) { pc.cancel(a.id); abandon(a, "timeout") } }
                pcLines++
                route(Route.PC, null)
                return
            }
            speakOnPhone(line, "send-failed")
            return
        }
        speakOnPhone(line, reasonFor(line.text))
    }

    private fun speakOnPhone(line: Line, reason: String?) {
        if (engine == Engine.PC) fallbacks++
        if (phoneAllowed() && phone.canSpeak(line.text) && phone.speak(line.text)) route(Route.PHONE, reason)
        else route(Route.SILENT, reason)
    }

    private fun pump() {
        while (active == null) {
            val next = queue.firstOrNull() ?: return
            if (pcCan(next.text) && phone.busy) return   // wait for the phone engine (onPhoneIdle)
            queue.removeFirst()
            start(next)
        }
    }

    /** Ends [a]; the next line starts before the hold is released, so listening never opens in between. */
    private fun finish(a: Active) {
        if (active !== a) return
        a.clearTimers()
        if (a.audio) events.onWord(a.words)
        active = null
        pump()
        phone.release()
    }

    private fun abandon(a: Active, reason: String) {
        if (active !== a) return
        a.clearTimers()
        active = null
        speakOnPhone(a.line, reason)
        pump()
        phone.release()
    }

    private fun route(r: Route, reason: String?) {
        lastRoute = r; lastReason = reason
        events.onRoute(r, reason)
    }

    private fun ticker(a: Active): () -> Unit {
        var cancel: () -> Unit = {}
        fun loop() {
            if (active !== a) return
            progress(a)
            cancel = timer.schedule(tickMs) { loop() }
        }
        cancel = timer.schedule(tickMs) { loop() }
        return { cancel() }
    }

    /** Word reveal from the playback position: linear within each sentence (an estimate, not word timings). */
    private fun progress(a: Active) {
        if (a.starts.isEmpty() || a.words == 0) return
        val played = sink.playedFrames
        val i = a.starts.indexOfLast { it <= played }.coerceAtLeast(0)
        val segEnd = if (i + 1 < a.starts.size) a.starts[i + 1] else a.written
        val wordsIn = (if (i + 1 < a.wordStarts.size) a.wordStarts[i + 1] else a.words) - a.wordStarts[i]
        val frac = ((played - a.starts[i]).toDouble() / maxOf(1L, segEnd - a.starts[i])).coerceIn(0.0, 1.0)
        val word = (a.wordStarts[i] + Math.ceil(frac * wordsIn).toInt()).coerceIn(1, a.words)
        if (word > a.lastWord) { a.lastWord = word; events.onWord(word) }
    }

    companion object {
        private val HEBREW = Regex("[\\u0590-\\u05FF]")
        private val SPEAKABLE = Regex("[A-Za-z0-9]")

        /** The PC voice reads English only; Hebrew text goes to the phone. */
        fun pcSpeakable(text: String) = !HEBREW.containsMatchIn(text) && SPEAKABLE.containsMatchIn(text)
    }
}

object Words {
    private val WORD = Regex("\\S+")
    fun count(text: String) = WORD.findAll(text).count()
    /** Words that start before [offset]. */
    fun before(text: String, offset: Int) = WORD.findAll(text).count { it.range.first < offset }
}
