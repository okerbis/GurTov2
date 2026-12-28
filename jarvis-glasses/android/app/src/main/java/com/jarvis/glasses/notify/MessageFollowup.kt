package com.jarvis.glasses.notify

import com.jarvis.glasses.voice.Hebrew

/** A single, short lived, one-use description. No message body, sender or notification key here. */
internal class MessageFollowup {
    data class Meaning(val title: String, val product: String? = null, val hint: String? = null)
    private var latest: Meaning? = null
    private var since = 0L
    fun clear() { latest = null }
    fun remember(value: Meaning, now: Long) {
        latest = if (latest != null && now - since in 0 until TTL) PRIVATE else value
        since = now
    }
    fun take(now: Long): Meaning? {
        val answer = latest
        clear()
        return answer?.takeIf { now - since in 0 until TTL }
    }

    companion object {
        const val TTL = 90_000L
        val PRIVATE = Meaning("כדאי שתבדוק בעצמך.")
        private val grocery = setOf("חלב","לחם","ביצים","מים","קפה","אורז","סוכר","חמאה","גבינה","עגבניות","מלפפונים","תפוחים","בננות","יוגורט","פסטה","שמן","מלח","ירקות","פירות","טחינה")
        private val request = Regex("""(?:(?:אתה )?(?:תוכל|יכול|אפשר|תצליח) (?:להביא|לקנות|לאסוף)|(?:תביא|תקנה|תאסוף))(?: לי| לנו)? (?:בבקשה )?([א-ת]+)(?: בבקשה)?""")
        private val unsafe = Regex("""דחוף|חשוב|חירום|סוד|קוד|אימות|רפוא|תאונ|משטר|בנק|כסף|חולה|בית חולים|סיסמ|הריון|היריון|פרטי|להסתיר|עכשיו|מיד|ג.?רוויס|ביטל|לא צריך|אל ת|[0-9@:/]|[a-z]""",RegexOption.IGNORE_CASE)
        private val allowed = "אם אתה בדרך הביתה היום יכול תוכל עובר ליד הסופר בסופר בחנות לקנות להביא תביא תקנה תעצור חסר חסרה נגמר נגמרו לנו לי את אין כבר נשאר נשארה רק מעט טיפת שכחנו בבקשה צריך צריכים תוכלי כשאתה חוזר מהמכולת במכולת אהוב שלי מותק אז אולי אפשר למכולת לסופר לבית של יש עוד מה שם מחר מהסופר".split(" ").toSet()
        private val wake = Regex("""^(?:ג'?א?רוויס|(?:hey )?jarvis) """)
        fun alertChoice(s: String) = when (Hebrew.normalize(s).replaceFirst(wake,"")) {
            "תזכיר לי על ההודעה", "תזכיר לי על ההודעה בעוד עשר דקות", "תזכיר לי על ההודעה בעוד 10 דקות" -> "later"
            "השתק את הקבוצה הזאת", "תשתיק את הקבוצה הזאת", "תתעלם מהקבוצה הזאת" -> "mute"
            else -> null
        }
        fun isQuestion(s: String) = Hebrew.normalize(s).replaceFirst(wake,"") in setOf(
            "על מה זה","על מה מדובר","מה היא כתבה","מה היא כתבה לי","מה היא שאלה","מה היא רוצה",
            "מה היא אמרה","מה כתוב בהודעה","מה כתוב שם","מה ההודעה","על מה ההודעה",
            "על מה ההודעה מאשתי","מה אשתי כתבה","מה היא ביקשה","what is it about","what did she say",
            "what did she write","what's it about","what did she ask")
        fun privateTerm(s: String, blocked: String): Boolean {
            val text = Hebrew.normalize(s)
            return blocked.split(',', '\n',';').map { Hebrew.normalize(it) }.any { it.isNotBlank() && text.contains(it) }
        }
        fun describe(body: String, blocked: String, hidden: Boolean = false): Meaning {
            if (hidden || body.isBlank() || body.length > 160 || SensitiveFilter.isSensitive(body) ||
                privateTerm(body, blocked) || body.any { it == '\n' || it == '…' } || "..." in body) return PRIVATE
            val s = Hebrew.normalize(body)
            if (unsafe.containsMatchIn(body) || unsafe.containsMatchIn(s)) return PRIVATE
            if (s in setOf("מתי אתה מגיע","מתי תגיע","מתי אתה חוזר","מתי אתה מגיע הביתה","עוד כמה זמן אתה מגיע"))
                return Meaning("היא שואלת מתי תגיע.")
            if (s in setOf("תתקשר כשתוכל","תתקשר אלי כשתוכל","תתקשר אליי כשתוכל"))
                return Meaning("היא מבקשת שתתקשר כשתוכל.")
            val direct = request.matchEntire(s)?.groupValues?.get(1)
            if (direct != null && direct in grocery) return Meaning("היא מבקשת שתביא $direct.",direct)
            // Indirect wording: only a short sequence of known words can be offered to a local classifier.
            // No names, arbitrary words, numbers or actual product are carried by the hint.
            val words = s.split(" ")
            val token = words.singleOrNull { it.removePrefix("ה") in grocery } ?: return PRIVATE
            if (words.size !in 3..18 || words.any { it != token && it !in allowed }) return PRIVATE
            val hint = words.joinToString(" ") { if (it == token) "מוצר" else it }
            return Meaning(PRIVATE.title,token.removePrefix("ה"),hint)
        }
        fun selected(r: RawNotification, name: String): Boolean {
            if (name.isBlank() || r.pkg != "com.whatsapp" || r.isGroupSummary || r.isOngoing || r.groupChat) return false
            val last = r.messages.lastOrNull()
            if (last != null && last.sender?.trim() != name) return false
            if (!r.conversationTitle.isNullOrBlank() && r.conversationTitle.trim() != name) return false
            return (r.title?.trim() == name || (last != null && r.title.isNullOrBlank()))
        }
    }
}

