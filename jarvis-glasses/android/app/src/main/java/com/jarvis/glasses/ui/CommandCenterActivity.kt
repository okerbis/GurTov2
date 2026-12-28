package com.jarvis.glasses.ui

import com.jarvis.glasses.glasses.LensMooGlasses
import com.jarvis.glasses.glasses.LensMooProtocol
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.view.WindowManager
import android.Manifest
import com.jarvis.glasses.assist.Daily
import com.jarvis.glasses.assist.Daily.Op
import com.jarvis.glasses.assist.Products
import com.jarvis.glasses.assist.CueSheet
import com.jarvis.glasses.voice.Hebrew
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.provider.AlarmClock
import com.jarvis.glasses.assist.PhoneRequest
import com.jarvis.glasses.notify.MessageFollowup
import com.jarvis.glasses.notify.DailyMessageService
import com.jarvis.glasses.assist.LocalTimer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import com.jarvis.glasses.assist.CalendarSource
import com.jarvis.glasses.assist.ReminderAlarms
import com.jarvis.glasses.core.AssistantView
import com.jarvis.glasses.core.CcAction
import com.jarvis.glasses.camera.FramingPurpose
import com.jarvis.glasses.camera.PhotoAction
import com.jarvis.glasses.core.CameraDesk
import com.jarvis.glasses.glasses.Gesture
import com.jarvis.glasses.glasses.GestureBindings
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.core.Phase
import com.jarvis.glasses.notify.NotificationCenter
import com.jarvis.glasses.notify.NotificationItem
import com.jarvis.glasses.notify.ReplyTracker
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.service.JarvisService
import com.jarvis.glasses.store.AlertPolicy
import com.jarvis.glasses.vision.ImageUtil
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Command Center: the approved holographic interface (assets/cc) hosted in a local, network-less WebView.
 * Kotlin owns all state and pushes snapshots to the page; the page posts user actions back through an
 * origin-restricted bridge. The previous screen remains available as "Advanced tools" ([MainActivity]).
 */
