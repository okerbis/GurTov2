package com.jarvis.glasses.glasses

/** What the user mapped: at most one gesture for each action, and never one gesture for two actions. */
internal data class GestureBindings(val talk: Gesture? = null, val photo: Gesture? = null) {
    enum class Slot(val he: String) { TALK("דיבור"), PHOTO("צילום") }
    sealed interface Change { data class Ok(val next: GestureBindings) : Change; data class Conflict(val with: Slot) : Change }

    fun get(s: Slot) = if (s == Slot.TALK) talk else photo
    fun with(s: Slot, g: Gesture?): GestureBindings = if (s == Slot.TALK) copy(talk = g) else copy(photo = g)
    /** With [replace] the other action loses the gesture. Without it a clash changes nothing. */
    fun bind(s: Slot, g: Gesture, replace: Boolean = false): Change {
        val other = if (s == Slot.TALK) Slot.PHOTO else Slot.TALK
        if (get(other) == g) return if (replace) Change.Ok(with(other, null).with(s, g)) else Change.Conflict(other)
        return Change.Ok(with(s, g))
    }
}

/**
 * Decides what one key does. Android's media callbacks do not say which device was pressed, so a media key may take
 * a picture without a question only when the glasses are the only thing that could have sent it.
 */
internal class ShutterKeys(private val now: () -> Long) {
    enum class Source {
        /** The glasses' own data channel. */
        GLASSES,
        /** A media key while the glasses are the only connected remote or headset. */
        ONLY_GLASSES,
        /** A media key that another headset or keyboard could have sent. */
        UNKNOWN
    }
    enum class Decision { IGNORE, TALK, PHOTO, ASK_PHOTO }
    data class Context(val connected: Boolean, val visionAllowed: Boolean, val musicPlaying: Boolean, val talkOn: Boolean)

    private var until = 0L
    private var lastPress = Long.MIN_VALUE / 2
    val active: Boolean get() = now() < until
    val minutesLeft: Int get() = ((until - now() + 59_999) / 60_000).coerceAtLeast(0).toInt()

    /** Temporary by design: the mode is never stored and ends by itself. */
    fun start() { until = now() + MODE_MS }
    fun stop() { until = 0 }

    fun decide(g: Gesture, source: Source, b: GestureBindings, c: Context): Decision {
        val at = now()
        val wanted = when (g) {
            b.photo -> if (active && c.connected && c.visionAllowed && !(c.musicPlaying && source != Source.GLASSES)) Decision.PHOTO else null
            b.talk -> if (c.talkOn) Decision.TALK else null
            else -> null
        } ?: return Decision.IGNORE
        // The same press can arrive as a key and again as a transport command, or as a repeat.
        if (at - lastPress < PRESS_MS) { lastPress = at; return Decision.IGNORE }
        lastPress = at
        return if (wanted == Decision.PHOTO && source == Source.UNKNOWN) Decision.ASK_PHOTO else wanted
    }

    /** A key used for teaching or testing must not also act a moment later. */
    fun swallow() { lastPress = now() }

    companion object {
        const val PRESS_MS = 1_500L
        const val MODE_MS = 30 * 60_000L

        /** [others]: connected audio devices apart from the glasses, wired headsets and external keyboards. */
        fun source(glassesAudioConnected: Boolean, others: Int): Source =
            if (glassesAudioConnected && others == 0) Source.ONLY_GLASSES else Source.UNKNOWN
    }
}
