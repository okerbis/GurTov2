package com.jarvis.glasses.notify

import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.glasses.core.JarvisCore

/** Daily has its own opt-in listener. Never enumerate existing notifications, persist bodies or bind Reply actions. */
class DailyMessageService : NotificationListenerService() {
    private val window = AlertWindow()
    private var lastKey: String? = null
    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() {
        connected = false
        lastKey = null
        JarvisCore.clearFollowup()
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == lastKey) { lastKey = null; JarvisCore.clearFollowup() }
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.whatsapp") return
        val p = options(this)
        val name = p.getString("contact","").orEmpty()
        val group = p.getString("group","").orEmpty()
        if (name.isBlank() && group.isBlank()) return
        val r = runCatching { RawNotifications.from(sbn) }.getOrNull() ?: return
        if (r.isGroupSummary || r.isOngoing) return
        val grouped = group.isNotBlank() && r.groupChat && r.conversationTitle?.trim() == group
        if (!grouped && !MessageFollowup.selected(r,name)) return
        val msg = r.messages.lastOrNull()
        if (msg != null && msg.sender == null) return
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
            AlertWindow.Decision.ACCEPT -> lastKey = sbn.key
        }
        JarvisCore.init(this)
        JarvisCore.announceFollowup(result, if (!grouped) null else if (forbidden) "" else group)
    }
    companion object {
        var connected = false
            private set
        fun options(c: Context) = c.getSharedPreferences("daily_alerts",Context.MODE_PRIVATE)
    }
}
