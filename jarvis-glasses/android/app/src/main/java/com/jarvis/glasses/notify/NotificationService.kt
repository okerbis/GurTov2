package com.jarvis.glasses.notify

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.glasses.core.JarvisCore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Android's notification listener. Only the packages the user selected are read; everything else is ignored
 * without being parsed or stored. Parsing and storage happen off the main thread in [NotificationCenter].
 */
class JarvisNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        JarvisCore.init(this)
        val active = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
        NotificationCenter.connected(active)
    }

    override fun onListenerDisconnected() = NotificationCenter.disconnected()
    override fun onNotificationPosted(sbn: StatusBarNotification) = NotificationCenter.posted(sbn)
    override fun onNotificationRemoved(sbn: StatusBarNotification) = NotificationCenter.removed(sbn)
}

/** StatusBarNotification → [RawNotification]: only the fields the parser needs. */
object RawNotifications {
    fun from(sbn: StatusBarNotification): RawNotification {
        val n = sbn.notification
        val e = n.extras ?: Bundle()
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val me = style?.user?.name?.toString()
        val messages = style?.messages.orEmpty().mapNotNull { m ->
            val text = m.text?.toString() ?: return@mapNotNull null
            val who = m.person?.name?.toString()
            RawMessage(if (who == null || (me != null && who == me && m.person?.key == style?.user?.key)) null else who, text, m.timestamp)
        }
        return RawNotification(
            key = sbn.key, pkg = sbn.packageName, postTime = sbn.postTime, whenTime = n.`when`,
            transfer = sbn.packageName.startsWith("com.whatsapp") && (n.category in setOf(Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS) ||
                e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) || e.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || e.getInt(Notification.EXTRA_PROGRESS) > 0),
            isGroupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isOngoing = sbn.isOngoing || n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
            title = (e.getCharSequence(Notification.EXTRA_TITLE_BIG) ?: e.getCharSequence(Notification.EXTRA_TITLE))?.toString(),
            text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            subText = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            conversationTitle = style?.conversationTitle?.toString() ?: e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            groupChat = style?.isGroupConversation == true,
            messages = messages,
            textLines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() }.orEmpty(),
            hasReplyAction = replyAction(n) != null,
            visibilitySecret = n.visibility == Notification.VISIBILITY_SECRET,
        )
    }

    /** The action Android lets other apps answer with free text (RemoteInput), if the notification offers one. */
    fun replyAction(n: Notification): Notification.Action? {
        fun ok(a: Notification.Action) = a.remoteInputs?.any { it.allowFreeFormInput } == true && a.actionIntent != null
        n.actions?.firstOrNull { ok(it) }?.let { return it }
        @Suppress("DEPRECATION")
        return runCatching { Notification.WearableExtender(n).actions.firstOrNull { ok(it) } }.getOrNull()
    }
}

/**
 * Owns notification capture: de-duplication ([NotificationHub]), storage, retention and the live reply actions.
 * Reply actions are kept in memory only, for notifications that are still showing, because Android cannot
 * send a RemoteInput reply once the source notification is gone.
 */
object NotificationCenter {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private class Binding(val action: Notification.Action, val ids: Set<String>, val pkg: String)
    private val replyActions = ConcurrentHashMap<String, Binding>()

    private fun bind(raw: RawNotification, n: Notification) {
        replyActions.remove(raw.key)
        val action = RawNotifications.replyAction(n) ?: return
        val items = NotificationParser.parse(raw)
        if (items.any { it.sensitive }) return
        val ids = items.filter { it.destination() != null }.map { it.id }.toSet()
        if (ids.isNotEmpty()) replyActions[raw.key] = Binding(action, ids, raw.pkg)
    }

    fun preferencesChanged() {
        replyActions.entries.removeIf { !enabled() || it.value.pkg !in JarvisCore.prefs.notifyApps }
    }
    private val chatUpdates = ChatUpdates()
    private lateinit var hub: NotificationHub
    lateinit var repo: NotificationRepo
        private set
    @Volatile var listenerConnected = false
        private set

    fun init(repo: NotificationRepo) {
        this.repo = repo
        hub = NotificationHub(repo)
        worker.execute { hub.retentionDays = JarvisCore.prefs.retentionDays; hub.purge() }
    }

