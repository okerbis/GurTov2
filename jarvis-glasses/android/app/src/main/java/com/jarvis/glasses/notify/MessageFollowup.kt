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
        fun isQuestion(s: String) = Hebrew.normalize(s).removePrefix("ג׳רוויס ").removePrefix("ג'רוויס ") in
            setOf("על מה זה","על מה מדובר","מה היא כתבה","מה היא שאלה","מה היא רוצה","מה כתוב בהודעה","מה כתוב שם","מה ההודעה","על מה ההודעה","what is it about","what did she say","what's it about")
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
