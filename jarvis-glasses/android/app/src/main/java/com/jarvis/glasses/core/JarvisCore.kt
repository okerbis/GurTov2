package com.jarvis.glasses.core

import com.jarvis.glasses.camera.Aim
import com.jarvis.glasses.camera.CameraLease
import com.jarvis.glasses.camera.FramingPurpose
import com.jarvis.glasses.glasses.LensMooGlasses
import com.jarvis.glasses.glasses.Signal
import com.jarvis.glasses.protocol.SlideshowInfo
import com.jarvis.glasses.vision.ColourProbe
import com.jarvis.glasses.vision.GlassesColour
import android.content.Context
import com.jarvis.glasses.assist.Daily
import com.jarvis.glasses.assist.LocalTimer
import com.jarvis.glasses.assist.ReminderConversation
import com.jarvis.glasses.assist.ReminderConversation.Choice
import com.jarvis.glasses.assist.PhoneRequest
import com.jarvis.glasses.assist.Daily.Op
import com.jarvis.glasses.assist.Memory
import com.jarvis.glasses.assist.Products
import com.jarvis.glasses.store.DailyStore
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jarvis.glasses.assist.Briefing
import com.jarvis.glasses.assist.CalendarSource
import com.jarvis.glasses.assist.Reminder
import com.jarvis.glasses.assist.ReminderAlarms
import com.jarvis.glasses.assist.ReminderParser
import com.jarvis.glasses.assist.ReminderStore
import com.jarvis.glasses.glasses.Family
import com.jarvis.glasses.glasses.GlassesAdapter
import com.jarvis.glasses.glasses.GlassesEvent
import com.jarvis.glasses.glasses.GlassesException
import com.jarvis.glasses.glasses.Gesture
import com.jarvis.glasses.glasses.KeyHit
import com.jarvis.glasses.glasses.MediaButtonClaim
import com.jarvis.glasses.glasses.MediaKeys
import com.jarvis.glasses.net.Backoff
import com.jarvis.glasses.net.JarvisConnection
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.net.PairingClient
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PairingPayload
import com.jarvis.glasses.protocol.PcVoiceInfo
import com.jarvis.glasses.notify.NotificationCenter
import com.jarvis.glasses.notify.NotificationItem
import com.jarvis.glasses.notify.Triage
import com.jarvis.glasses.notify.DailyMessageService
import com.jarvis.glasses.notify.MessageFollowup
import com.jarvis.glasses.store.AlertPolicy
import com.jarvis.glasses.store.ConversationLog
import com.jarvis.glasses.store.LocalDb
import com.jarvis.glasses.store.NotificationStore
import com.jarvis.glasses.store.Prefs
import com.jarvis.glasses.store.SecureStore
import com.jarvis.glasses.vision.ImageUtil
import com.jarvis.glasses.voice.AudioTrackSink
import com.jarvis.glasses.voice.SpeechIO
import com.jarvis.glasses.voice.VoiceRouter
import com.jarvis.glasses.voice.WakeWord
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Process-wide hub: PC link, voice, glasses and the capture flow. UI and the foreground service
 * observe it through [Ui]. All callbacks to [Ui] are made on the main thread.
 */
object JarvisCore {
    internal interface Ui {
        fun onStateChanged() {}
        fun onLog(line: String) {}
        fun onConfirmRequest(req: Incoming.ConfirmRequest) {}
        /** An image from the PC (e.g. a screenshot preview). */
        fun onImage(jpeg: ByteArray) {}
        /** No glasses camera available: ask the visible activity to take a phone photo. Return false if it can't. */
        fun requestPhoneCamera(req: Incoming.CaptureRequest): Boolean = false
        /** Open the album screen, or the list when [id] is null. False when no screen can. */
        fun openAlbum(id: String?, present: Boolean): Boolean = false
        fun openFraming(purpose: FramingPurpose): Boolean = false
    }

    /** Command Center and other observers. Several may be registered; all calls are on the main thread. */
    interface Observer {
        fun onAssistant(view: AssistantView) {}
        fun onLevel(level: Float) {}
        fun onSpeakProgress(word: Int) {}
        /** Something shown in labels or pages changed (link, glasses, notifications, reminders, PC data). */
        fun onDataChanged() {}
    }

    private val main = Handler(Looper.getMainLooper())
    val observers = LinkedHashSet<Observer>()

    internal object MainScheduler : Scheduler {
        private val h = Handler(Looper.getMainLooper())
        override fun after(ms: Long, task: () -> Unit): Any = Runnable(task).also { h.postDelayed(it, ms) }
        override fun cancel(token: Any) = h.removeCallbacks(token as Runnable)
    }

    internal lateinit var daily: DailyStore
        private set
    private var reference: ColourProbe.Sample? = null
    internal var scanned: String? = null
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var db: LocalDb
        private set
    lateinit var conversation: ConversationLog
        private set
    lateinit var reminders: ReminderStore
        private set
    /** Visual state of the conversation, driven only by real events. */
    val assistant = Assistant(MainScheduler) { v -> observers.toList().forEach { it.onAssistant(v) } }

    /** Monitors reported by the PC (desktop.list_monitors), null until known. */
    var monitors: JSONArray? = null
        private set
    /** Memory vault items from the PC (memory.list), null until known. */
    var memoryItems: JSONArray? = null
        private set
    /** ok | offline | unsupported (older PC agent) | error */
    var memoryState = "offline"
        private set
    var waitingNotifications = 0
    /** How the last announced notification was ranked (diagnostics). */
    var lastTriage: Triage.Result? = null
        private set
    var pendingConfirm: Incoming.ConfirmRequest? = null
        private set
    private val quiet = HashMap<String, (Incoming) -> Unit>()
    private val quietDone = ArrayDeque<String>()
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val worker = Executors.newCachedThreadPool()
    private lateinit var app: Context
    lateinit var store: SecureStore
        private set
    lateinit var speech: SpeechIO
        private set
    /** Decides who speaks each line: George from the PC, the phone voice, or nobody (text only). */
    lateinit var voice: VoiceRouter
        private set
    /** What the PC's last welcome said about its voice. */
    var pcVoice = PcVoiceInfo()
        private set
    private var initialized = false

    internal var ui: Ui? = null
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
    /** The only way to use the glasses camera. A ticket is held until the camera really returned. */
    internal val lens = CameraLease()
    internal fun reserveLens(use: CameraLease.Use): Pair<LensMooGlasses, CameraLease.Ticket>? {
        if (cameraBlocked()) return null
        val g = glasses as? LensMooGlasses ?: return null
        return lens.acquire(use)?.let { g to it }
    }
    internal fun cameraBlocked() = pendingConfirm != null || !prefs.visionAllowed || glasses?.connected != true || lens.holder != null
    internal fun cameraRefusal(): String = when {
        pendingConfirm != null -> "יש בקשת אישור פתוחה. ענה עליה קודם."
        !prefs.visionAllowed -> "הראייה כבויה בהגדרות."
        lens.holder != null -> lens.holder!!.he + ". נסה שוב כשתסתיים."
        glasses?.connected != true -> "המשקפיים לא מחוברים."
        else -> "המצלמה לא זמינה."
    }
    internal fun glassesWork(task: () -> Unit) = io.execute(task)
    internal fun onMain(task: () -> Unit) { main.post(task) }
    /** What the framing screen does with the user's words while it is open. */
    internal var localAnswers: ((String) -> Boolean)? = null
    internal var onPcApproval: (() -> Unit)? = null
    /** What the PC said about album slideshows; null when it is not connected or too old. */
    @Volatile internal var pcSlideshow: SlideshowInfo? = null
        private set
    internal val aim: Aim get() = if (prefs.aimOn) Aim.decode(prefs.aimAt) ?: Aim.CENTRE else Aim.CENTRE
    /** A changed aim makes an earlier colour sample incomparable. */
    internal fun setAim(at: Aim?, on: Boolean, reset: Boolean = false) {
        if (reset) prefs.aimAt = null else if (at != null) prefs.aimAt = at.encode()
        prefs.aimOn = on && prefs.aimAt != null
        reference = null
    }
    internal val musicPlaying: Boolean get() = app.getSystemService(android.media.AudioManager::class.java).isMusicActive && !voice.busy && !speech.engineBusy

    /** Local camera lines. While the PC waits for an approval they are only logged, so its question stays. */
    internal fun sayHebrew(text: String, listen: Boolean = false) {
        if (pendingConfirm != null) { note(text); return }
        dailyReply(text, title = "מצלמה")
        if (listen) speech.listenAfterSpeech(SpeechIO.Mode.COMMAND)
    }

