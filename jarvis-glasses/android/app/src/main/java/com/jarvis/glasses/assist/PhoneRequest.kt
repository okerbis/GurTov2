package com.jarvis.glasses.assist

import com.jarvis.glasses.voice.Hebrew

/** Only explicit, complete commands can start or stop a countdown. No LLM output is parsed here. */
internal sealed class PhoneRequest {
    data class Start(val seconds: Int) : PhoneRequest()
    data class AskClaude(val text: String) : PhoneRequest()
    object TimerHelp : PhoneRequest()
    object Remaining : PhoneRequest()
    object Stop : PhoneRequest()
    object Claude : PhoneRequest()

    companion object {
        private val ask = Regex("""^(?:(?:ת?שאל)(?: את)? (?:קלוד|קלאוד|claude)|ask claude)(?:[ ,:]+(.+))?$""",RegexOption.IGNORE_CASE)
        private val wake = Regex("""^(?:ג['׳]?א?רוויס|jarvis)[ ,]+""",RegexOption.IGNORE_CASE)
        private val command = Regex("""^(?:(?:תפעיל|הפעל|שים|תשים|התחל|תתחיל|קבע|תקבע)(?: לי)? |(?:start|set)(?: a )? ?)?(?:טיימר|טימר|timer)(?: (.*))?$""")
        private val simple = mapOf("אחת" to 1, "אחד" to 1, "שתי" to 2, "שני" to 2, "שלוש" to 3, "שלושה" to 3,
            "ארבע" to 4, "ארבעה" to 4, "חמש" to 5, "חמישה" to 5, "שש" to 6, "שבע" to 7, "שמונה" to 8, "תשע" to 9,
            "עשר" to 10, "עשרה" to 10, "חמש עשרה" to 15, "עשרים" to 20, "שלושים" to 30, "ארבעים" to 40,
            "ארבעים וחמש" to 45, "חמישים" to 50, "שישים" to 60, "תשעים" to 90,
            "one" to 1, "two" to 2, "three" to 3, "five" to 5, "ten" to 10)
        private val singular = mapOf("שנייה" to 1, "שניה" to 1, "דקה" to 60, "דקה וחצי" to 90, "שתי דקות וחצי" to 150,
            "דקותיים" to 120, "שתי דקות" to 120, "שתי שניות" to 2, "שעתיים וחצי" to 9000, "שעה" to 3600, "חצי דקה" to 30, "חצי שעה" to 1800,
            "רבע שעה" to 900, "שעה וחצי" to 5400, "שעתיים" to 7200, "a minute" to 60)
        private val unit = Regex("""(.+?) (שניות|שניה|שנייה|דקות|דקה|שעות|שעה|seconds?|minutes?|hours?)( וחצי)?""")
        fun parse(raw: String): PhoneRequest? {
            val input = raw.trim().replaceFirst(wake, "")
            ask.matchEntire(input)?.let { m ->
                val question = m.groupValues[1].trim()
                return if (question.isBlank()) Claude else AskClaude(question)
            }
            val text = Hebrew.normalize(input).removeSuffix(" בבקשה")
                .replace("טימר", "טיימר").replace("טיימר של ", "טיימר ").replace("טיימר למשך ", "טיימר ")
            when (text) {
                "פתח קלוד", "פתח את קלוד", "תפתח את קלוד", "open claude" -> return Claude
                "עצור טיימר","בטל טיימר","תעצור את הטיימר","עצור את הטיימר","תעצור טיימר","בטל את הטיימר","תבטל את הטיימר","תבטל טיימר","cancel timer","stop timer" -> return Stop
                "כמה זמן נשאר","כמה נשאר בטיימר","כמה זמן נשאר בטיימר","כמה נשאר לטיימר","כמה זמן נשאר לטיימר","מה מצב הטיימר","time left","timer status" -> return Remaining
            }
            val m = command.matchEntire(text) ?: return null
            // Normalisation discards signs and punctuation. Never reinterpret a negative or a decimal.
            if (Regex("""[-−]\s*\d|\d[.,:]\d""").containsMatchIn(input.replace("ל-","ל").replace("ל־","ל"))) return TimerHelp
            val arg = m.groupValues[1].removePrefix("ל").trim().removePrefix("for ")
            val seconds = singular[arg] ?: run {
                val (number, dimension, half) = unit.matchEntire(arg)?.destructured ?: return TimerHelp
                val amount = number.toIntOrNull() ?: simple[number] ?: run {
                    val pieces = number.split(" ו", limit = 2)
                    val tens = simple[pieces[0]] ?: return TimerHelp
                    val ones = simple[pieces.getOrNull(1)] ?: return TimerHelp
                    if (tens !in 20..90 || tens % 10 != 0 || ones !in 1..9) return TimerHelp
                    tens + ones
                }
                if (amount !in 1..86400) return TimerHelp
                val multiplier = when (dimension) {
                    "שעה","שעות","hour","hours" -> 3600
                    "דקה","דקות","minute","minutes" -> 60
                    else -> 1
                }
                if (half.isNotEmpty() && multiplier == 1) return TimerHelp
                amount * multiplier + if (half.isEmpty()) 0 else multiplier / 2
            }
            return if (seconds in 1..86400) Start(seconds) else TimerHelp
        }
        fun duration(s: Int): String {
            val units = listOf(s / 3600 to "שעות", (s / 60) % 60 to "דקות", s % 60 to "שניות")
            return units.filter { it.first > 0 }.joinToString(" ו־") { (n, label) ->
                when {
                    n != 1 -> "$n $label"
                    label == "שעות" -> "שעה"
                    label == "דקות" -> "דקה"
                    else -> "שנייה"
                }
            }.ifEmpty { "0 שניות" }
        }
    }
}

internal data class RunningTimer(val end: Long, val boot: Int) {
    fun left(now: Long, currentBoot: Int): Int = if (currentBoot != boot || now >= end) 0
        else ((end - now + 999L) / 1000L).coerceIn(0,86400).toInt()
    fun due(ticket: Long, now: Long, currentBoot: Int) = end > 0 && end == ticket && boot == currentBoot && now >= end
}
