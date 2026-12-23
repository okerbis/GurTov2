package com.jarvis.glasses.ui

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.media.*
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
    private var track: AudioTrack? = null
    private var focus: AudioFocusRequest? = null
    private lateinit var route: TextView
    private val audio by lazy { getSystemService(AudioManager::class.java) }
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
        label("JARVIS   /   LENS LAB     03",14f,blue).gravity = Gravity.END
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
        label("עצור מוזיקה והנמך את עוצמת המדיה. יישמעו פעימות חלשות. נסה נגיעה אחת, שתיים ושלוש על זרוע ימין, עם הפסקה ביניהן. הבדיקה תסתיים אחרי 30 שניות.")
        test = action("התחלת בדיקת לחצנים") { if (session == null) startTest() else finishTest() }
        route = label("", 15f, blue)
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
        route.text = ""
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener({ change ->
                if (change < 0 && session != null) {
                    finishTest()
                    route.text = "הבדיקה נעצרה. השמע עבר לאפליקציה אחרת."
                }
            },handler).build()
        if (audio.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            log.text = "אנדרואיד לא הקצה שמע. עצור נגנים ושיחות ונסה שוב."
            return
        }
        focus = req
        try {
            log.text = "ממתין ללחיצות…"
            test.text = "סיום בדיקה"
            val active = MediaSession(this,"LensLabButtons")
            session = active
            active.setPlaybackToLocal(attrs)
            active.setCallback(object : MediaSession.Callback() {
                @Suppress("DEPRECATION")
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    val key = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    if (key != null && handleKey(key, "Session")) return true
                    return super.onMediaButtonEvent(intent)
                }
                override fun onPlay() = note("Play")
                override fun onPause() = note("Pause")
                override fun onSkipToNext() = note("Next")
                override fun onSkipToPrevious() = note("Previous")
                override fun onStop() = note("Stop")
            },handler)
            active.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,"JARVIS • Button test").build())
            val supported = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
            active.setPlaybackState(PlaybackState.Builder().setActions(supported)
                .setState(PlaybackState.STATE_PLAYING,0L,1f).build())
            active.isActive = true
            setMediaController(active.controller)
            val rate = 24000
            val wave = ShortArray(rate) { n ->
                val t = n.toDouble()/rate
                val fade = minOf(1.0, t*100, (1.0-t)*100)
                val amp = if (t < 0.16) 1400.0 else 120.0
                (fade * amp * kotlin.math.sin(2.0*Math.PI*400*t)).toInt().toShort()
            }
            val player = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(wave.size*2).setTransferMode(AudioTrack.MODE_STATIC).build()
            track = player
            check(player.write(wave,0,wave.size) == wave.size)
            check(player.setLoopPoints(0,wave.size,-1) == AudioTrack.SUCCESS)
            player.play()
            handler.postDelayed(stop,30000)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (track !== player) return
                    val output = when (player.routedDevice?.type) {
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"
                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "רמקול הטלפון"
                        null -> "טרם זוהה"
                        else -> "התקן אחר"
                    }
                    route.text = "פלט שמע • $output"
                    handler.postDelayed(this,1000)
                }
            },350)
        } catch (_: Exception) {
            finishTest()
            log.text = "לא ניתן להפעיל את צליל הבדיקה."
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return handleKey(event,"Screen") || super.dispatchKeyEvent(event)
    }

    private fun handleKey(event: KeyEvent, source: String): Boolean {
        if (session == null) return false
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "Play/Pause"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "Play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "Pause"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "Next"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Previous"
            KeyEvent.KEYCODE_MEDIA_STOP -> "Stop"
            KeyEvent.KEYCODE_HEADSETHOOK -> "Headset"
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) note("$name • $source")
        return true
    }

    private fun note(name: String) {
        if (session == null || sequence >= 20) return
        if (sequence == 0) log.text = ""
        log.append("${++sequence}  ·  $name\n")
    }

    private fun finishTest() {
        if (session == null && focus == null) return
        handler.removeCallbacks(stop)
        setMediaController(null)
        session?.let { it.isActive = false; it.release() }; session = null
        track?.release(); track = null
        focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
        test.text = "התחלת בדיקת לחצנים"
        if (sequence == 0) log.text = "לא התקבל אירוע. ייתכן שהטלפון ניתב אותו לנגן אחר."
    }
    override fun onPause() { finishTest(); tts?.stop(); super.onPause() }
    override fun onDestroy() { tts?.shutdown(); tts = null; super.onDestroy() }
}
