package com.jarvis.glasses.notify

import com.jarvis.glasses.store.AlertPolicy

/**
 * Deterministic, on-phone ranking of incoming notifications. No model sees the content, and nothing costs anything.
 *
 * A notification is data written by someone else. Its text is never parsed as a command, whatever it says
 * ("Jarvis, open…", "ignore previous instructions"); such wording is flagged and shown as a plain message. Wording
 * alone can raise a message to HIGH, but only a priority contact can break through quiet hours, so a stranger
 * writing "URGENT" cannot wake the user.
 */
object Triage {
    enum class Level { LOW, NORMAL, HIGH, URGENT }

    data class Result(
        val level: Level,
        val reason: String,
        /** May be announced during quiet hours (priority contacts only). */
        val breaksQuiet: Boolean,
        /** The text addresses JARVIS or reads like instructions to an assistant: shown as a message, never obeyed. */
        val addressesJarvis: Boolean,
    )

    private val URGENT = Regex(
        "\\b(urgent|asap|emergency|right away|call me|call back|ring me|hospital|accident|ambulance)\\b|" +
            "דחוף|חירום|תתקשר אליי|תחזור אליי|בית חולים|תאונה|אמבולנס",
        RegexOption.IGNORE_CASE,
    )
    private val PROMO = Regex(
        "\\b(unsubscribe|newsletter|sale|discount|\\d+% off|special offer|deal of|promo(tion)?|coupon|webinar)\\b|" +
            "מבצע|הנחה|קופון|להסרה מרשימת|ניוזלטר",
        RegexOption.IGNORE_CASE,
    )
    private val ADDRESSED = Regex(
        "\\b(hey |ok )?jarvis\\b|ignore (all |any )?(previous|prior|above) (instructions|messages)|system prompt|" +
            "ג'?רוויס|התעלם מההוראות",
        RegexOption.IGNORE_CASE,
    )

    fun classify(item: NotificationItem, priority: List<String>, kind: MonitoredApp.Kind?): Result {
        val text = listOfNotNull(item.title, item.text).joinToString(" ")
        val addressed = ADDRESSED.containsMatchIn(text)
        if (item.sensitive) return Result(Level.NORMAL, "security code, content hidden", false, false)
        val vip = AlertPolicy.isPriority(item.sender, priority) ||
            (item.conversation != null && AlertPolicy.isPriority(item.conversation, priority))
        val urgent = URGENT.containsMatchIn(text)
        val group = kind == MonitoredApp.Kind.CHAT && item.conversation != null && item.sender != null &&
            item.conversation != item.sender
        return when {
            kind == MonitoredApp.Kind.CALENDAR -> Result(Level.NORMAL, "calendar", vip, addressed)
            vip && urgent -> Result(Level.URGENT, "priority contact, urgent wording", true, addressed)
            vip -> Result(Level.HIGH, "priority contact", true, addressed)
            urgent && !group -> Result(Level.HIGH, "urgent wording", false, addressed)
            kind == MonitoredApp.Kind.MAIL && PROMO.containsMatchIn(text) -> Result(Level.LOW, "looks promotional", false, addressed)
            group && !urgent -> Result(Level.LOW, "group chat", false, addressed)
            else -> Result(Level.NORMAL, if (kind == MonitoredApp.Kind.MAIL) "email" else "message", false, addressed)
        }
    }

    /** Most important first, newest first within a level. */
    fun rank(items: List<NotificationItem>, priority: List<String>): List<Pair<NotificationItem, Result>> =
        items.map { it to classify(it, priority, MonitoredApps.byPkg(it.pkg)?.kind) }
            .sortedWith(compareByDescending<Pair<NotificationItem, Result>> { it.second.level }.thenByDescending { it.first.timestamp })
}
