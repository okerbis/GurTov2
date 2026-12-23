package com.jarvis.glasses.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.TextView

/**
 * Lens Lab 05: answers android.intent.action.VOICE_COMMAND, which Android's Bluetooth service starts when a headset
 * asks for voice recognition (often a long press). If several apps answer, Android asks which one to use; choosing
 * Lens Lab "just once" is enough for the test and changes nothing permanently. Logs the event and closes.
 */
class LensVoiceCommandActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        LensGestureService.voiceCommand(this)
        setContentView(TextView(this).apply {
            text = "JARVIS Lens Lab 05\nVoice command received from Bluetooth"
            textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); setBackgroundColor(Color.rgb(9, 20, 34))
        })
        Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) finish() }, 1800)
    }
}
