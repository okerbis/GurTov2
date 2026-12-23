package com.jarvis.glasses.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.LinkedBlockingQueue

/**
 * Plays the PC voice: 16-bit mono PCM streamed into an app-owned [AudioTrack].
 *
 * A writer thread feeds the track without blocking the main thread. Output follows Android's normal routing
 * (phone speaker, or Bluetooth glasses/headphones as a media device). When the user routes speech through the
 * glasses as a call headset (SCO), the track uses voice-communication attributes and prefers that device, like
 * the phone-TTS path in [SpeechIO]. Transient focus with ducking lowers music while JARVIS talks.
 *
 * Device behaviour (routing to the glasses, focus, drain timing) is UNVERIFIED until tested on the Z Flip 5.
 */
class AudioTrackSink(
    private val context: Context,
    private val headset: () -> Boolean,
    private val onDrained: () -> Unit,
) : VoiceRouter.Sink {
    private val main = Handler(Looper.getMainLooper())
    private var stream: Stream? = null

    override val playedFrames: Long
        get() = stream?.track?.let { runCatching { it.playbackHeadPosition.toLong() and 0xffffffffL }.getOrNull() } ?: 0L

    override fun start(rate: Int): Boolean {
        stop()
        return try { stream = Stream(rate).also { it.begin() }; true } catch (e: Exception) { stream = null; false }
    }

    override fun write(pcm: ByteArray) { if (pcm.isNotEmpty()) stream?.queue?.offer(pcm) }

    override fun finish() { stream?.queue?.offer(END) }

    override fun stop() {
        val s = stream ?: return
        stream = null
        s.halt()
    }

    private inner class Stream(private val rate: Int) {
        val queue = LinkedBlockingQueue<ByteArray>()
        @Volatile var track: AudioTrack? = null
        @Volatile private var stopped = false
        private val am = context.getSystemService(AudioManager::class.java)
        private val sco = headset() && Build.VERSION.SDK_INT >= 31
        private val attrs = AudioAttributes.Builder()
            .setUsage(if (sco) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build()
        private val thread = Thread({ run() }, "jarvis-pc-voice")

        fun begin() {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, rate)) // about half a second
                .build()
            if (sco) am?.communicationDevice?.let { t.setPreferredDevice(it) }
            track = t
            am?.requestAudioFocus(focus)
            thread.start()
        }

        fun halt() {
            stopped = true
            queue.clear(); queue.offer(END)
            runCatching { track?.pause(); track?.flush() }
        }

        private fun run() {
            val t = track ?: return
            var written = 0L
            var playing = false
            try {
                while (!stopped) {
                    val chunk = queue.take()
                    if (chunk === END) break
                    var off = 0
                    while (off < chunk.size && !stopped) {
                        val n = t.write(chunk, off, chunk.size - off, AudioTrack.WRITE_NON_BLOCKING)
                        if (n < 0) throw IllegalStateException("AudioTrack.write $n")
                        off += n
                        if (!playing) { t.play(); playing = true }
                        if (n == 0) Thread.sleep(10)
                    }
                    written += chunk.size / 2
                }
                if (!stopped && playing) {
                    // Wait for the tail to play (a little margin for devices that report the head late).
                    val deadline = System.currentTimeMillis() + written * 1000 / rate + 1_500
                    while (!stopped && (t.playbackHeadPosition.toLong() and 0xffffffffL) < written &&
                        System.currentTimeMillis() < deadline) Thread.sleep(20)
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
            } finally {
                runCatching { t.stop() }
                runCatching { t.release() }
                track = null
                am?.abandonAudioFocusRequest(focus)
                if (!stopped) main.post { if (stream === this) { stream = null; onDrained() } }
            }
        }
    }

    private companion object { val END = ByteArray(0) }
}