/** Compare only notification identity, time and the bounded classifier result. No raw text. */
internal class AlertWindow {
    enum class Decision { ACCEPT, IGNORE, AMBIGUOUS }
    private var lastStamp = -1L
    private var lastKey: String? = null
    private var lastKind = 0

    fun accept(key: String, sent: Long, now: Long, meaning: MessageFollowup.Meaning): Decision {
        if (sent <= 0 || now - sent !in -5_000L until MessageFollowup.TTL || sent < lastStamp)
            return Decision.IGNORE
        if (sent == lastStamp) {
            if (lastKey == key && lastKind == meaning.hashCode()) return Decision.IGNORE
            return Decision.AMBIGUOUS
        }
        lastStamp = sent
        lastKey = key
        lastKind = meaning.hashCode()
        return Decision.ACCEPT
    }
}

/** In-memory only. Android post time changes on re-publication, even without new mail. */
internal class ChatUpdates {
    private val seen = linkedMapOf<String, Pair<Long, String>>()
    fun clear() = seen.clear()
    fun remove(key: String) { seen.remove(key) }
    private fun identity(r: RawNotification): String {
        val last = r.messages.lastOrNull()
        return NotificationParser.stableId(r.conversationTitle ?: r.title, last?.sender,
            last?.text ?: r.bigText ?: r.text ?: r.textLines.lastOrNull(), last?.timestamp?.takeIf { it > 0 } ?: 0L)
    }
    fun matches(r: RawNotification) = seen[r.key]?.second == identity(r)
    fun accept(r: RawNotification): Boolean {
        if (r.isGroupSummary || r.isOngoing || r.transfer) return false
        val last = r.messages.lastOrNull()
        if (last != null && last.sender == null) return false
        val stamp = last?.timestamp?.takeIf { it > 0 } ?: 0L
        val identity = identity(r)
        val previous = seen[r.key]
        if (previous != null && (previous.second == identity ||
                (previous.first > 0 && stamp < previous.first))) return false
        seen[r.key] = stamp to identity
        if (seen.size > 32) seen.remove(seen.keys.first())
        return true
    }
}

/** Fixed, non-sliding voice cooldown. No trailing playback of a burst. */
internal class VoiceCooldown {
    private val spoken = linkedMapOf<String, Long>()
    fun allow(chat: String?, now: Long): Boolean {
        val generic = chat.isNullOrBlank() || chat.equals("WhatsApp", true) || chat.equals("WhatsApp Business", true)
        val key = if (generic) "" else NotificationParser.stableId(chat)
        val interval = if (generic) 60_000L else 15_000L
        spoken.entries.removeAll { now - it.value >= 60_000L }
        if (now - (spoken[key] ?: (now - interval)) < interval) return false
        spoken[key] = now
        if (spoken.size > 128) spoken.remove(spoken.keys.first())
        return true
    }
}
