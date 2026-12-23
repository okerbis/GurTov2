package com.jarvis.glasses.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.*

class LensFrameActivity : Activity() {
    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var clear: Button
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
            setPadding(dp(20), dp(22), dp(20), dp(36))
        }
        page.addView(panel)
        setContentView(page)
        fun label(value: String, size: Float, tint: Int = Color.WHITE) = TextView(this).apply {
            text = value; textSize = size; setTextColor(tint)
            setPadding(0, dp(6), 0, dp(8))
            panel.addView(this, -1, -2)
        }
        fun button(title: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
            text = title; textSize = 17f; isAllCaps = false
            background = GradientDrawable().apply { setColor(if (primary) cyan else 0xff243750.toInt()); cornerRadius = dp(14).toFloat() }
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            setOnClickListener { click() }
            panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        label("LENS LAB   /   05", 14f, cyan)
        label("תמונה אחת מ־LensMoo", 25f)
        label("1. פתח את השידור ב־LensMoo וכוון את המשקפיים לחפץ מואר ומוכר. החזק את הטלפון לאורך וחזור לכאן.", 16f)
        label("2. לחץ על הכפתור ובחר בשיתוף של אפליקציה אחת בלבד. בחר LensMoo. אם מוצע רק מסך מלא, בטל.", 16f)
        label("3. השאר את חלונית הווידאו פעילה ב־LensMoo במשך 12 שניות. חזור לכאן כדי לבדוק מה התקבל.", 16f)
        label("המערכת משתפת את התוכן שבחרת. כעבור 8 שניות המעבדה קוראת תמונה אחת ומציגה את הפינה השמאלית העליונה למשך דקה לכל היותר. אין שמירה לקובץ או שליחה.", 15f, Color.LTGRAY)
        start = button("בחירת אפליקציה לשיתוף", true) {
            FrameResult.set("ממתין לאישור של Android")
            runCatching {
                startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 51)
            }.onFailure { FrameResult.set("שיתוף לא זמין בטלפון הזה.") }
        }
        status = label("", 17f, cyan)
        image = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "חיתוך משוער של החלונית"
            panel.addView(this, -1, -2)
        }
        clear = button("סיום", false) {
            if (FrameResult.pending) stopService(Intent(this, LensFrameService::class.java))
            FrameResult.set("הבדיקה הסתיימה.")
            finish()
        }
    }

    @Deprecated("Framework-only activity")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != 51) return
        if (result != RESULT_OK || data == null) return FrameResult.set("השיתוף בוטל.")
        FrameResult.set("ממתין לתמונה. השאר את LensMoo בחזית.", busy = true)
        runCatching { startForegroundService(Intent(this, LensFrameService::class.java).putExtra("grant", data)) }
            .onFailure { FrameResult.set("השיתוף לא התחיל.") }
    }

    private fun render() {
        status.text = if (Build.VERSION.SDK_INT < 34) "הבדיקה דורשת Android 14 ומעלה עם שיתוף אפליקציה אחת." else FrameResult.message
        start.isEnabled = Build.VERSION.SDK_INT >= 34 && !FrameResult.pending
        image.setImageBitmap(FrameResult.image)
        image.visibility = if (FrameResult.image == null) View.GONE else View.VISIBLE
        clear.text = if (FrameResult.pending) "עצירת הבדיקה" else "סיום ומחיקה"
    }

    override fun onStart() { super.onStart(); FrameResult.listener = ::render; render() }
    override fun onStop() {
        FrameResult.listener = null
        image.setImageDrawable(null)
        if (isFinishing) {
            if (FrameResult.pending) stopService(Intent(this, LensFrameService::class.java))
            FrameResult.set("הבדיקה הסתיימה.")
        }
        super.onStop()
    }
}
