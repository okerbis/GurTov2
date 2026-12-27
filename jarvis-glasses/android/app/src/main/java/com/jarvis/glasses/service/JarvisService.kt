package com.jarvis.glasses.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jarvis.glasses.R
import com.jarvis.glasses.core.CameraDesk
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.ui.CommandCenterActivity

/**
 * Keeps the process alive while hands-free listening or a glasses link is active. All logic lives
 * in [JarvisCore]; this service only owns the ongoing notification required by Android.
 */
class JarvisService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        JarvisCore.init(this)
        if (intent?.action == ACTION_STOP) {
            JarvisCore.prefs.glassesTalk = false
            CameraDesk.stopAll()
            JarvisCore.cancelColour()
            JarvisCore.speech.cancel()
            JarvisCore.setHandsFree(false)
            JarvisCore.releaseGestures()
            JarvisCore.disconnectGlasses()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val types = foregroundTypes(this)
        if (types == 0) { stopSelf(); return START_NOT_STICKY }
        ServiceCompat.startForeground(this, 1, notification(), types)
        return START_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, CommandCenterActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, JarvisService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(if (CameraDesk.keys.active) "צילום בלחיצה במשקפיים פועל" else getString(R.string.service_text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "jarvis"
        private const val ACTION_STOP = "com.jarvis.glasses.STOP"

        private fun granted(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

        fun foregroundTypes(c: Context): Int {
            var t = 0
            // The microphone type exists from API 30; on Android 10 the service runs without it.
            if (Build.VERSION.SDK_INT >= 30 && granted(c, Manifest.permission.RECORD_AUDIO)) {
                t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (Build.VERSION.SDK_INT < 31 || granted(c, Manifest.permission.BLUETOOTH_CONNECT)) {
                t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            return t
        }

        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, JarvisService::class.java))
        fun stop(c: Context) = c.startService(Intent(c, JarvisService::class.java).setAction(ACTION_STOP))
    }
}