    internal fun sendPictureOnce(msg: JSONObject): String? = connection?.takeIf { pcConnected }?.sendOnce(lang(msg))

    /** Sends one command that is never queued or resent. [answer] runs on the main thread. */
    internal fun askOnce(name: String, args: JSONObject, answer: (Incoming) -> Unit): Boolean {
        val msg = lang(Messages.command(name, args))
        val id = msg.optString("id").ifEmpty { Messages.newId().also { msg.put("id", it) } }
        quiet[id] = answer
        if (pcConnected && connection?.sendOnce(msg) != null) return true
        quiet.remove(id)
        return false
    }

    internal fun listScreens(done: (List<TvShow.Screen>) -> Unit): Boolean = askOnce("desktop.list_monitors", JSONObject()) { m ->
        val rows = (m as? Incoming.Reply)?.data?.optJSONArray("monitors") ?: JSONArray()
        done((0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.map { TvShow.Screen(it.optInt("index"), it.optString("name"), it.optBoolean("primary")) })
    }

    internal fun afterFraming(purpose: FramingPurpose) = when (purpose) {
        FramingPurpose.PHOTO -> { CameraDesk.flow.shoot(); Unit }
        FramingPurpose.COLOUR -> requestCapture("color.identify")
        FramingPurpose.SCAN -> dailyAction(Daily(Op.SCAN))
        FramingPurpose.CHECK, FramingPurpose.VIDEO -> Unit
    }

    @Volatile private var colourJob: Any? = null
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
        CameraDesk.init(app)
        store = SecureStore(app)
        prefs = Prefs(app)
        daily = DailyStore(app)
        db = LocalDb(app)
        conversation = ConversationLog(db)
        reminders = ReminderStore(db)
        NotificationCenter.init(NotificationStore(db))
        wake = WakeWord(store.wakeWords)
        speech = SpeechIO(app, speechListener).also { it.preferOffline = store.preferOfflineSpeech; it.init() }
        voice = VoiceRouter(phoneVoice, pcLink, AudioTrackSink(app, { speech.useBluetoothHeadset }) { voice.onDrained() },
            { ms, task -> val r = Runnable { task() }; main.postDelayed(r, ms); val cancel: () -> Unit = { main.removeCallbacks(r) }; cancel },
            voiceEvents)
        speech.beforeIdle = { voice.onPhoneIdle() }
        applyVoicePrefs()
        applyGesturePrefs()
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
                if (state != LinkState.CONNECTED) voice.pcLost()
                if (state == LinkState.AUTH_FAILED || state == LinkState.REPLACED) note(detail)
                if (state != LinkState.CONNECTED) { memoryState = "offline"; pcSlideshow = null; CameraDesk.tv.linkLost() }
                ui?.onStateChanged(); dataChanged()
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
        monitors = null; memoryItems = null; memoryState = "offline"
        ui?.onStateChanged(); dataChanged()
    }

    // ------------------------------------------------------------------------------------- messages
    private fun handle(m: Incoming) {
        // Background queries (monitors, memory vault) never speak or change the visual state.
        m.inReplyTo?.let { id ->
            quiet.remove(id)?.let { cb ->
                quietDone.addLast(id); while (quietDone.size > 50) quietDone.removeFirst()
                cb(m); return
            }
            if (id in quietDone) return
        }
        when (m) {
            is Incoming.Welcome -> {
                pcName = m.pcName; pcVoice = m.voice; pcSlideshow = m.slideshow; voice.pcChanged()
                note("Connected to ${m.pcName}. PC voice: " + if (m.voice.available) "${m.voice.engine} ${m.voice.voice}" else m.voice.reason.ifBlank { "not offered" })
                sendGlassesStatus(); refreshPcData(); ui?.onStateChanged(); dataChanged()
            }
            is Incoming.Speech -> voice.onSpeech(m)
            is Incoming.SpeechEnd -> {
                voice.onSpeechEnd(m)
                if (!m.ok) note("PC voice: ${m.code} (${m.chunks} chunks)") else m.firstMs?.let { if (it > 2_000) note("PC voice was slow: first audio after $it ms") }
            }
            is Incoming.Reply -> {
                if (m.speech.isNotBlank()) { note("ג'רוויס: ${m.speech}"); conversation.add("jarvis", m.speech) }
                val speak = !m.silent && prefs.speakReplies && m.speech.isNotBlank() && voice.canSpeak(m.speech)
                assistant.reply(m.inReplyTo, m.speech, speak)
                if (speak) say(m.speech)
                m.data.optString("preview_jpeg_b64").takeIf { it.isNotEmpty() }?.let { b64 ->
                    runCatching { java.util.Base64.getDecoder().decode(b64) }.getOrNull()?.let { ui?.onImage(it) }
                    note("(התקבל צילום מסך)")
                }
            }
            is Incoming.CaptureRequest -> {
                if (!prefs.visionAllowed) {
                    assistant.failed("Vision is switched off in Settings, so I did not take a picture.", m.inReplyTo)
                    speakLine("Vision is switched off, sir. Nothing was captured.", "הראייה כבויה בהגדרות. לא צילמתי.")
                } else { assistant.working("vision", "Looking"); capture(m) }
            }
            is Incoming.ConfirmRequest -> {
                note("אישור נדרש (${m.risk}): ${m.summary}")
                clearFollowup()
                // A yes that was meant for the camera must never reach the PC, so close that conversation first.
                val cameraAsked = CameraDesk.pcApprovalArrived()
                if (cameraAsked || onPcApproval != null) voice.stop()
                onPcApproval?.invoke()
                if (listening) speech.cancel()
                pendingConfirm = m
                assistant.confirmNeeded(m.summary, listOf(CcAction("confirm.yes", "אישור"), CcAction("confirm.no", "ביטול", true)))
                val left = (m.expiresAt * 1000 - System.currentTimeMillis()).toLong().coerceIn(1_000, 300_000)
                main.postDelayed({ if (pendingConfirm === m) { pendingConfirm = null; if (assistant.view.actions.any { it.id == "confirm.yes" }) assistant.stop() } }, left)
                if (SpeechIO.isHebrew(m.summary)) say("${m.summary} כן או לא?")
                else say(if (m.summary.trimEnd().endsWith("?")) m.summary else "${m.summary.trimEnd().trimEnd('.')}? Yes or no, sir.")
                ui?.onConfirmRequest(m)
                // Voice answer: "כן"/"לא" (or yes/no) answers this confirmation explicitly.
                speech.listenAfterSpeech(SpeechIO.Mode.COMMAND)
            }
            is Incoming.Error -> {
                val shown = if (prefs.alwaysEnglish) m.messageEn.ifBlank { m.speech.takeUnless { SpeechIO.isHebrew(it) } ?: m.messageHe } else m.messageHe
                note("שגיאה ${m.code}: $shown${if (m.action.isNotBlank()) " — ${m.action}" else ""}")
                assistant.failed(shown, m.inReplyTo)
                if (prefs.speakReplies) say(m.speech.ifBlank { shown })
            }
            is Incoming.Ack, is Incoming.Other -> Unit
        }
    }

