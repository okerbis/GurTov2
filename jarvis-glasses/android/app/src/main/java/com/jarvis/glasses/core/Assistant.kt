package com.jarvis.glasses.core

/** Visual states of the Command Center core. The JS names are part of the UI contract (assets/cc/cc.js). */
enum class Phase(val js: String) {
    IDLE("idle"), LISTENING("listening"), THINKING("thinking"), EXECUTING("executing"),
    SPEAKING("speaking"), SUCCESS("success"), ERROR("error"), NOTICE("notice")
}

data class CcAction(val id: String, val label: String, val danger: Boolean = false)

/** What the Command Center shows about the conversation. Built only from real events. */
data class AssistantView(
    val phase: Phase = Phase.IDLE,
    val status: String = "Standing by",
    val hint: String = "Touch the core to speak",
    val ask: String = "",
    val askLive: Boolean = false,
    val reply: String = "",
    /** Orbit label to highlight (slot id in cc.js), or null. */
    val target: String? = null,
    val actions: List<CcAction> = emptyList(),
)

/** Timers, abstracted so the state machine runs in plain JVM tests. */
interface Scheduler {
    fun after(ms: Long, task: () -> Unit): Any
    fun cancel(token: Any)
}

/**
 * Turns application events into Command Center states. It never reports success on its own: SUCCESS is entered
 * only when the PC answers a request that was executing, and ERROR only from a real failure.
 * All methods must be called on one thread (the main thread in the app).
 */
class Assistant(private val scheduler: Scheduler, private val onChange: (AssistantView) -> Unit) {
    var view = AssistantView()
        private set
    private val pending = LinkedHashSet<String>()
    private var timer: Any? = null

    val busy: Boolean get() = view.phase in setOf(Phase.LISTENING, Phase.THINKING, Phase.EXECUTING, Phase.SPEAKING)

    private fun set(v: AssistantView, timeoutMs: Long = 0, then: (() -> Unit)? = null) {
        timer?.let { scheduler.cancel(it) }
        timer = null
        view = v
        if (timeoutMs > 0 && then != null) timer = scheduler.after(timeoutMs) { timer = null; then() }
        onChange(v)
    }

    private fun idle(hint: String = DEFAULT_HINT, keep: AssistantView = view) =
        set(keep.copy(phase = Phase.IDLE, status = "Standing by", hint = hint, askLive = false, target = null, actions = emptyList()))

    // ------------------------------------------------------------------------------------------ voice
    fun listeningStarted() {
        // A pending approval keeps its question and buttons on screen while the user answers by voice.
        val keep = view.phase == Phase.NOTICE && view.actions.isNotEmpty()
        set(AssistantView(Phase.LISTENING, "Listening", "Touch again to stop", askLive = true,
            ask = if (keep) view.ask else "", reply = if (keep) view.reply else "", target = if (keep) view.target else null, actions = if (keep) view.actions else emptyList()))
    }

    fun partialTranscript(text: String) {
        if (view.phase == Phase.LISTENING && view.actions.none { it.id == "confirm.yes" }) set(view.copy(ask = text))
    }

    /** The recogniser stopped. [heard] is false when nothing usable was recognised. */
    fun listeningStopped(heard: Boolean) {
        if (view.phase != Phase.LISTENING || heard) return
        if (view.actions.any { it.id == "confirm.yes" }) confirmNeeded(view.reply, view.actions)
        else idle("I didn't catch that", view.copy(ask = ""))
    }

    // ------------------------------------------------------------------------------------- requests
    /** A typed or spoken request. [requestId] is the protocol message id when it was handed to the PC link. */
    fun userRequest(text: String, requestId: String?, pcReachable: Boolean) {
        if (requestId == null) { set(AssistantView(ask = text, status = "Not sent", hint = "Pair with your PC first")); return }
        pending += requestId
        if (!pcReachable) {
            set(AssistantView(Phase.IDLE, "Waiting for the PC", "Queued until the link is back", ask = text))
            return
        }
        set(AssistantView(Phase.THINKING, "Thinking", "", ask = text), THINK_TIMEOUT_MS) {
            set(view.copy(phase = Phase.ERROR, status = "No answer yet", hint = "The PC has not replied",
                reply = "The PC has not answered yet. I'll show the reply when it arrives."), ERROR_HOLD_MS) { idle() }
        }
    }

    /** Something is being done for the user: a command on the PC, a capture, an approved action. */
    fun working(target: String?, what: String, requestId: String? = null) {
        if (requestId != null) pending += requestId
        set(AssistantView(Phase.EXECUTING, "Working on it", "", ask = what, target = target), WORK_TIMEOUT_MS) {
            set(view.copy(phase = Phase.ERROR, status = "No confirmation", hint = "Not confirmed by the PC",
                reply = "I have no confirmation that it finished."), ERROR_HOLD_MS) { idle() }
        }
    }

