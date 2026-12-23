package com.jarvis.glasses.glasses

/**
 * Glasses taps as Android sees them. The firmware counts taps itself and sends standard Bluetooth media keys
 * (AVRCP), so Android only ever reports key codes. Which tap pattern produces which key differs per model and
 * firmware, so nothing here assumes a mapping: [MappingWizard] records it, and [GestureMap] holds what the user
 * chose. Pure Kotlin (no Android types) so it is unit-tested and shared by the lab and the main app.
 */
object MediaKeys {
    const val CAMERA = 27
    const val HEADSETHOOK = 79
    const val PLAY_PAUSE = 85
    const val STOP = 86
    const val NEXT = 87
    const val PREVIOUS = 88
    const val REWIND = 89
    const val FAST_FORWARD = 90
    const val PLAY = 126
    const val PAUSE = 127
    const val ASSIST = 219
    const val VOICE_ASSIST = 231

    /** Pseudo codes for signals that are not key events (kept negative so they never clash with Android's). */
    const val VOICE_COMMAND = -1   // ACTION_VOICE_COMMAND started by Bluetooth (headset long-press, if sent)
    const val SPP_EVENT = -2       // unsolicited LensMoo SPP node (C001/C101/C107), lab only

    fun name(code: Int): String = when (code) {
        CAMERA -> "CAMERA"; HEADSETHOOK -> "HEADSETHOOK"; PLAY_PAUSE -> "MEDIA_PLAY_PAUSE"; STOP -> "MEDIA_STOP"
        NEXT -> "MEDIA_NEXT"; PREVIOUS -> "MEDIA_PREVIOUS"; REWIND -> "MEDIA_REWIND"; FAST_FORWARD -> "MEDIA_FAST_FORWARD"
        PLAY -> "MEDIA_PLAY"; PAUSE -> "MEDIA_PAUSE"; ASSIST -> "ASSIST"; VOICE_ASSIST -> "VOICE_ASSIST"
        VOICE_COMMAND -> "VOICE_COMMAND"; SPP_EVENT -> "SPP_EVENT"
        else -> "KEY_$code"
    }

    /**
     * Play, pause and play/pause are one signal: over AVRCP the glasses send PLAY or PAUSE depending on what they
     * think the phone is doing, so the same tap can arrive as either.
     */
    fun signal(code: Int): Signal? = when (code) {
        HEADSETHOOK, PLAY_PAUSE, PLAY, PAUSE -> Signal.TOGGLE
        NEXT, FAST_FORWARD -> Signal.NEXT
        PREVIOUS, REWIND -> Signal.PREVIOUS
        STOP -> Signal.STOP
        CAMERA -> Signal.CAMERA
        ASSIST, VOICE_ASSIST, VOICE_COMMAND -> Signal.VOICE
        SPP_EVENT -> Signal.SPP
        else -> null
    }
}

enum class Signal { TOGGLE, NEXT, PREVIOUS, STOP, CAMERA, VOICE, SPP }

/** One key as delivered: code, when it went down, how long it was held, and where it came from. */
data class KeyHit(val code: Int, val atMs: Long, val heldMs: Long = 0, val source: String = "session") {
    val long: Boolean get() = heldMs >= LONG_PRESS_MS
    companion object { const val LONG_PRESS_MS = 600L }
}

/** A recognised gesture: a signal, how many times it repeated, and whether it was held. */
data class Gesture(val signal: Signal, val count: Int = 1, val long: Boolean = false) {
    fun encode() = "${signal.name}:$count${if (long) "L" else ""}"
    /** Plain English for the main app's settings. */
    fun label(): String {
        val base = when (signal) {
            Signal.TOGGLE -> "play/pause"; Signal.NEXT -> "next"; Signal.PREVIOUS -> "previous"; Signal.STOP -> "stop"
            Signal.CAMERA -> "camera"; Signal.VOICE -> "voice"; Signal.SPP -> "glasses event"
        }
        val held = if (long) "Held $base" else base.replaceFirstChar { it.uppercase() }
        return held + (if (count > 1) " ×$count" else "") + " key"
    }
    fun describe(): String = when {
        long -> "long ${signal.name.lowercase()}"
        count == 1 -> signal.name.lowercase()
        else -> "${signal.name.lowercase()} ×$count"
    }
    companion object {
        fun decode(s: String): Gesture? {
            val m = Regex("^([A-Z]+):(\\d)(L?)$").matchEntire(s.trim()) ?: return null
            val signal = runCatching { Signal.valueOf(m.groupValues[1]) }.getOrNull() ?: return null
            val count = m.groupValues[2].toInt().takeIf { it in 1..5 } ?: return null
            return Gesture(signal, count, m.groupValues[3] == "L")
        }
    }
}

/**
 * Turns key hits into gestures. Most firmware sends one key per gesture (window 0: immediate). Some send one key
 * per tap; then hits of the same signal within [windowMs] are counted together and the gesture is emitted when the
 * window closes ([poll]) or a different signal arrives.
 */
class TapGrouper(private val windowMs: Long = 0) {
    private var pending: Signal? = null
    private var count = 0
    private var lastAt = 0L

    fun add(hit: KeyHit): List<Gesture> {
        val signal = MediaKeys.signal(hit.code) ?: return emptyList()
        if (windowMs <= 0 || hit.long) return flush() + Gesture(signal, 1, hit.long)
        val out = if (pending != null && (pending != signal || hit.atMs - lastAt > windowMs)) flush() else emptyList()
        pending = signal; count += 1; lastAt = hit.atMs
        if (count >= 5) return out + flush()
        return out
    }

