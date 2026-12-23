package com.jarvis.glasses.ui

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.*
import android.speech.tts.TextToSpeech
import android.view.*
import android.widget.*
import com.jarvis.glasses.vision.ColorNamer
import com.jarvis.glasses.vision.PhotoSpot
import java.util.Locale
import kotlin.concurrent.thread

/** No owner credentials or private Bluetooth commands. Only explicitly selected images are opened. */
class LensToolsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var cue: ToneGenerator? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var speech = ""
    private var sequence = 0
    private var photo: Bitmap? = null
    private lateinit var result: TextView
    private lateinit var log: TextView
    private lateinit var test: Button
    private lateinit var image: ImageView
    private var marker: FloatArray? = null
    private var generation = 0
    private val stop = Runnable { finishTest() }
    private val blue = Color.rgb(116,222,254)
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(9,20,34))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(18),dp(20),dp(30))
        }
        page.addView(panel)
        setContentView(page)
        fun label(title: String, size: Float = 16f, tint: Int = Color.LTGRAY) = TextView(this).apply {
            text = title; textSize = size; setTextColor(tint)
            setPadding(0,dp(6),0,dp(6))
            panel.addView(this, -1, -2)
        }
        fun action(title: String, click: () -> Unit) = Button(this).apply {
            text = title; textSize = 16f; isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(blue)
            setTextColor(Color.BLACK)
            setOnClickListener { click() }
            panel.addView(this,-1,-2)
        }
        label("JARVIS   /   LENS LAB     02",14f,blue).gravity = Gravity.END
        label("צבע מתמונה",24f,Color.WHITE)
        label("שתף תמונה מהאלבום או בחר קובץ. גע בפריט כדי לבדוק את הצבע שלו. התאורה יכולה לשנות את התוצאה.")
        action("בחירת תמונה") {
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), 11)
            } catch (_: Exception) { result.text = "פתח את התמונה בגלריה ובחר שיתוף." }
        }
        image = object : ImageView(this) {
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val point = marker?.clone() ?: return
                imageMatrix.mapPoints(point)
                pen.color = Color.BLACK; pen.strokeWidth = dp(5).toFloat()
                canvas.drawCircle(point[0], point[1], dp(11).toFloat(), pen)
                pen.color = Color.WHITE; pen.strokeWidth = dp(2).toFloat()
                canvas.drawCircle(point[0], point[1], dp(11).toFloat(), pen)
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val point = floatArrayOf(event.x,event.y)
                    val inverse = Matrix()
                    if (imageMatrix.invert(inverse)) { inverse.mapPoints(point); sample(point) }
                    performClick()
                }
                return true
            }
            override fun performClick(): Boolean { super.performClick(); return true }
        }.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            contentDescription = "בחירת נקודה בתמונה"
        }
        panel.addView(image, -1, dp(242))
        result = label("",21f,Color.WHITE).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        action("השמעת הצבע בקול הטלפון") {
            if (speech.isBlank()) result.text = "בחר תמונה תחילה."
            else if (ready) tts?.speak(speech,TextToSpeech.QUEUE_FLUSH,null,"spot")
            else Toast.makeText(this, "קול מקומי באנגלית אינו זמין כרגע.",Toast.LENGTH_SHORT).show()
        }
        label("לחצני מדיה",22f,Color.WHITE)
        label("עצור מוזיקה. יישמע צליל קצר. נסה נגיעה אחת, שתיים ושלוש על זרוע ימין, עם הפסקה ביניהן. הבדיקה תסתיים אחרי 30 שניות.")
        test = action("התחלת בדיקת לחצנים") { if (session == null) startTest() else finishTest() }
        log = label("יוצגו רק אירועי מדיה שאנדרואיד העביר למסך הזה.")
        tts = TextToSpeech(this) { code ->
            handler.post {
                val engine = tts ?: return@post
                val local = if (code == TextToSpeech.SUCCESS) engine.voices?.firstOrNull {
                    it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                        "notInstalled" !in it.features.orEmpty()
                } else null
                ready = local != null && engine.setVoice(local) == TextToSpeech.SUCCESS
            }
        }
        if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val uri = runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.clipData?.getItemAt(0)?.uri }.getOrNull()
            loadPhoto(uri)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == 11 && resultCode == RESULT_OK) loadPhoto(data?.data)
    }

    private fun loadPhoto(uri: Uri?) {
        if (uri == null || uri.scheme != "content") { result.text = "בחר תמונה מהגלריה."; return }
        val current = ++generation
        result.text = "טוען תמונה…"; speech = ""; photo = null; marker = null
        image.setImageDrawable(null); image.visibility = View.GONE
        thread {
            val bmp = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                    val w = info.size.width; val h = info.size.height
                    require(w in 1..32768 && h in 1..32768 && w.toLong()*h <= 120000000)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    val scale = minOf(1.0, 1600.0 / maxOf(w,h))
                    decoder.setTargetSize(maxOf(1,(w*scale).toInt()),maxOf(1,(h*scale).toInt()))
                }.apply { density = resources.displayMetrics.densityDpi }
            }.getOrNull()
            runOnUiThread {
                if (isDestroyed || current != generation) return@runOnUiThread
                if (bmp == null) { result.text = "לא הצלחתי לקרוא את התמונה. נסה לשמור בגלריה ולבחור שוב."; return@runOnUiThread }
                photo = bmp; image.setImageBitmap(bmp); image.visibility = View.VISIBLE
                sample(floatArrayOf(bmp.width/2f,bmp.height/2f))
            }
        }
    }

    private fun sample(point: FloatArray) {
        val bmp = photo ?: return
        val a = PhotoSpot.area(point[0],point[1],bmp.width,bmp.height) ?: return
        val pixels = IntArray(a.width*a.height)
        bmp.getPixels(pixels,0,a.width,a.x,a.y,a.width,a.height)
        val opaque = pixels.filter { Color.alpha(it) >= 200 }.toIntArray()
        marker = point; image.invalidate()
        if (opaque.isEmpty()) { speech = ""; result.text = "אזור שקוף"; return }
        val (r,g,b) = ColorNamer.medianRgb(opaque)
        val name = ColorNamer.name(r,g,b)
        result.text = name.he + "   ·   " + String.format(Locale.ROOT,"#%02X%02X%02X",r,g,b)
        speech = name.en
    }

    private fun startTest() {
        sequence = 0
        log.text = "ממתין ללחיצות…"
        test.text = "סיום בדיקה"
        val supported = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        session = MediaSession(this,"LensLabButtons").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = note("Play")
                override fun onPause() = note("Pause")
                override fun onSkipToNext() = note("Next")
                override fun onSkipToPrevious() = note("Previous")
                override fun onStop() = note("Stop")
            },handler)
            setPlaybackState(PlaybackState.Builder().setActions(supported)
                .setState(PlaybackState.STATE_PLAYING,0L,1f).build())
            isActive = true
        }
        handler.postDelayed(stop,30000)
        runCatching {
            cue = ToneGenerator(AudioManager.STREAM_MUSIC,20)
            cue?.startTone(ToneGenerator.TONE_PROP_BEEP,130)
        }
    }

    private fun note(name: String) {
        if (session == null || sequence >= 20) return
        if (sequence == 0) log.text = ""
        log.append("${++sequence}  ·  $name\n")
    }

    private fun finishTest() {
        val active = session ?: return
        handler.removeCallbacks(stop)
        active.isActive = false; active.release(); session = null
        cue?.release(); cue = null
        test.text = "התחלת בדיקת לחצנים"
        if (sequence == 0) log.text = "לא התקבל אירוע. ייתכן שהטלפון ניתב אותו לנגן אחר."
    }
    override fun onPause() { finishTest(); tts?.stop(); super.onPause() }
    override fun onDestroy() { tts?.shutdown(); tts = null; super.onDestroy() }
}