    fun confirmNeeded(summary: String, actions: List<CcAction>) =
        set(AssistantView(Phase.NOTICE, "Needs your approval", "", ask = view.ask, reply = summary, target = "desktop", actions = actions))

    fun confirmAnswered(approved: Boolean) {
        if (approved) working("desktop", view.ask.ifBlank { "Approved" })
        else set(AssistantView(Phase.IDLE, "Cancelled", "Nothing was done", ask = view.ask))
    }

    /**
     * The PC (or a local skill) answered. [speak] says whether the reply will be spoken now; the SPEAKING state is
     * then held until [speechFinished] (with a watchdog in case the engine never reports back).
     */
    fun reply(inReplyTo: String?, text: String, speak: Boolean) {
        val known = inReplyTo != null && pending.remove(inReplyTo)
        val wasWorking = view.phase == Phase.EXECUTING
        if (!known && busy && view.phase != Phase.SPEAKING) {
            // An answer to something else while a request is in flight: show it without disturbing the state.
            if (text.isNotBlank()) set(view.copy(reply = text))
            return
        }
        if (wasWorking) {
            set(view.copy(phase = Phase.SUCCESS, status = "Done", hint = "", reply = "", actions = emptyList()), SUCCESS_HOLD_MS) {
                answer(text, speak)
            }
        } else answer(text, speak)
    }

    private fun answer(text: String, speak: Boolean) {
        if (text.isBlank()) { idle(keep = view.copy(reply = "")); return }
        if (!speak) { idle(keep = view.copy(reply = text)); return }
        val estimate = 1_500L + text.split(Regex("\\s+")).size * 450L
        set(view.copy(phase = Phase.SPEAKING, status = "Speaking", hint = "Touch to interrupt", reply = text, askLive = false,
            target = null, actions = emptyList()), estimate + 6_000) { idle() }
    }

    /**
     * Answered on the phone without the PC (reminders, briefing, notification summary, label descriptions).
     * Actions stay on screen after the speech ends, as in the design.
     */
    fun local(ask: String, text: String, speak: Boolean, target: String? = null, actions: List<CcAction> = emptyList()) {
        if (speak && text.isNotBlank()) {
            set(AssistantView(Phase.SPEAKING, "Speaking", "Touch to interrupt", ask = ask, reply = text, target = target, actions = actions),
                1_500L + text.split(' ').size * 450L + 6_000) { set(view.copy(phase = Phase.IDLE, status = "Standing by", hint = DEFAULT_HINT)) }
        } else set(AssistantView(Phase.IDLE, "Standing by", DEFAULT_HINT, ask = ask, reply = text, target = target, actions = actions))
    }

    /** Expiry must never replace an intervening confirmation, speech turn or newer card. */
    internal fun expireFollowup() {
        if (view.actions.none { it.id.startsWith("follow.") }) return
        val remaining = view.actions.filterNot { it.id.startsWith("follow.") }
        if (remaining.isEmpty()) {
            set(AssistantView())
        } else {
            set(view.copy(actions = remaining))
        }
    }

    fun speechFinished() {
        if (view.phase != Phase.SPEAKING) return
        // After describing a label, keep its actions on screen (as the design does once speech ends).
        if (view.actions.isNotEmpty()) set(view.copy(phase = Phase.IDLE, status = "Standing by", hint = DEFAULT_HINT)) else idle()
    }

    fun failed(message: String, inReplyTo: String? = null) {
        if (inReplyTo != null) pending.remove(inReplyTo)
        set(view.copy(phase = Phase.ERROR, status = "Problem", hint = message.take(60), reply = message, askLive = false,
            target = null, actions = emptyList()), ERROR_HOLD_MS) { idle() }
    }

    /** A notification or other event worth surfacing. Ignored while the user is mid-conversation. */
    fun notice(target: String, status: String, hint: String, text: String, actions: List<CcAction> = emptyList()) {
        if (busy) return
        set(AssistantView(Phase.NOTICE, status, hint, ask = "", reply = text, target = target, actions = actions), NOTICE_HOLD_MS) { idle() }
    }

    /** The user picked an orbit label: describe it with real data, optionally offering actions. */
    fun describe(target: String, title: String, text: String, actions: List<CcAction>, speak: Boolean) =
        local(title, text, speak, target, actions)

    /** The core was touched while busy, or the user navigated away: stop showing activity. */
    fun stop() = idle(keep = view.copy(askLive = false))

    fun pendingCount() = pending.size

    companion object {
        const val DEFAULT_HINT = "Touch the core to speak"
        const val THINK_TIMEOUT_MS = 45_000L
        const val WORK_TIMEOUT_MS = 90_000L
        const val SUCCESS_HOLD_MS = 900L
        const val ERROR_HOLD_MS = 6_000L
        const val NOTICE_HOLD_MS = 6_500L
    }
}
