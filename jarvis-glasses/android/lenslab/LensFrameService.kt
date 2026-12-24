package com.jarvis.glasses.ui

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.WindowManager
import com.jarvis.glasses.vision.PreviewChanges
import com.jarvis.glasses.vision.PreviewCrop

/** Main thread only. No exported surface, frame history, disk writes or network. */
internal object FrameResult {
    private val main = Handler(Looper.getMainLooper())
    var listener: (() -> Unit)? = null
    var image: Bitmap? = null
        private set
    var message = ""
        private set
    var pending = false
        private set
    var freeze: (() -> Unit)? = null
    var focus: ((Boolean) -> Unit)? = null
    var focused = false
        set(value) { field = value; focus?.invoke(value) }

    fun set(text: String, bitmap: Bitmap? = null, busy: Boolean = false) {
        main.removeCallbacksAndMessages(null)
        pending = busy
        message = text
        image = bitmap
        listener?.invoke()
        if (bitmap != null && !busy) main.postDelayed({ set("עברו 60 שניות. התמונה הוסרה.") }, 60_000)
    }
}

/** One display per approval. The optional moving preview is time-limited and stops on inspection. */
class LensFrameService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var finished = false
    private var moving = false
    private var deadline = 0L
    private var lastRead = -1000L
    private var lastVisible = -10000L
    private var dark = false
    private val changes = PreviewChanges()
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finishTest("השיתוף הופסק. התמונה הוסרה.")
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel" || intent == null || Build.VERSION.SDK_INT < 34) {
            finishTest("הבדיקה בוטלה.")
            return START_NOT_STICKY
        }
        if (projection != null || finished) return START_NOT_STICKY
        moving = intent.getBooleanExtra("moving", false)
        try {
            val channel = "lenslab-frame"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "LensMoo preview test", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 20, Intent(this, LensFrameService::class.java).setAction("cancel"),
                PendingIntent.FLAG_IMMUTABLE)
            val note = Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("JARVIS Lens Lab 06")
                .setContentText(if (moving) "בדיקת תנועה • עד 30 שניות" else "בדיקת תמונה אחת").setOngoing(true)
                .addAction(Notification.Action.Builder(null, "עצירה", stop).build()).build()
            startForeground(12, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val grant = requireNotNull(intent.getParcelableExtra("grant", Intent::class.java))
            val p = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, grant))
            projection = p
            p.registerCallback(callback, main)
            val duration = if (moving) 30_000L else 12_000L
            deadline = SystemClock.elapsedRealtime() + duration
            main.postDelayed({ freeze() }, duration)
            if (moving) {
                FrameResult.freeze = ::freeze
                FrameResult.focus = { changes.setFocused(it, SystemClock.elapsedRealtime()) }
                changes.setFocused(FrameResult.focused, SystemClock.elapsedRealtime())
                main.post(tick)
            }
            main.postDelayed({
                if (!finished) runCatching { sample(p) }.onFailure { finishTest("לא ניתן לפתוח תצוגה לשיתוף.") }
            }, if (moving) 2500L else 8000L)
        } catch (_: Exception) { finishTest("לא ניתן להתחיל את השיתוף. נסה שוב מתוך המעבדה.") }
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            if (finished) return
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline) return freeze()
            val remaining = (deadline - now + 999) / 1000
            val state = when {
                dark -> "האזור חשוך • מציג תמונה קודמת אם יש"
                FrameResult.image == null -> "ממתין לתמונה"
                now - lastVisible > 1600 -> "אין עדכון • מציג תמונה אחרונה"
                now - (changes.lastChangeMs ?: -10000L) > 1800 -> "טרם זוהה שינוי לאחרונה"
                else -> "זוהה שינוי בתמונה"
            }
            FrameResult.set("נותרו $remaining שנ׳  ·  $state\nשינויים כשהמעבדה בחזית  ${changes.inLab}", FrameResult.image, true)
            main.postDelayed(this, 400)
        }
    }

    private fun freeze() {
        val bmp = FrameResult.image
        if (bmp == null) return finishTest(if (dark) "האזור היה חשוך. נסה תמונה אחת." else "לא התקבלה תמונה בזמן.")
        finishTest("השיתוף הסתיים • תמונה אחרונה\nשינויים בסך הכול  ${changes.total}  ·  במעבדה  ${changes.inLab}", bmp)
    }

    @android.annotation.TargetApi(34)
    private fun sample(p: MediaProjection) {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        if (bounds.width() >= bounds.height()) return finishTest("החזק את הטלפון לאורך ונסה שוב.")
        val height = minOf(if (moving) 1440 else 1920, bounds.height())
        val width = bounds.width() * height / bounds.height()
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ source ->
            if (!finished) try {
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) return@setOnImageAvailableListener freeze()
                val crop = (source.acquireLatestImage() ?: return@setOnImageAvailableListener).use { image ->
                    if (moving && now-lastRead < 125) return@setOnImageAvailableListener
                    lastRead = now
                    val plane = image.planes.first()
                    PreviewCrop.read(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
                }
                dark = crop.nonBlackPct <= 1
                if (moving && dark) return@setOnImageAvailableListener
                val bitmap = Bitmap.createBitmap(crop.pixels, crop.width, crop.height, Bitmap.Config.ARGB_8888)
                if (moving) {
                    changes.add(crop, now)
                    lastVisible = now
                    FrameResult.set(FrameResult.message, bitmap, true)
                } else {
                    finishTest(if (dark) "האזור חשוך. נסה שוב מול חפץ מואר." else "השיתוף הסתיים • תמונה אחת", bitmap)
                }
            } catch (_: Exception) { finishTest("התקבלה תמונה בפורמט לא נתמך.") }
        }, main)
        display = requireNotNull(p.createVirtualDisplay("LensLabPreview", width, height, resources.configuration.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main))
    }

    private fun finishTest(text: String, bitmap: Bitmap? = null) {
        if (finished) return
        finished = true
        FrameResult.freeze = null
        FrameResult.focus = null
        main.removeCallbacksAndMessages(null)
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
        projection = null
        display = null
        reader = null
        FrameResult.set(text, bitmap)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finishTest("הבדיקה נעצרה.")
        super.onDestroy()
    }
}