class CommandCenterActivity : ComponentActivity(), JarvisCore.Ui, JarvisCore.Observer {
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private val retail = registerForActivityResult(ScanContract()) { result ->
        val value = result.contents ?: return@registerForActivityResult
        if (!JarvisCore.prefs.visionAllowed) return@registerForActivityResult
        openTab("command")
        JarvisCore.productFound(value)
        if (Products.valid(value)) productDialog(Products.canonical(value))
    }
    private lateinit var web: WebView
    private lateinit var frame: FrameLayout
    private var ready = false
    private var tab = "command"
    private val building = AtomicBoolean(false)
    private val rebuildAgain = AtomicBoolean(false)
    private var lowPower = false
    private var layoutInfo = JSONObject().put("fold", "flat")
    private var foldAdapter: WindowInfoTrackerCallbackAdapter? = null
    private val foldListener = androidx.core.util.Consumer<WindowLayoutInfo> { onWindowLayout(it) }
    private var afterPermission: (() -> Unit)? = null
    private var pendingCapture: Incoming.CaptureRequest? = null
    private var photoUri: Uri? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = afterPermission
        afterPermission = null
        if (result.values.all { it }) action?.invoke() else toast("הפעולה דורשת הרשאה. אפשר להפעיל אותה בהגדרות.")
        refresh()
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri; val req = pendingCapture
        pendingCapture = null
        if (ok && uri != null && req != null) bg.execute {
            val jpeg = runCatching { contentResolver.openInputStream(uri)!!.use { ImageUtil.prepareJpeg(it.readBytes()) } }.getOrNull()
            main.post { if (jpeg != null) JarvisCore.deliverImage(jpeg, req) else JarvisCore.assistant.failed("I couldn't read the photo.") }
        } else JarvisCore.assistant.stop()
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { updatePower(); push(JSONObject().put("lowPower", lowPower)) }
    }

    // ------------------------------------------------------------------------------------ lifecycle
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        JarvisCore.init(this)
        tab = savedInstanceState?.getString("tab") ?: "command"
        frame = FrameLayout(this).apply { setBackgroundColor(Color.rgb(2, 6, 15)) }
        web = WebView(this).apply {
            setBackgroundColor(Color.rgb(2, 6, 15))
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        frame.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        setupWebView()
        setupInsets()
        updatePower()
        // ASSIST only opens the command surface. Ignore external extras and never auto-record.
        if (intent.action == Intent.ACTION_ASSIST) tab = "command"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            js("JarvisCC.closeTyping()")
            openTab("command")
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("tab", tab) }

    override fun onStart() {
        super.onStart()
        JarvisCore.ui = this
        JarvisCore.observers += this
        foldAdapter = WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(this)).also {
            it.addWindowLayoutInfoListener(this, ContextCompat.getMainExecutor(this), foldListener)
        }
        ContextCompat.registerReceiver(this, powerReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        if (ready) { onAssistant(JarvisCore.assistant.view); refresh() }
    }

    override fun onResume() {
        super.onResume()
        web.onResume(); web.resumeTimers()
        js("JarvisCC.pause(false)")
        if (JarvisCore.pcConnected) JarvisCore.refreshPcData()
        if (JarvisCore.prefs.glassesTalk && granted(Manifest.permission.RECORD_AUDIO)) { JarvisCore.applyGesturePrefs(reclaim = true); JarvisService.start(this) }
        JarvisCore.notificationsChanged(emptyList())
        refresh()
    }

    override fun onPause() {
        // Background: stop every animation frame and JS timer; nothing is drawn while the app is not visible.
        js("JarvisCC.pause(true)")
        web.onPause(); web.pauseTimers()
        super.onPause()
    }

    override fun onStop() {
        foldAdapter?.removeWindowLayoutInfoListener(foldListener); foldAdapter = null
        runCatching { unregisterReceiver(powerReceiver) }
        JarvisCore.observers -= this
        if (JarvisCore.ui === this) JarvisCore.ui = null
        super.onStop()
    }

    override fun onDestroy() {
        (web.parent as? FrameLayout)?.removeView(web)
        web.destroy()
        bg.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            tab == "daily" -> openTab("command")
            tab == "notifyApps" -> openTab("settings")
            tab != "command" -> openTab("command")
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------------------------ web view
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            databaseEnabled = false
            setGeolocationEnabled(false)
            setSupportZoom(false)
            builtInZoomControls = false
            textZoom = 100
            mediaPlaybackRequiresUserGesture = true
            blockNetworkLoads = true          // only the asset loader serves content; nothing reaches the network
            safeBrowsingEnabled = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url) ?: WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, null)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true   // no navigation, ever

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The renderer crashed or was killed for memory: rebuild the screen instead of crashing the app.
                ready = false
                main.post { recreate() }
                return true
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "JarvisBridge", setOf(ORIGIN)) { _, message, origin, isMainFrame, _ ->
                if (isMainFrame && origin.toString().trimEnd('/') == ORIGIN) message.data?.let { onMessage(it) }
            }
        } else {
            web.addJavascriptInterface(object {
                @JavascriptInterface fun post(json: String) { main.post { onMessage(json) } }
            }, "JarvisBridge")
        }
        web.loadUrl("$ORIGIN/assets/cc/index.html")
    }

    private fun js(code: String) { if (ready) web.evaluateJavascript("window.JarvisCC && $code", null) }

    private fun push(o: JSONObject) = js("JarvisCC.apply(${JSONObject.quote(o.toString())})")

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // Shrink the page above the keyboard (edge-to-edge apps are not resized by the system).
            frame.setPadding(0, 0, 0, ime.bottom)
            val d = resources.displayMetrics.density
            layoutInfo.put("insetTop", bars.top / d).put("insetBottom", if (ime.bottom > 0) 0f else bars.bottom / d)
            js("JarvisCC.layout(${JSONObject.quote(layoutInfo.toString())})")
            insets
        }
    }

    private fun onWindowLayout(info: WindowLayoutInfo) {
        val fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
        val loc = IntArray(2).also { web.getLocationInWindow(it) }
        val d = resources.displayMetrics.density
        if (fold != null && fold.state == FoldingFeature.State.HALF_OPENED && fold.orientation == FoldingFeature.Orientation.HORIZONTAL) {
            layoutInfo.put("fold", "half").put("hingeTop", (fold.bounds.top - loc[1]) / d).put("hingeBottom", (fold.bounds.bottom - loc[1]) / d)
        } else layoutInfo.put("fold", "flat").put("hingeTop", 0).put("hingeBottom", 0)
        js("JarvisCC.layout(${JSONObject.quote(layoutInfo.toString())})")
    }

    private fun updatePower() {
        lowPower = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }

    // ---------------------------------------------------------------------------------- snapshots
    /** Rebuilds labels and the open page off the main thread, coalescing bursts of changes. */
    private fun refresh() {
        if (!ready) return
        if (!building.compareAndSet(false, true)) { rebuildAgain.set(true); return }
        val t = tab
        val cam = camera()
        bg.execute {
            val snap = runCatching {
                JSONObject().put("labels", CcModel.labels(this)).put("tab", t)
                    .put("timerMs", LocalTimer.remaining(this))
                    .put("page", CcModel.page(this, t) ?: JSONObject.NULL).put("lowPower", lowPower)
                    .put("camera", cam ?: JSONObject.NULL)
            }.getOrNull()
            main.post {
                building.set(false)
                if (snap != null && t == tab) push(snap)
                if (rebuildAgain.getAndSet(false) || t != tab) refresh()
            }
        }
    }

    /** What the camera, an album or the TV show is doing now. Read on the main thread, where it changes. */
    private fun camera(): JSONObject? = CameraDesk.view()?.let { v ->
        JSONObject().put("text", v.text).put("seconds", v.secondsLeft ?: JSONObject.NULL)
            .put("actions", org.json.JSONArray(v.actions.map { JSONObject().put("id", it.id).put("label", it.label).put("danger", it.danger) }))
    }

    private fun openTab(t: String) {
        tab = t
        if (t == "memory" && JarvisCore.pcConnected) JarvisCore.refreshPcData()
        refresh()
    }

    override fun onAssistant(view: AssistantView) = push(CcModel.assistant(view))
    override fun onLevel(level: Float) = js("JarvisCC.level($level)")
    override fun onSpeakProgress(word: Int) = js("JarvisCC.reveal($word)")
    override fun onDataChanged() = refresh()

    // ------------------------------------------------------------------------------- page → app
    private fun onMessage(json: String) {
        val m = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (m.optString("type")) {
            "ready" -> {
                ready = true
                js("JarvisCC.layout(${JSONObject.quote(layoutInfo.toString())})")
                onAssistant(JarvisCore.assistant.view)
                refresh()
            }
            "core" -> {
                val canListen = granted(Manifest.permission.RECORD_AUDIO)
                if (!canListen && JarvisCore.assistant.view.phase !in setOf(Phase.LISTENING, Phase.SPEAKING)) {
                    ensure(listOf(Manifest.permission.RECORD_AUDIO)) { JarvisCore.coreTapped(true) }
                } else JarvisCore.coreTapped(canListen)
            }
            "send" -> m.optString("text").trim().take(2_000).takeIf { it.isNotEmpty() }?.let { JarvisCore.sendText(it) }
            "typing" -> Unit
            "tab" -> m.optString("tab").takeIf { it in NAV_TABS }?.let { openTab(it) }
            "back" -> openTab(when (tab) { "notifyApps" -> "settings"; else -> "command" })
            "label" -> describeLabel(m.optString("id"))
            "action" -> onAction(m.optString("id"))
            "switch" -> onSwitch(m.optString("page"), m.optString("id"), m.optBoolean("on"))
            "row" -> onRow(m.optString("page"), m.optString("id"))
            "rowAction" -> onRowAction(m.optString("page"), m.optString("row"), m.optString("id"))
        }
    }

    private fun speakable(text: String) = JarvisCore.prefs.speakReplies && JarvisCore.speech.canSpeak(text)

    private fun describe(target: String, title: String, text: String, actions: List<CcAction>) {
        val speak = speakable(text)
        JarvisCore.assistant.describe(target, title, text, actions, speak)
        if (speak) JarvisCore.say(text)
    }

    private fun describeLabel(id: String) {
        if (JarvisCore.pendingConfirm != null) return
        if (!CcModel.hasNotificationHub) {
            if (id == "notifications") { shoppingList(); return }
            if (id == "displays") { journal(); return }
        }
        if (JarvisCore.assistant.busy && JarvisCore.assistant.view.phase != Phase.SPEAKING) return
        if (JarvisCore.assistant.view.phase == Phase.SPEAKING) JarvisCore.voice.stop()
        bg.execute {
            val ev = if (id == "calendar" && CalendarSource.granted(this)) CcModel.nextEvent(this) else null
            val open = if (id == "reminders") JarvisCore.reminders.open() else emptyList()
            val latest = if (id == "notifications") NotificationCenter.repo.recent(5, includeDismissed = false).firstOrNull { !it.read } else null
            main.post { describeLabelWith(id, ev, open, latest) }
        }
    }

    private fun describeLabelWith(id: String, ev: com.jarvis.glasses.assist.CalendarEvent?, open: List<com.jarvis.glasses.assist.Reminder>,
                                  latest: NotificationItem?) {
        val core = JarvisCore
        when (id) {
            "desktop" -> when {
                core.pcConnected -> describe(id, "Desktop", "Your PC, ${core.pcName.ifBlank { "the desktop" }}, is connected, sir.",
                    listOf(CcAction("pc.screenshot", "Screenshot"), CcAction("pc.status", "Status")))
                !core.isPaired -> describe(id, "Desktop", "The phone isn't paired with your PC yet. Pairing lives in Advanced tools.",
                    listOf(CcAction("advanced", "Pair now")))
                else -> describe(id, "Desktop", "I can't reach ${core.pcName.ifBlank { "your PC" }} at the moment. " +
                    core.linkDetail.takeIf { d -> d.isNotBlank() && d.none { it in '\u0590'..'\u05FF' } }.orEmpty(),
                    listOf(CcAction("pc.reconnect", "Reconnect")))
            }
            "glasses" -> {
                val g = core.glasses
                if (g != null && g.connected) describe(id, "Glasses", "The glasses are connected" +
                    (core.glassesBattery?.let { ", with $it percent charge." } ?: "."),
                    listOf(CcAction("vision.color", "איזה צבע זה?"), CcAction("glasses.disconnect", "ניתוק", true)))
                else describe(id, "Glasses", "The glasses aren't connected. Close LensMoo and choose your paired glasses.",
                    listOf(CcAction("glasses.connect", "חיבור")))
            }
            "calendar" -> when {
                !CalendarSource.granted(this) -> describe(id, "Calendar", "I need calendar access to see your appointments. It stays on the phone.",
                    listOf(CcAction("calendar.allow", "Allow access")))
                ev == null -> describe(id, "Calendar", "Nothing in your calendar for the next day and a half, sir.",
                    listOf(CcAction("briefing", "Briefing")))
                else -> describe(id, "Calendar", "${ev.title}, ${CcModel.when_(ev.begin).lowercase()}" +
                    (ev.location?.let { ", at $it" } ?: "") + ".",
                    buildList {
                        if (ev.begin - 15 * 60_000 > System.currentTimeMillis()) add(CcAction("cal.remind:${ev.begin}:${ev.title.take(80)}", "Remind me 15 min before"))
                        add(CcAction("briefing", "Briefing"))
                    })
            }
            "vision" -> if (!core.prefs.visionAllowed) describe(id, "Vision", "Vision is switched off, sir.", listOf(CcAction("vision.on", "Turn on")))
                else describe(id, "Vision", "I can look through the ${if (core.glasses?.connected == true) "glasses" else "phone camera"}. What shall I look at?",
                    listOf(CcAction("vision.color", "איזה צבע זה?"), CcAction("vision.describe", "Describe")))
            "reminders" -> {
                val next = open.filter { it.needsAlarm }.minByOrNull { it.due!! }
                describe(id, "Reminders", when {
                    next?.fromMessage == true -> "Personal reminder. Check your reminders list."
                    next != null -> "Next: ${next.title}, ${CcModel.when_(next.due!!).lowercase()}." + if (open.size > 1) " ${open.size} open in all." else ""
                    open.isNotEmpty() -> "${open.size} open, sir. Check the list for outstanding items."
                    else -> "No reminders set. Say \"remind me in ten minutes to…\", or add one here."
                }, listOf(CcAction("r.list", "Show all"), CcAction("r.add", "Add")))
            }
            "memory" -> describe(id, "Memory", when (core.memoryState) {
                "ok" -> core.memoryItems?.length()?.let { n -> if (n == 0) "The vault is empty, sir." else "$n things saved in the vault." } ?: "The vault is empty."
                "unsupported" -> "The PC agent needs an update before I can show the vault here."
                else -> "The memory vault lives on your PC, which isn't connected."
            }, listOf(CcAction("tab.memory", "Open vault")))
            "displays" -> {
                val mons = core.monitors
                describe(id, "Displays", if (mons == null) (if (core.pcConnected) "I'm asking the PC about its screens." else "I can't see the displays while the PC is offline.")
                    else "${mons.length()} ${if (mons.length() == 1) "display" else "displays"} connected" +
                    (0 until mons.length()).mapNotNull { mons.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
                        .takeIf { it.isNotEmpty() }?.let { ": ${it.joinToString(", ")}." }.orEmpty().ifEmpty { "." },
                    if (core.pcConnected) listOf(CcAction("pc.screenshot", "Screenshot")) else emptyList())
            }
            "notifications" -> when {
                !CcModel.hasNotificationHub -> describe(id, "Notifications", "This test build cannot read other apps’ notifications. My own reminders still work.", emptyList())
                core.prefs.notifyApps.isEmpty() -> describe(id, "Notifications", "Choose which apps to watch first, sir.",
                    listOf(CcAction("notify.choose", "Choose apps")))
                !NotificationCenter.hasAccess(this) -> describe(id, "Notifications",
                    "I need notification access to watch WhatsApp, Gmail, Outlook and Calendar. Nothing leaves the phone.",
                    listOf(CcAction("notify.grant", "Grant access"), CcAction("notify.restricted", "Blocked?")))
                !core.prefs.watchNotifications -> describe(id, "Notifications", "Watching notifications is switched off, sir.",
                    listOf(CcAction("notify.on", "Turn on")))
                latest == null -> describe(id, "Notifications", "Nothing waiting, sir.", listOf(CcAction("n.list", "Show all")))
                else -> describe(id, "Notifications", "${core.waitingNotifications} waiting. Latest from ${latest.sender ?: latest.app} on ${latest.app}" +
                    if (latest.sensitive) ", and it looks like a security code." else ".",
                    buildList {
                        if (NotificationCenter.canReply(latest)) add(CcAction("n.reply:${latest.id}", "Reply"))
                        add(CcAction("n.list", "Show all"))
                    })
            }
        }
    }

    private fun onAction(id: String) {
        val core = JarvisCore
        when {
            id == "confirm.yes" || id == "confirm.no" -> core.pendingConfirm?.let { core.confirm(it.confirmationId, id == "confirm.yes") }
                ?: core.assistant.stop()
            id == "advanced" -> startActivity(Intent(this, MainActivity::class.java))
            id == "pc.screenshot" -> core.command("desktop.screenshot", label = "Screenshot")
            id == "pc.status" -> core.command("system.status", label = "Status")
            id == "pc.reconnect" -> { core.reconnectNow(); core.assistant.stop() }
            id.startsWith("follow.") -> core.followAction(id)
            id.startsWith("timer.") || id.startsWith("claude.") -> phoneTool(id)
            id.startsWith("daily.") -> dailyTool(id)
            id == "photo.shoot" -> withLens { CameraDesk.action(id) }
            id.startsWith("photo.album:") -> chooseAlbum(id.substringAfter(':'))
            CAMERA_IDS.any(id::startsWith) -> CameraDesk.action(id)
            id == "shopping" -> shoppingList()
            id == "glasses.connect" -> lensConnect()
            id == "glasses.disconnect" -> { core.disconnectGlasses(); core.assistant.stop() }
            id == "vision.color" -> core.requestCapture("color.identify")
            id == "vision.describe" -> core.requestCapture("vision.describe")
            id == "vision.on" -> { core.prefs.visionAllowed = true; core.assistant.stop(); refresh() }
            id == "calendar.allow" -> ensure(listOf(Manifest.permission.READ_CALENDAR)) { core.assistant.stop(); refresh() }
            id == "briefing" -> core.briefing()
            id.startsWith("cal.remind:") -> {
                val parts = id.removePrefix("cal.remind:").split(':', limit = 2)
                val at = parts[0].toLong() - 15 * 60_000
                val rid = core.reminders.add(parts.getOrElse(1) { "Appointment" }, at, "reminder")
                ReminderAlarms.schedule(this, rid, at)
                val text = "I'll remind you at ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date(at))}" +
                    if (ReminderAlarms.exact(this)) ", sir." else ", timing may vary."
                core.assistant.local("Reminder", text, speakable(text), "reminders"); if (speakable(text)) core.say(text)
                refresh()
            }
            id == "r.list" -> { core.assistant.stop(); openTab("reminders") }
            id == "r.add" -> addReminderDialog()
            id.startsWith("r.snooze:") -> core.snoozeReminder(id.removePrefix("r.snooze:").toLong())
            id == "tab.memory" -> { core.assistant.stop(); openTab("memory") }
            id == "n.list" -> { core.assistant.stop(); openTab("notifications") }
            id.startsWith("n.read:") -> { NotificationCenter.markRead(listOf(id.removePrefix("n.read:"))); core.assistant.stop() }
            id.startsWith("n.reply:") -> replyTo(id.removePrefix("n.reply:"))
            id == "notify.choose" -> openTab("notifyApps")
            id == "notify.grant" -> notificationOnboarding()
            id == "notify.restricted" -> openAppInfo()
            id == "notify.on" -> { core.prefs.watchNotifications = true; core.assistant.stop(); refresh() }
        }
    }

    private fun onSwitch(page: String, id: String, on: Boolean) {
        val p = JarvisCore.prefs
        if (page == "notifyApps") {
            p.notifyApps = if (on) p.notifyApps + id else p.notifyApps - id
            NotificationCenter.preferencesChanged()
            refresh(); return
        }
        when (id) {
            "wake" -> if (!on) JarvisCore.setHandsFree(false) else ensure(backgroundPermissions()) {
                JarvisCore.setHandsFree(true); JarvisService.start(this)
            }
            "vision" -> { p.visionAllowed = on; if (!on) { JarvisCore.cancelColour(); CameraDesk.visionOff() } }
            "voice" -> { p.speakReplies = on; if (!on) JarvisCore.voice.stop() }
            "george" -> { p.pcVoice = on; JarvisCore.voice.stop(); JarvisCore.applyVoicePrefs() }
            "voiceFallback" -> { p.phoneVoiceFallback = on; JarvisCore.applyVoicePrefs() }
            "glassesTalk" -> if (!on) { p.glassesTalk = false; JarvisCore.applyGesturePrefs() }
                else ensure(backgroundPermissions()) { learnGesture(GestureBindings.Slot.TALK) }
            "shutter" -> if (!on) CameraDesk.stopShutter() else if (CameraDesk.photoGesture == null) learnGesture(GestureBindings.Slot.PHOTO)
                else ensure(backgroundPermissions()) { CameraDesk.startShutter(); refresh() }
            "notes" -> { p.watchNotifications = on; NotificationCenter.preferencesChanged(); if (on && !NotificationCenter.hasAccess(this)) notificationOnboarding() }
            "english" -> p.alwaysEnglish = on
            "alerts" -> p.proactiveAlerts = on
            "quiet" -> p.quietHoursOn = on
            "briefing" -> {
                p.briefingOn = on
                if (on && Build.VERSION.SDK_INT >= 33) ensure(listOf(Manifest.permission.POST_NOTIFICATIONS)) {}
                ReminderAlarms.scheduleBriefing(this)
            }
        }
        refresh()
    }

    private fun onRow(page: String, id: String) {
        if (id.startsWith("timer.") || id.startsWith("claude.")) { phoneTool(id); return }
        if (id == "daily") { openTab("daily"); return }
        if (id.startsWith("daily.")) { dailyTool(id); return }
        val p = JarvisCore.prefs
        when (id) {
            "shopping" -> shoppingList()
            "lensConnect" -> lensConnect()
            "desktop", "glasses", "advanced" -> startActivity(Intent(this, MainActivity::class.java))
            "displays" -> if (JarvisCore.pcConnected) { JarvisCore.refreshPcData(); toast("Asking the PC about its screens.") }
            "notifications" -> openTab("notifications")
            "reminders" -> openTab("reminders")
            "notifyApps" -> openTab("notifyApps")
            "calendar", "calendarAccess" -> if (!CalendarSource.granted(this)) ensure(listOf(Manifest.permission.READ_CALENDAR)) { refresh() }
                else openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            "keyTest" -> keyTest()
            "aim" -> openFraming(FramingPurpose.CHECK)
            "grant", "notifyAccess" -> notificationOnboarding()
            "restricted" -> openAppInfo()
            "add" -> addReminderDialog()
            "retention" -> choose("Keep notification history for", listOf(1, 3, 7, 14, 30).map { "$it ${if (it == 1) "day" else "days"}" to it }) {
                p.retentionDays = it; NotificationCenter.applyRetention(it); refresh()
            }
            "priority" -> priorityDialog()
            "quietTimes" -> pickTime("Quiet hours start", p.quietStart) { s -> p.quietStart = s; pickTime("Quiet hours end", p.quietEnd) { e -> p.quietEnd = e; refresh() } }
            "briefingTime" -> pickTime("Briefing time", p.briefingAt) { p.briefingAt = it; ReminderAlarms.scheduleBriefing(this); refresh() }
            "exact" -> if (Build.VERSION.SDK_INT >= 31 && !ReminderAlarms.exact(this))
                openSettings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", packageName, null))
            "englishVoice" -> runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
                .onFailure { toast("Open Settings → Text-to-speech and install an English (UK) voice.") }
        }
    }

    private fun onRowAction(page: String, row: String, id: String) {
        when (page) {
            "notifications" -> when (id) {
                "reply" -> replyTo(row)
                "read" -> NotificationCenter.markRead(listOf(row))
            }
            "reminders" -> row.removePrefix("r").toLongOrNull()?.let { rid ->
                if (id.startsWith("retime:")) {
                    val deadline = id.substringAfter(':').toLongOrNull() ?: return
                    choose("מתי להזכיר מהזמן הנוכחי?", listOf("בעוד 10 דקות" to 10, "בעוד חצי שעה" to 30,
                        "בעוד שעה" to 60, "בעוד שעתיים" to 120)) { minutes ->
                        if (JarvisCore.pendingConfirm == null) {
                            openTab("command")
                            JarvisCore.changeReminderFromList(rid, deadline, minutes)
                        }
                    }
                } else if (id == "done" || id == "delete") {
                    ReminderAlarms.cancel(this, rid)
                    if (id == "done") JarvisCore.reminders.setDone(rid) else JarvisCore.reminders.delete(rid)
                    refresh()
                }
            }
            "memory" -> if (id == "forget") row.removePrefix("m").toLongOrNull()?.let { mid ->
                // The PC asks for confirmation (memory.forget is gated) and the approval shows on the Command Center.
                openTab("command")
                JarvisCore.command("memory.forget", JSONObject().put("id", mid), "memory", "Forget")
            }
            "settings" -> if (id == "learnGesture") ensure(backgroundPermissions()) { learnGesture(GestureBindings.Slot.TALK) }
            else if (id == "learnPhoto") learnGesture(GestureBindings.Slot.PHOTO)
            else if (id == "unmapPhoto") { CameraDesk.bindings = CameraDesk.bindings.copy(photo = null); refresh() }
            else if (id == "voiceTest") {
                openTab("command")
                JarvisCore.voiceTest()
            } else if (id == "deleteHistory") AlertDialog.Builder(this, DIALOG)
                .setMessage("Delete every stored notification from this phone? This cannot be undone.")
                .setPositiveButton("Delete") { _, _ -> NotificationCenter.deleteHistory() }
                .setNegativeButton("Keep", null).show()
        }
    }

    private fun phoneTool(id: String) {
        val core = JarvisCore
        if (core.pendingConfirm != null) { openTab("command"); return }
        fun act(r: PhoneRequest) { openTab("command"); core.handlePhone(r) }
        fun launch(i: Intent) = runCatching { startActivity(i) }.isSuccess
        when (id) {
            "timer.open" -> {
                if (LocalTimer.remaining(this) > 0) { act(PhoneRequest.Remaining); return }
                val choices = listOf(30, 60, 180, 300, 600, 900, 1800)
                val names = choices.map { PhoneRequest.duration(it) } + listOf("זמן אחר…", "דרך אפליקציית השעון…")
                AlertDialog.Builder(this, DIALOG).setTitle("לכמה זמן?")
                    .setItems(names.toTypedArray()) { _, i ->
                        if (i < choices.size) act(PhoneRequest.Start(choices[i]))
                        else if (i == choices.size) editDaily("טיימר", "למשל 45 שניות, 8 דקות או חצי שעה", "") { t ->
                            val r = PhoneRequest.parse("טיימר $t") as? PhoneRequest.Start
                            if (r != null) act(r)
                            r != null
                        } else phoneTool("timer.clock")
                    }.setNegativeButton("ביטול", null).show()
            }
            "timer.cancel" -> act(PhoneRequest.Stop)
            "timer.exact" -> if (Build.VERSION.SDK_INT >= 31)
                openSettings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            "timer.notifications" -> {
                if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)
                    && !getPreferences(MODE_PRIVATE).getBoolean("timerNotificationPrompt",false)) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("timerNotificationPrompt",true).apply()
                    ensure(listOf(Manifest.permission.POST_NOTIFICATIONS)) {
                        toast("ההתראות אושרו. בחר שוב את משך הטיימר להפעלה.")
                        phoneTool("timer.open")
                    }
                    return
                }
                val nm = getSystemService(android.app.NotificationManager::class.java)
                val channel = nm.areNotificationsEnabled() && nm.getNotificationChannel(LocalTimer.CHANNEL)?.importance == 0
                val page = if (channel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS
                if (!launch(Intent(page).putExtra(Settings.EXTRA_APP_PACKAGE,packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID,LocalTimer.CHANNEL))) openAppInfo()
            }
            "timer.clock" -> if (!launch(Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, core.timerSuggestion).putExtra(AlarmClock.EXTRA_SKIP_UI,false)))
                toast("לא נמצאה אפליקציית שעון שתומכת בטיימר.")
            "claude.menu" -> {
                val pc = if (core.pcConnected) "שאלה דרך המחשב · נדרש אישור" else "שאלה דרך המחשב · מנותק"
                AlertDialog.Builder(this, DIALOG).setTitle("Claude")
                    .setItems(arrayOf("פתיחת האפליקציה בטלפון",pc,"בחירת עוזר ברירת המחדל בטלפון")) { _, i ->
                        when (i) {
                            0 -> phoneTool("claude.open")
                            1 -> if (!core.pcConnected) toast("יש לצמד ולחבר את המחשב לפני שליחת שאלה.")
                            else editDaily("שאלה לקלוד","השאלה תעבור למחשב המצומד. רק אחרי אישור נוסף היא תישלח לקלוד, בלי תמונות או היסטוריה.", "") { text ->
                                val valid = text.isNotBlank() && text.length <= 2000
                                if (valid) act(PhoneRequest.AskClaude(text.trim()))
                                valid
                            }
                            2 -> openSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                        }
                    }.setNegativeButton("סגור",null).show()
            }
            "claude.open" -> {
                val pkg = "com.anthropic.claude"
                if (packageManager.getLaunchIntentForPackage(pkg)?.let(::launch) != true)
                    AlertDialog.Builder(this, DIALOG).setTitle("אי אפשר לפתוח את Claude")
                        .setMessage("אפשר לבדוק אם האפליקציה הרשמית מותקנת. לא הועבר אליה מידע.")
                        .setPositiveButton("Google Play") { _, _ ->
                            if (!launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))))
                                toast("לא ניתן לפתוח את החנות.")
                        }.setNegativeButton("סגור", null).show()
            }
        }
    }

    private fun followSettings() {
        val core = JarvisCore
        val p = DailyMessageService.options(this)
        val blocked = p.getString("blocked","").orEmpty()
        val options = mutableListOf("הדגמה · בקשה לחלב","הדגמה · תוכן פרטי","הדגמה · שם קבוצה בעברית",
            "הדגמה · בקשה עקיפה", "מילים שלא מקריאים", "פירוש עקיף במחשב · " + if (p.getBoolean("localModel",false)) "פעיל" else "כבוי")
        if (packageName.endsWith(".daily")) {
            options += listOf("השם של אשתי בוואטסאפ","שם קבוצה להכרזה בלבד",
                "גישה להתראות · "+if (DailyMessageService.connected) "מחובר" else "לא מחובר","כיבוי ומחיקת השמות",
                if (p.getBoolean("groupMuted",false)) "הפעל הכרזות לקבוצה" else "השתק קבוצה בג׳רוויס")
        }
        fun demo(text: String, group: String? = null) {
            openTab("command")
            core.announceFollowup(MessageFollowup.describe(text, blocked),group,true)
        }
        fun field(key: String, title: String, help: String) {
            editDaily(title,help,p.getString(key,"").orEmpty()) { text ->
                if (text.length > (if (key == "blocked") 400 else 70)) false
                else {
                    core.clearFollowup()
                    DailyMessageService.resetAlerts()
                    p.edit().putString(key,text.trim()).apply { if (key == "group") remove("groupMuted") }.apply()
                    toast("נשמר בטלפון.")
                    true
                }
            }
        }
        AlertDialog.Builder(this,DIALOG).setTitle("על מה ההודעה?")
            .setItems(options.toTypedArray()) { _, i ->
                when (i) {
                    0 -> demo("תוכל להביא חלב?")
                    1 -> demo("חשוב ודחוף, תתקשר כשאתה יכול.")
                    2 -> demo("", if (MessageFollowup.privateTerm("משפחה",blocked)) "" else "משפחה")
                    3 -> demo("אם אתה עובר ליד הסופר, נגמר לנו החלב")
                    4 -> field("blocked","מילים פרטיות","הפרד בפסיקים. התאמה חלקית מספיקה כדי לא להקריא את ההודעה. אפשר לנסות עם המילה חלב.")
                    5 -> AlertDialog.Builder(this,DIALOG).setTitle("פירוש בקשות עקיפות")
                        .setMessage("רק אחרי ״על מה זה?״ יעברו למחשב המצומד מילות הקשר מתוך רשימה מוגבלת. שם המוצר מוחלף ב״מוצר״. המחשב משתמש במודל מקומי בלבד. אם יש ספק, התוכן נשאר חסוי.")
                        .setPositiveButton("הפעלה") { _, _ -> core.clearFollowup(); p.edit().putBoolean("localModel",true).apply() }
                        .setNegativeButton("כיבוי") { _, _ -> core.clearFollowup(); p.edit().putBoolean("localModel",false).apply() }.show()
                    6 -> field("contact","השם של אשתי","הקלד את השם בדיוק כפי שמופיע בהתראה אישית מוואטסאפ. השם הוא מסנן בלבד. צריך לאפשר בנפרד גישה להתראות.")
                    7 -> field("group","שם קבוצה","הקלד שם מדויק של קבוצה אחת. רק השם יוקרא, תוכן הקבוצה נשאר חסוי.")
                    8 -> AlertDialog.Builder(this,DIALOG).setTitle("גישה להתראות למכשיר הזה")
                        .setMessage("אנדרואיד מעניק גישה רחבה להתראות. ג׳רוויס דיילי מסנן לוואטסאפ ולשמות שהגדרת. הוא שומר תיאור קצר בזיכרון עד 90 שניות. אין היסטוריית הודעות. אפשר לבטל בכל עת בהגדרות.")
                        .setPositiveButton("הגדרות אנדרואיד") { _, _ -> openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
                        .setNegativeButton("ביטול",null).show()
                    9 -> {
                        core.clearFollowup()
                        DailyMessageService.resetAlerts()
                        p.edit().remove("groupMuted").remove("contact").remove("group").putBoolean("localModel",false).apply()
                        toast("המעקב כבוי. אפשר לבטל גם את הרשאת המערכת.")
                    }
                    10 -> {
                        val mute = !p.getBoolean("groupMuted",false)
                        core.clearFollowup()
                        DailyMessageService.resetAlerts()
                        p.edit().putBoolean("groupMuted",mute).apply()
                        toast(if (mute) "הקבוצה הושתקה בג׳רוויס" else "הכרזות הקבוצה הופעלו")
                    }
                }
            }.setNegativeButton("סגור",null).show()
    }

    private fun dailyTool(id: String) {
        val core = JarvisCore
        fun run(op: Op) { openTab("command"); core.dailyAction(Daily(op)) }
        when (id) {
            "daily.video" -> withLens { startActivity(Intent(this,GlassesVideoActivity::class.java)) }
            "daily.still" -> withLens {
                choose("מה לעשות עם התמונה?", listOf<Pair<String, PhotoAction?>>("צלם ואז שאל אותי" to null, "צלם ושמור בגלריה" to PhotoAction.Save,
                    "צלם וזהה צבע" to PhotoAction.Colour, "צלם ובקש תיאור מהמחשב" to PhotoAction.Describe)) { a -> openTab("command"); CameraDesk.flow.shoot(a) }
            }
            "daily.frame" -> choose("בדיקת כיוון", FramingPurpose.entries.map { (if (it == FramingPurpose.CHECK) "בדיקה בלבד" else "לפני ${it.he}") to it }) { openFraming(it) }
            "daily.albums" -> openAlbum(null, false)
            "daily.collect" -> if (CameraDesk.flow.collection != null) { openTab("command"); toast("כבר יש איסוף פעיל. הכפתורים במסך הבית.") } else withLens {
                editDaily("איסוף תמונות לאלבום", "כל תמונה תישמר באלבום בטלפון בלי לשאול. תן שם לאירוע.", CameraDesk.defaultName()) { name ->
                    val label = name.trim()
                    if (label.length !in 1..40) false else { openTab("command"); CameraDesk.collect(label); true }
                }
            }
            "daily.shutter" -> openTab("settings")
            "daily.follow" -> followSettings()
            "daily.colour" -> if (core.glasses is LensMooGlasses && core.glasses?.connected == true) {
                openTab("command")
                core.requestCapture("color.identify")
            } else lensConnect()
            "daily.sample" -> run(Op.SAMPLE)
            "daily.compare" -> run(Op.COMPARE)
            "daily.battery" -> run(Op.BATTERY)
            "daily.first" -> run(Op.FIRST)
            "daily.prev" -> run(Op.BACK)
            "daily.next" -> run(Op.NEXT)
            "daily.again" -> run(Op.AGAIN)
            "daily.scan" -> run(Op.SCAN)
            "daily.phone" -> if (!core.prefs.visionAllowed) toast("הראייה כבויה בהגדרות.") else {
                ensure(listOf(Manifest.permission.CAMERA)) {
                    retail.launch(ScanOptions().setBeepEnabled(false).setOrientationLocked(false)
                        .setDesiredBarcodeFormats(listOf("EAN_8", "EAN_13", "UPC_A"))
                        .setPrompt("כוון לברקוד שעל האריזה"))
                }
            }
            "daily.product" -> core.scanned?.let { productDialog(it) }
            "daily.price" -> editDaily("השוואת מחירים", "לדוגמה 500 גרם ב־12 מול 750 גרם ב־15. אפשר גם ליטרים או יחידות.", "") { value ->
                if (com.jarvis.glasses.assist.UnitPrice.compare(value) == null) false else {
                    openTab("command")
                    core.sendText("השווה מחירים $value")
                    true
                }
            }
            "daily.products" -> {
                val products = core.daily.products()
                val keys = products.keys().asSequence().toList()
                if (keys.isEmpty()) { toast("סרוק מוצר ושייך אותו לפריט ברשימה."); return }
                AlertDialog.Builder(this, DIALOG).setTitle("מוצרים שלמדתי")
                    .setItems(keys.map { "${products.getString(it)} · $it" }.toTypedArray()) { _, i ->
                        productDialog(keys[i])
                    }.show()
            }
            "daily.photo" -> editDaily("שמירת תמונה מהמשקפיים", "תמונה אחת נשמרת בטלפון. תן לה שם כדי לחזור אליה.", "") { key ->
                val label = Hebrew.normalize(key)
                if (label.length !in 1..64) false else {
                    openTab("command")
                    core.dailyAction(Daily(Op.PHOTO, label))
                    true
                }
            }
            "daily.note" -> editDaily("שמירת זיכרון", "כתוב משפט כמו ״חניתי בקומה שתיים״ או ״תזכור ששמתי את המטען במגירה״.", "") { text ->
                val task = Daily.parse(text)
                if (task == null || task.op !in setOf(Op.PARK,Op.NOTE)) false else {
                    openTab("command"); core.dailyAction(task); true
                }
            }
            "daily.edit" -> editDaily("טלפרומפטר באוזן", "עד 100 שורות של 300 תווים. שמירה מחליפה את התסריט ומחזירה להתחלה.",
                core.daily.cues.lines.joinToString("\n"), true) { text ->
                val sheet = CueSheet.from(text)
                if (sheet == null) false else {
                    core.daily.cues = sheet
                    core.dataChanged()
                    true
                }
            }
            "daily.journal" -> journal()
        }
    }

    /** Runs [task] when the glasses camera can be used, and otherwise says what is missing. */
    private fun withLens(task: () -> Unit) {
        val core = JarvisCore
        when {
            core.pendingConfirm != null -> openTab("command")
            !core.prefs.visionAllowed -> toast("הפעל ראייה בהגדרות כדי לצלם.")
            core.glasses !is LensMooGlasses || core.glasses?.connected != true -> { toast("חבר את המשקפיים ואז לחץ שוב."); lensConnect() }
            else -> task()
        }
    }

    override fun openFraming(purpose: FramingPurpose): Boolean { withLens { startActivity(FramingActivity.intent(this, purpose)) }; return true }
    override fun openAlbum(id: String?, present: Boolean): Boolean { startActivity(AlbumActivity.intent(this, id, present)); return true }

    /** The picture stays the one the button named, even if another arrives while the list is open. */
    private fun chooseAlbum(shot: String) {
        if (!CameraDesk.flow.keep(shot)) return toast("התמונה הזו כבר לא זמינה.")
        fun put(name: String) { if (!CameraDesk.flow.instruct(PhotoAction.Album(name), shot)) toast("התמונה הזו כבר לא זמינה.") }
        bg.execute {
            val names = runCatching { CameraDesk.albums.all().map { it.name } }.getOrDefault(emptyList())
            main.post {
                if (isDestroyed) return@post
                choose("לאיזה אלבום להוסיף?", listOf<Pair<String, String?>>("אלבום חדש" to null) + names.map { it to it }) { name ->
                    if (name != null) put(name) else editDaily("אלבום חדש", "שם של עד 40 תווים.", CameraDesk.defaultName()) { t ->
                        val label = t.trim()
                        if (label.length !in 1..40) false else { put(label); true }
                    }
                }
            }
        }
    }

    private fun editDaily(title: String, hint: String, initial: String, multiline: Boolean = false, save: (String) -> Boolean) {
        val field = EditText(this).apply {
            isSingleLine = !multiline
            minLines = if (multiline) 5 else 1
            maxLines = if (multiline) 10 else 1
            setText(initial)
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle(title).setMessage(hint)
            .setView(field).setNegativeButton("ביטול", null)
            .setPositiveButton(if (title.startsWith("שמירת תמונה")) "צלם ושמור" else if (title == "טיימר") "הפעל" else if (title == "שאלה לקלוד") "העבר למחשב" else if (title == "השוואת מחירים") "השווה" else "שמור", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (save(field.text.toString())) dialog.dismiss() else field.error = "בדוק את הנוסח או את אורך הטקסט."
        }
    }

    private fun journal() {
        val core = JarvisCore
        val all = core.daily.memories()
        if (all.isEmpty()) { toast("עוד אין זיכרונות. אפשר לשמור תמונה או פתק."); return }
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.UK)
        val lines = all.map { "${it.key} · ${fmt.format(java.util.Date(it.at))}\n${it.detail}" }
        AlertDialog.Builder(this, DIALOG).setTitle("הזיכרונות שלי")
            .setItems(lines.toTypedArray()) { _, i ->
                val item = all[i]
                AlertDialog.Builder(this, DIALOG).setTitle(item.key).setMessage(lines[i])
                    .setPositiveButton("הצג והקרא") { _, _ -> openTab("command"); core.showMemory(item) }
                    .setNegativeButton("סגור", null)
                    .setNeutralButton("מחק") { _, _ ->
                        AlertDialog.Builder(this, DIALOG).setTitle("למחוק את הזיכרון מהמכשיר?")
                            .setMessage(lines[i]).setNegativeButton("ביטול", null)
                            .setPositiveButton("מחק") { _, _ ->
                                bg.execute {
                                    val ok = runCatching { core.daily.remove(item) }.isSuccess
                                    main.post {
                                        core.dataChanged()
                                        if (!isDestroyed) toast(if (ok) "הזיכרון נמחק." else "המחיקה נכשלה.")
                                    }
                                }
                            }.show()
                    }.show()
            }.show()
    }

    private fun productDialog(code: String) {
        val core = JarvisCore
        val known = core.daily.product(code)
        val list = core.prefs.shopping
        if (known == null) {
            val names = list.items.keys.toList()
            if (names.isEmpty()) {
                toast("הוסף מוצר לרשימה וסרוק שוב.")
                shoppingList()
                return
            }
            AlertDialog.Builder(this, DIALOG).setTitle("לאיזה מוצר לשייך את הברקוד?\n$code")
                .setItems(names.toTypedArray()) { _, i ->
                    core.daily.link(code, names[i])
                    core.dataChanged()
                    productDialog(code)
                }.setNegativeButton("ביטול", null).show()
            return
        }
        val status = when (known) {
            in list.pending -> "להוסיף לעגלה ולסמן ברשימה?"
            in list.items -> "כבר סומן בעגלה."
            else -> "המוצר לא נמצא ברשימה הנוכחית."
        }
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle(known).setMessage("$code\n$status")
            .setNegativeButton("סגור", null)
            .setNeutralButton("הסר שיוך") { _, _ ->
                AlertDialog.Builder(this, DIALOG).setTitle("להסיר את השיוך ל־$known?")
                    .setNegativeButton("ביטול", null).setPositiveButton("הסר") { _, _ ->
                        core.daily.link(code, null); core.dataChanged()
                    }.show()
            }
        if (known in list.pending) dialog.setPositiveButton("סמן בעגלה") { _, _ ->
            val next = Products.confirm(core.prefs.shopping, known)
            if (next == null || core.daily.product(code) != known) toast("הרשימה השתנתה. בדוק שוב.")
            else {
                core.prefs.shopping = next
                core.dataChanged()
                openTab("command")
                core.sendText("מה נשאר לקנות?")
            }
        }
        dialog.show()
    }

    private fun shoppingList() {
        val prefs = JarvisCore.prefs
        val snapshot = prefs.shopping
        val names = snapshot.items.keys.toTypedArray()
        val checks = snapshot.items.values.toBooleanArray()
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle("רשימת קניות")
        if (names.isEmpty()) dialog.setMessage("לחץ על עריכה או אמור ״תוסיף חלב לרשימת הקניות״.")
        else dialog.setMultiChoiceItems(names, checks) { _, index, checked ->
            prefs.shopping = prefs.shopping.mark(names[index], checked)
            JarvisCore.dataChanged()
        }
        dialog.setPositiveButton("סיום", null).setNeutralButton("עריכה") { _, _ -> editShopping() }.show()
    }

    private fun editShopping() {
        val prefs = JarvisCore.prefs
        val snapshot = prefs.shopping
        val field = EditText(this).apply {
            minLines = 4
            maxLines = 9
            setText(snapshot.items.keys.joinToString("\n"))
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle("מוצר אחד בכל שורה")
            .setMessage("השמירה תחליף את הרשימה. מוצרים שלא שונו ישמרו את הסימון שלהם.")
            .setView(field).setPositiveButton("שמירה", null).setNegativeButton("ביטול", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (prefs.shopping != snapshot) {
                toast("הרשימה השתנתה. פתח את העריכה מחדש.")
                return@setOnClickListener
            }
            val next = snapshot.edit(field.text.toString())
            if (next == null) {
                field.error = "עד 80 מוצרים, עד 64 תווים לשם."
                return@setOnClickListener
            }
            prefs.shopping = next
            JarvisCore.dataChanged()
            dialog.dismiss()
            shoppingList()
        }
    }

    @SuppressLint("MissingPermission")
    private fun lensConnect() {
        val core = JarvisCore
        val connected = core.glasses as? LensMooGlasses
        if (connected?.connected == true) {
            AlertDialog.Builder(this, DIALOG).setTitle(connected.displayName)
                .setMessage("כוון למרכז פריט אחד. בדיקת הצבע מתבצעת בטלפון.")
                .setPositiveButton("איזה צבע זה?") { _, _ ->
                    openTab("command")
                    if (core.glasses === connected && connected.connected) core.requestCapture("color.identify")
                    else toast("Reconnect your glasses.")
                }
                .setNegativeButton("ניתוק") { _, _ -> core.disconnectGlasses() }
                .setNeutralButton("סגור", null).show()
            return
        }
        val permissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
        ensure(permissions) {
            val devices = runCatching {
                getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                    .map { it to (it.name ?: "Bluetooth device") }.sortedBy { it.second }
            }.getOrDefault(emptyList())
            if (devices.isEmpty()) return@ensure toast("Turn on Bluetooth and pair the glasses first.")
            AlertDialog.Builder(this, DIALOG).setTitle("בחר את משקפי LensMoo")
                .setItems(devices.map { it.second }.toTypedArray()) { _, index ->
                    val (device, name) = devices[index]
                    lensOwner(device, name)
                }.show()
        }
    }

    private fun lensOwner(device: BluetoothDevice, name: String) {
        val field = EditText(this).apply {
            hint = "Owner ID"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle(name)
            .setMessage("סגור את LensMoo ואת Lens Lab. המזהה המאומת נשמר בזיכרון לחיבור הנוכחי בלבד. החיבור מסנכרן את שעון המשקפיים.")
            .setView(field).setPositiveButton("חיבור", null).setNegativeButton("ביטול", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { field.text.clear() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val id = field.text.toString().trim()
            if (!LensMooProtocol.looksLikeAccountId(id)) {
                field.error = "נדרש Owner ID מאומת באורך 32 תווים."
                return@setOnClickListener
            }
            dialog.dismiss()
            JarvisService.start(this)
            JarvisCore.connectGlasses { LensMooGlasses.bluetooth(device, id) }
            refresh()
        }
    }

    // ------------------------------------------------------------------------- glasses gestures
    /** Learns one gesture for one action. Nothing changes and nothing is photographed if no tap arrives. */
    private fun learnGesture(slot: GestureBindings.Slot) {
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle("בחירת מחווה ל${slot.he}")
            .setMessage("עצור מוזיקה והקש או החלק פעם אחת על המשקפיים. הלימוד לא מצלם ולא מקשיב." +
                if (slot == GestureBindings.Slot.PHOTO) "\n\nכפתור הצילום הפיזי שומר תמונה במשקפיים עצמם, וייתכן שהוא לא יזוהה כאן." else "")
            .setNegativeButton("ביטול") { _, _ -> JarvisCore.stopLearningGesture() }
            .setOnCancelListener { JarvisCore.stopLearningGesture() }
            .show()
        JarvisCore.learnGesture { g ->
            if (dialog.isShowing) dialog.dismiss()
            if (g == null) toast("לא התקבלה לחיצה. עצור את המוזיקה ונסה שוב.")
            else when (val change = CameraDesk.bindings.bind(slot, g)) {
                is GestureBindings.Change.Ok -> bound(slot, g, change.next)
                is GestureBindings.Change.Conflict -> if (!isDestroyed) AlertDialog.Builder(this, DIALOG).setTitle("המחווה כבר בשימוש")
                    .setMessage("${g.label()} משמשת עכשיו ל${change.with.he}. להעביר אותה ל${slot.he}? ${change.with.he} יישאר בלי מחווה.")
                    .setPositiveButton("העבר") { _, _ ->
                        (CameraDesk.bindings.bind(slot, g, replace = true) as? GestureBindings.Change.Ok)?.let { bound(slot, g, it.next) }
                    }.setNegativeButton("השאר", null).show()
            }
            refresh()
        }
    }

    private fun bound(slot: GestureBindings.Slot, g: Gesture, next: GestureBindings) {
        if (slot == GestureBindings.Slot.TALK) JarvisCore.prefs.glassesTalk = true
        CameraDesk.bindings = next
        if (slot == GestureBindings.Slot.TALK) JarvisService.start(this)   // keeps taps and the microphone working with the screen off
        toast(if (slot == GestureBindings.Slot.TALK) "${g.label()} מפעילה עכשיו פקודה קולית." else "${g.label()} נשמרה לצילום. הפעל צילום בלחיצה כשתרצה.")
        refresh()
    }

    /** Shows each key as it arrives. No picture, no microphone, nothing stored. */
    private fun keyTest() {
        val dialog = AlertDialog.Builder(this, DIALOG).setTitle("בדיקת לחיצות")
            .setMessage(if (JarvisCore.musicPlaying) "עצור מוזיקה ופתח את הבדיקה שוב." else "לחץ על המשקפיים. הבדיקה לא מצלמת ולא מקשיבה.\n\nעדיין לא התקבלה לחיצה.")
            .setPositiveButton("סיום", null).create()
        var count = 0
        dialog.setOnDismissListener { JarvisCore.keyTest = null; refresh() }
        dialog.show()
        JarvisCore.keyTest = { g, from ->
            val use = GestureBindings.Slot.entries.firstOrNull { CameraDesk.bindings.get(it) == g }?.he ?: "לא מוגדרת"
            dialog.setMessage("לחיצה ${++count}: ${g.label()}\nמקור: $from\nפעולה: $use\n\nלא צולם דבר.")
        }
    }

    // ------------------------------------------------------------------------- notifications
    private fun notificationOnboarding() {
        if (!CcModel.hasNotificationHub) return
        AlertDialog.Builder(this, DIALOG).setTitle("Notification access")
            .setMessage("JARVIS reads notifications only from the apps you select (WhatsApp, Gmail, Outlook, Google Calendar). " +
                "Selected messages are stored locally. Detected codes are skipped. Detection is imperfect. No notification content goes to AI or the PC.\n\n" +
                "1. Tap Open settings and switch JARVIS on.\n" +
                "2. If the switch is greyed out (\"restricted setting\"), tap App info, then ⋮ → Allow restricted settings, and try again.")
            .setPositiveButton("Open settings") { _, _ -> runCatching { startActivity(NotificationCenter.accessIntent(this)) }
                .onFailure { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) } }
            .setNeutralButton("App info") { _, _ -> openAppInfo() }
            .setNegativeButton("Not now", null).show()
    }

    private fun openAppInfo() = openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

    private fun openSettings(action: String, data: Uri? = null) {
        runCatching { startActivity(Intent(action).apply { if (data != null) setData(data) }) }.onFailure { toast("מסך ההגדרות לא זמין במכשיר הזה.") }
    }

    /** Reply flow: write the text, then confirm the exact text and recipient, then send through RemoteInput. */
    private fun replyTo(itemId: String) {
        bg.execute {
            val item = NotificationCenter.repo.get(itemId)
            main.post {
                val binding = item?.let { NotificationCenter.ticket(it) }
                if (item == null || binding == null) {
                    JarvisCore.assistant.failed("${item?.app ?: "The app"} no longer offers a reply for this message. Reply in the app itself.")
                    return@post
                }
                val field = EditText(this).apply {
                    hint = "Write your reply"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; setPadding(48, 32, 48, 32)
                }
                AlertDialog.Builder(this, DIALOG).setTitle(item.destination())
                    .setMessage(if (item.sensitive) "(message hidden)" else item.text.take(300))
                    .setView(field)
                    .setPositiveButton("Next") { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() }?.let { confirmReply(item, it, binding) } }
                    .setNegativeButton("ביטול", null).show()
            }
        }
    }

    private fun confirmReply(item: NotificationItem, text: String, binding: Any) {
        AlertDialog.Builder(this, DIALOG).setTitle("Send this reply?")
            .setMessage("${item.app}\n${item.destination()}\n\n\"$text\"")
            .setPositiveButton("Send") { _, _ ->
                JarvisCore.assistant.working("notifications", "Reply in ${item.conversation ?: item.title}")
                if (!NotificationCenter.sendReply(this, item, text, binding)) {
                    JarvisCore.assistant.failed("${item.app} no longer accepts a reply from this notification. Nothing was sent.")
                    return@setPositiveButton
                }
                NotificationCenter.markRead(listOf(item.id))
                ReplyTracker.expect(item, text) { shown ->
                    val msg = if (shown) "${item.app} shows your reply in ${item.conversation ?: item.title}, sir."
                    else "I handed the reply to ${item.app}, but it hasn't confirmed it. Worth a glance in the app."
                    if (shown) JarvisCore.assistant.local("Reply", msg, speakable(msg), "notifications")
                    else JarvisCore.assistant.failed(msg)
                    if (speakable(msg)) JarvisCore.say(msg)
                }
            }
            .setNegativeButton("Don't send", null).show()
    }

    // ------------------------------------------------------------------------------- dialogs
    private fun addReminderDialog() {
        val field = EditText(this).apply { hint = "What should I remind you about?"; setPadding(48, 32, 48, 32) }
        AlertDialog.Builder(this, DIALOG).setTitle("New reminder").setView(field)
            .setPositiveButton("When…") { _, _ ->
                val title = field.text.toString().trim().ifEmpty { return@setPositiveButton }
                val now = System.currentTimeMillis()
                choose("Remind me", listOf("In 10 minutes" to now + 600_000, "In 1 hour" to now + 3_600_000,
                    "Pick a time…" to -1L, "No time (task)" to 0L)) { at ->
                    when (at) {
                        -1L -> pickTime("Time", (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) + 1) * 60 % 1440) { m ->
                            val c = java.util.Calendar.getInstance().apply {
                                set(java.util.Calendar.HOUR_OF_DAY, m / 60); set(java.util.Calendar.MINUTE, m % 60); set(java.util.Calendar.SECOND, 0)
                                if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
                            }
                            saveReminder(title, c.timeInMillis)
                        }
                        0L -> saveReminder(title, null)
                        else -> saveReminder(title, at)
                    }
                }
            }
            .setNegativeButton("ביטול", null).show()
    }

    private fun saveReminder(title: String, at: Long?) {
        val id = JarvisCore.reminders.add(title, at, if (at == null) "task" else "reminder")
        if (at != null) {
            ReminderAlarms.schedule(this, id, at)
            if (Build.VERSION.SDK_INT >= 33) ensure(listOf(Manifest.permission.POST_NOTIFICATIONS)) {}
        }
        toast(if (at == null) "Task added." else if (!ReminderAlarms.canPost(this)) "Saved. Enable phone notifications for alerts." else "Reminder set for ${CcModel.when_(at).lowercase()}" + if (ReminderAlarms.exact(this)) "." else " (timing may vary).")
        JarvisCore.dataChanged()
    }

    private fun priorityDialog() {
        val field = EditText(this).apply {
            setText(JarvisCore.prefs.priorityContacts.joinToString("\n")); hint = "One name per line, as it appears in notifications"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 3; setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this, DIALOG).setTitle("Priority contacts").setView(field)
            .setPositiveButton("שמירה") { _, _ -> JarvisCore.prefs.priorityContacts = field.text.toString().split('\n', ','); refresh() }
            .setNegativeButton("ביטול", null).show()
    }

    private fun <T> choose(title: String, options: List<Pair<String, T>>, then: (T) -> Unit) {
        AlertDialog.Builder(this, DIALOG).setTitle(title).setItems(options.map { it.first }.toTypedArray()) { _, i -> then(options[i].second) }
            .setNegativeButton("ביטול", null).show()
    }

    private fun pickTime(title: String, minutes: Int, then: (Int) -> Unit) {
        TimePickerDialog(this, DIALOG, { _, h, m -> then(h * 60 + m) }, minutes / 60, minutes % 60, true).apply { setTitle(title) }.show()
    }

    // ------------------------------------------------------------------------- JarvisCore.Ui
    override fun onStateChanged() = refresh()

    override fun onConfirmRequest(req: Incoming.ConfirmRequest) { js("JarvisCC.closeTyping()"); openTab("command") }

    override fun onImage(jpeg: ByteArray) {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        val view = android.widget.ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true }
        AlertDialog.Builder(this, DIALOG).setView(view).setPositiveButton("סגור", null).show()
    }

    override fun requestPhoneCamera(req: Incoming.CaptureRequest): Boolean {
        pendingCapture = req
        ensure(listOf(Manifest.permission.CAMERA)) {
            val file = File(cacheDir, "captures").apply { mkdirs() }.resolve("capture.jpg")
            photoUri = FileProvider.getUriForFile(this, "$packageName.files", file)
            takePicture.launch(photoUri!!)
        }
        return true
    }

    // ------------------------------------------------------------------------------- helpers
    private fun backgroundPermissions() = listOf(Manifest.permission.RECORD_AUDIO) +
        if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun ensure(perms: List<String>, then: () -> Unit) {
        val missing = perms.filter { !granted(it) }
        if (missing.isEmpty()) then() else { afterPermission = then; permissions.launch(missing.toTypedArray()) }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        private const val ORIGIN = "https://appassets.androidplatform.net"
        private val CAMERA_IDS = listOf("photo.", "album.", "shutter.", "tv.")
        private val NAV_TABS = setOf("command", "daily", "conversations", "memory", "workspace", "settings")
        private val DIALOG = android.R.style.Theme_DeviceDefault_Dialog_Alert
    }
}
