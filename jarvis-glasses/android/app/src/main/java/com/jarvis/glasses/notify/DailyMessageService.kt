package com.jarvis.glasses.notify

import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.glasses.core.JarvisCore

/** Daily has its own opt-in listener. Never enumerate existing notifications, persist bodies or bind Reply actions. */
class DailyMessageService : NotificationListenerService() {
    private val windows = listOf(AlertWindow(), AlertWindow())
    private val updates = ChatUpdates()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tickets = mutableMapOf<Boolean, Pair<String, Runnable>>()
    private var lastGroup = false
    private fun cancel(key: String) {
        tickets.filterValues { it.first == key }.keys.forEach { handler.removeCallbacks(tickets.remove(it)!!.second) }
        if (lastKey == key) { lastKey = null; JarvisCore.clearFollowup() }
    }
    private fun select(mute: Boolean): Boolean {
        val key = lastKey ?: return false
        val group = lastGroup
        val prefs = options(this)
        if (mute) {
            if (!group) return false
            prefs.edit().putBoolean("groupMuted", true).apply()
            cancel(key)
            return true
        }
        tickets.remove(group)?.let { handler.removeCallbacks(it.second) }
        val task = Runnable {
            tickets.remove(group)
            if (!connected || (group && prefs.getBoolean("groupMuted", false))) return@Runnable
            val sbn = runCatching { getActiveNotifications(arrayOf(key))?.singleOrNull() }.getOrNull() ?: return@Runnable
            if (sbn.key != key || sbn.packageName != "com.whatsapp") return@Runnable
            val r = runCatching { RawNotifications.from(sbn) }.getOrNull() ?: return@Runnable
            if (!updates.matches(r) || r.isOngoing || r.transfer || r.isGroupSummary || (r.messages.isNotEmpty() && r.messages.last().sender == null)) return@Runnable
            if (group) {
                if (!r.groupChat || r.conversationTitle?.trim() != prefs.getString("group","") || r.conversationTitle.isNullOrBlank()) return@Runnable
            } else if (!MessageFollowup.selected(r, prefs.getString("contact","").orEmpty())) return@Runnable
            JarvisCore.alertStillActive()
        }
        tickets[group] = key to task
        handler.postDelayed(task, 600_000L)
        return true
    }
    private var lastKey: String? = null
    override fun onListenerConnected() { connected = true; instance = this }
    override fun onListenerDisconnected() {
        connected = false
        instance = null
        handler.removeCallbacksAndMessages(null)
        tickets.clear()
        updates.clear()
        lastKey = null
        JarvisCore.clearFollowup()
    }
    override fun onDestroy() { if (instance === this) onListenerDisconnected(); super.onDestroy() }
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        updates.remove(sbn.key)
        cancel(sbn.key)
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.whatsapp") return
        val p = options(this)
        val name = p.getString("contact","").orEmpty()
        val group = p.getString("group","").orEmpty()
        if (name.isBlank() && group.isBlank()) return
        val r = runCatching { RawNotifications.from(sbn) }.getOrNull() ?: return
        if (r.isGroupSummary || r.isOngoing || r.transfer) return
        val grouped = group.isNotBlank() && r.groupChat && r.conversationTitle?.trim() == group
        val msg = r.messages.lastOrNull()
        if (msg != null && msg.sender == null) { cancel(sbn.key); return }
        if (!grouped && !MessageFollowup.selected(r,name)) return
        if (grouped && p.getBoolean("groupMuted", false)) return
        if (!updates.accept(r)) return
        tickets.remove(grouped)?.let { handler.removeCallbacks(it.second) }
        val window = windows[if (grouped) 1 else 0]
        val stamp = msg?.timestamp?.takeIf { it > 0 } ?: r.whenTime.takeIf { it > 0 } ?: r.postTime
        val blocked = p.getString("blocked","").orEmpty()
        val forbidden = r.visibilitySecret || r.messages.size > 1 || r.textLines.size > 1 ||
            listOfNotNull(r.title,r.text,r.bigText,r.subText,r.conversationTitle).any {
                SensitiveFilter.isSensitive(it) || MessageFollowup.privateTerm(it,blocked)
            }
        val body = msg?.text ?: r.bigText ?: r.text.orEmpty()
        val result = if (grouped) MessageFollowup.PRIVATE else MessageFollowup.describe(body,blocked,forbidden)
        when (window.accept(sbn.key, stamp, System.currentTimeMillis(), result)) {
            AlertWindow.Decision.IGNORE -> return
            AlertWindow.Decision.AMBIGUOUS -> { JarvisCore.clearFollowup(); return }
            AlertWindow.Decision.ACCEPT -> { lastKey = sbn.key; lastGroup = grouped }
        }
        JarvisCore.init(this)
        JarvisCore.announceFollowup(result, if (!grouped) null else if (forbidden) "" else group)
    }
    companion object {
        private var instance: DailyMessageService? = null
        internal fun choose(mute: Boolean) = instance?.select(mute) == true
        internal fun resetAlerts() {
            instance?.apply { handler.removeCallbacksAndMessages(null); tickets.clear(); lastKey = null }
        }
        var connected = false
            private set
        fun options(c: Context) = c.getSharedPreferences("daily_alerts",Context.MODE_PRIVATE)
    }
}
