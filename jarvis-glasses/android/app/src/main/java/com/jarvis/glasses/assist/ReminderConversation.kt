package com.jarvis.glasses.assist

import com.jarvis.glasses.voice.Hebrew

/** One proposal or one recently scheduled phone reminder. Never retains message bodies or sender names.
 * A button carries a generation, so an earlier card cannot act on a newer item.
 */
internal class ReminderConversation {
    data class Ref(val id: Long, val due: Long)
    sealed class Choice {
        data class Add(val product: String): Choice()
        data class Create(val product: String, val seconds: Int): Choice()
        data class Move(val ref: Ref, val seconds: Int): Choice()
        data class Cancel(val ref: Ref): Choice()
        object Dismiss: Choice()
        object Stale: Choice()
        object InvalidTime: Choice()
        object ListPhone: Choice()
    }

    private var product: String? = null
    private var ref: Ref? = null
    private var since = 0L
    var generation = 0L
        private set

    fun clear() {
        product = null
        ref = null
        generation++
    }

    fun offer(item: String, now: Long) {
        clear()
        product = item
        since = now
    }

    fun saved(id: Long, due: Long, now: Long) {
        clear()
        if (id > 0) ref = Ref(id, due)
        since = now
    }

    private fun expire(now: Long) {
        if (product != null && now - since !in 0 until OFFER_MS ||
            ref != null && now - since !in 0 until EDIT_MS) clear()
    }

    fun button(key: String, now: Long): Choice {
        expire(now)
        if (key.substringAfterLast(':').toLongOrNull() != generation) return Choice.Stale
        return when (key.substringBefore(':')) {
            "follow.add" -> add()
            "follow.dismiss" -> dismiss()
            "follow.hour" -> schedule(3600, false)
            "follow.two" -> schedule(7200, true)
            "follow.cancel" -> cancel()
            else -> Choice.Stale
        }
    }

    private fun add(): Choice = product?.let { clear(); Choice.Add(it) } ?: Choice.Stale
    private fun dismiss(): Choice = if (product == null) Choice.Stale else { clear(); Choice.Dismiss }
    private fun cancel(): Choice = ref?.let { clear(); Choice.Cancel(it) } ?: Choice.Stale

    private fun schedule(seconds: Int, edit: Boolean): Choice {
        val picked = product
        val current = ref
        return when {
            !edit && picked != null -> { clear(); Choice.Create(picked, seconds) }
            edit && current != null -> { clear(); Choice.Move(current, seconds) }
            else -> Choice.Stale
        }
    }

    /** Returns null only when the utterance belongs to another handler. */
    fun input(raw: String, now: Long): Choice? {
        expire(now)
        val s = Hebrew.normalize(raw).replaceFirst(wake,"").removeSuffix(" בבקשה")
        if (s in addPhrases) return add()
        if (product != null && s in setOf("לא","לא עכשיו","אל תוסיף","no thanks")) return dismiss()
        if (s in cancelPhrases) return cancel()
        if (s in listPhrases || localNumber.matches(s)) { clear(); return Choice.ListPhone }
        val correction = change.matchEntire(s)
        val create = request.matchEntire(s)
        if (correction != null || create != null) {
            val delay = (correction ?: create!!).groupValues[1]
                .removeSuffix(" על זה").removeSuffix(" about it").removeSuffix(" על כך").removeSuffix(" את זה")
            val seconds = (PhoneRequest.parse("timer $delay") as? PhoneRequest.Start)?.seconds
            // A complete, independent reminder keeps its own subject, even during a grocery offer.
            if (seconds == null && !timeOnly.matches(delay)) {
                clear()
                return null
            }
            if (seconds == null || badNumber.containsMatchIn(raw)) return Choice.InvalidTime
            return schedule(seconds, correction != null)
        }
        if (s in incomplete) return if (product != null || ref != null) Choice.InvalidTime else Choice.Stale
        clear()
        return null
    }

    companion object {
        const val OFFER_MS = 30_000L
        const val EDIT_MS = 120_000L
        private val wake = Regex("""^(?:ג'?א?רוויס|(?:hey )?jarvis) """)
        private val change = Regex("""(?:(?:לא )?(?:בעצם|התכוונתי|תשנה|תעדכן|actually|i meant|make it|instead)(?: את התזכורת)?(?: ל)? ?(?:בעוד |עוד |in )?|(?:תדחה את התזכורת ב|שנה את התזכורת ל))(.+)""")
        private val request = Regex("""(?:תזכיר לי|הזכר לי|תזכורת|remind me)(?: על זה| על כך| את זה| about it)? (?:בעוד|עוד|in) (.+)""")
        private val timeOnly = Regex("""(?:[\d ]+|[א-תa-z]+(?: [א-תa-z]+)? )?(?:שנייה|שניה|שניות|דקות|דקה|שעה|שעות|שעתיים|seconds?|minutes?|hours?)(?: וחצי)?""")
        private val badNumber = Regex("""[-−]\s*\d|\d[.,:]\d""")
        private val addPhrases = setOf("כן תוסיף","כן תוסיף את זה","כן תוסיף לרשימה","תוסיף את זה לרשימה",
            "תוסיף את זה לרשימת הקניות","כן תוסיף לרשימת הקניות","כן תוסיף את זה לרשימת הקניות",
            "תוסיף לרשימה","תוסיף לרשימת הקניות","add it to the shopping list","yes add it")
        private val cancelPhrases = setOf("בטל את התזכורת","תבטל את התזכורת","בטל את התזכורת הזאת",
            "תבטל את התזכורת הזו","בטל תזכורת אחרונה","cancel that reminder","cancel the reminder")
        private val incomplete = setOf("תזכיר לי","תזכיר לי על זה","תזכיר לי את זה","תזכיר לי על כך","remind me","remind me about it")
        private val listPhrases = setOf("רשימת התזכורות","מה התזכורות שלי","התזכורות שלי","list my reminders","list reminders")
        private val localNumber = Regex("""(?:ת?בטל תזכורת|cancel reminder) \d+""")
    }
}