    /** Call regularly (or once [windowMs] after the last hit): closes a finished tap run. */
    fun poll(nowMs: Long): List<Gesture> = if (pending != null && nowMs - lastAt > windowMs) flush() else emptyList()

    fun flush(): List<Gesture> {
        val s = pending ?: return emptyList()
        val g = Gesture(s, count)
        pending = null; count = 0
        return listOf(g)
    }
}

enum class GestureAction { NONE, TALK, STOP_SPEAKING }

/** What the user chose: gesture → action. Empty by default, so nothing is taken over until the user opts in. */
class GestureMap(private val entries: Map<Gesture, GestureAction> = emptyMap()) {
    fun action(g: Gesture): GestureAction = entries[g] ?: GestureAction.NONE
    fun with(g: Gesture, a: GestureAction): GestureMap {
        val m = entries.filterValues { it != a || a == GestureAction.NONE }.toMutableMap()
        if (a == GestureAction.NONE) m.remove(g) else m[g] = a
        return GestureMap(m)
    }
    val isEmpty get() = entries.isEmpty()
    fun gestureFor(a: GestureAction): Gesture? = entries.entries.firstOrNull { it.value == a }?.key
    fun encode() = entries.entries.sortedBy { it.key.encode() }.joinToString(";") { "${it.key.encode()}=${it.value.name}" }
    companion object {
        fun decode(s: String?): GestureMap {
            if (s.isNullOrBlank()) return GestureMap()
            val m = mutableMapOf<Gesture, GestureAction>()
            for (part in s.split(';')) {
                val (g, a) = part.split('=').takeIf { it.size == 2 } ?: continue
                val gesture = Gesture.decode(g) ?: continue
                val action = runCatching { GestureAction.valueOf(a.trim()) }.getOrNull() ?: continue
                if (action != GestureAction.NONE) m[gesture] = action
            }
            return GestureMap(m)
        }
    }
}

/**
 * Guided recording of what each physical gesture sends. The user performs one gesture per step; every key that
 * arrives during the step is kept with its timing. The summary says which steps can be told apart, which is what
 * decides whether a gesture can safely be given to JARVIS. No identifiers are recorded, only key codes and times.
 */
class MappingWizard(val steps: List<Step> = Step.entries.toList()) {
    enum class Step(val en: String, val he: String) {
        SINGLE_TAP("Tap once", "נגיעה אחת"),
        DOUBLE_TAP("Tap twice quickly", "שתי נגיעות מהירות"),
        TRIPLE_TAP("Tap three times quickly", "שלוש נגיעות מהירות"),
        LONG_PRESS("Touch and hold for two seconds", "נגיעה ארוכה של שתי שניות"),
        SWIPE_FORWARD("Swipe forward", "החלקה קדימה"),
        SWIPE_BACK("Swipe back", "החלקה אחורה"),
    }

    data class StepResult(val step: Step, val hits: List<KeyHit>) {
        val signature: String get() = if (hits.isEmpty()) "nothing" else hits.joinToString(" + ") {
            MediaKeys.name(it.code) + if (it.long) " (held)" else ""
        }
        /** Gaps between consecutive hits, in ms: one key per tap shows several short gaps. */
        val gaps: List<Long> get() = hits.zipWithNext { a, b -> b.atMs - a.atMs }
    }

    private val results = mutableListOf<StepResult>()
    private var current = mutableListOf<KeyHit>()
    var index = 0; private set
    val done get() = index >= steps.size
    val step: Step? get() = steps.getOrNull(index)
    val recorded: List<StepResult> get() = results.toList()

    fun hit(h: KeyHit) { if (!done && current.size < 12) current.add(h) }
    fun live(): List<KeyHit> = current.toList()

    fun next() {
        if (done) return
        results.add(StepResult(steps[index], current.toList()))
        current = mutableListOf(); index++
    }

    /** Replay with the same timing rules as the service. A mixed or slow sequence
     * may emit multiple gestures. Do not offer those steps or their individual triggers. */
    private fun replay(r: StepResult): List<Gesture> {
        val grouper = TapGrouper(600)
        return r.hits.flatMap { grouper.add(it) } + grouper.flush()
    }

    fun gestureOf(r: StepResult): Gesture? = replay(r).singleOrNull()

    fun tapWindowMs(): Long = if (results.any { r -> replay(r).any { it.count > 1 } }) 600L else 0L

    fun ambiguous(): Set<Gesture> {
        val runs = results.map(::replay)
        val repeated = runs.flatten().groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return repeated + runs.filter { it.size > 1 }.flatten()
    }

    /** Gestures that arrived and can be told apart from every other step: safe candidates for an action. */
    fun distinctGestures(): List<Pair<Step, Gesture>> {
        val amb = ambiguous()
        return results.mapNotNull { r -> gestureOf(r)?.takeIf { it !in amb }?.let { r.step to it } }
    }

    /** Plain report the user may copy: key names, counts and gaps only. */
    fun report(header: String = "JARVIS Lens Lab gesture map"): String = buildString {
        appendLine(header)
        for (r in results) {
            append(r.step.en).append(": ").append(r.signature)
            if (r.gaps.isNotEmpty()) append("  gaps ").append(r.gaps.joinToString("/")).append(" ms")
            appendLine()
        }
        val amb = ambiguous()
        if (amb.isNotEmpty()) appendLine("Same signal for several gestures: " + amb.joinToString("; ") { it.describe() })
        val ok = distinctGestures()
        appendLine("Distinct: " + if (ok.isEmpty()) "none" else ok.joinToString(", ") { "${it.first.en} = ${it.second.describe()}" })
    }.trimEnd()
}
