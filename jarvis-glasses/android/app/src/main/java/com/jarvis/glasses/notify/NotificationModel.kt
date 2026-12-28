package com.jarvis.glasses.notify

import java.security.MessageDigest

/** Apps JARVIS can watch in this version. Nothing is captured until the user grants access and selects an app. */
data class MonitoredApp(val pkg: String, val name: String, val kind: Kind) {
    enum class Kind { CHAT, MAIL, CALENDAR }
}

object MonitoredApps {
    val SUPPORTED = listOf(
        MonitoredApp("com.whatsapp", "WhatsApp", MonitoredApp.Kind.CHAT),
        MonitoredApp("com.whatsapp.w4b", "WhatsApp Business", MonitoredApp.Kind.CHAT),
        MonitoredApp("com.google.android.gm", "Gmail", MonitoredApp.Kind.MAIL),
        MonitoredApp("com.microsoft.office.outlook", "Outlook", MonitoredApp.Kind.MAIL),
        MonitoredApp("com.google.android.calendar", "Google Calendar", MonitoredApp.Kind.CALENDAR),
    )
    val DEFAULT_SELECTION: Set<String> = emptySet()
    fun byPkg(pkg: String) = SUPPORTED.firstOrNull { it.pkg == pkg }
}

/** One message inside a MessagingStyle notification. [sender] is null for the user's own messages. */
data class RawMessage(val sender: String?, val text: String, val timestamp: Long)

/** Plain copy of what Android exposes for one notification (see [RawNotifications]); testable without Android. */
data class RawNotification(
    val key: String,
    val pkg: String,
    val postTime: Long,
    val whenTime: Long,
    val isGroupSummary: Boolean = false,
    val isOngoing: Boolean = false,
    val title: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val subText: String? = null,
    val conversationTitle: String? = null,
    val messages: List<RawMessage> = emptyList(),
    val textLines: List<String> = emptyList(),
    val hasReplyAction: Boolean = false,
    val visibilitySecret: Boolean = false,
    val groupChat: Boolean = false,
    val transfer: Boolean = false,
)

/** A stored notification entry: one message, one e-mail line or one event. */
data class NotificationItem(
    /** Stable id: the same message re-posted, updated or re-grouped maps to the same id. */
    val id: String,
    val key: String,
    val pkg: String,
    val app: String,
    val sender: String?,
    val title: String?,
    val text: String,
    val timestamp: Long,
    val conversation: String?,
    val sensitive: Boolean,
    val replyable: Boolean,
    val fromSelf: Boolean = false,
    val dismissed: Boolean = false,
    val read: Boolean = false,
) {
    fun destination(): String? {
        if (sensitive || dismissed || fromSelf || !replyable) return null
        val target = conversation ?: title ?: return null
        if (target.isBlank()) return null
        return if (sender != null && target != sender) "Chat: $target\nMessage from: $sender"
            else "Chat: $target"
    }

    fun matchesEcho(own: NotificationItem, body: String) =
        own.fromSelf && pkg == own.pkg && key == own.key && conversation == own.conversation &&
            own.text.trim() == body.trim()
}

object NotificationParser {
    private const val MAX_TEXT = 2_000

    private fun clean(s: String?): String? = s?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_TEXT)?.ifEmpty { null }

    fun stableId(vararg parts: Any?): String {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update((it?.toString() ?: "\u0000").toByteArray()); md.update(0x1f) }
        return md.digest().take(16).joinToString("") { "%02x".format(it) }
    }

    /**
     * Splits one Android notification into stored items, or none. Group summaries ("5 messages from 2 chats") and
     * ongoing notifications are skipped because the per-conversation notifications carry the same content.
     */
    fun parse(raw: RawNotification, appName: String = MonitoredApps.byPkg(raw.pkg)?.name ?: raw.pkg): List<NotificationItem> {
        val common = listOfNotNull(raw.title, raw.subText, raw.conversationTitle).joinToString(" ")
        val hidden = raw.visibilitySecret || SensitiveFilter.isSensitive(common) ||
            listOfNotNull(raw.title, raw.subText, raw.conversationTitle, raw.text, raw.bigText)
                .any { SensitiveFilter.isSensitive(it) } ||
            listOfNotNull(raw.text, raw.bigText).any { SensitiveFilter.isSensitive("$common $it") }
        return split(raw, appName).map { item ->
            val secret = hidden || item.sensitive || SensitiveFilter.isSensitive(item.text) ||
                SensitiveFilter.isSensitive("$common ${item.sender.orEmpty()} ${item.text}")
            if (secret) item.copy(sensitive = true, sender = null, title = null, text = "",
                conversation = null, replyable = false) else item
        }
    }

    private fun split(raw: RawNotification, appName: String): List<NotificationItem> {
        if (raw.isGroupSummary || raw.isOngoing || raw.transfer) return emptyList()
        val conv = clean(raw.conversationTitle)
        if (raw.messages.isNotEmpty()) {
            return raw.messages.mapNotNull { m ->
                val text = clean(m.text) ?: return@mapNotNull null
                val sender = clean(m.sender)
                val fromSelf = m.sender == null
                NotificationItem(
                    id = stableId(raw.pkg, conv ?: clean(raw.title), sender, m.timestamp, text),
                    key = raw.key, pkg = raw.pkg, app = appName, sender = sender ?: conv ?: clean(raw.title),
                    title = conv ?: clean(raw.title), text = text, timestamp = m.timestamp, conversation = conv ?: clean(raw.title),
                    sensitive = raw.visibilitySecret || SensitiveFilter.isSensitive(text),
                    replyable = raw.hasReplyAction && (!raw.groupChat || conv != null),
                    fromSelf = fromSelf,
                )
            }
        }
        if (raw.textLines.isNotEmpty()) {
            val title = clean(raw.title)
            return raw.textLines.mapNotNull { line ->
                val text = clean(line) ?: return@mapNotNull null
                NotificationItem(stableId(raw.pkg, title, text), raw.key, raw.pkg, appName, null, title, text,
                    raw.whenTime.takeIf { it > 0 } ?: raw.postTime, null,
                    raw.visibilitySecret || SensitiveFilter.isSensitive("$title $text"), false)
            }
        }
        val title = clean(raw.title)
        val text = clean(raw.bigText) ?: clean(raw.text) ?: return if (title != null) listOf(single(raw, appName, title, title)) else emptyList()
        return listOf(single(raw, appName, title, text))
    }

    private fun single(raw: RawNotification, appName: String, title: String?, text: String): NotificationItem {
        val ts = raw.whenTime.takeIf { it > 0 } ?: raw.postTime
        return NotificationItem(stableId(raw.pkg, title, ts, text), raw.key, raw.pkg, appName,
            sender = title, title = title, text = text, timestamp = ts, conversation = null,
            sensitive = raw.visibilitySecret || SensitiveFilter.isSensitive("${title.orEmpty()} $text"),
            replyable = raw.hasReplyAction && !raw.groupChat)
    }
}

