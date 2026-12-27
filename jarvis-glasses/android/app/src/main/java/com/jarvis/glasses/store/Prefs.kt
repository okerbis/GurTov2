package com.jarvis.glasses.store

import android.content.Context
import com.jarvis.glasses.notify.MonitoredApps

/** User choices for the Command Center, notifications and the assistant. Not secret; app-private, no backup. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = p.getBoolean(key, def)
    private fun put(key: String, v: Boolean) = p.edit().putBoolean(key, v).apply()

    internal var shopping: com.jarvis.glasses.assist.ShoppingList
        get() = com.jarvis.glasses.assist.ShoppingList.decode(p.getString("shopping_v1", "[]") ?: "[]")
        set(value) = p.edit().putString("shopping_v1", value.encode()).apply()

    /** Read replies aloud (off keeps text only). */
    var speakReplies: Boolean get() = bool("speak_replies", true); set(v) = put("speak_replies", v)
    /** Allow camera captures (phone or glasses). Off refuses every capture request. */
    var visionAllowed: Boolean get() = bool("vision_allowed", true); set(v) = put("vision_allowed", v)
    /** Replies in George's voice (Kokoro bm_george on the PC) when the PC offers it; off uses the phone voice. */
    var pcVoice: Boolean get() = bool("pc_voice", true); set(v) = put("pc_voice", v)
    /** When George is unavailable, read replies with the phone's voice; off shows text only. */
    var phoneVoiceFallback: Boolean get() = bool("phone_voice_fallback", true); set(v) = put("phone_voice_fallback", v)
    /**
     * A glasses tap (a Bluetooth media key) starts a voice command. Off by default: until the user turns it on,
     * media keys stay with music apps exactly as before.
     */
    var glassesTalk: Boolean get() = bool("glasses_talk", false); set(v) = put("glasses_talk", v)
    /** The learned talk gesture (Gesture.encode()); null until the user teaches one. */
    var talkGesture: String? get() = p.getString("talk_gesture", null); set(v) = p.edit().putString("talk_gesture", v).apply()
    /** Aim correction for colour checks, set by the user in the framing screen. Off until the user turns it on. */
    var aimOn: Boolean get() = bool("aim_on", false); set(v) = put("aim_on", v)
    var aimAt: String? get() = p.getString("aim_at", null); set(v) = p.edit().putString("aim_at", v).apply()
    /** The learned photo gesture (Gesture.encode()); null until the user teaches one. */
    var photoGesture: String? get() = p.getString("photo_gesture", null); set(v) = p.edit().putString("photo_gesture", v).apply()
    /** Ask the PC to answer in British English whatever language was spoken. */
    var alwaysEnglish: Boolean get() = bool("always_english", true); set(v) = put("always_english", v)
    /** Capture notifications from the selected apps (requires notification access). */
    var watchNotifications: Boolean get() = bool("watch_notifications", true); set(v) = put("watch_notifications", v)
    /** Announce new notifications and due reminders. */
    var proactiveAlerts: Boolean get() = bool("proactive_alerts", true); set(v) = put("proactive_alerts", v)
    var quietHoursOn: Boolean get() = bool("quiet_on", true); set(v) = put("quiet_on", v)
    /** Minutes after midnight. */
    var quietStart: Int get() = p.getInt("quiet_start", 23 * 60); set(v) = p.edit().putInt("quiet_start", v).apply()
    var quietEnd: Int get() = p.getInt("quiet_end", 7 * 60); set(v) = p.edit().putInt("quiet_end", v).apply()

    var notifyApps: Set<String>
        get() = p.getStringSet("notify_apps", null)?.toSet() ?: MonitoredApps.DEFAULT_SELECTION
        set(v) { p.edit().putStringSet("notify_apps", v).apply() }

    var retentionDays: Int get() = p.getInt("retention_days", 7); set(v) = p.edit().putInt("retention_days", v.coerceIn(1, 90)).apply()

    /** Names exactly as they appear in notifications, compared case-insensitively. */
    var priorityContacts: List<String>
        get() = p.getString("priority_contacts", "")!!.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) { p.edit().putString("priority_contacts", v.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")).apply() }

    var briefingOn: Boolean get() = bool("briefing_on", false); set(v) = put("briefing_on", v)
    var briefingAt: Int get() = p.getInt("briefing_at", 8 * 60); set(v) = p.edit().putInt("briefing_at", v).apply()
}

/** Pure helpers for alert policy (unit-tested). */
object AlertPolicy {
    /** True when [minuteOfDay] falls in the quiet window [start, end), which may wrap past midnight. */
    fun inQuietHours(minuteOfDay: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    fun isPriority(sender: String?, priority: List<String>): Boolean {
        val s = sender?.trim()?.lowercase() ?: return false
        return s.isNotEmpty() && priority.any { it.trim().lowercase().let { p -> p.isNotEmpty() && (s == p || s.startsWith("$p ")) } }
    }

    /** Announce now? Priority contacts break through quiet hours; nothing is announced when alerts are off. */
    fun shouldAnnounce(proactive: Boolean, quietOn: Boolean, minuteOfDay: Int, start: Int, end: Int, priority: Boolean): Boolean =
        proactive && (priority || !quietOn || !inQuietHours(minuteOfDay, start, end))

    fun hhmm(minutes: Int) = "%02d:%02d".format((minutes / 60) % 24, minutes % 60)
}
