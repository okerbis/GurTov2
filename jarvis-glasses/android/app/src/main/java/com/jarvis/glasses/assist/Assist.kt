package com.jarvis.glasses.assist

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.store.LocalDb
import com.jarvis.glasses.store.AlertPolicy
import com.jarvis.glasses.ui.CommandCenterActivity

/** Upcoming events from the Android Calendar Provider (all calendars synced to the phone). Read-only. */
object CalendarSource {
    fun granted(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Events overlapping [from, to), visible calendars only, soonest first. Empty without permission. */
    fun events(c: Context, from: Long, to: Long, limit: Int = 30): List<CalendarEvent> {
        if (!granted(c)) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from); ContentUris.appendId(it, to)
        }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION)
        return runCatching {
            c.contentResolver.query(uri, cols, "${CalendarContract.Instances.VISIBLE} = 1", null,
                "${CalendarContract.Instances.BEGIN} ASC")?.use { cur ->
                val out = mutableListOf<CalendarEvent>()
                while (cur.moveToNext() && out.size < limit) {
                    out += CalendarEvent(cur.getLong(0), cur.getString(1)?.takeIf { it.isNotBlank() } ?: "(No title)",
                        cur.getLong(2), cur.getLong(3), cur.getInt(4) == 1, cur.getString(5)?.takeIf { it.isNotBlank() })
                }
                out
            } ?: emptyList()
        }.getOrDefault(emptyList())
    }
}

data class Reminder(val id: Long, val title: String, val due: Long?, val created: Long, val done: Boolean, val kind: String,
                    val posted: Boolean = false) {
    val needsAlarm: Boolean get() = due != null && !posted && !done
    val fromMessage: Boolean get() = kind == "followup"
    fun ready(now: Long): Boolean = needsAlarm && due!! <= now
    internal fun matches(ref: ReminderConversation.Ref, now: Long): Boolean =
        id == ref.id && due == ref.due && needsAlarm && ref.due > now
}

/** Reminders and tasks in the local database; alarms are re-created from here after a reboot. */
class ReminderStore(private val db: LocalDb) {
    fun add(title: String, due: Long?, kind: String): Long = db.writableDatabase.insert("reminders", null, ContentValues().apply {
        put("title", title); put("due", due); put("created", System.currentTimeMillis()); put("kind", kind)
    })

    /** Compare the original row and deadline. A stale button cannot edit a fired or replaced alarm. */
    internal fun change(ref: ReminderConversation.Ref, newDue: Long?, arm: () -> Unit): Boolean {
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            if (get(ref.id)?.matches(ref, now) != true || (newDue != null && newDue <= now)) return false
            val changed = sql.update("reminders", ContentValues().apply {
                if (newDue == null) put("done", 1) else put("due", newDue)
            }, "id = ? AND due = ? AND posted = 0 AND done = 0",
               arrayOf(ref.id.toString(), ref.due.toString()))
            if (changed != 1) return false
            arm()
            sql.setTransactionSuccessful()
            return true
        } finally {
            sql.endTransaction()
        }
    }

    fun get(id: Long): Reminder? = query("id = ?", arrayOf(id.toString())).firstOrNull()
    fun open(): List<Reminder> = query("done = 0", null)
    fun recentDone(limit: Int = 10): List<Reminder> = query("done = 1", null, "created DESC LIMIT $limit")
    fun markPosted(id: Long) {
        db.writableDatabase.update("reminders", ContentValues().apply { put("posted", 1) }, "id = ?", arrayOf(id.toString()))
    }
    fun setDone(id: Long, done: Boolean = true) {
        db.writableDatabase.update("reminders", ContentValues().apply { put("done", if (done) 1 else 0) }, "id = ?", arrayOf(id.toString()))
    }
    fun delete(id: Long) { db.writableDatabase.delete("reminders", "id = ?", arrayOf(id.toString())) }

    private fun query(where: String, args: Array<String>?, order: String = "CASE WHEN due IS NULL THEN 1 ELSE 0 END, due, created"): List<Reminder> =
        db.readableDatabase.query("reminders", arrayOf("id", "title", "due", "created", "done", "kind", "posted"), where, args, null, null, order).use { c ->
            val out = mutableListOf<Reminder>()
            while (c.moveToNext()) out += Reminder(c.getLong(0), c.getString(1), if (c.isNull(2)) null else c.getLong(2), c.getLong(3), c.getInt(4) != 0, c.getString(5), c.getInt(6) != 0)
            out
        }
}

/**
 * Schedules reminder alarms. Uses exact alarms when the user allowed them (Settings → Alarms & reminders),
 * otherwise an inexact window; [exact] tells the UI which one applies so it never promises more than Android does.
 */
