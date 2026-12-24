package com.jarvis.glasses.ui

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.jarvis.glasses.glasses.Gesture
import com.jarvis.glasses.glasses.KeyHit

/**
 * Lens Lab 06 state shared by the gesture screen, its foreground service and the voice-command catcher. In memory
 * only: key codes, times and screen state, nothing that identifies the glasses or the user.
 */
object LensGestureHub {
    data class Entry(val hit: KeyHit, val wallMs: Long, val screenOn: Boolean, val locked: Boolean, val labVisible: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val entries = ArrayDeque<Entry>()
    private val listeners = LinkedHashSet<(Entry) -> Unit>()
    private val stateListeners = LinkedHashSet<(String) -> Unit>()

    @Volatile var labVisible = false
    var state = "idle"; private set
    @Volatile var lastTalkLatencyMs: Long? = null
    var talks = 0

    val log: List<Entry> get() = synchronized(entries) { entries.toList() }

    fun add(context: Context, hit: KeyHit): Entry {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val e = Entry(hit, System.currentTimeMillis(), power?.isInteractive == true, keyguard?.isKeyguardLocked == true, labVisible)
        synchronized(entries) { entries.addLast(e); while (entries.size > 200) entries.removeFirst() }
        main.post { listeners.toList().forEach { it(e) } }
        return e
    }

    fun clear() = synchronized(entries) { entries.clear(); lastTalkLatencyMs = null; talks = 0 }

    fun setState(s: String) { state = s; main.post { stateListeners.toList().forEach { it(s) } } }

    fun listen(l: (Entry) -> Unit) { listeners.add(l) }
    fun unlisten(l: (Entry) -> Unit) { listeners.remove(l) }
    fun onState(l: (String) -> Unit) { stateListeners.add(l) }
    fun offState(l: (String) -> Unit) { stateListeners.remove(l) }

    // Saved choices (lab only).
    private fun prefs(c: Context) = c.getSharedPreferences("lenslab", Context.MODE_PRIVATE)
    fun talkGesture(c: Context): Gesture? = prefs(c).getString("talk", null)?.let(Gesture::decode)
    fun setTalkGesture(c: Context, g: Gesture?) = prefs(c).edit().apply { if (g == null) remove("talk") else putString("talk", g.encode()) }.apply()
    fun tapWindow(c: Context): Long = prefs(c).getLong("window", 0L)
    fun setTapWindow(c: Context, ms: Long) = prefs(c).edit().putLong("window", ms).apply()
}