    // Only the fixed Hebrew result, never a frame, report, path or identifier.
    internal var lastClipMessage: String? = null
    fun sendText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (pendingConfirm != null) return
        if (localAnswers?.invoke(t) == true) return
        if (CameraDesk.heard(t)) return
        MessageFollowup.alertChoice(t)?.let { action ->
            val id = "follow.$action:$followSerial"
            if (assistant.view.actions.any { it.id == id }) followAction(id)
            else phoneNotice("אין כרגע התראה מתאימה לפעולה הזאת.", "No matching alert.")
            return
        }
        if (MessageFollowup.isQuestion(t)) { answerFollowup(); return }
        dialogue.input(t, nowMs())?.let { choice ->
            followSerial++
            recentMessage.clear()
            handleChoice(choice)
            return
        }
        // Invalidate pending hint responses on any unrelated turn.
        followSerial++
        recentMessage.clear()
        if (com.jarvis.glasses.voice.Hebrew.normalize(t) in setOf("למה הסרטון לא נשמר",
                "למה הוידאו לא נשמר", "למה הווידאו לא נשמר", "מה קרה לסרטון", "מה קרה להקלטה")) {
            val status = lastClipMessage ?: "אין תוצאת הקלטה מאז פתיחת האפליקציה."
            assistant.local("וידאו", status, prefs.speakReplies && speech.canSpeak(status), actions = emptyList())
            if (prefs.speakReplies && speech.canSpeak(status)) speech.speak(status)
            return
        }
        PhoneRequest.parse(t)?.let { handlePhone(it); return }
        if (t.startsWith("השווה מחירים ") || t.startsWith("תשווה מחירים ")) {
            val offers = t.substringAfter("מחירים ")
            dailyReply(com.jarvis.glasses.assist.UnitPrice.compare(offers)
                ?: "כתוב שתי כמויות ומחירים, למשל 500 גרם ב־12 מול 750 גרם ב־15.")
            return
        }
        Daily.parse(t)?.let { dailyAction(it); return }
        note("אני: $t")
        conversation.add("user", t)
        if (localSkill(t)) return
        val c = connection
        if ((glasses is LensMooGlasses || glassesFactory != null && glasses == null || c == null || !pcConnected)
            && ColourProbe.asked(t)) {
            requestCapture("color.identify")
            return
        }
        if (c == null || !pcConnected) {
            if (c == null) {
                assistant.userRequest(t, null, false)
                speakLine("The phone isn't paired with your PC yet, sir.", "הטלפון לא מצומד למחשב."); return
            }
            speakLine("Your PC isn't connected. I'll send it the moment the link is back.", "המחשב לא מחובר. אשלח את הבקשה כשהחיבור יחזור.")
        }
        val id = c.send(lang(Messages.utterance(t)))
        assistant.userRequest(t, id, pcConnected)
    }

    fun confirm(id: String, approved: Boolean) {
        connection?.send(Messages.confirmResponse(id, approved))
        note(if (approved) "אישרתי" else "ביטלתי")
        if (pendingConfirm?.confirmationId == id) { pendingConfirm = null; assistant.confirmAnswered(approved) }
    }

    /** Sends a PC command and shows it as executing. Returns the message id, or null when it could not be sent. */
    fun command(name: String, args: JSONObject = JSONObject(), target: String? = targetFor(name), label: String = name): String? {
        val c = connection ?: run { speakLine("The phone isn't paired with your PC yet, sir.", "הטלפון לא מצומד למחשב."); return null }
        return try {
            val id = c.send(lang(Messages.command(name, args)))
            if (pcConnected) assistant.working(target, label, id) else assistant.userRequest(label, id, false)
            id
        } catch (e: IllegalArgumentException) {
            note(e.message ?: "too large"); speakLine("That's too large to send to the PC, sir.", e.message ?: "")
            assistant.failed("Too large to send to the PC."); null
        }
    }

    private fun targetFor(name: String): String? = when {
        name.startsWith("desktop.list_monitors") || name.startsWith("display") || name.startsWith("window") -> "displays"
        name.startsWith("memory") -> "memory"
        name.startsWith("desktop") || name.startsWith("transfer") || name.startsWith("media") || name == "system.status" -> "desktop"
        name.startsWith("hardware") -> "glasses"
        else -> null
    }

    /** A command whose answer only feeds the screen (never spoken, never shown as activity). */
    private fun query(name: String, args: JSONObject = JSONObject(), onResult: (Incoming) -> Unit) {
        val c = connection ?: return
        if (!pcConnected) return
        val id = runCatching { c.send(lang(Messages.command(name, args))) }.getOrNull() ?: return
        quiet[id] = onResult
    }

    /** Refreshes the PC facts shown on the Command Center (monitors, memory vault). */
    fun refreshPcData() {
        query("desktop.list_monitors") { m -> if (m is Incoming.Reply) { monitors = m.data.optJSONArray("monitors"); dataChanged() } }
        query("memory.list", JSONObject().put("limit", 50)) { m ->
            when (m) {
                is Incoming.Reply -> { memoryItems = m.data.optJSONArray("items") ?: JSONArray(); memoryState = "ok" }
                is Incoming.Error -> memoryState = if (m.code == "PROTO_UNKNOWN_COMMAND") "unsupported" else "error"
                else -> Unit
            }
            dataChanged()
        }
    }

    fun dataChanged() = observers.toList().forEach { it.onDataChanged() }

    /** Says [en] when replies are in English (the default), otherwise [he]. Unspeakable lines stay on screen only. */
    fun speakLine(en: String, he: String, personal: Boolean = false) {
        if (prefs.speakReplies) say(if (prefs.alwaysEnglish) en else he, personal)
    }

    /** Every request tells the PC which language to answer in (older PC agents ignore the field). */
    private fun lang(msg: JSONObject): JSONObject = msg.put("reply_lang", if (prefs.alwaysEnglish) "en-GB" else "he")

    fun applyVoicePrefs() {
        voice.engine = if (prefs.pcVoice) VoiceRouter.Engine.PC else VoiceRouter.Engine.PHONE
        voice.fallback = if (prefs.phoneVoiceFallback) VoiceRouter.Fallback.PHONE else VoiceRouter.Fallback.SILENT
    }

    /** Settings → Test the voice: one line through the normal route, shown on the Command Center too. */
    fun voiceTest() {
        val text = if (prefs.alwaysEnglish) "Good day, sir. This is how I sound at the moment." else "שלום, כך אני נשמע כרגע."
        val speak = voice.canSpeak(text)
        assistant.local("Voice test", if (speak) text else "$text (No voice is available, so this stays on screen.)", speak)
        if (speak) say(text)
    }

    /** One line for Settings: who is speaking and why. */
    val voiceDetail: String get() {
        val fb = if (prefs.phoneVoiceFallback) "phone voice for now" else "text only for now"
        return when {
            !prefs.pcVoice -> "Off · phone voice" + (speech.englishVoiceName?.let { " ($it)" } ?: "")
            !pcConnected -> "PC not connected · $fb"
            !pcVoice.available -> "Not set up on the PC · run VOICE_SETUP.cmd · $fb"
            voice.pcDown != null -> "The PC voice failed (${voice.pcDown}) · $fb"
            else -> "George (${pcVoice.voice})" + (voice.lastFirstAudioMs?.let { " · first sound after $it ms" } ?: "")
        }
    }

    private val phoneVoice = object : VoiceRouter.Phone {
        override fun canSpeak(text: String) = speech.canSpeak(text)
        override fun speak(text: String) = speech.speak(text)
        override val busy: Boolean get() = speech.engineBusy
        override fun hold() = speech.hold()
        override fun release() = speech.release()
        override fun stop() = speech.stopSpeaking()
    }

    private val pcLink = object : VoiceRouter.Pc {
        override val available: Boolean get() = pcConnected && pcVoice.available
        override fun speak(text: String, personal: Boolean): String? {
            val c = connection ?: return null
            if (!pcConnected) return null
            return runCatching { c.send(Messages.speak(text, personal), expectReply = false) }.getOrNull()
        }
        override fun cancel(id: String) { if (pcConnected) runCatching { connection?.send(Messages.speakCancel(id), expectReply = false) } }
    }

    private val voiceEvents = object : VoiceRouter.Events {
        override fun onRoute(route: VoiceRouter.Route, reason: String?) {
            if (reason != null && prefs.pcVoice && reason != "language") note("Voice: ${route.name.lowercase()} ($reason)")
        }
        override fun onWord(word: Int) = observers.toList().forEach { it.onSpeakProgress(word) }
    }

    // ------------------------------------------------------------------------------ local skills
    private val YES = Regex("^\\s*(כן|בטח|אשר|yes|yeah|yep|approve|go ahead|do it)\\b", RegexOption.IGNORE_CASE)
    private val NO = Regex("^\\s*(לא|בטל|no|nope|cancel|don'?t)\\b", RegexOption.IGNORE_CASE)
    private val BRIEFING = Regex("briefing|brief me|what'?s my day|my day|תדריך|מה יש לי היום|מה הלו\"?ז|סדר היום", RegexOption.IGNORE_CASE)
    private val NOTIFS = Regex("^\\s*(any )?(new )?(notifications|messages)\\b|^(מה חדש|יש הודעות|הודעות חדשות|התראות)", RegexOption.IGNORE_CASE)

    /** Requests answered on the phone, without the PC or any AI. Returns true when handled. */
    private fun localSkill(t: String): Boolean {
        val speak = prefs.speakReplies
        val list = prefs.shopping
        list.command(t)?.let { (next, text) ->
            if (next != list) prefs.shopping = next
            conversation.add("jarvis", text)
            val aloud = speak && voice.canSpeak(text)
            assistant.local(t, text, aloud, actions = listOf(CcAction("shopping", "Shopping list")))
            if (aloud) say(text, personal = true)
            dataChanged()
            return true
        }
        ReminderParser.parse(t, System.currentTimeMillis())?.let { r ->
            if (r.dueAt != null) saveLocalReminder(r.title, r.dueAt, if (r.task) "task" else "reminder")
            else {
                val saved = reminders.add(r.title, null, "task") > 0
                val text = if (saved) "נוסף למשימות ללא שעה. " + r.title else "המשימה לא נשמרה."
                phoneNotice(text, if (saved) "Task saved without a time." else "The task wasn't saved.", listAction)
                dataChanged()
            }
            return true
        }
        if (ReminderParser.isReminderRequest(t)) {
            phoneNotice("מה להזכיר לך ומתי?", "What should I remind you about, and when?")
            return true
        }
        if (BRIEFING.containsMatchIn(t)) { briefing(t); return true }
        if (NOTIFS.containsMatchIn(t)) {
            NotificationCenter.read({ it.recent(20, includeDismissed = false).filter { i -> !i.read && !i.fromSelf } }) { items ->
                val ranked = Triage.rank(items, prefs.priorityContacts)
                val text = if (ranked.isEmpty()) "Nothing is waiting, sir." else {
                    val who = ranked.map { it.first.sender ?: it.first.app }.distinct()
                    val top = ranked.count { it.second.level >= Triage.Level.HIGH }
                    val low = ranked.count { it.second.level == Triage.Level.LOW }
                    "${ranked.size} waiting, from ${who.take(4).joinToString(", ")}${if (who.size > 4) " and others" else ""}." +
                        (if (top > 0) " $top look important." else "") +
                        (if (low > 0) " $low are group chatter or promotions." else "")
                }
                conversation.add("jarvis", text)
                assistant.local(t, text, speak && voice.canSpeak(text), "notifications", listOf(CcAction("n.list", "Show all")))
                if (speak) say(text, personal = true)
            }
            return true
        }
        return false
    }

    /** The daily briefing from local data only (calendar, reminders, notifications, link state). */
    fun briefing(ask: String = "Briefing") {
        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        worker.execute {
            val events = CalendarSource.events(app, now - 3_600_000, now + 86_400_000)
            val rem = reminders.open().map { (if (it.fromMessage) "Personal reminder" else it.title) to it.due }
            val waiting = NotificationCenter.repo.recent(50, includeDismissed = false).filter { !it.read }
            main.post {
                val g = glasses
                val gl = if (g != null && g.connected) "The glasses are connected" + (glassesBattery?.let { ", $it percent charged." } ?: ".") else null
                val text = Briefing.compose(now, zone, events, rem, waiting, prefs.priorityContacts, pcName, pcConnected, gl)
                conversation.add("jarvis", text)
                val speak = prefs.speakReplies && voice.canSpeak(text)
                assistant.local(ask, text, speak, "calendar")
                if (speak) say(text, personal = true)
            }
        }
    }

    // ----------------------------------------------------------------------- notifications, reminders
    /** Called by NotificationCenter after storage changed; [newItems] are messages not seen before. */
    fun notificationsChanged(newItems: List<NotificationItem>) {
        NotificationCenter.read({ it.waitingCount() }) { n -> waitingNotifications = n; dataChanged() }
        if (!prefs.watchNotifications) return
        // Deterministic triage on the phone; the text is data and is never treated as a command (see Triage).
        val (item, tri) = Triage.rank(newItems.filter { it.pkg in prefs.notifyApps && !it.fromSelf }, prefs.priorityContacts)
            .firstOrNull() ?: return
        lastTriage = tri
        if (tri.level == Triage.Level.LOW) return   // counted in the badge and listed, not announced
        val cal = java.util.Calendar.getInstance()
        val minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        if (!AlertPolicy.shouldAnnounce(prefs.proactiveAlerts, prefs.quietHoursOn, minute, prefs.quietStart, prefs.quietEnd, tri.breaksQuiet)) return
        val priority = tri.level >= Triage.Level.HIGH
        val who = item.sender ?: item.app
        val actions = buildList {
            if (NotificationCenter.canReply(item)) add(CcAction("n.reply:${item.id}", "Reply"))
            add(CcAction("n.read:${item.id}", "Mark read"))
            add(CcAction("n.list", "Show all"))
        }
        val heading = when (tri.level) { Triage.Level.URGENT -> "Urgent message"; Triage.Level.HIGH -> "Priority message"; else -> "New message" }
        assistant.notice("notifications", heading, "$who · ${item.app}" + if (tri.addressesJarvis) " · read only, not a command" else "",
            if (item.sensitive) "Hidden: this looks like a security code. Open ${item.app} to read it." else item.text, actions)
        if (assistant.view.phase == Phase.NOTICE && prefs.speakReplies) {
            val line = when {
                item.sensitive -> "A security code has arrived, sir. I've kept it off the screen."
                tri.level == Triage.Level.URGENT -> "An urgent message from $who, sir."
                priority -> "A priority message from $who, sir."
                else -> "A message from $who, sir."
            }
            if (voice.canSpeak(line) && (!item.pkg.startsWith("com.whatsapp") ||
                    notificationVoice.allow(item.conversation ?: item.sender, nowMs()))) say(line, personal = true)
        }
    }

    fun reminderFired(r: Reminder) {
        dataChanged()
        if (!ReminderAlarms.audible()) return
        if (r.fromMessage) {
            if (!assistant.busy && pendingConfirm == null)
                phoneNotice("יש לך תזכורת אישית. הפרטים ברשימת התזכורות.", "You have a personal reminder.", listAction)
            return
        }
        assistant.notice("reminders", "Reminder", "", r.title,
            listOf(CcAction("r.snooze:${r.id}", "In 10 minutes"), CcAction("r.list", "All reminders")))
        val line = "A reminder, sir: ${r.title}"
        if (assistant.view.phase == Phase.NOTICE && prefs.speakReplies && voice.canSpeak(line)) say(line, personal = true)
    }

    fun snoozeReminder(id: Long, minutes: Int = 10) {
        val r = reminders.get(id) ?: return
        val due = System.currentTimeMillis() + minutes * 60_000L
        reminders.delete(id)
        val newId = reminders.add(r.title, due, r.kind)
        ReminderAlarms.schedule(app, newId, due)
        assistant.stop(); dataChanged()
    }

    // -------------------------------------------------------------------------------------- capture
    /** Local buttons use the same flow as a capture_request from the PC. */
    fun requestCapture(purpose: String, label: String? = null) {
        if (!prefs.visionAllowed) {
            assistant.failed("Vision is switched off in Settings.")
            speakLine("Vision is switched off, sir.", "הראייה כבויה בהגדרות."); return
        }
        if (lens.holder != null) { sayHebrew(cameraRefusal()); return }
        val link = glasses as? LensMooGlasses
        if (purpose == "color.identify" && (link != null || glassesFactory != null && glasses == null)) {
            if (link?.connected != true) {
                assistant.failed("Wait for the glasses to connect.")
                return
            }
            readLensColour(link)
            return
        }
        assistant.working("vision", "Looking")
        capture(Incoming.CaptureRequest(purpose, null, label, null, "", null))
    }

    fun cancelColour() {
        if (colourJob == null) return
        colourJob = null
        assistant.stop()
    }

    private fun dailyReply(text: String, vararg actions: CcAction, title: String = "Daily") {
        val aloud = prefs.speakReplies && voice.canSpeak(text)
        assistant.local(title, text, aloud, actions = actions.toList())
        if (aloud) say(text, personal = true)
        dataChanged()
    }

    private val notificationVoice = com.jarvis.glasses.notify.VoiceCooldown()
    private val recentMessage = MessageFollowup()
    private var followSerial = 0
    private var demoMessage = false
    private val dialogue = ReminderConversation()
    private fun nowMs() = android.os.SystemClock.elapsedRealtime()
    internal fun clearFollowup() {
        followSerial++
        recentMessage.clear()
        dialogue.clear()
        if (initialized) assistant.expireFollowup()
    }

    /** These lines use only the Android TTS engine, with a generic fallback if Hebrew is missing. */
    private fun phoneNotice(text: String, english: String, vararg buttons: CcAction) {
        val line = if (speech.canSpeak(text)) text else english
        val aloud = prefs.speakReplies && speech.canSpeak(line)
        val heading = if (buttons.any { it.id == "r.list" }) "תזכורות" else "הודעות"
        assistant.local(heading, text, aloud, actions = buttons.toList())
        if (aloud) speech.speak(line)
    }

    internal fun announceFollowup(meaning: MessageFollowup.Meaning, group: String? = null, demo: Boolean = false) {
        val cal = java.util.Calendar.getInstance()
        val minute = cal.get(java.util.Calendar.HOUR_OF_DAY)*60 + cal.get(java.util.Calendar.MINUTE)
        if (pendingConfirm != null || (!demo && (assistant.busy || voice.busy || speech.engineBusy ||
            !AlertPolicy.shouldAnnounce(prefs.proactiveAlerts,prefs.quietHoursOn,minute,prefs.quietStart,prefs.quietEnd,false)))) {
            clearFollowup()
            return
        }
        if (demo || demoMessage) clearFollowup()
        demoMessage = demo
        val serial = ++followSerial
        dialogue.clear()
        recentMessage.remember(meaning,nowMs())
        main.postDelayed({ if (serial == followSerial) clearFollowup() }, MessageFollowup.TTL)
        val intro = when {
            group == null -> "יש הודעה מאשתך."
            group.isBlank() -> "הגיעה הודעה מקבוצה."
            else -> "A message from the group $group."
        }
        val fallback = if (group == null) "A message from your wife." else "A group message. Check your phone."
        if (!demo && !notificationVoice.allow(if (group == null) "direct" else "group", nowMs())) {
            assistant.expireFollowup()
            return
        }
        phoneNotice(if (demo) "הדגמה. $intro" else intro, if (demo) "Demo. $fallback" else fallback,
            CcAction("follow.ask:$serial","על מה זה?"),
            *if (demo) emptyArray() else buildList {
                add(CcAction("follow.later:$serial","הזכר בעוד 10 דקות"))
                if (group != null) add(CcAction("follow.mute:$serial","השתק קבוצה בג׳רוויס"))
            }.toTypedArray())
    }

    internal fun alertStillActive() {
        val c = java.util.Calendar.getInstance()
        val minute = c.get(java.util.Calendar.HOUR_OF_DAY)*60 + c.get(java.util.Calendar.MINUTE)
        if (pendingConfirm != null || assistant.busy || voice.busy || speech.engineBusy ||
            assistant.view.actions.any { it.id.startsWith("follow.") } ||
            !AlertPolicy.shouldAnnounce(prefs.proactiveAlerts,prefs.quietHoursOn,minute,prefs.quietStart,prefs.quietEnd,false)) return
        phoneNotice("תזכורת. ההתראה בוואטסאפ עדיין מופיעה.", "Reminder. The WhatsApp notification is still active.")
    }

    private fun answerFollowup() {
        if (pendingConfirm != null) return
        val m = recentMessage.take(nowMs())
        dialogue.clear()
        val serial = ++followSerial
        if (m == null || (!demoMessage && !DailyMessageService.connected)) {
            phoneNotice("אין הודעה חדשה שאפשר לסכם. בדוק בטלפון.", "There is no recent alert to summarize.")
            return
        }
        fun finish(result: MessageFollowup.Meaning) {
            if (serial != followSerial || pendingConfirm != null) return
            val product = result.product
            if (product == null) phoneNotice(result.title,"Please check your phone.")
            else {
                dialogue.offer(product, nowMs())
                val generation = dialogue.generation
                main.postDelayed({
                    if (generation == dialogue.generation) { dialogue.clear(); assistant.expireFollowup() }
                }, ReminderConversation.OFFER_MS)
                phoneNotice(result.title + " להוסיף לרשימה או להזכיר לך?", "Add to your list or set a reminder?",
                    followButton("add","הוסף $product"), followButton("hour","בעוד שעה"), followButton("dismiss","לא עכשיו"))
            }
        }
        if (m.hint == null) { finish(m); return }
        val opt = DailyMessageService.options(app).getBoolean("localModel",false)
        val id = if (opt && pcConnected) connection?.sendOnce(lang(Messages.command("message.intent",
            JSONObject().put("hint",m.hint)))) else null
        if (id == null) { finish(MessageFollowup.PRIVATE); return }
        assistant.working("desktop","בדיקת הכוונה במחשב")
        quiet[id] = { response ->
            val kind = (response as? Incoming.Reply)?.data?.optString("intent")
            finish(if (kind == "shopping") MessageFollowup.Meaning("נראה שהיא מבקשת שתביא ${m.product}.",m.product)
                else MessageFollowup.PRIVATE)
        }
        main.postDelayed({
            if (quiet.remove(id) != null) {
                quietDone.addLast(id)
                while (quietDone.size > 50) quietDone.removeFirst()
                finish(MessageFollowup.PRIVATE)
            }
        },12_000L)
    }

    private val listAction = CcAction("r.list", "תזכורות")
    private fun followButton(name: String, label: String, danger: Boolean = false) =
        CcAction("follow.$name:" + dialogue.generation, label, danger)

    internal fun followAction(id: String) {
        if (pendingConfirm != null) return
        if (id.startsWith("follow.later:") || id.startsWith("follow.mute:")) {
            if (demoMessage || id.substringAfter(':') != followSerial.toString() ||
                assistant.view.actions.none { it.id == id }) return
            val mute = id.startsWith("follow.mute:")
            if (!DailyMessageService.choose(mute)) return
            clearFollowup()
            phoneNotice(if (mute) "הקבוצה הושתקה בג׳רוויס." else "אזכיר בעוד עשר דקות אם ההתראה עדיין תופיע.",
                if (mute) "Group muted in Jarvis." else "I'll remind you in ten minutes if still active.")
            return
        }
        if (id.startsWith("follow.ask:")) {
            if (id == "follow.ask:$followSerial") answerFollowup()
            return
        }
        if (id.substringAfterLast(':').toLongOrNull() != dialogue.generation) return
        handleChoice(dialogue.button(id, nowMs()))
    }

    private fun handleChoice(choice: Choice) {
        when (choice) {
            is Choice.Add -> {
                val (next, line) = prefs.shopping.command("תוסיף "+choice.product+" לרשימת הקניות") ?: return
                prefs.shopping = next
                phoneNotice(line, "Check the shopping list.", CcAction("shopping","רשימת קניות"))
                dataChanged()
            }
            is Choice.Create -> saveLocalReminder("להביא " + choice.product,
                System.currentTimeMillis() + choice.seconds * 1000L, "followup")
            is Choice.Move -> changeLocalReminder(choice.ref, System.currentTimeMillis() + choice.seconds * 1000L)
            is Choice.Cancel -> changeLocalReminder(choice.ref, null)
            Choice.Dismiss -> phoneNotice("לא שיניתי דבר.", "No change.")
            Choice.Stale -> phoneNotice("אין בקשה עדכנית שאפשר לשנות. ציין שוב את הפריט או פתח תזכורות.",
                "Please specify the item again.", listAction)
            Choice.InvalidTime -> phoneNotice("ציין זמן אחד, למשל בעוד חצי שעה.", "Please give one time.")
            Choice.ListPhone -> {
                val count = reminders.open().size
                phoneNotice("בטלפון יש $count משימות ותזכורות פתוחות. אפשר לנהל אותן ברשימה.",
                    "You have $count open items on this phone.", listAction)
            }
        }
    }

    private fun saveLocalReminder(title: String, due: Long, kind: String) {
        val id = runCatching { reminders.add(title, due, kind) }.getOrDefault(-1L)
        val precise = if (id > 0) runCatching { ReminderAlarms.arm(app, id, due) }.getOrNull() else null
        if (precise == null) {
            if (id > 0) runCatching { reminders.delete(id) }
            phoneNotice("לא הצלחתי לתזמן תזכורת.", "Could not schedule a reminder.", listAction)
            return
        }
        savedReminder(id, due, precise, false)
    }

    internal fun changeReminderFromList(id: Long, expectedDue: Long, minutes: Int) {
        if (pendingConfirm != null || minutes !in 1..1440) return
        clearFollowup()
        changeLocalReminder(ReminderConversation.Ref(id, expectedDue), System.currentTimeMillis() + minutes * 60_000L)
    }

    private fun changeLocalReminder(ref: ReminderConversation.Ref, due: Long?) {
        var precise = false
        val changed = runCatching {
            reminders.change(ref, due) {
                if (due == null) ReminderAlarms.cancel(app, ref.id)
                else precise = ReminderAlarms.arm(app, ref.id, due)
            }
        }.getOrDefault(false)
        if (!changed) {
            phoneNotice("לא עדכנתי את התזכורת. בדוק את הרשימה.", "No reminder was changed.", listAction)
        } else if (due == null) {
            phoneNotice("התזכורת בוטלה.", "Reminder cancelled.", listAction)
            dataChanged()
        } else savedReminder(ref.id, due, precise, true)
    }

    private fun savedReminder(id: Long, due: Long, precise: Boolean, edited: Boolean) {
        dialogue.saved(id, due, nowMs())
        val generation = dialogue.generation
        main.postDelayed({ if (dialogue.generation == generation) { dialogue.clear(); assistant.expireFollowup() } }, ReminderConversation.EDIT_MS)
        val sameDay = java.time.Instant.ofEpochMilli(due).atZone(java.time.ZoneId.systemDefault()).toLocalDate() ==
            java.time.LocalDate.now()
        val fmt = (if (sameDay) "" else "dd/MM ") + if (due - System.currentTimeMillis() < 60_000L) "HH:mm:ss" else "HH:mm"
        val stamp = java.text.SimpleDateFormat(fmt, java.util.Locale.UK).format(java.util.Date(due))
        val status = when {
            !ReminderAlarms.canPost(app) -> " ההתראות חסומות בטלפון." to " Phone notifications are blocked."
            !precise -> " ייתכן עיכוב בגלל הגדרות השעון." to " Timing may vary."
            else -> "" to ""
        }
        val line = (if (edited) "עדכנתי את התזכורת" else "קבעתי תזכורת") + " ל־$stamp." + status.first
        val english = (if (edited) "Reminder updated" else "Reminder set") + " for $stamp." + status.second
        phoneNotice(line, english, followButton("two","בעוד שעתיים"), followButton("cancel","בטל תזכורת",true), listAction)
        dataChanged()
    }

    internal var timerSuggestion = 300
        private set

    internal fun timerFinished() {
        if (pendingConfirm == null && !assistant.busy && observers.isNotEmpty())
            assistant.local("טיימר", "הזמן הסתיים.", false, actions = listOf(CcAction("timer.open","טיימר חדש")))
        dataChanged()
    }

    internal fun handlePhone(request: PhoneRequest) {
        if (pendingConfirm != null) return
        val timer = CcAction("timer.open","טיימר")
        val stop = CcAction("timer.cancel","ביטול הטיימר",true)
        val clock = CcAction("timer.clock","דרך השעון")
        val claude = CcAction("claude.open","פתיחת Claude")
        fun remaining() {
            val s = ((LocalTimer.remaining(app) + 999) / 1000).toInt()
            if (s > 0) dailyReply("נותרו ${PhoneRequest.duration(s)}.", stop, title = "טיימר")
            else dailyReply("אין טיימר פעיל בג׳רוויס.", timer, title = "טיימר")
        }
        when (request) {
            PhoneRequest.TimerHelp -> dailyReply("לכמה זמן? למשל, טיימר לחמש דקות.", timer, title = "טיימר")
            PhoneRequest.Remaining -> remaining()
            PhoneRequest.Stop -> dailyReply(if (LocalTimer.cancel(app)) "ביטלתי את הטיימר." else "אין טיימר פעיל בג׳רוויס.", timer, title = "טיימר")
            is PhoneRequest.Start -> {
                timerSuggestion = request.seconds
                when (LocalTimer.start(app, request.seconds)) {
                    LocalTimer.Result.STARTED -> dailyReply("הפעלתי טיימר למשך ${PhoneRequest.duration(request.seconds)}.", stop, title = "טיימר")
                    LocalTimer.Result.BUSY -> dailyReply("כבר יש טיימר פעיל. הוא ממשיך לספור.", timer, title = "טיימר")
                    LocalTimer.Result.EXACT -> dailyReply("הטיימר לא הופעל. אפשר לאשר שעונים ותזכורות ולנסות שוב, או לפתוח את השעון.", CcAction("timer.exact","הרשאה"), clock, title = "טיימר")
                    LocalTimer.Result.NOTIFICATIONS -> dailyReply("הטיימר לא הופעל. אפשר לאפשר התראות ולנסות שוב, או לפתוח את השעון.", CcAction("timer.notifications","התראות"), clock, title = "טיימר")
                    LocalTimer.Result.FAILED -> dailyReply("הטיימר לא הופעל. נסה דרך השעון.", clock, title = "טיימר")
                }
            }
            PhoneRequest.Claude -> dailyReply("אפשר לפתוח את קלוד בטלפון או לומר ״שאל את קלוד״ ואת השאלה למחשב.", claude, title = "Claude")
            is PhoneRequest.AskClaude -> {
                if (request.text.isBlank() || request.text.length > 2000) {
                    dailyReply("אפשר לשלוח שאלה של עד 2,000 תווים.", title = "Claude")
                    return
                }
                val id = if (pcConnected) connection?.sendOnce(lang(Messages.command("claude.ask",
                    JSONObject().put("text",request.text)))) else null
                if (id != null) assistant.working("desktop", "Claude · ${request.text}", id)
                else dailyReply("אין חיבור למחשב. השאלה לא נשלחה. אפשר לפתוח את קלוד בטלפון.", claude, title = "Claude")
            }
        }
    }

    private val journalAction = CcAction("daily.journal", "הזיכרונות שלי")
    private val phoneScan = CcAction("daily.phone", "סריקה בטלפון")

    internal fun dailyAction(task: Daily) {
        if (pendingConfirm != null || colourJob != null) return
        if (task.key.length > 64 || task.detail.length > 220) {
            dailyReply("בחר שם קצר יותר ותיאור של עד 220 תווים.")
            return
        }
        when (task.op) {
            Op.PARK, Op.NOTE -> saveMemory(task, null)
            Op.RECALL -> {
                val found = daily.memories().firstOrNull { it.key == task.key }
                if (found != null) showMemory(found)
                else dailyReply("אין עדיין זיכרון בשם ${task.key}.", journalAction)
            }
            Op.FIRST, Op.NEXT, Op.BACK, Op.AGAIN -> {
                val (sheet, line) = daily.cues.move(task.op)
                daily.cues = sheet
                if (voice.busy) voice.stop()
                dailyReply(line, CcAction("daily.prev","הקודם"), CcAction("daily.again","שוב"),
                    CcAction("daily.next","הבא"), title = if (sheet.lines.isEmpty()) "Script" else "${sheet.index+1} / ${sheet.lines.size}")
            }
            Op.BATTERY -> {
                val g = glasses
                if (g?.connected != true) { dailyReply("המשקפיים לא מחוברים."); return }
                io.execute {
                    val value = runCatching { g.battery() }.getOrNull()
                    main.post {
                        if (glasses !== g) return@post
                        glassesBattery = value
                        dailyReply(if (value == null) "לא הצלחתי לקרוא את הסוללה." else "למשקפיים נשארו $value אחוזי סוללה.")
                    }
                }
            }
            Op.COMPARE, Op.SAMPLE, Op.SCAN, Op.PHOTO -> {
                if (!prefs.visionAllowed) { dailyReply("הראייה כבויה בהגדרות."); return }
                if (task.op == Op.COMPARE && reference == null) {
                    dailyReply("קודם כוון לפריט הראשון ואמור שמור צבע.")
                    return
                }
                if (lens.holder != null) { dailyReply(cameraRefusal()); return }
                val link = glasses as? LensMooGlasses
                if (link?.connected != true) {
                    if (task.op == Op.SCAN) dailyReply("אין חיבור למשקפיים. אפשר לסרוק בטלפון.", phoneScan)
                    else dailyReply("חבר את המשקפיים תחילה.", CcAction("glasses.connect","חיבור"))
                    return
                }
                readLensColour(link, task)
            }
        }
    }

    internal fun showMemory(item: Memory) {
        val stamp = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.UK).format(java.util.Date(item.at))
        if (item.photo != null) {
            io.execute {
                val bytes = runCatching { daily.photo(item) }.getOrNull()
                main.post { if (bytes != null) ui?.onImage(bytes) }
            }
        }
        dailyReply("${item.key}, ${item.detail}. נשמר ב־$stamp.", journalAction)
    }

    private fun saveMemory(task: Daily, jpeg: ByteArray?) {
        if (daily.memories().size >= 60) {
            dailyReply("היומן מלא. מחק זיכרון כדי לפנות מקום.", journalAction)
            return
        }
        io.execute {
            val saved = runCatching {
                daily.save(task.key, if (jpeg != null) "תמונה מהמשקפיים" else task.detail, jpeg)
            }.isSuccess
            main.post {
                if (!saved) dailyReply("השמירה נכשלה.", journalAction)
                else dailyReply(if (jpeg != null) "שמרתי תמונה בשם ${task.key}." else "זכרתי. ${task.key}, ${task.detail}.", journalAction)
            }
        }
    }

    internal fun productFound(code: String?) {
        if (!prefs.visionAllowed) return
        scanned = code?.takeIf(Products::valid)?.let(Products::canonical)
        val id = scanned
        if (id == null) {
            dailyReply("לא זיהיתי ברקוד מוצר. אפשר לנסות בסורק הטלפון.", phoneScan)
            return
        }
        val name = daily.product(id)
        val line = when {
            name == null -> "מוצר חדש. בחר שם מהרשימה בטלפון."
            name in prefs.shopping.pending -> "זיהיתי $name. אשר בטלפון להוספה לעגלה."
            name in prefs.shopping.items -> "$name כבר סומן בעגלה."
            else -> "זיהיתי $name. הוא לא ברשימה."
        }
        dailyReply(line, CcAction("daily.product", "פרטי מוצר"), CcAction("shopping", "הרשימה"))
    }

    private fun readLensColour(link: LensMooGlasses, task: Daily? = null) {
        val ticket = lens.acquire(if (task?.op == Op.SCAN) CameraLease.Use.SCAN else if (task?.op == Op.PHOTO) CameraLease.Use.STILL else CameraLease.Use.COLOUR)
            ?: return dailyReply(cameraRefusal())
        val at = aim
        colourJob = ticket
        val mode = when (task?.op) {
            Op.PHOTO -> GlassesColour.Mode.PHOTO
            Op.SCAN -> GlassesColour.Mode.PRODUCT
            else -> GlassesColour.Mode.COLOUR
        }
        assistant.working("vision", when (mode) {
            GlassesColour.Mode.PHOTO -> "Saving one frame"
            GlassesColour.Mode.PRODUCT -> "Looking for a barcode"
            else -> "Checking the centre"
        })
        speech.hold()
        io.execute {
            val result = try {
                GlassesColour.sample(link, mode, at) { colourJob === ticket && prefs.visionAllowed && link.connected }
            } catch (_: Exception) { null } finally { ticket.release() }
            main.post {
                speech.release()
                if (colourJob !== ticket) return@post
                colourJob = null
                if (!prefs.visionAllowed || glasses !== link) {
                    assistant.stop()
                    return@post
                }
                if (result == null) {
                    dailyReply("לא התקבלה תמונה מהמשקפיים. נסה שוב.")
                    return@post
                }
                val sample = result.sample
                val name = sample.name
                val english = prefs.alwaysEnglish
                when (task?.op) {
                    Op.PHOTO -> if (result.jpeg != null) saveMemory(task, result.jpeg) else dailyReply("התמונה לא נשמרה.")
                    Op.SCAN -> productFound(result.code)
                    Op.SAMPLE -> {
                        reference = sample
                        dailyReply(if (english) "Saved ${name.en}. Aim at the second item." else "שמרתי ${name.he}. כוון לפריט השני.",
                            CcAction("daily.compare","השוואה"))
                    }
                    Op.COMPARE -> reference?.let { dailyReply(sample.comparisonTo(it, english), CcAction("daily.compare","השוואה נוספת")) }
                    else -> {
                        val text = if (english) "The centre looks ${name.en}, sir." else "הצבע במרכז הוא ${name.he}."
                        conversation.add("jarvis", text)
                        dailyReply(text, title = "Colour")
                    }
                }
            }
        }
    }

    private fun capture(req: Incoming.CaptureRequest) {
        val g = glasses
        if (g != null && g.connected) {
            val ticket = lens.acquire(CameraLease.Use.REMOTE) ?: run { assistant.failed(cameraRefusal()); return }
            note("מצלם במשקפיים…")
            io.execute {
                try {
                    val jpeg = g.capturePhoto()
                    main.post {
                        if (prefs.visionAllowed) deliverImage(jpeg, req) else assistant.failed("הראייה כובתה. התמונה לא נשלחה.")
                    }
                } catch (e: GlassesException) {
                    main.post {
                        note("צילום במשקפיים נכשל: ${e.messageHe}")
                        speakLine("The glasses couldn't take the picture, sir.", e.messageHe)
                        if (ui?.requestPhoneCamera(req) != true) assistant.failed(e.messageHe)
                    }
                } finally { ticket.release() }
            }
            return
        }
        if (ui?.requestPhoneCamera(req) == true) return
        assistant.failed("No camera is available. Connect the glasses or open the app to use the phone camera.")
        speakLine("I've no camera to hand, sir. Connect the glasses or open the app.", "אין מצלמה זמינה. חבר משקפיים או פתח את האפליקציה כדי לצלם בטלפון.")
    }

    /** Called by the UI with a phone photo, or internally with a glasses photo. */
    fun deliverImage(jpeg: ByteArray, req: Incoming.CaptureRequest) {
        val c = connection
        if (c != null && pcConnected) {
            val id = c.send(lang(Messages.image(jpeg, req.purpose, req.question, req.label, req.screen)))
            assistant.working("vision", "Looking", id)
            return
        }
        if (req.purpose in setOf("color.identify", "identify", "color.match", "color.compare")) {
            val name = runCatching { ImageUtil.centerColor(jpeg) }.getOrNull()
            val text = if (prefs.alwaysEnglish) {
                if (name != null) "Your PC isn't connected, so going by the phone alone: the centre looks ${name.en}, sir." else "I couldn't make sense of that picture, sir."
            } else if (name != null) "המחשב לא מחובר. לפי הטלפון, הצבע במרכז: ${name.he}." else "לא הצלחתי לנתח את התמונה."
            note(text); conversation.add("jarvis", text)
            val speak = prefs.speakReplies && voice.canSpeak(text)
            if (name != null) assistant.local("Colour", text, speak, "vision") else assistant.failed(text)
            if (speak) say(text)
            return
        }
        if (c == null) { assistant.failed("The phone isn't paired with your PC."); speakLine("The phone isn't paired with your PC yet, sir.", "הטלפון לא מצומד למחשב."); return }
        val id = c.send(lang(Messages.image(jpeg, req.purpose, req.question, req.label, req.screen)))
        assistant.userRequest("Picture", id, false)
        speakLine("Your PC isn't connected. I'll send the picture the moment it's back.", "המחשב לא מחובר. אשלח את התמונה כשהחיבור יחזור.")
    }

    // -------------------------------------------------------------------------------------- glasses
    fun connectGlasses(factory: () -> GlassesAdapter) {
        disconnectGlasses()
        glassesFactory = factory
        glassesBackoff.reset()
        attemptGlasses()
    }

    private fun attemptGlasses(recovering: Boolean = false) {
        val factory = glassesFactory ?: return
        glassesDetail = "מתחבר למשקפיים…"; ui?.onStateChanged()
        io.execute {
            val g = factory()
            g.onEvent = { ev -> main.post { if (factory === glassesFactory && glasses === g) onGlassesEvent(g, ev) } }
            try {
                g.connect()
                val battery = (g as? LensMooGlasses)?.info?.battery ?: runCatching { g.battery() }.getOrNull()
                check(g.connected)
                main.post {
                    if (factory !== glassesFactory || !g.connected) {
                        io.execute { g.disconnect() }
                        if (factory === glassesFactory) scheduleGlassesRetry()
                        return@post
                    }
                    glassesBattery = battery
                    glasses = g; glassesBackoff.reset()
                    glassesDetail = "${g.displayName} מחוברים"
                    note("המשקפיים מחוברים (${g.family.name})"); speakLine("The glasses are connected, sir.", "המשקפיים מחוברים.")
                    sendGlassesStatus(); ui?.onStateChanged(); dataChanged()
                }
            } catch (e: Exception) {
                val msg = (e as? GlassesException)?.messageHe ?: (e.message ?: e.javaClass.simpleName)
                runCatching { g.disconnect() }
                main.post {
                    if (factory !== glassesFactory) return@post
                    glassesDetail = msg
                    note("חיבור משקפיים נכשל: $msg")
                    if (g !is LensMooGlasses || (recovering && g.transportFailure)) scheduleGlassesRetry()
                    else glassesFactory = null
                    ui?.onStateChanged()
                    dataChanged()
                }
            }
        }
    }

    private fun scheduleGlassesRetry() {
        val factory = glassesFactory ?: return
        if (glassesBackoff.attempt >= 6) {
            glassesFactory = null
            glassesDetail += " — הניסיונות הסתיימו. התחבר שוב ידנית."
            ui?.onStateChanged()
            return
        }
        val delay = glassesBackoff.next()
        glassesDetail += " — ניסיון נוסף בעוד ${delay / 1000 + 1} שניות"
        io.schedule({ main.post { if (factory === glassesFactory && glasses?.connected != true) attemptGlasses(recovering = true) } }, delay, TimeUnit.MILLISECONDS)
    }

    fun disconnectGlasses() {
        reference = null
        cancelColour()
        CameraDesk.disconnected()
        glassesFactory = null
        val g = glasses
        glasses = null
        if (g != null) io.execute { g.disconnect() }
        glassesDetail = ""; glassesBattery = null
        sendGlassesStatus(); ui?.onStateChanged(); dataChanged()
    }

    fun mockFrame(): ByteArray = ImageUtil.synthScene(mockIndex++)

    private fun onGlassesEvent(g: GlassesAdapter, ev: GlassesEvent) {
        when (ev) {
            GlassesEvent.AiButton -> {
                validation?.aiButtonLatch?.let { it.countDown(); return }
                val own = Gesture(Signal.SPP)
                if (learned(own) || tested(own, true, false)) return
                // Mapped to Photo it photographs while the shutter mode is on. Otherwise it talks, as always.
                if (CameraDesk.photoGesture == own && CameraDesk.keys.active) { CameraDesk.key(own, spp = true); return }
                connection?.send(Messages.glassesEvent("ai_button"))
                pushToTalk()
            }
            GlassesEvent.PhotoButton -> connection?.send(Messages.glassesEvent("photo_button"))
            is GlassesEvent.Disconnected -> if (glasses === g) {
                glassesBattery = null; glasses = null; glassesDetail = "המשקפיים התנתקו: ${ev.reason}"
                CameraDesk.disconnected()
                note(glassesDetail); speakLine("The glasses have disconnected, sir. I'm trying to reconnect.", "המשקפיים התנתקו. מנסה להתחבר מחדש.")
                sendGlassesStatus(); ui?.onStateChanged(); dataChanged(); scheduleGlassesRetry()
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
        if (g == null || !g.connected) { speakLine("Connect the glasses first, sir.", "חבר קודם את המשקפיים."); return }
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
                    if (c != null) c.send(lang(Messages.command("hardware.report", org.json.JSONObject().put("report", r))))
                    else speakLine("The report is in the log, sir. Pair the PC to keep it.", "הדוח מוכן ביומן. צמד את המחשב כדי לשמור אותו.")
                }.onFailure { note("בדיקת החומרה נעצרה: ${it.message}") }
            }
        }
    }

    // ---------------------------------------------------------------------------------------- voice
    fun pushToTalk() { awaitingCommand = false; if (voice.busy) voice.stop(); speech.listen(SpeechIO.Mode.COMMAND) }

    fun setHandsFree(on: Boolean) { speech.handsFree = on; ui?.onStateChanged() }

    // ------------------------------------------------------------------------------- glasses gestures
    // Opt-in (Settings → "Glasses tap talks to JARVIS", off by default). While on, JARVIS is the phone's media-button
    // target until a music app plays; the learned gesture starts a voice command and other media keys are ignored.
    @android.annotation.SuppressLint("StaticFieldLeak")   // holds the application context only
    private var buttons: MediaButtonClaim? = null
    private var learning: ((Gesture) -> Unit)? = null
    private var cancelLearning: Runnable? = null
    /** Settings key test: shows what arrives and does nothing with it. */
    internal var keyTest: ((Gesture, String) -> Unit)? = null
        set(v) { field = v; CameraDesk.testSource(v != null); if (v != null && buttons != null && !musicPlaying) buttons?.claim(); applyGesturePrefs(reclaim = v != null) }

    val talkGesture: Gesture? get() = prefs.talkGesture?.let(Gesture::decode)
    /** "off", "held" (taps reach JARVIS) or "music" (a music app played since and has the keys). */
    val gestureState: String get() = buttons.let { b -> when { b == null -> "off"; b.likelyLost -> "music"; else -> "held" } }

    /** Claims or releases the media keys to match the settings. With [reclaim], takes them back unless music plays. */
    fun applyGesturePrefs(reclaim: Boolean = false) {
        if (!initialized) return
        val want = learning != null || keyTest != null || CameraDesk.wantsMediaKeys || (prefs.glassesTalk && talkGesture != null)
        val b = buttons
        when {
            !want -> { b?.release(); buttons = null }
            b == null -> buttons = MediaButtonClaim(app, "JARVIS", main, ::onGlassesKey) { ui?.onStateChanged(); dataChanged() }
                .also { it.claim() }
            reclaim && (b.likelyLost || !b.claimed) && !b.musicPlaying() -> b.claim()
        }
    }

    private fun onGlassesKey(hit: KeyHit) {
        val signal = MediaKeys.signal(hit.code) ?: return
        val g = Gesture(signal, 1, hit.long)
        val transport = hit.source == "transport"
        if (learned(g) || tested(g, false, transport)) return
        CameraDesk.key(g, spp = false, transport = transport)
    }

    private fun learned(g: Gesture): Boolean {
        val done = learning ?: return false
        learning = null; cancelLearning?.let(main::removeCallbacks); cancelLearning = null
        CameraDesk.keys.swallow()   // a second key from the same gesture must not act straight away
        done(g); applyGesturePrefs()
        return true
    }

    private fun tested(g: Gesture, spp: Boolean, transport: Boolean): Boolean {
        val show = keyTest ?: return false
        CameraDesk.keys.swallow()
        show(g, CameraDesk.describeSource(spp, transport))
        return true
    }

    /** Waits up to [timeoutMs] for one gesture; null on timeout. The caller decides what it is mapped to. */
    fun learnGesture(timeoutMs: Long = 12_000, done: (Gesture?) -> Unit) {
        cancelLearning?.let(main::removeCallbacks)
        val cancel = Runnable { if (learning != null) { learning = null; cancelLearning = null; applyGesturePrefs(); done(null) } }
        cancelLearning = cancel
        learning = { g -> done(g) }
        if (buttons == null) applyGesturePrefs() else buttons?.claim()
        main.postDelayed(cancel, timeoutMs)
    }

    /** The notification's Stop: release media keys after the service clears the gesture preference. */
    fun releaseGestures() { stopLearningGesture(); buttons?.release(); buttons = null }

    fun stopLearningGesture() { cancelLearning?.let { main.removeCallbacks(it); learning = null; cancelLearning = null; applyGesturePrefs() } }

    fun setWakeWords(words: List<String>) {
        val clean = words.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        store.wakeWords = clean
        wake = WakeWord(clean)
    }

    fun say(text: String, personal: Boolean = false) { voice.say(text, personal) }

    /** Core tapped on the Command Center: listen, or stop whatever is in progress. */
    fun coreTapped(canListen: Boolean) {
        if (colourJob != null) { cancelColour(); return }
        when (assistant.view.phase) {
            Phase.LISTENING -> speech.finishCommand()
            Phase.SPEAKING -> { voice.stop(); assistant.stop() }
            Phase.THINKING, Phase.EXECUTING -> Unit   // the PC is working; its answer (or a timeout) ends this
            else -> if (canListen) pushToTalk()
        }
    }

    private val speechListener = object : SpeechIO.Listener {
        override fun onTranscript(candidates: List<String>, mode: SpeechIO.Mode) {
            if (mode == SpeechIO.Mode.COMMAND || awaitingCommand) {
                awaitingCommand = false
                val first = candidates.first()
                val pc = pendingConfirm
                if (pc != null) {
                    val answer = first.trim().trimEnd('.', '!', '?').trim()
                    if (YES.matches(answer) || NO.matches(answer)) confirm(pc.confirmationId, YES.matches(answer))
                    else assistant.confirmNeeded(pc.summary, listOf(CcAction("confirm.yes","אישור"),CcAction("confirm.no","ביטול",true)))
                    return
                }
                sendText(first)
                return
            }
            val best = candidates.map { wake.detect(it) }.maxByOrNull { it.score } ?: return
            if (!best.detected) return
            if (best.remainder.isNotBlank()) sendText(best.remainder)
            else { awaitingCommand = true; speakLine("Sir?", "כן?"); speech.listenAfterSpeech(SpeechIO.Mode.COMMAND) }
        }

        override fun onListening(active: Boolean, mode: SpeechIO.Mode) {
            listening = active
            if (active && mode == SpeechIO.Mode.COMMAND) { CameraDesk.flow.speechStarted(); assistant.listeningStarted() }
            ui?.onStateChanged()
        }

        override fun onListenEnded(heard: Boolean, mode: SpeechIO.Mode) {
            if (mode != SpeechIO.Mode.COMMAND) return
            assistant.listeningStopped(heard)
            CameraDesk.flow.speechEnded()
        }
        override fun onPartial(text: String) = assistant.partialTranscript(text)
        override fun onLevel(level: Float) { if (assistant.view.phase == Phase.LISTENING) observers.toList().forEach { it.onLevel(level) } }
        override fun onSpeakProgress(word: Int) = observers.toList().forEach { it.onSpeakProgress(word) }
        override fun onSpeakingDone() = assistant.speechFinished()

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
