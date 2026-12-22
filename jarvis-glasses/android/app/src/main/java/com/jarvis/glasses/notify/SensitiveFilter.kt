package com.jarvis.glasses.notify

/**
 * Detects authentication codes and similar secrets in notification text, and prepares notification context for
 * any AI request. Rule: sensitive items are never included; other items are sent with numbers, links and
 * addresses redacted, and are marked as personal data so the PC router keeps them on local models.
 */
object SensitiveFilter {
    private val KEYWORDS = Regex(
        "(?i)(\\bcode\\b|\\bcodes\\b|verif|one[- ]time|\\botp\\b|\\b2fa\\b|two[- ]factor|passcode|password|\\bpin\\b|" +
            "security code|login|log in|sign[- ]?in|authenticat|confirm your|reset|קוד|אימות|סיסמ|הזדהות|כניסה|חד[- ]פעמי|אבטחה)"
    )
    // 4-8 digits, optionally split as 123-456 / 123 456, or a short letter prefix such as G-123456.
    private val CODE = Regex("(?<![\\d.,])(?:[A-Z]{1,3}-)?\\d{3,4}[- ]?\\d{2,4}(?![\\d.,])|(?<![\\d.,])\\d{4,8}(?![\\d.,])")
    private val BARE = Regex("""^\s*\d{3,4}[- ]?\d{1,4}[.!]?\s*$""")
    private val PASSWORD = Regex("""(?i)(password|passcode|סיסמ[הא]|\botp\b|\bpin\b)\s*[:=]\s*\S+""")
    private val STRONG = Regex("(?i)(is your (verification |security |login |one[- ]time )?code|your code is|קוד האימות|קוד הכניסה|G-\\d{6})")
    private val CARD = Regex("\\b(?:\\d{4}[ -]?){3}\\d{4}\\b")
    private val URL = Regex("(?i)\\bhttps?://\\S+|\\bwww\\.\\S+")
    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val DIGITS = Regex("\\d[\\d -]{2,}\\d")

    fun isSensitive(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        if (BARE.matches(text) || PASSWORD.containsMatchIn(text)) return true
        if (STRONG.containsMatchIn(text) || CARD.containsMatchIn(text)) return true
        return KEYWORDS.containsMatchIn(text) && CODE.containsMatchIn(text.replace(Regex("""[.,](?!\d)"""), " "))
    }

    fun redact(text: String): String = text
        .replace(URL, "[link]")
        .replace(EMAIL, "[email]")
        .replace(CARD, "[number]")
        .replace(DIGITS, "[number]")

    /** Context lines for an AI request: sensitive items dropped entirely, the rest redacted. */
    fun forAi(items: List<NotificationItem>, maxItems: Int = 20): List<String> = items
        .asSequence()
        .filter { !it.sensitive && !it.fromSelf && !isSensitive(it.text) && !isSensitive(it.title) }
        .take(maxItems)
        .map { "${it.app}: ${redact(it.sender ?: it.title ?: "")}: ${redact(it.text).take(300)}" }
        .toList()
}
