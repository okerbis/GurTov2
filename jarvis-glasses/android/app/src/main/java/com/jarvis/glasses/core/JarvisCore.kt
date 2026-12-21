package com.jarvis.glasses.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jarvis.glasses.glasses.Family
import com.jarvis.glasses.glasses.GlassesAdapter
import com.jarvis.glasses.glasses.GlassesEvent
import com.jarvis.glasses.glasses.GlassesException
import com.jarvis.glasses.net.Backoff
import com.jarvis.glasses.net.JarvisConnection
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.net.PairingClient
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PairingPayload
import com.jarvis.glasses.store.SecureStore
import com.jarvis.glasses.vision.ImageUtil
import com.jarvis.glasses.voice.SpeechIO
import com.jarvis.glasses.voice.WakeWord
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Process-wide hub: PC link, voice, glasses and the capture flow. UI and the foreground service
 * observe it through [Ui]. All callbacks to [Ui] are made on the main thread.
 */
object JarvisCore {
    interface Ui {
        fun onStateChanged() {}
        fun onLog(line: String) {}
        fun onConfirmRequest(req: Incoming.ConfirmRequest) {}
        /** An image from the PC (e.g. a screenshot preview). */
        fun onImage(jpeg: ByteArray) {}
        /** No glasses camera available: ask the visible activity to take a phone photo. Return false if it can't. */
        fun requestPhoneCamera(req: Incoming.CaptureRequest): Boolean = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val worker = Executors.newCachedThreadPool()
    private lateinit var app: Context
    lateinit var store: SecureStore
        private set
    lateinit var speech: SpeechIO
        private set
    private var initialized = false

    var ui: Ui? = null
    val log = ArrayDeque<String>()

    var connection: JarvisConnection? = null
        private set
    var linkState = LinkState.IDLE
        private set
    var linkDetail = ""
        private set
    var pcName = ""
        private set

    var glasses: GlassesAdapter? = null
        private set
    private var glassesFactory: (() -> GlassesAdapter)? = null
    private val glassesBackoff = Backoff(baseMs = 2_000, maxMs = 60_000)
    var glassesBattery: Int? = null
        private set
    var glassesDetail = ""
        private set

