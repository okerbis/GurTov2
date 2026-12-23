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
import com.jarvis.glasses.vision.PreviewCrop

/** Single-process, main-thread handoff. No files, content provider, intent bitmap or retained projection token. */
internal object FrameResult {
    private val main = Handler(Looper.getMainLooper())
    var listener: (() -> Unit)? = null
    var image: Bitmap? = null
        private set
    var message = "ממתין לאישור שלך"
        private set
    var pending = false
        private set

    fun set(text: String, bitmap: Bitmap? = null, busy: Boolean = false) {
        main.removeCallbacksAndMessages(null)
        pending = busy
        message = text
        image = bitmap
        listener?.invoke()
        if (bitmap != null) main.postDelayed({ set("עברו 60 שניות. התמונה הוסרה.") }, 60_000)
    }
}

/** Standalone lab only. Each approval is used once, with one display and one image read. */
class LensFrameService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var finished = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finishTest("שיתוף המסך הופסק.")
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel" || intent == null || Build.VERSION.SDK_INT < 34) {
            finishTest("הבדיקה בוטלה.")
            return START_NOT_STICKY
        }
        if (projection != null || finished) return START_NOT_STICKY
        try {
            val channel = "lenslab-frame"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "LensMoo preview test", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 20, Intent(this, LensFrameService::class.java).setAction("cancel"),
                PendingIntent.FLAG_IMMUTABLE)
            val note = Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("JARVIS Lens Lab 05")
                .setContentText("בדיקת תמונה אחת • אפשר לעצור בכל רגע").setOngoing(true)
                .addAction(Notification.Action.Builder(null, "עצירה", stop).build()).build()
            startForeground(12, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val grant = requireNotNull(intent.getParcelableExtra("grant", Intent::class.java))
            val p = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, grant))
            projection = p
            p.registerCallback(callback, main)
            main.postDelayed({ finishTest("לא התקבלה תמונה בזמן. השיתוף נעצר.") }, 12_000)
            // Give the user time to open the live tile. No image surface exists during the wait.
            main.postDelayed({
                if (!finished) runCatching { sample(p) }.onFailure { finishTest("לא ניתן לפתוח תצוגה לשיתוף.") }
            }, 8_000)
        } catch (_: Exception) { finishTest("לא ניתן להתחיל את השיתוף. נסה שוב מתוך המעבדה.") }
        return START_NOT_STICKY
    }

    @android.annotation.TargetApi(34)
    private fun sample(p: MediaProjection) {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        if (bounds.width() >= bounds.height()) return finishTest("החזק את הטלפון לאורך ונסה שוב.")
        val height = minOf(1920, bounds.height())
        val width = bounds.width() * height / bounds.height()
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ source ->
            if (!finished) try {
                val crop = (source.acquireLatestImage() ?: return@setOnImageAvailableListener).use { image ->
                    val plane = image.planes.first()
                    PreviewCrop.read(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
                }
                val bitmap = Bitmap.createBitmap(crop.pixels, crop.width, crop.height, Bitmap.Config.ARGB_8888)
                val summary = "חיתוך ‎${crop.width}×${crop.height} • ${crop.nonBlackPct}% מעל סף שחור"
                finishTest(summary + if (crop.nonBlackPct <= 1) "\nהאזור חשוך. אין מסקנה לגבי המצלמה." else
                    "\nבדוק אם רואים את החפץ שמול המשקפיים.", bitmap)
            } catch (_: Exception) { finishTest("התקבלה תמונה בפורמט לא נתמך.") }
        }, main)
        display = requireNotNull(p.createVirtualDisplay("LensLabOneFrame", width, height, resources.configuration.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main))
    }

    private fun finishTest(text: String, bitmap: Bitmap? = null) {
        if (finished) return
        finished = true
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
