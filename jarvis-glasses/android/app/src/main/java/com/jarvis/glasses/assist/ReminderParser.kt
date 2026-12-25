package com.jarvis.glasses.assist

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** A reminder or task asked for in plain Hebrew or English. [dueAt] is null for a task without a time. */
data class ParsedReminder(val title: String, val dueAt: Long?, val task: Boolean)

/**
 * Small, predictable parser for "remind me" requests, handled on the phone (nothing is sent to the PC).
 * Understands relative times ("בעוד 10 דקות", "in 2 hours", "בעוד חצי שעה"), clock times ("ב-18:30", "at 6pm")
 * and "tomorrow"/"מחר". Anything it does not understand is left in the title rather than guessed.
 */
object ReminderParser {
    private val TRIGGER = Regex("^\\s*(?:(?:jarvis|ג['׳]?א?רוויס)[,\\s]+)?(?:(?:please|בבקשה)\\s+)?(remind me|set a reminder|reminder|תזכיר(?:י)? לי|הזכר(?:י)? לי|תזכורת|add (?:a )?task|new task|הוסף משימה|משימה)(?=\\s|[:,]|$)\\s*[:,]?\\s*", RegexOption.IGNORE_CASE)
    private val TASK_WORDS = Regex("task|משימה", RegexOption.IGNORE_CASE)

    private val NUM_WORDS = mapOf(
        "a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "five" to 5.0, "ten" to 10.0, "fifteen" to 15.0,
        "twenty" to 20.0, "thirty" to 30.0, "half an" to 0.5, "half a" to 0.5,
        "ארבע" to 4.0, "שש" to 6.0, "שבע" to 7.0, "שמונה" to 8.0, "תשע" to 9.0, "חמש עשרה" to 15.0,
        "עשרים" to 20.0, "שלושים" to 30.0, "ארבעים" to 40.0, "ארבעים וחמש" to 45.0,
        "דקה" to 1.0, "שתי" to 2.0, "שלוש" to 3.0, "חמש" to 5.0, "עשר" to 10.0, "רבע" to 0.25, "חצי" to 0.5,
    )
    private val REL_EN = Regex("\\bin\\s+(\\d+(?:\\.\\d+)?|half an|half a|an|a|one|two|three|five|ten|fifteen|twenty|thirty)\\s+(seconds?|secs?|minutes?|mins?|hours?|hrs?|days?)\\b", RegexOption.IGNORE_CASE)
    private val REL_HE = Regex("""(?:^|\s)(?:בעוד|עוד)\s+(?:(\d+(?:\.\d+)?|שתי|שלוש|ארבע|חמש|שש|שבע|שמונה|תשע|עשר|חמש עשרה|עשרים|שלושים|ארבעים|ארבעים וחמש|רבע|חצי)\s+)?(שניות|שנייה|שניה|דקות|דקה|שעות|שעה|שעתיים|ימים|יום|יומיים)( וחצי)?(?=\s|[.,!?]|$)""")
    private val AT_EN = Regex("\\bat\\s+(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm)?\\b", RegexOption.IGNORE_CASE)
    private val AT_HE = Regex("(?:^|\\s)(?:ב-?|בשעה\\s+)(\\d{1,2})[:.](\\d{2})")
    private val CLOCK = Regex("(?:^|\\s)(\\d{1,2}):(\\d{2})(?=\\s|$)")
    private val TOMORROW = Regex("\\btomorrow\\b|מחר", RegexOption.IGNORE_CASE)
    private val TONIGHT = Regex("\\btonight\\b|\\bthis evening\\b|הערב")
    // Connector words only ("to", "that", "about", "על"); a Hebrew infinitive such as "לבדוק" keeps its ל.
    private val LEADING = Regex("^(?:to|that|about|על)\\s+|^ש(?=\\S)", RegexOption.IGNORE_CASE)

    fun isReminderRequest(text: String) = TRIGGER.containsMatchIn(text)

    fun parse(text: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): ParsedReminder? {
        val trig = TRIGGER.find(text) ?: return null
        val task = TASK_WORDS.containsMatchIn(trig.value)
        var rest = text.substring(trig.range.last + 1)
        val base = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        var due: ZonedDateTime? = null

        REL_EN.find(rest)?.let { m ->
            val n = m.groupValues[1].lowercase().let { it.toDoubleOrNull() ?: NUM_WORDS[it] ?: 1.0 }
            if (!n.isFinite() || n <= 0 || n > 2_592_000) return null
            due = plus(base, n, m.groupValues[2].lowercase()); rest = rest.removeRange(m.range)
        } ?: REL_HE.find(rest)?.let { m ->
            val unit = m.groupValues[2]
            val n = when {
                unit == "שעתיים" || unit == "יומיים" -> 2.0
                m.groupValues[1].isEmpty() -> 1.0
                else -> m.groupValues[1].toDoubleOrNull() ?: NUM_WORDS[m.groupValues[1]] ?: 1.0
            }
            if (!n.isFinite() || n <= 0 || n > 2_592_000) return null
            val half = if (m.groupValues[3].isNotEmpty()) 0.5 else 0.0
            if (half > 0 && unit.startsWith("שנ")) return null
            due = plus(base, n + half, unit)
            rest = rest.removeRange(m.range)
        }

        if (due == null) {
            if (Regex("""^(?:בעוד|עוד|in)\s""", RegexOption.IGNORE_CASE).containsMatchIn(rest.trim())) return null
            val tomorrow = TOMORROW.containsMatchIn(rest)
            val clock: LocalTime? = AT_EN.find(rest)?.let { m ->
                var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toIntOrNull() ?: 0
                val ap = m.groupValues[3].lowercase()
                if (ap == "pm" && h < 12) h += 12
                if (ap == "am" && h == 12) h = 0
                rest = rest.removeRange(m.range)
                if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
            } ?: (AT_HE.find(rest) ?: CLOCK.find(rest))?.let { m ->
                val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
                rest = rest.removeRange(m.range)
                if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
            } ?: if (TONIGHT.containsMatchIn(rest)) LocalTime.of(19, 0) else if (tomorrow) LocalTime.of(9, 0) else null
            if (clock != null) {
                var d = base.with(clock).withSecond(0).withNano(0)
                if (tomorrow) d = d.plusDays(1) else if (!d.isAfter(base)) d = d.plusDays(1)
                due = d
            }
            rest = rest.replace(TOMORROW, " ").replace(TONIGHT, " ")
        }

        val title = rest.replace(Regex("\\s+"), " ").trim().replace(LEADING, "").trim().trimEnd('.', '!', '?', ',')
        if (title.isEmpty()) return null
        return ParsedReminder(title.take(200), due?.toInstant()?.toEpochMilli(), task || due == null)
    }

    private fun plus(base: ZonedDateTime, n: Double, unit: String): ZonedDateTime {
        val minutes = when {
            unit.startsWith("sec") || unit.startsWith("שנ") -> n / 60.0
            unit.startsWith("min") || unit.startsWith("דק") -> n
            unit.startsWith("h") || unit.startsWith("שע") -> n * 60
            else -> n * 1440
        }
        return base.plusSeconds(kotlin.math.round(minutes * 60).toLong().coerceAtLeast(1L))
    }
}