/** Storage used by [NotificationHub]; SQLite in the app, in memory in tests. */
interface NotificationRepo {
    /** Inserts the item unless its id exists. Returns true when it was new. */
    fun insertIfNew(item: NotificationItem): Boolean
    /** Marks all items that came from [key] as dismissed. Returns how many changed. */
    fun dismissKey(key: String): Int
    fun markRead(id: String)
    fun recent(limit: Int, includeDismissed: Boolean = true): List<NotificationItem>
    fun get(id: String): NotificationItem?
    fun waitingCount(): Int
    fun activeKeys(): Set<String>
    fun purgeOlderThan(cutoffMs: Long): Int
    fun deleteAll()
}

class MemoryNotificationRepo : NotificationRepo {
    private val items = LinkedHashMap<String, NotificationItem>()
    override fun insertIfNew(item: NotificationItem): Boolean {
        if (items.containsKey(item.id)) return false
        items[item.id] = item; return true
    }
    override fun dismissKey(key: String): Int {
        var n = 0
        items.replaceAll { _, v -> if (v.key == key && !v.dismissed) { n++; v.copy(dismissed = true) } else v }
        return n
    }
    override fun markRead(id: String) { items[id]?.let { items[id] = it.copy(read = true) } }
    override fun recent(limit: Int, includeDismissed: Boolean) =
        items.values.filter { includeDismissed || !it.dismissed }.sortedByDescending { it.timestamp }.take(limit)
    override fun get(id: String) = items[id]
    override fun waitingCount() = items.values.count { !it.dismissed && !it.read && !it.fromSelf }
    override fun activeKeys() = items.values.filter { !it.dismissed }.map { it.key }.toSet()
    override fun purgeOlderThan(cutoffMs: Long): Int {
        val old = items.values.filter { it.timestamp < cutoffMs }.map { it.id }
        old.forEach { items.remove(it) }; return old.size
    }
    override fun deleteAll() = items.clear()
}

/**
 * Applies Android's posted/updated/removed callbacks to the store without duplicates:
 * group summaries are ignored, a re-posted (updated) notification only adds the messages that are new, and a
 * removed notification marks its items dismissed instead of deleting the history.
 */
class NotificationHub(private val repo: NotificationRepo, private val clock: () -> Long = System::currentTimeMillis) {
    data class Posted(val newItems: List<NotificationItem>, val ownMessages: List<NotificationItem>)

    var retentionDays: Int = 7
        set(v) { field = v.coerceIn(1, 90) }

    fun onPosted(raw: RawNotification, enabled: Set<String>): Posted {
        if (raw.pkg !in enabled) return Posted(emptyList(), emptyList())
        val items = NotificationParser.parse(raw)
        val fresh = items.filter { !it.sensitive && repo.insertIfNew(it) }
        return Posted(fresh.filter { !it.fromSelf }, fresh.filter { it.fromSelf })
    }

    fun onRemoved(key: String): Int = repo.dismissKey(key)

    /** After (re)connecting: anything we think is active but Android no longer shows was dismissed meanwhile. */
    fun reconcile(activeKeys: Set<String>): Int = (repo.activeKeys() - activeKeys).sumOf { repo.dismissKey(it) }

    fun purge(): Int = repo.purgeOlderThan(clock() - retentionDays * 86_400_000L)
}
