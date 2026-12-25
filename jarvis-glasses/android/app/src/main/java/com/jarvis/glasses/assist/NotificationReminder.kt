package com.jarvis.glasses.assist

import com.jarvis.glasses.notify.NotificationItem

/**
 * Turns a stored notification into a local reminder request ("remind me about this").
 *
 * Privacy policy, deliberately strict:
 *  - A sensitive notification never becomes a reminder. Sensitive items are already
 *    dropped before storage (see [com.jarvis.glasses.notify.NotificationHub.onPosted]),
 *    and this refuses them again as a guard so a security code can never land in a
 *    reminder title that a lock-screen alarm would later show.
 *  - The user's own outgoing messages (`fromSelf`) are not reminders about anything.
 *  - Everything stays on the phone; nothing here is sent to the PC.
 *
 * The result is a plain [ParsedReminder] with a default delay, so the reminder store
 * and alarm scheduler are reached exactly as a spoken "remind me" would reach them.
 */
object NotificationReminder {
    /** Default when the user just says "remind me about this" with no time. */
    const val DEFAULT_DELAY_MIN = 60L
    private const val MAX_BODY = 80
    private val WS = Regex("\\s+")

    fun from(item: NotificationItem, now: Long, delayMinutes: Long = DEFAULT_DELAY_MIN): ParsedReminder? {
        if (item.sensitive || item.fromSelf) return null
        val who = (item.sender ?: item.app).trim()
        val body = item.text.trim().replace(WS, " ")
        val title = when {
            body.isEmpty() && who.isEmpty() -> return null
            body.isEmpty() -> "Follow up on ${item.app}".trim()
            who.isEmpty() -> body.take(MAX_BODY)
            else -> "$who: ${body.take(MAX_BODY)}"
        }
        val due = now + delayMinutes.coerceIn(1, 7 * 24 * 60) * 60_000L
        return ParsedReminder(title.take(200), due, task = false)
    }
}
