package com.jarvis.glasses.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import com.jarvis.glasses.camera.CameraLease
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.vision.GlassesClip
import com.jarvis.glasses.vision.StopReason

/** Visible, user-started recording. Leaving stops capture and saves only a valid clip. */
class GlassesVideoActivity : Activity() {
    private lateinit var display: SurfaceView
    private lateinit var title: TextView
    private lateinit var info: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var live: Button
    private lateinit var details: Button
    private var report = ""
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
            minLines=2
        }
        box.addView(info,LinearLayout.LayoutParams(-1,-2))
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
        details = Button(this).apply {
            text="העתקת דוח קצר"; setBackgroundColor(Color.TRANSPARENT); setTextColor(Color.rgb(134,225,249)); textSize=15f
            contentDescription="העתקת דוח קצר על הצילום, מספרים בלבד בלי תמונות"
            visibility=View.GONE
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("JARVIS",report))
                Toast.makeText(this@GlassesVideoActivity,"הדוח הועתק",Toast.LENGTH_SHORT).show()
            }
        }
        // Start once, when the picture area exists, and never again after the screen is rebuilt.
        val approved=state == null && intent.getBooleanExtra(START,false)
        if (approved) display.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { h.removeCallback(this); display.post { if (!processing && saved == null) record() } }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, b: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {}
        })
        live = Button(this).apply {
            text = "תצוגה חיה ללא שמירה"
            setOnClickListener { if (!processing) record(true) }
        }
        box.addView(live,row(48))
        box.addView(details,row(48))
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
    private fun record(previewOnly: Boolean = false) {
        val surface = display.holder.surface
        if (!surface.isValid) { info.text="המסך עדיין לא מוכן. נסה שוב."; return }
        val (lens, ticket) = JarvisCore.reserveLens(CameraLease.Use.VIDEO) ?: run { info.text=JarvisCore.cameraRefusal(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        details.visibility=View.GONE
        live.visibility=View.GONE
        if (!previewOnly) JarvisCore.lastClipMessage = "ההקלטה עדיין לא הסתיימה."
        processing=true
        discard=false
        capturing=true
        primary.text=if (previewOnly) "עצור תצוגה" else "עצירה ושמירה"
        info.text=if (previewOnly) "תצוגה בלבד. הסרטון לא יישמר." else "עד דקה ללא קול."
        secondary.text="ביטול ללא שמירה"
        title.text="מחכה לתמונה…"
        val context = applicationContext
        Thread({
            val result = try {
                runCatching { GlassesClip.record(context,lens,surface,{
                    when {
                        discard -> StopReason.CANCELLED
                        !JarvisCore.prefs.visionAllowed -> StopReason.VISION_OFF
                        !capturing -> StopReason.USER
                        !lens.connected -> StopReason.DISCONNECTED
                        else -> null
                    }
                }, previewOnly) { s ->
                    // The clock belongs to recorded pictures, so it does not run while waiting for the first one.
                    runOnUiThread { if (capturing && s >= 0) title.text=if (previewOnly) "תצוגה חיה ללא שמירה" else "מצלם  •  00:${s.toString().padStart(2,'0')}" }
                } }.getOrNull()
            } finally { ticket.release() }
            runOnUiThread {
                if (!previewOnly) JarvisCore.lastClipMessage = result?.messageHe ?: "ההקלטה נכשלה ללא דוח. נסה שוב."
                capturing=false
                processing=false
                if (isDestroyed || isFinishing) return@runOnUiThread
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                live.visibility=if (previewOnly || result?.uri == null) View.VISIBLE else View.GONE
                saved=result?.uri
                report=result?.report.orEmpty()
                val clear=!discard && report.isNotEmpty()
                details.visibility=if (clear) View.VISIBLE else View.GONE
                title.text=when { previewOnly -> "תצוגה בלבד"; saved!=null && result?.partial==true -> "נשמר חלק מהסרטון"; saved!=null -> "נשמר בגלריה"; discard -> "הצילום בוטל"; else -> "לא נשמר סרטון" }
                info.text=(result?.messageHe ?: "אירעה תקלה ולא נשמר סרטון. נסה שוב.") +
                    if (saved!=null) "\nMovies / JARVIS  ·  MP4" else ""
                info.announceForAccessibility("${title.text}. ${info.text}")
                primary.isEnabled=true
                secondary.isEnabled=true
                primary.text=if (previewOnly) "התחל צילום" else if (saved==null) "צלם שוב" else "ניגון הסרטון"
                secondary.text="חזרה"
            }
        },"DailyClip").start()
    }
    override fun onPause() { stopCapture(false); super.onPause() }

    companion object {
        /** Set only by the framing screen, after the user approved this one recording. */
        const val START = "start"
    }
}