    var ttsDetail = ""
        private set
    var listening = false
        private set
    private var wake = WakeWord(listOf("ג'רוויס", "jarvis"))
    private var awaitingCommand = false
    private var mockIndex = 0

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        app = context.applicationContext
        store = SecureStore(app)
        wake = WakeWord(store.wakeWords)
        speech = SpeechIO(app, speechListener).also { it.preferOffline = store.preferOfflineSpeech; it.init() }
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { main.post { connection?.kick() } }
        })
        connectToPc()
    }

    // ---------------------------------------------------------------------------------------- PC link
    val isPaired: Boolean get() = store.endpoint != null && store.token != null
    val pcConnected: Boolean get() = linkState == LinkState.CONNECTED

    fun connectToPc() {
        connection?.stop()
        connection = null
        val endpoint = store.endpoint ?: return
        val token = store.token ?: return note("הטוקן השמור לא נקרא (ייתכן שהמכשיר שוחזר). יש לצמד מחדש.")
        pcName = endpoint.pcName
        connection = JarvisConnection(endpoint, token, object : JarvisConnection.Listener {
            override fun onState(state: LinkState, detail: String) = main.post {
                linkState = state; linkDetail = detail
                if (state == LinkState.AUTH_FAILED || state == LinkState.REPLACED) note(detail)
                ui?.onStateChanged()
            }.let { }

            override fun onMessage(message: Incoming) { main.post { handle(message) } }
        }).also { it.start() }
    }

    fun reconnectNow() { connection?.kick() ?: connectToPc() }

    fun pair(raw: String, deviceName: String, done: (Boolean, String) -> Unit) {
        val payload = try { PairingPayload.parse(raw) } catch (e: IllegalArgumentException) {
            done(false, e.message ?: "קוד לא תקין"); return
        }
        worker.execute {
            try {
                val result = PairingClient().pair(payload, deviceName, Build.MODEL ?: "")
                store.endpoint = result.endpoint
                store.token = result.token
                main.post { note("צומד בהצלחה עם ${result.endpoint.pcName}"); connectToPc(); done(true, result.endpoint.pcName) }
            } catch (e: Exception) {
                main.post { done(false, e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun forgetPairing() {
        connection?.stop(); connection = null
        store.forgetPairing(); store.token = null
        linkState = LinkState.IDLE; linkDetail = ""
        ui?.onStateChanged()
    }

    // ------------------------------------------------------------------------------------- messages
    private fun handle(m: Incoming) {
        when (m) {
            is Incoming.Welcome -> { pcName = m.pcName; note("מחובר למחשב ${m.pcName}"); sendGlassesStatus() }
            is Incoming.Reply -> {
                if (m.speech.isNotBlank()) { note("ג'רוויס: ${m.speech}"); if (!m.silent) say(m.speech) }
                m.data.optString("preview_jpeg_b64").takeIf { it.isNotEmpty() }?.let { b64 ->
                    runCatching { java.util.Base64.getDecoder().decode(b64) }.getOrNull()?.let { ui?.onImage(it) }
                    note("(התקבל צילום מסך)")
                }
            }
            is Incoming.CaptureRequest -> capture(m)
            is Incoming.ConfirmRequest -> {
                note("אישור נדרש (${m.risk}): ${m.summaryHe}")
                say("${m.summaryHe} כן או לא?")
                ui?.onConfirmRequest(m)
                // Voice answer: the PC maps "כן"/"לא" to the single pending confirmation of this device.
                speech.listenAfterSpeech(SpeechIO.Mode.COMMAND)
            }
            is Incoming.Error -> {
                note("שגיאה ${m.code}: ${m.messageHe}${if (m.action.isNotBlank()) " — ${m.action}" else ""}")
                say(m.speech.ifBlank { m.messageHe })
            }
            is Incoming.Ack, is Incoming.Other -> Unit
        }
    }

    fun sendText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        note("אני: $t")
        val c = connection
        if (c == null || !pcConnected) {
            // Offline: the only useful local skill is colour identification on the phone.
            if (Regex("צבע|color|colour").containsMatchIn(t)) {
                capture(Incoming.CaptureRequest("color.identify", null, null, null, "", null)); return
            }
            if (c == null) { say("הטלפון לא מצומד למחשב."); return }
            say("המחשב לא מחובר. אשלח את הבקשה כשהחיבור יחזור.")
        }
        c.send(Messages.utterance(t))
    }

    fun confirm(id: String, approved: Boolean) {
        connection?.send(Messages.confirmResponse(id, approved))
        note(if (approved) "אישרתי" else "ביטלתי")
    }

    fun command(name: String, args: org.json.JSONObject = org.json.JSONObject()) {
        val c = connection ?: return say("הטלפון לא מצומד למחשב.")
        try { c.send(Messages.command(name, args)) } catch (e: IllegalArgumentException) { note(e.message ?: "too large"); say(e.message ?: "") }
    }

    // -------------------------------------------------------------------------------------- capture
    /** Local buttons use the same flow as a capture_request from the PC. */
    fun requestCapture(purpose: String, label: String? = null) =
        capture(Incoming.CaptureRequest(purpose, null, label, null, "", null))

    private fun capture(req: Incoming.CaptureRequest) {
        val g = glasses
        if (g != null && g.connected) {
            note("מצלם במשקפיים…")
            io.execute {
                try {
                    val jpeg = g.capturePhoto()
                    main.post { deliverImage(jpeg, req) }
                } catch (e: GlassesException) {
                    main.post {
                        note("צילום במשקפיים נכשל: ${e.messageHe}")
                        say(e.messageHe)
                        if (ui?.requestPhoneCamera(req) != true) Unit
                    }
                }
            }
            return
        }
        if (ui?.requestPhoneCamera(req) == true) return
        say("אין מצלמה זמינה. חבר משקפיים או פתח את האפליקציה כדי לצלם בטלפון.")
    }

    /** Called by the UI with a phone photo, or internally with a glasses photo. */
    fun deliverImage(jpeg: ByteArray, req: Incoming.CaptureRequest) {
        val c = connection
        if (c != null && pcConnected) {
            c.send(Messages.image(jpeg, req.purpose, req.question, req.label, req.screen))
            return
        }
        if (req.purpose in setOf("color.identify", "identify", "color.match", "color.compare")) {
            val name = runCatching { ImageUtil.centerColor(jpeg) }.getOrNull()
            val text = if (name != null) "המחשב לא מחובר. לפי הטלפון, הצבע במרכז: ${name.he}." else "לא הצלחתי לנתח את התמונה."
            note(text); say(text)
            return
        }
        if (c == null) { say("הטלפון לא מצומד למחשב."); return }
        c.send(Messages.image(jpeg, req.purpose, req.question, req.label, req.screen))
        say("המחשב לא מחובר. אשלח את התמונה כשהחיבור יחזור.")
    }

    // -------------------------------------------------------------------------------------- glasses
    fun connectGlasses(factory: () -> GlassesAdapter) {
        disconnectGlasses()
        glassesFactory = factory
        glassesBackoff.reset()
        attemptGlasses()
    }

    private fun attemptGlasses() {
        val factory = glassesFactory ?: return
        glassesDetail = "מתחבר למשקפיים…"; ui?.onStateChanged()
        io.execute {
            val g = factory()
            g.onEvent = { ev -> main.post { onGlassesEvent(g, ev) } }
            try {
                g.connect()
                glassesBattery = runCatching { g.battery() }.getOrNull()
                main.post {
                    glasses = g; glassesBackoff.reset()
                    glassesDetail = "${g.displayName} מחוברים"
                    note("המשקפיים מחוברים (${g.family.name})"); say("המשקפיים מחוברים.")
                    sendGlassesStatus(); ui?.onStateChanged()
                }
            } catch (e: Exception) {
                val msg = (e as? GlassesException)?.messageHe ?: (e.message ?: e.javaClass.simpleName)
                main.post { glassesDetail = msg; note("חיבור משקפיים נכשל: $msg"); ui?.onStateChanged(); scheduleGlassesRetry() }
            }
        }
    }

    private fun scheduleGlassesRetry() {
        if (glassesFactory == null || glassesBackoff.attempt >= 6) return
        val delay = glassesBackoff.next()
        glassesDetail += " — ניסיון נוסף בעוד ${delay / 1000 + 1} שניות"
        io.schedule({ main.post { if (glasses?.connected != true) attemptGlasses() } }, delay, TimeUnit.MILLISECONDS)
    }

    fun disconnectGlasses() {
        glassesFactory = null
        val g = glasses
        glasses = null
        if (g != null) io.execute { g.disconnect() }
        glassesDetail = ""; glassesBattery = null
        sendGlassesStatus(); ui?.onStateChanged()
    }

    fun mockFrame(): ByteArray = ImageUtil.synthScene(mockIndex++)

    private fun onGlassesEvent(g: GlassesAdapter, ev: GlassesEvent) {
        when (ev) {
            GlassesEvent.AiButton -> {
                validation?.aiButtonLatch?.let { it.countDown(); return }
                connection?.send(Messages.glassesEvent("ai_button"))
                speech.listen(SpeechIO.Mode.COMMAND)
            }
            GlassesEvent.PhotoButton -> connection?.send(Messages.glassesEvent("photo_button"))
            is GlassesEvent.Disconnected -> if (glasses === g) {
                glasses = null; glassesDetail = "המשקפיים התנתקו: ${ev.reason}"
                note(glassesDetail); say("המשקפיים התנתקו. מנסה להתחבר מחדש.")
                sendGlassesStatus(); ui?.onStateChanged(); scheduleGlassesRetry()
            }
            is GlassesEvent.Status -> { glassesDetail = ev.text; ui?.onStateChanged() }
        }
    }

    private fun sendGlassesStatus() {
        val c = connection ?: return
        val g = glasses
        val caps = (g?.capabilities() ?: emptyList()).associate { it.name to it.evidence.name }
        c.send(Messages.glassesStatus(g?.family?.name ?: Family.UNKNOWN.name, g?.displayName ?: "",
            g?.connected == true, glassesBattery, caps))
    }

    // ---------------------------------------------------------------------------------- validation
    @Volatile private var validation: HardwareValidation? = null

    /** Guided hardware check on the connected glasses; the report goes to the PC (command hardware.report). */
    fun runHardwareValidation(ask: (String, List<String>, (Int) -> Unit) -> Unit) {
        val g = glasses
        if (g == null || !g.connected) { say("חבר קודם את המשקפיים."); return }
        if (validation != null) return
        note("בדיקת חומרה התחילה")
        val v = HardwareValidation(g, { q, o, a -> main.post { ask(q, o, a) } }, { t -> main.post { note(t); say(t) } })
        validation = v
        io.execute {
            val report = runCatching { v.run() }
            main.post {
                validation = null
                report.onSuccess { r ->
                    note("דוח בדיקת חומרה:\n" + r.toString(1))
                    val c = connection
                    if (c != null) c.send(Messages.command("hardware.report", org.json.JSONObject().put("report", r)))
                    else say("הדוח מוכן ביומן. צמד את המחשב כדי לשמור אותו.")
                }.onFailure { note("בדיקת החומרה נעצרה: ${it.message}") }
            }
        }
    }

    // ---------------------------------------------------------------------------------------- voice
    fun pushToTalk() { awaitingCommand = false; speech.listen(SpeechIO.Mode.COMMAND) }

    fun setHandsFree(on: Boolean) { speech.handsFree = on; ui?.onStateChanged() }

    fun setWakeWords(words: List<String>) {
        val clean = words.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        store.wakeWords = clean
        wake = WakeWord(clean)
    }

    fun say(text: String) = speech.speak(text)

    private val speechListener = object : SpeechIO.Listener {
        override fun onTranscript(candidates: List<String>, mode: SpeechIO.Mode) {
            if (mode == SpeechIO.Mode.COMMAND || awaitingCommand) {
                awaitingCommand = false
                sendText(candidates.first())
                return
            }
            val best = candidates.map { wake.detect(it) }.maxByOrNull { it.score } ?: return
            if (!best.detected) return
            if (best.remainder.isNotBlank()) sendText(best.remainder)
            else { awaitingCommand = true; say("כן?"); speech.listenAfterSpeech(SpeechIO.Mode.COMMAND) }
        }

        override fun onListening(active: Boolean, mode: SpeechIO.Mode) { listening = active; ui?.onStateChanged() }

        override fun onSpeechProblem(messageHe: String, fatal: Boolean) {
            note(messageHe)
            if (fatal) ui?.onStateChanged()
        }

        override fun onTtsState(ready: Boolean, messageHe: String) { ttsDetail = messageHe; note(messageHe); ui?.onStateChanged() }
    }

    private fun note(line: String) {
        log.addLast(line)
        while (log.size > 200) log.removeFirst()
        ui?.onLog(line)
    }
}
