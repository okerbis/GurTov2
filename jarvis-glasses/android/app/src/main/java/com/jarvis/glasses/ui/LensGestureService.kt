package com.jarvis.glasses.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.glasses.glasses.KeyHit
import com.jarvis.glasses.glasses.MediaButtonClaim
import com.jarvis.glasses.glasses.MediaKeys
import com.jarvis.glasses.glasses.TapGrouper

/**
 * Lens Lab 05: holds the media-button claim for a limited time so taps can be tested with the screen off, locked
 * or another app in front. Visible notification with Stop; ends by itself. If the user picked a talk gesture,
 * it answers "Yes, sir?" with the phone's local English voice to measure gesture-to-voice latency. No microphone,
 * no network, no PC.
 */
class LensGestureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var claim: MediaButtonClaim? = null
    private var grouper = TapGrouper(0)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingTalk = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var windowMs = 0L
    private var count = 0
    private val expire = Runnable { stopSelf() }
    private val poll = object : Runnable {
        override fun run() { grouper.poll(SystemClock.uptimeMillis()).forEach(::gesture); handler.postDelayed(this, 150) }
    }
    private val onEntry: (LensGestureHub.Entry) -> Unit = { e ->
        count++
        notifyCount()
        val learned = LensGestureHub.tapWindow(this)
        if (learned != windowMs) {
            windowMs = learned
            grouper = TapGrouper(windowMs)
        }
        grouper.add(e.hit).forEach(::gesture)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val minutes = (intent?.getIntExtra("minutes", 3) ?: 3).coerceIn(1, 15)
        startForegroundCompat(notification("Listening for glasses taps"))
        running = true
        if (claim == null) {
            LensGestureHub.listen(onEntry)
            claim = MediaButtonClaim(this, "JarvisLensLab", handler, { hit -> LensGestureHub.add(this, hit) }) { s ->
                LensGestureHub.setState(s)
            }
            tts = TextToSpeech(this) { code ->
                handler.post {
                    val engine = tts ?: return@post
                    val local = if (code == TextToSpeech.SUCCESS) engine.voices?.firstOrNull {
                        it.locale.language == "en" && !it.isNetworkConnectionRequired && "notInstalled" !in it.features.orEmpty()
                    } else null
                    ttsReady = local != null && engine.setVoice(local) == TextToSpeech.SUCCESS
                    // Assistant usage: the answer must not look like media playback that takes the keys back.
                    engine.setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) {
                            val at = pendingTalk.remove(id) ?: return
                            LensGestureHub.lastTalkLatencyMs = SystemClock.uptimeMillis() - at
                        }
                        override fun onDone(id: String) {}
                        @Deprecated("Deprecated in Java") override fun onError(id: String) {}
                    })
                }
            }
        }
        windowMs = LensGestureHub.tapWindow(this)
        grouper = TapGrouper(windowMs)
        claim?.autoReclaim = intent?.getBooleanExtra("autoReclaim", false) == true
        claim?.claim(audible = intent?.getBooleanExtra("audible", false) == true)
        handler.removeCallbacks(expire); handler.postDelayed(expire, minutes * 60_000L)
        handler.removeCallbacks(poll); handler.post(poll)
        return START_NOT_STICKY
    }

    private fun gesture(g: com.jarvis.glasses.glasses.Gesture) {
        val talk = LensGestureHub.talkGesture(this) ?: return
        if (g != talk || !ttsReady) return
        pendingTalk.clear()
        LensGestureHub.talks++
        val id = "talk${LensGestureHub.talks}"
        pendingTalk[id] = LensGestureHub.log.lastOrNull()?.hit?.atMs ?: SystemClock.uptimeMillis()
        tts?.speak("Yes, sir?", TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun startForegroundCompat(n: Notification) = startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Lens Lab gesture test", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, LensGestureActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LensGestureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("JARVIS Lens Lab 05")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stop).build())
            .build()
    }

    private fun notifyCount() {
        getSystemService(NotificationManager::class.java)
            .notify(NOTE, notification("Listening for glasses taps · $count received"))
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        LensGestureHub.unlisten(onEntry)
        claim?.release(); claim = null
        tts?.shutdown(); tts = null
        LensGestureHub.setState("stopped")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "lenslab-gestures"
        private const val NOTE = 7
        private const val ACTION_STOP = "com.jarvis.glasses.lenslab.STOP_GESTURES"
        @Volatile var running = false; private set

        fun start(c: Context, minutes: Int, audible: Boolean, autoReclaim: Boolean) {
            c.startForegroundService(Intent(c, LensGestureService::class.java)
                .putExtra("minutes", minutes).putExtra("audible", audible).putExtra("autoReclaim", autoReclaim))
        }
        fun stop(c: Context) { c.stopService(Intent(c, LensGestureService::class.java)) }

        /** Used by the voice-command catcher so long-press results land in the same log. */
        fun voiceCommand(c: Context) = LensGestureHub.add(c, KeyHit(MediaKeys.VOICE_COMMAND, SystemClock.uptimeMillis(), 0, "voice-command"))
    }
}
