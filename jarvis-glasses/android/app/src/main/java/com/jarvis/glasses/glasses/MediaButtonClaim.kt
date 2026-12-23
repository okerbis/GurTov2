package com.jarvis.glasses.glasses

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.view.KeyEvent

/**
 * Receives the glasses' Bluetooth media keys while the user has opted in. Framework APIs only (the standalone lab
 * build has no AndroidX).
 *
 * Android gives media keys to the media session of the app that played audio most recently. [claim] therefore
 * activates a session and plays a short, silent clip with media usage, without taking audio focus (music that is
 * playing is not interrupted). Another app that starts media playback takes the keys back; [likelyLost] reports
 * that, and [autoReclaim] (off unless the caller enables it) claims again once that playback has stopped.
 *
 * Nothing here can tell which Bluetooth device sent a key: any headset's play/pause arrives the same way.
 * UNVERIFIED on the Z Flip 5: whether a silent clip is enough, behaviour when locked, Samsung media routing.
 */
class MediaButtonClaim(
    private val context: Context,
    private val tag: String,
    private val handler: Handler,
    private val onHit: (KeyHit) -> Unit,
    private val onState: (String) -> Unit = {},
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var session: MediaSession? = null
    private var track: AudioTrack? = null
    private var claimingUntil = 0L
    private val down = HashMap<Int, Long>()
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN).build()

    val claimed: Boolean get() = session?.isActive == true
    @Volatile var likelyLost = false; private set
    var autoReclaim = false
    var claims = 0; private set
    var lastClaimAt = 0L; private set

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (session == null || android.os.SystemClock.uptimeMillis() < claimingUntil) return
            val others = configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA ||
                it.audioAttributes.usage == AudioAttributes.USAGE_GAME }
            if (others && !likelyLost) { likelyLost = true; onState("lost") }
            else if (!others && likelyLost) {
                if (autoReclaim) handler.postDelayed(reclaim, 1500) else onState("free")
            }
        }
    }
    private val reclaim = Runnable { if (session != null && likelyLost && !musicPlaying()) claim() }

    fun musicPlaying(): Boolean = audio.isMusicActive

    /** Becomes the media-button target. With [audible] the clip is a quiet tone (diagnostics); otherwise silence. */
    fun claim(audible: Boolean = false): Boolean {
        val s = session ?: MediaSession(context, tag).also { created ->
            created.setCallback(callback, handler)
            created.setPlaybackToLocal(media)
            session = created
            audio.registerAudioPlaybackCallback(playback, handler)
        }
        s.setPlaybackState(state(PlaybackState.STATE_PLAYING))
        s.isActive = true
        claimingUntil = android.os.SystemClock.uptimeMillis() + 900
        val ok = playClip(audible)
        handler.postDelayed({ session?.setPlaybackState(state(PlaybackState.STATE_PAUSED)) }, 700)
        likelyLost = false
        claims++; lastClaimAt = System.currentTimeMillis()
        onState(if (ok) "claimed" else "claim-no-audio")
        return ok
    }

    fun release() {
        handler.removeCallbacks(reclaim)
        runCatching { audio.unregisterAudioPlaybackCallback(playback) }
        session?.let { it.isActive = false; it.release() }
        session = null
        track?.release(); track = null
        down.clear()
        onState("released")
    }

    private fun state(s: Int) = PlaybackState.Builder()
        .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
        .setState(s, 0L, if (s == PlaybackState.STATE_PLAYING) 1f else 0f).build()

    private fun playClip(audible: Boolean): Boolean = runCatching {
        track?.release()
        val rate = 24000
        val pcm = ShortArray(rate * 3 / 10) { n ->
            if (!audible) 0 else {
                val t = n.toDouble() / rate
                (minOf(1.0, t * 80, (0.3 - t) * 80) * 900 * kotlin.math.sin(2 * Math.PI * 440 * t)).toInt().toShort()
            }
        }
        val t = AudioTrack.Builder().setAudioAttributes(media).setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        check(t.write(pcm, 0, pcm.size) == pcm.size)
        track = t
        t.play()
        handler.postDelayed({ if (track === t) { t.release(); track = null } }, 800)
        true
    }.getOrDefault(false)

    private fun emit(code: Int, at: Long, held: Long, source: String) = onHit(KeyHit(code, at, held, source))

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(intent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val key = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return super.onMediaButtonEvent(intent)
            if (MediaKeys.signal(key.keyCode) == null) return super.onMediaButtonEvent(intent)
            when (key.action) {
                KeyEvent.ACTION_DOWN -> if (key.repeatCount == 0) {
                    down.remove(key.keyCode)?.let { emit(key.keyCode, it, 0, "session") }   // a DOWN without its UP
                    down[key.keyCode] = key.eventTime
                }
                KeyEvent.ACTION_UP -> {
                    val at = down.remove(key.keyCode) ?: key.downTime
                    emit(key.keyCode, at, (key.eventTime - at).coerceAtLeast(0), "session")
                }
            }
            return true
        }
        // Some Bluetooth stacks call the transport controls directly instead of sending key events.
        private fun transport(code: Int) = emit(code, android.os.SystemClock.uptimeMillis(), 0, "transport")
        override fun onPlay() = transport(MediaKeys.PLAY)
        override fun onPause() = transport(MediaKeys.PAUSE)
        override fun onSkipToNext() = transport(MediaKeys.NEXT)
        override fun onSkipToPrevious() = transport(MediaKeys.PREVIOUS)
        override fun onStop() = transport(MediaKeys.STOP)
    }
}
