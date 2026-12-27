package com.jarvis.glasses.core

import android.content.Context
import android.media.AudioAttributes
import android.media.ToneGenerator
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator

/** Camera signals that differ by rhythm and tone, so none depends on seeing a colour. */
enum class Haptic(private val pattern: LongArray, private val tone: Int, private val ms: Int) {
    /** One short pulse: the shutter was accepted. */
    ACCEPTED(longArrayOf(0, 40), ToneGenerator.TONE_PROP_BEEP, 60),
    /** Two short pulses: the picture is here and the next press is possible. */
    READY(longArrayOf(0, 40, 90, 40), ToneGenerator.TONE_PROP_BEEP2, 120),
    /** One long pulse: saved. */
    SAVED(longArrayOf(0, 260), ToneGenerator.TONE_PROP_ACK, 180),
    /** Three pulses: nothing was saved. */
    FAILED(longArrayOf(0, 90, 90, 90, 90, 90), ToneGenerator.TONE_PROP_NACK, 250);

    fun play(context: Context, sound: Boolean = false) {
        runCatching { context.getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }
            ?.vibrate(VibrationEffect.createWaveform(pattern, -1), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()) }
        if (sound) runCatching {
            // STREAM_MUSIC reaches the glasses' speakers. Mixing only, no audio focus is taken.
            val t = ToneGenerator(AudioManager.STREAM_MUSIC, 45)
            t.startTone(tone, ms)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ t.release() }, ms + 120L)
        }
    }
}
