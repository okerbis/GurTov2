package com.jarvis.glasses.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.*
import android.widget.*
import com.jarvis.glasses.camera.*
import com.jarvis.glasses.camera.Target
import com.jarvis.glasses.core.Haptic
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.vision.LensPreview
import com.jarvis.glasses.vision.TargetReader

/**
 * Optional framing check: the live picture, where its middle is, and where the colour sample is taken. Shapes and
 * words carry the meaning, never colour alone. Nothing is stored or sent, and leaving the screen stops the camera.
 */
class FramingActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var purpose: FramingPurpose
    private lateinit var picture: PictureView
    private lateinit var state: TextView
    private lateinit var time: TextView
    private lateinit var go: Button
    private lateinit var aimButton: Button
    private var session: FramingSession? = null
    private var guide = FramingGuide()
    @Volatile private var running = false
    private var worker: Thread? = null
    private var approvedAt = 0L
    private var asked = false
    private var marking = false
    private var lastState: FramingGuide.State? = null
    private var visible = false
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun now() = SystemClock.elapsedRealtime()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        JarvisCore.init(this)
        purpose = runCatching { FramingPurpose.valueOf(intent.getStringExtra(PURPOSE)!!) }.getOrDefault(FramingPurpose.CHECK)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.rgb(4, 13, 25))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnApplyWindowInsetsListener { v, w ->
                @Suppress("DEPRECATION") v.setPadding(dp(14), w.systemWindowInsetTop + dp(6), dp(14), w.systemWindowInsetBottom + dp(6)); w
            }
        }
        fun label(size: Float, bold: Boolean = false) = TextView(this).apply {
            textSize = size; gravity = Gravity.CENTER; setTextColor(Color.WHITE); if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(label(20f, true).apply { text = if (purpose == FramingPurpose.CHECK) purpose.he else "בדיקת כיוון לפני ${purpose.he}" })
        time = label(14f); box.addView(time)
        picture = PictureView(this).apply { setOnTouchListener { v, e -> if (e.action == MotionEvent.ACTION_UP) { v.performClick(); marked(e.x, e.y) }; true } }
        box.addView(picture, LinearLayout.LayoutParams(-1, 0, 1f))
        state = label(19f, true).apply { minLines = 2; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }
        box.addView(state)
        fun button(name: String, action: () -> Unit) = Button(this).apply { text = name; textSize = 16f; minHeight = dp(50); setOnClickListener { action() } }
        fun row(vararg b: Button) = box.addView(LinearLayout(this).apply { b.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) } })
        go = button(if (purpose == FramingPurpose.CHECK) "סיום" else "✓ מוכן, המשך ל${purpose.he}") { if (purpose == FramingPurpose.CHECK) stop("") else confirm() }
        row(go)
        row(button("↻ נסה שוב") { retry() }, button("🎤 דבר") { listen() }, button("✕ בטל") { stop("בדיקת הכיוון בוטלה") })
        aimButton = button("") { aimMenu() }
        row(aimButton)
        showAim()
        setContentView(box)
    }

    override fun onStart() { super.onStart(); visible = true; JarvisCore.localAnswers = ::heard; JarvisCore.onPcApproval = { session?.close("הגיעה בקשת אישור מהמחשב"); halt() }; begin() }
    override fun onStop() {
        visible = false
        JarvisCore.localAnswers = null; JarvisCore.onPcApproval = null
        session?.close(""); halt(); main.removeCallbacksAndMessages(null)
        if (!isChangingConfigurations && !isFinishing) finish()
        super.onStop()
    }

    private fun begin() {
        if (running || worker?.isAlive == true) return
        val reserved = JarvisCore.reserveLens(CameraLease.Use.FRAMING)
        if (reserved == null) { state.text = JarvisCore.cameraRefusal(); go.isEnabled = false; return }
        val (lens, ticket) = reserved
        val s = FramingSession(purpose, now())
        session = s; asked = false; lastState = null; approvedAt = 0
        guide = FramingGuide(if (purpose == FramingPurpose.COLOUR || purpose == FramingPurpose.CHECK) JarvisCore.aim else Aim.CENTRE)
        go.isEnabled = true
        state.text = "מחכה לתמונה מהמשקפיים"
        running = true
        var shownAt = 0L
        worker = Thread({
            val failed = try {
                LensPreview.run(lens, { running && lens.connected && JarvisCore.prefs.visionAllowed }) { frame ->
                    val at = now()
                    if (at - shownAt < 120) return@run
                    shownAt = at
                    val y = frame.luminance()
                    val targets = TargetReader.find(y, frame.width, frame.height)
                    val light = TargetReader.brightness(y)
                    val bitmap = Bitmap.createBitmap(frame.pixels(), frame.width, frame.height, Bitmap.Config.ARGB_8888)
                    main.post { if (session === s && s.open) shown(bitmap, targets, light) }
                }
                false
            } catch (_: Exception) { true } finally { ticket.release() }
            main.post { ended(s, failed) }
        }, "Framing").apply { start() }
        tick()
    }

    private fun tick() {
        val s = session ?: return
        if (s.expired(now())) { halt(); return }
        guide.tick(now())?.let(::cue)
        time.text = "נותרו ${s.secondsLeft(now())} שניות. שום דבר לא נשמר ולא נשלח."
        showState()
        main.postDelayed(::tick, 250)
    }

    private fun shown(bitmap: Bitmap, targets: List<Target>, light: Int) {
        picture.show(bitmap, targets, guide0Aim())
        guide.frame(now(), targets, light)?.let(::cue)
        showState()
    }
    private fun guide0Aim() = if (purpose == FramingPurpose.PHOTO || purpose == FramingPurpose.VIDEO || purpose == FramingPurpose.SCAN) Aim.CENTRE else JarvisCore.aim

    private fun showState() {
        if (marking) return
        val v = guide.view
        // Without a printed code this screen cannot know what the target is, and says so.
        state.text = when (v.state) {
            FramingGuide.State.CENTRED -> "◎ ${v.text}"
            FramingGuide.State.OFF_CENTRE -> "➤ ${v.text}"
            FramingGuide.State.SEARCHING, FramingGuide.State.MISSING -> "○ אין קוד מודפס בתמונה. לחפץ אחר, הסתכל בתמונה ואשר בעצמך"
            else -> "△ ${v.text}"
        }
        if (v.state != lastState) {
            if (v.state == FramingGuide.State.CENTRED) Haptic.READY.play(this) else if (lastState == FramingGuide.State.CENTRED) Haptic.FAILED.play(this)
            lastState = v.state
        }
    }

    private fun cue(text: String) {
        if (JarvisCore.pendingConfirm != null) return
        val ask = guide.view.state == FramingGuide.State.CENTRED && purpose != FramingPurpose.CHECK && !asked
        if (JarvisCore.speech.engineBusy && !ask) return
        if (ask) asked = true
        JarvisCore.sayHebrew(if (ask) "$text. להמשיך ל${purpose.he}?" else text, listen = ask && mic())
    }

    private fun mic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun listen() { if (mic()) JarvisCore.pushToTalk() else Toast.makeText(this, "אין הרשאת מיקרופון. אפשר להשתמש בכפתורים.", Toast.LENGTH_LONG).show() }

    /** Only the exact words of this screen are used here. Everything else is left alone while the check is open. */
    private fun heard(text: String): Boolean {
        when (FramingSession.parse(text)) {
            FramingSession.Say.CONFIRM -> if (purpose == FramingPurpose.CHECK) stop("") else confirm()
            FramingSession.Say.RETRY -> retry()
            FramingSession.Say.CANCEL -> stop("בדיקת הכיוון בוטלה")
            null -> JarvisCore.sayHebrew("אפשר לומר מאשר, נסה שוב או בטל")
        }
        return true
    }

    private fun confirm() {
        val s = session ?: return
        when (s.confirm(now(), guide.fresh(now()), JarvisCore.pendingConfirm != null)) {
            FramingSession.Result.GO -> { approvedAt = now(); go.isEnabled = false; state.text = "מכין את המצלמה"; halt() }
            FramingSession.Result.STALE -> JarvisCore.sayHebrew("התמונה לא עדכנית. חכה לתמונה חדשה ונסה שוב")
            FramingSession.Result.CLOSED -> halt()
        }
    }

    private fun retry() { asked = false; if (session?.open == true) { guide = FramingGuide(guide0Aim()); lastState = null } else begin() }
    private fun stop(why: String) { session?.close(why); halt(); finish() }
    private fun halt() { running = false }

    /** Runs after the camera was released, so the capture that follows can reserve it. */
    private fun ended(s: FramingSession, failed: Boolean) {
        running = false; worker = null
        if (session !== s || !visible || isFinishing) return
        if (approvedAt > 0) {
            val core = JarvisCore
            if (now() - approvedAt <= HANDOVER_MS && !failed && core.pendingConfirm == null && core.prefs.visionAllowed && core.glasses?.connected == true) {
                finish()
                if (purpose == FramingPurpose.VIDEO) startActivity(Intent(this, GlassesVideoActivity::class.java).putExtra(GlassesVideoActivity.START, true))
                else core.afterFraming(purpose)
                return
            }
            approvedAt = 0
            state.text = "עבר יותר מדי זמן מאז האישור, ולכן לא צולם דבר. נסה שוב."
        } else state.text = when {
            !JarvisCore.prefs.visionAllowed -> "הראייה כובתה בהגדרות"
            failed || JarvisCore.glasses?.connected != true -> "השידור מהמשקפיים נעצר. בדוק את החיבור ונסה שוב"
            s.reason.isNotEmpty() -> s.reason
            else -> "הבדיקה הסתיימה"
        }
        s.close(""); go.isEnabled = purpose == FramingPurpose.CHECK
        picture.clear()
    }

    // ------------------------------------------------------------------------------------ calibration
    private fun showAim() {
        aimButton.text = when { JarvisCore.prefs.aimAt == null -> "כיול לזיהוי צבע: לא הוגדר"; JarvisCore.prefs.aimOn -> "כיול לזיהוי צבע: פועל"; else -> "כיול לזיהוי צבע: כבוי" }
    }

    private fun aimMenu() {
        val p = JarvisCore.prefs
        val options = buildList<Pair<String, () -> Unit>> {
            add("סימון המקום שאליו אני מסתכל" to { marking = true; state.text = "הסתכל על נקודה קבועה, ואז געת בה בתמונה" })
            if (p.aimAt != null) {
                add((if (p.aimOn) "כיבוי הכיול" else "הפעלת הכיול") to { JarvisCore.setAim(null, !p.aimOn) })
                add("איפוס הכיול" to { JarvisCore.setAim(null, false, reset = true) })
            }
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("כיול לזיהוי צבע והשוואה. המרחק משפיע, לכן בדוק מקרוב ומרחוק.")
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second(); guide = FramingGuide(guide0Aim()); showAim() }
            .setNegativeButton("סגור", null).show()
    }

    private fun marked(x: Float, y: Float) {
        if (!marking) return
        val a = picture.map()?.aimAt(x, y) ?: return
        marking = false
        JarvisCore.setAim(a, true); guide = FramingGuide(guide0Aim()); showAim()
        JarvisCore.sayHebrew("הכיול נשמר בטלפון")
    }

    /** Whole frame in the middle, a cross at its centre, a dashed square where colour is sampled, circles on codes. */
    internal class PictureView(context: Context) : View(context) {
        private var bitmap: Bitmap? = null
        private var targets = emptyList<Target>()
        private var aim = Aim.CENTRE
        private val d = resources.displayMetrics.density
        private fun pen(width: Float, dash: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = width * d; if (dash) pathEffect = DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f)
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; color = Color.WHITE; textAlign = Paint.Align.CENTER; setShadowLayer(3 * d, 0f, 0f, Color.BLACK) }

        init { contentDescription = "תמונה חיה מהמשקפיים"; setLayerType(LAYER_TYPE_SOFTWARE, null) }
        fun show(b: Bitmap, t: List<Target>, a: Aim) { bitmap = b; targets = t; aim = a; invalidate() }
        fun clear() { bitmap = null; targets = emptyList(); invalidate() }
        fun map(): PictureMap? = bitmap?.let { if (width > 0 && height > 0) PictureMap(it.width, it.height, width, height) else null }

        override fun onDraw(c: Canvas) {
            val b = bitmap ?: return
            val m = map() ?: return
            c.drawBitmap(b, null, RectF(m.left, m.top, m.left + m.width, m.top + m.height), null)
            fun twice(draw: (Paint) -> Unit, dash: Boolean) { draw(pen(5f).apply { color = Color.BLACK }); draw(pen(2f, dash).apply { color = Color.WHITE }) }
            twice({ c.drawRect(m.left, m.top, m.left + m.width, m.top + m.height, it) }, false)
            val (cx, cy) = m.toView(.5f, .5f)
            twice({ c.drawLine(cx - 14 * d, cy, cx + 14 * d, cy, it); c.drawLine(cx, cy - 14 * d, cx, cy + 14 * d, it) }, false)
            c.drawText("מרכז", cx, cy - 18 * d, text)
            val (l, t) = m.toView(.45f + aim.x, .45f + aim.y); val (r, bottom) = m.toView(.55f + aim.x, .55f + aim.y)
            twice({ c.drawRect(l, t, r, bottom, it) }, true)
            c.drawText("אזור הדגימה", (l + r) / 2, bottom + 16 * d, text)
            for (x in targets) {
                val (tx, ty) = m.toView(x.x, x.y)
                twice({ c.drawCircle(tx, ty, 22 * d, it) }, false)
                c.drawText("קוד", tx, ty + 5 * d, text)
            }
        }
    }

    companion object {
        const val PURPOSE = "purpose"
        private const val HANDOVER_MS = 6_000L
        internal fun intent(c: Context, p: FramingPurpose) = Intent(c, FramingActivity::class.java).putExtra(PURPOSE, p.name)
    }
}
