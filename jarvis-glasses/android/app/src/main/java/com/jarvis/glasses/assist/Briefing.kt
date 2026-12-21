package com.jarvis.glasses.assist

import com.jarvis.glasses.notify.NotificationItem
import com.jarvis.glasses.store.AlertPolicy
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class CalendarEvent(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val location: String?)

/**
 * The daily briefing, composed on the phone from real local data only (calendar, reminders, waiting
 * notifications, link state). It never quotes notification text, so codes and private content are not read aloud.
 */
object Briefing {
    private val HM = DateTimeFormatter.ofPattern("HH:mm")

    fun compose(now: Long, zone: ZoneId, events: List<CalendarEvent>, reminders: List<Pair<String, Long?>>,
                waiting: List<NotificationItem>, priority: List<String>, pcName: String, pcConnected: Boolean,
                glasses: String?): String {
        val t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        val endOfDay = t.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val greeting = when (t.hour) { in 4..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
        val parts = mutableListOf("$greeting, Mr. Kerbis.")

        val today = events.filter { it.end > now && it.begin < endOfDay }.sortedBy { it.begin }
        parts += if (today.isEmpty()) "There is nothing in your calendar for the rest of today."
        else {
            val names = today.take(4).map { e -> if (e.allDay) "${e.title} (all day)" else "${e.title} at ${fmt(e.begin, zone)}" }
            val more = if (today.size > 4) ", and ${today.size - 4} more" else ""
            "You have ${today.size} ${plural(today.size, "appointment")} left today: ${join(names)}$more."
        }

        val dueToday = reminders.filter { (_, due) -> due != null && due in now until endOfDay }.sortedBy { it.second }
        val tasks = reminders.count { it.second == null }
        if (dueToday.isNotEmpty()) parts += "${plural(dueToday.size, "Reminder", "Reminders")}: " +
            join(dueToday.take(4).map { (title, due) -> "$title at ${fmt(due!!, zone)}" }) + "."
        if (tasks > 0) parts += "$tasks open ${plural(tasks, "task")}."

        if (waiting.isEmpty()) parts += "No notifications are waiting."
        else {
            val vip = waiting.filter { AlertPolicy.isPriority(it.sender, priority) }.mapNotNull { it.sender }.distinct()
            val codes = waiting.count { it.sensitive }
            parts += "${waiting.size} ${plural(waiting.size, "notification")} ${if (waiting.size == 1) "is" else "are"} waiting" +
                (if (vip.isNotEmpty()) ", including ${join(vip.take(3))}" else "") + "." +
                (if (codes > 0) " $codes ${if (codes == 1) "looks" else "look"} like a security code, so I shall keep ${if (codes == 1) "it" else "them"} off the screen." else "")
        }

        parts += if (pcConnected) "Your PC${if (pcName.isNotBlank()) ", $pcName," else ""} is connected." else "Your PC is not connected."
        if (glasses != null) parts += glasses
        return parts.joinToString(" ")
    }

    private fun fmt(ms: Long, zone: ZoneId) = HM.format(Instant.ofEpochMilli(ms).atZone(zone))
    private fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) one else many
    private fun join(xs: List<String>) = when (xs.size) { 0 -> ""; 1 -> xs[0]; else -> xs.dropLast(1).joinToString(", ") + " and " + xs.last() }
}
