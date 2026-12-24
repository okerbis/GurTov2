package com.jarvis.glasses.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.vision.GlassesClip

/** Visible, user-started recording. Leaving stops capture and saves only a valid clip. */
class GlassesVideoActivity : Activity() {
    private lateinit var display: SurfaceView
    private lateinit var title: TextView
    private lateinit var info: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    @Volatile private var capturing = false
    @Volatile private var discard = false
    private var processing = false
    private var saved: Uri? = null
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun row(h: Int) = LinearLayout.LayoutParams(-1,dp(h))
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(4,13,25))
            setPadding(dp(16),dp(8),dp(16),dp(8))
            setOnApplyWindowInsetsListener { v, w ->
                v.setPadding(dp(16),w.systemWindowInsetTop+dp(8),dp(16),w.systemWindowInsetBottom+dp(8))
                w
            }
        }
        title = TextView(this).apply { gravity = Gravity.CENTER; textSize=22f; setTextColor(Color.WHITE); text="וידאו מהמשקפיים" }
        box.addView(title,row(48))
        val holder = FrameLayout(this)
        display = SurfaceView(this)
        holder.addView(display,FrameLayout.LayoutParams(1,1,Gravity.CENTER))
        holder.addOnLayoutChangeListener { _,l,t,r,b,_,_,_,_ ->
            val w = minOf(r-l,(b-t)*4/3).coerceAtLeast(1)
            if (display.layoutParams.width != w) display.layoutParams = FrameLayout.LayoutParams(w,w*3/4,Gravity.CENTER)
        }
        box.addView(holder,LinearLayout.LayoutParams(-1,0,1f))
        info = TextView(this).apply {
            gravity=Gravity.CENTER; textSize=15f; setTextColor(Color.rgb(185,214,238))
            text="עד דקה ללא קול, באיכות השידור החי.\nהסרטון יישמר בגלריה. יציאה עוצרת ושומרת."
        }
        box.addView(info,row(64))
        primary = Button(this).apply {
            text="התחל צילום"; setBackgroundColor(Color.rgb(134,225,249)); setTextColor(Color.BLACK); textSize=18f
            setOnClickListener {
                val u = saved
                if (u != null) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u,"video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { info.text="פתח את הסרטון בגלריה, בתיקיית JARVIS." }
                } else if (processing) stopCapture(false) else record()
            }
        }
        secondary = Button(this).apply {
            text="חזרה"; setBackgroundColor(Color.TRANSPARENT); setTextColor(Color.WHITE)
            setOnClickListener { if (processing) stopCapture(true) else finish() }
        }
        box.addView(primary,row(54))
        box.addView(secondary,row(50))
        setContentView(box)
    }

    private fun stopCapture(cancel: Boolean) {
        if (!capturing) return
        discard = cancel
        capturing = false
        primary.isEnabled=false
        secondary.isEnabled=false
        title.text=if (cancel) "מבטל…" else "מסיים את הצילום…"
    }
    private fun record() {
        val surface = display.holder.surface
        if (!surface.isValid) { info.text="המסך עדיין לא מוכן. נסה שוב."; return }
        val lens = JarvisCore.reserveVideo() ?: run { info.text="בדוק חיבור למשקפיים, הרשאת ראייה ושהמצלמה פנויה."; return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        processing=true
        discard=false
        capturing=true
        primary.text="עצירה ושמירה"
        secondary.text="ביטול ללא שמירה"
        title.text="מחכה לתמונה…"
        val context = applicationContext
        Thread({
            val result = try {
                runCatching { GlassesClip.record(context,lens,surface,
                    { capturing && lens.connected && JarvisCore.prefs.visionAllowed },
                    { discard || !JarvisCore.prefs.visionAllowed }) { s ->
                        runOnUiThread { if (capturing) title.text="מצלם  •  00:${s.toString().padStart(2,'0')}" }
                } }.getOrNull()
            } finally { JarvisCore.releaseVideo() }
            runOnUiThread {
                capturing=false
                processing=false
                if (isDestroyed || isFinishing) return@runOnUiThread
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                saved=result
                title.text=when { result!=null -> "נשמר בגלריה"; discard -> "הצילום בוטל"; else -> "לא נשמר סרטון" }
                info.text=when {
                    result!=null -> "Movies / JARVIS  ·  MP4"
                    discard -> "לא נשמר קובץ. אפשר לצלם מחדש."
                    else -> "לא התקבל סרטון תקין. בדוק חיבור ומקום פנוי ונסה לצלם כמה שניות."
                }
                primary.isEnabled=true
                secondary.isEnabled=true
                primary.text=if (result==null) "צלם שוב" else "ניגון הסרטון"
                secondary.text="חזרה"
            }
        },"DailyClip").start()
    }
    override fun onPause() { stopCapture(false); super.onPause() }
}
