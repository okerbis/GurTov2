package com.jarvis.glasses.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*

class LensFrameActivity : Activity() {
    private lateinit var image: LensFrameView
    private lateinit var status: TextView
    private lateinit var color: TextView
    private lateinit var help: TextView
    private lateinit var single: Button
    private lateinit var live: Button
    private lateinit var freeze: Button
    private lateinit var zoom: Button
    private lateinit var clear: Button
    private lateinit var again: Button
    private var tts: TextToSpeech? = null
    private var ready = false
    private var speech = ""
    private val cyan = 0xff74defe.toInt()
    private fun dp(size: Int) = (resources.displayMetrics.density * size).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val page = ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
            setBackgroundColor(0xff091422.toInt())
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(30))
        }
        page.addView(panel)
        setContentView(page)
        fun label(value: String, size: Float, tint: Int = Color.WHITE) = TextView(this).apply {
            text = value; textSize = size; setTextColor(tint)
            setPadding(0, dp(5), 0, dp(6))
            panel.addView(this, -1, -2)
        }
        fun button(title: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
            text = title; textSize = 17f; isAllCaps = false
            background = GradientDrawable().apply { setColor(if (primary) cyan else 0xff243750.toInt()); cornerRadius = dp(14).toFloat() }
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            setOnClickListener { click() }
            panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        }
        label("JARVIS     /     LAB 06", 14f, cyan).gravity = Gravity.END
        label("הגדלה וזיהוי צבעים", 24f)
        status = label("", 16f, cyan)
        image = LensFrameView(this).apply {
            setBackgroundColor(Color.BLACK)
            contentDescription = "תמונה מוגדלת. נגיעה עוצרת את השיתוף ובודקת צבע."
            onSample = { sampled, title, en ->
                if (FrameResult.pending) FrameResult.freeze?.invoke()
                if (!FrameResult.pending) {
                    if (sampled !== FrameResult.image) FrameResult.set(FrameResult.message, sampled)
                    speech = en; color.text = title; again.visibility = View.VISIBLE
                    if (ready) sayColor()
                }
            }
        }
        panel.addView(image, -1, dp(295))
        color = label("",21f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        freeze = button("עצירה על התמונה האחרונה",true) { FrameResult.freeze?.invoke() }
        zoom = button("הגדלה",false) { image.cycle(); updateZoomTitle() }
        again = button("השמעת הצבע שוב",false) { sayColor() }
        help = label("פתח את השידור ב־LensMoo. החזק את הטלפון לאורך וחזור לכאן. בחר בשיתוף של אפליקציה אחת ובחר LensMoo. אם יש רק מסך מלא, בטל.\n\nבבדיקת תנועה השאר את השידור פתוח 5 שניות, חזור למעבדה והזז חפץ מול המשקפיים. לתמונה בודדת המתן 12 שניות ב־LensMoo.\n\nהמעבדה מציגה חיתוך משוער של החלונית. אין הקלטה או העלאה. התמונה האחרונה מוצגת עד דקה אחרי העצירה.",16f,Color.LTGRAY)
        live = button("בדיקת תנועה • 30 שניות",true) { requestShare(52) }
        single = button("תמונה אחת • כמו בגרסה 05",false) { requestShare(51) }
        clear = button("סיום ומחיקה",false) {
            if (FrameResult.pending) stopService(Intent(this, LensFrameService::class.java))
            FrameResult.set("")
            finish()
        }
        tts = TextToSpeech(this) { code ->
            window.decorView.post {
                val engine = tts ?: return@post
                val voice = if (code == TextToSpeech.SUCCESS) engine.voices?.firstOrNull {
                    it.locale.language == "en" && !it.isNetworkConnectionRequired && "notInstalled" !in it.features.orEmpty()
                } else null
                ready = voice != null && engine.setVoice(voice) == TextToSpeech.SUCCESS
            }
        }
    }

    private fun sayColor() {
        if (ready) tts?.speak(speech,TextToSpeech.QUEUE_FLUSH,null,"lens-spot")
        else Toast.makeText(this,"אין כרגע קול מקומי באנגלית.",Toast.LENGTH_SHORT).show()
    }

    private fun requestShare(code: Int) {
        FrameResult.set("ממתין לאישור של Android")
        runCatching {
            startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), code)
        }.onFailure { FrameResult.set("שיתוף לא זמין בטלפון הזה.") }
    }

    @Deprecated("Framework-only activity")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != 51 && code != 52) return
        if (result != RESULT_OK || data == null) return FrameResult.set("השיתוף בוטל.")
        FrameResult.set("ממתין לתמונה. השאר את LensMoo בחזית.", busy = true)
        runCatching { startForegroundService(Intent(this, LensFrameService::class.java)
            .putExtra("grant", data).putExtra("moving",code == 52)) }
            .onFailure { FrameResult.set("השיתוף לא התחיל.") }
    }

    private fun updateZoomTitle() {
        zoom.text = if (image.zoom == 3) "חזרה לגודל רגיל" else "הגדלה ×${image.zoom+1}"
    }

    private fun render() {
        val busy = FrameResult.pending
        val shown = FrameResult.image != null
        status.text = if (Build.VERSION.SDK_INT < 34) "הבדיקה דורשת Android 14 ומעלה עם שיתוף אפליקציה אחת." else FrameResult.message
        fun View.visible(value: Boolean) { visibility = if (value) View.VISIBLE else View.GONE }
        live.visible(!busy); single.visible(!busy)
        live.isEnabled = Build.VERSION.SDK_INT >= 34; single.isEnabled = live.isEnabled
        image.show(FrameResult.image)
        image.visible(shown); zoom.visible(shown); freeze.visible(busy && shown)
        updateZoomTitle()
        help.visible(!shown && !busy)
        if (!shown || busy) speech = ""
        color.visible(shown)
        if (speech.isEmpty()) {
            color.textSize = 16f
            color.text = if (busy) "גע בחפץ לעצירה וזיהוי צבע." else "גע לבדיקת צבע. אחרי הגדלה אפשר לגרור."
        } else color.textSize = 21f
        again.visible(speech.isNotEmpty())
        clear.text = if (busy) "ביטול ומחיקה" else "סיום ומחיקה"
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        FrameResult.focused = hasFocus
    }
    override fun onStart() { super.onStart(); FrameResult.listener = ::render; render() }
    override fun onStop() {
        FrameResult.focused = false
        FrameResult.listener = null
        image.show(null)
        tts?.stop()
        if (isFinishing) {
            if (FrameResult.pending) stopService(Intent(this, LensFrameService::class.java))
            FrameResult.set("")
        }
        super.onStop()
    }
    override fun onDestroy() { tts?.shutdown(); tts = null; super.onDestroy() }
}
