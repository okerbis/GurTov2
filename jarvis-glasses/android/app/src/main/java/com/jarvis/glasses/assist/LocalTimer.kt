package com.jarvis.glasses.assist

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.ui.CommandCenterActivity

/** A single elapsed-realtime timer. The OS owns the alarm even if the UI process goes away. */
internal object LocalTimer {
    enum class Result { STARTED, BUSY, EXACT, NOTIFICATIONS, FAILED }
    const val CHANNEL = "daily_timers"
    private const val ID = 6012
    private fun state(c: Context) = c.getSharedPreferences("timer_v1", Context.MODE_PRIVATE)
    private fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun load(c: Context) = state(c).let { RunningTimer(it.getLong("end",0),it.getInt("boot",-2)) }
    private fun alarm(c: Context, end: Long) = PendingIntent.getBroadcast(c, ID,
        Intent(c,TimerReceiver::class.java).setAction("com.jarvis.glasses.COUNTDOWN.$end").putExtra("end",end),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    fun allowed(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "טיימרים", NotificationManager.IMPORTANCE_HIGH))
        return (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            nm.areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: 0) > 0
    }
    fun remaining(c: Context): Long {
        val timer = load(c)
        val elapsed = SystemClock.elapsedRealtime()
        return if (timer.left(elapsed, boot(c)) == 0 || !ReminderAlarms.exact(c)) 0 else timer.end - elapsed
    }
    @Synchronized fun start(c: Context, seconds: Int): Result {
        if (seconds !in 1..86400) return Result.FAILED
        if (!allowed(c)) return Result.NOTIFICATIONS
        if (!ReminderAlarms.exact(c)) return Result.EXACT
        if (remaining(c) > 0) return Result.BUSY
        val am = c.getSystemService(AlarmManager::class.java) ?: return Result.FAILED
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        return try {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,end,alarm(c,end))
            state(c).edit().putLong("end",end).putInt("boot",boot(c)).apply()
            Result.STARTED
        } catch (_: SecurityException) { Result.EXACT }
          catch (_: RuntimeException) { Result.FAILED }
    }
    @Synchronized fun cancel(c: Context): Boolean {
        val timer = load(c)
        if (timer.end <= 0) return false
        val active = timer.left(SystemClock.elapsedRealtime(),boot(c)) > 0
        state(c).edit().clear().apply()
        c.getSystemService(AlarmManager::class.java)?.cancel(alarm(c,timer.end))
        return active
    }
    @Synchronized fun finish(c: Context, end: Long): Boolean {
        if (!load(c).due(end,SystemClock.elapsedRealtime(),boot(c))) return false
        state(c).edit().clear().apply()
        if (allowed(c)) {
            val open = PendingIntent.getActivity(c,ID,Intent(c,CommandCenterActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("הטיימר הסתיים").setContentText("JARVIS Daily").setContentIntent(open).setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_HIGH).build()
            runCatching { c.getSystemService(NotificationManager::class.java)?.notify(ID,notification) }
        }
        return true
    }
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LocalTimer.finish(context,intent.getLongExtra("end",0L))) JarvisCore.timerFinished()
    }
}