    fun hasAccess(c: Context) = NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName)

    /** Settings screen for this app's listener access (falls back to the general list on older devices). */
    fun accessIntent(c: Context): Intent =
        if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(c, JarvisNotificationService::class.java).flattenToString())
        else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    private fun enabled() = JarvisCore.prefs.watchNotifications

    fun connected(active: List<StatusBarNotification>) {
        listenerConnected = true
        if (!enabled()) { main.post { JarvisCore.notificationsChanged(emptyList()) }; return }
        val apps = JarvisCore.prefs.notifyApps
        val mine = active.filter { it.packageName in apps }
        replyActions.clear()
        chatUpdates.clear()
        val raws = mine.map { sbn -> RawNotifications.from(sbn).also { bind(it, sbn.notification); if (it.pkg.startsWith("com.whatsapp")) chatUpdates.accept(it) } }
        worker.execute {
            hub.reconcile(mine.map { it.key }.toSet())
            if (enabled()) raws.forEach { hub.onPosted(it, JarvisCore.prefs.notifyApps) }   // catch up on what arrived while the listener was off
            hub.purge()
            main.post { JarvisCore.notificationsChanged(emptyList()) }
        }
    }

    fun disconnected() { listenerConnected = false; replyActions.clear(); main.post { JarvisCore.notificationsChanged(emptyList()) } }

    fun posted(sbn: StatusBarNotification) {
        if (!enabled()) return
        val apps = JarvisCore.prefs.notifyApps
        if (sbn.packageName !in apps) return
        val raw = RawNotifications.from(sbn)
        bind(raw, sbn.notification)
        val fresh = !raw.pkg.startsWith("com.whatsapp") || chatUpdates.accept(raw)
        worker.execute {
            if (!enabled()) return@execute
            val r = hub.onPosted(raw, JarvisCore.prefs.notifyApps)
            main.post {
                ReplyTracker.observe(r.ownMessages)
                if (r.newItems.isNotEmpty()) JarvisCore.notificationsChanged(if (fresh) r.newItems else emptyList())
            }
        }
    }

    fun removed(sbn: StatusBarNotification) {
        replyActions.remove(sbn.key)
        chatUpdates.remove(sbn.key)
        if (sbn.packageName !in JarvisCore.prefs.notifyApps) return
        worker.execute { if (hub.onRemoved(sbn.key) > 0) main.post { JarvisCore.notificationsChanged(emptyList()) } }
    }

    fun ticket(item: NotificationItem): Any? {
        if (!listenerConnected || !enabled() || item.pkg !in JarvisCore.prefs.notifyApps ||
            item.destination() == null) return null
        return replyActions[item.key]?.takeIf { it.pkg == item.pkg && item.id in it.ids }
    }

    fun canReply(item: NotificationItem) = ticket(item) != null

    /** Reads on the worker thread; [done] runs on the main thread. */
    fun <T> read(block: (NotificationRepo) -> T, done: (T) -> Unit) { worker.execute { val v = block(repo); main.post { done(v) } } }

    fun markRead(ids: Collection<String>) = worker.execute { ids.forEach { repo.markRead(it) }; main.post { JarvisCore.notificationsChanged(emptyList()) } }

    fun applyRetention(days: Int) = worker.execute { hub.retentionDays = days; hub.purge(); main.post { JarvisCore.notificationsChanged(emptyList()) } }

    fun deleteHistory() {
        replyActions.clear()
        worker.execute { repo.deleteAll(); main.post { JarvisCore.notificationsChanged(emptyList()) } }
    }

    /**
     * Sends [text] through the notification's own reply action. Call only after the user confirmed the exact text.
     * Returns false when Android no longer offers the action (the notification was dismissed or updated without one).
     */
    fun sendReply(c: Context, item: NotificationItem, text: String, approved: Any): Boolean {
        if (!hasAccess(c) || ticket(item) !== approved || approved !is Binding) return false
        val action = approved.action
        val inputs = action.remoteInputs?.filter { it.allowFreeFormInput }?.toTypedArray() ?: return false
        if (inputs.isEmpty()) return false
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val fill = Intent()
        RemoteInput.addResultsToIntent(inputs, fill, results)
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return runCatching { action.actionIntent.send(c, 0, fill); true }.getOrDefault(false)
    }
}

/**
 * Honest reply status: a reply counts as shown by the app only when the app re-posts its notification with the
 * user's own message in it (WhatsApp does this). Otherwise the result stays "handed to the app".
 */
object ReplyTracker {
    private data class Pending(val text: String, val item: NotificationItem, val done: (Boolean) -> Unit)
    private val pending = mutableListOf<Pending>()
    private val main = Handler(Looper.getMainLooper())

    fun expect(item: NotificationItem, text: String, timeoutMs: Long = 8_000, done: (Boolean) -> Unit) {
        val p = Pending(text.trim(), item, done)
        pending += p
        main.postDelayed({ if (pending.remove(p)) done(false) }, timeoutMs)
    }

    fun observe(own: List<NotificationItem>) {
        if (own.isEmpty() || pending.isEmpty()) return
        val hit = pending.filter { p -> own.any { p.item.matchesEcho(it, p.text) } }
        hit.forEach { pending.remove(it); it.done(true) }
    }
}