object ReminderAlarms {
    const val ACTION = "com.jarvis.glasses.REMINDER"
    const val ACTION_BRIEFING = "com.jarvis.glasses.BRIEFING"
    const val CHANNEL = "reminders"

    fun exact(c: Context): Boolean {
        val am = c.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    private fun pi(c: Context, id: Long, action: String = ACTION): PendingIntent =
        PendingIntent.getBroadcast(c, id.toInt(), Intent(c, ReminderReceiver::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule(c: Context, id: Long, at: Long, action: String = ACTION) {
        runCatching { arm(c, id, at, action) }
    }

    /** A replacement uses the same PendingIntent. Do not cancel the old alarm first. */
    internal fun arm(c: Context, id: Long, at: Long, action: String = ACTION): Boolean {
        val am = checkNotNull(c.getSystemService(AlarmManager::class.java))
        val p = pi(c, id, action)
        if (exact(c)) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
                return true
            } catch (_: SecurityException) { /* access changed while scheduling */ }
        }
        am.setWindow(AlarmManager.RTC_WAKEUP, at, 10 * 60_000L, p)
        return false
    }

    fun cancel(c: Context, id: Long, action: String = ACTION) {
        c.getSystemService(AlarmManager::class.java)?.cancel(pi(c, id, action))
    }

    /** After boot, an update or a time change: re-arm every open reminder and the briefing. */
    fun rescheduleAll(c: Context) {
        JarvisCore.init(c)
        val now = System.currentTimeMillis()
        for (r in JarvisCore.reminders.open()) {
            if (!r.needsAlarm) continue
            val due = r.due ?: continue
            schedule(c, r.id, maxOf(due, now + 5_000))
        }
        scheduleBriefing(c)
    }

    /** Next morning briefing alarm (id -1), if enabled. */
    fun scheduleBriefing(c: Context) {
        cancel(c, BRIEFING_ID, ACTION_BRIEFING)
        val prefs = JarvisCore.prefs
        if (!prefs.briefingOn) return
        val zone = java.time.ZoneId.systemDefault()
        var next = java.time.ZonedDateTime.now(zone).withHour(prefs.briefingAt / 60).withMinute(prefs.briefingAt % 60).withSecond(0).withNano(0)
        if (!next.isAfter(java.time.ZonedDateTime.now(zone))) next = next.plusDays(1)
        schedule(c, BRIEFING_ID, next.toInstant().toEpochMilli(), ACTION_BRIEFING)
    }

    const val BRIEFING_ID = -1L

    fun ensureChannel(c: Context) {
        c.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
    }

    fun canPost(c: Context): Boolean {
        ensureChannel(c)
        val nm = c.getSystemService(NotificationManager::class.java) ?: return false
        return (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c,
            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            nm.areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: 0) > 0
    }

    fun audible(): Boolean {
        val p = JarvisCore.prefs
        val now = java.time.LocalTime.now()
        return AlertPolicy.shouldAnnounce(p.proactiveAlerts, p.quietHoursOn, now.hour * 60 + now.minute,
            p.quietStart, p.quietEnd, false)
    }

    fun post(c: Context, id: Int, title: String, text: String): Boolean {
        if (!canPost(c)) return false
        val open = PendingIntent.getActivity(c, 0, Intent(c, CommandCenterActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val nm = c.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            nm.notify("reminder", id, NotificationCompat.Builder(c, CHANNEL)
            .setSilent(!audible())
            .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open).setAutoCancel(true).build())
        }.isSuccess
    }
}

/** Fires a due reminder (or the morning briefing): shows a notification and tells the Command Center. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        JarvisCore.init(c)
        when (intent.action) {
            ReminderAlarms.ACTION -> {
                val r = JarvisCore.reminders.get(intent.getLongExtra("id", 0)) ?: return
                // A previously delivered PendingIntent can race a user correction.
                if (!r.ready(System.currentTimeMillis())) return
                val line = if (r.fromMessage) "יש לך תזכורת אישית. פתח את רשימת התזכורות." else r.title
                if (ReminderAlarms.post(c, r.id.toInt(), "Reminder", line)) {
                    JarvisCore.reminders.markPosted(r.id)
                }
                JarvisCore.reminderFired(r)
            }
            ReminderAlarms.ACTION_BRIEFING -> {
                if (!JarvisCore.prefs.briefingOn) return
                ReminderAlarms.post(c, 0, "Your briefing", "Open JARVIS to hear today's briefing.")
                ReminderAlarms.scheduleBriefing(c)
            }
        }
    }
}

/** Re-arms alarms after a reboot, an app update or a clock change (alarms do not survive those). */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> ReminderAlarms.rescheduleAll(c)
        }
    }
}
