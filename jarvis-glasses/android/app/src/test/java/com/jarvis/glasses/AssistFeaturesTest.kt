package com.jarvis.glasses

import com.jarvis.glasses.assist.Briefing
import com.jarvis.glasses.assist.CalendarEvent
import com.jarvis.glasses.assist.ReminderParser
import com.jarvis.glasses.notify.NotificationItem
import com.jarvis.glasses.store.AlertPolicy
import com.jarvis.glasses.voice.SpeechIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AssistFeaturesTest {
    private val zone = ZoneId.of("Asia/Jerusalem")
    private val now = ZonedDateTime.of(2026, 12, 21, 16, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private fun at(h: Int, m: Int, plusDays: Long = 0) = now.withHour(h).withMinute(m).plusDays(plusDays).toInstant().toEpochMilli()

    @Test fun relativeReminders() {
        val a = ReminderParser.parse("תזכיר לי בעוד 10 דקות לבדוק את התנור", nowMs, zone)!!
        assertEquals("לבדוק את התנור", a.title)
        assertEquals(nowMs + 10 * 60_000, a.dueAt)
        val b = ReminderParser.parse("remind me in 2 hours to call the bank", nowMs, zone)!!
        assertEquals("call the bank", b.title)
        assertEquals(nowMs + 2 * 3_600_000, b.dueAt)
        assertEquals(nowMs + 30 * 60_000, ReminderParser.parse("תזכיר לי בעוד חצי שעה להוציא כביסה", nowMs, zone)!!.dueAt)
        assertEquals(nowMs + 2 * 3_600_000, ReminderParser.parse("תזכיר לי בעוד שעתיים לצאת", nowMs, zone)!!.dueAt)
        assertEquals(nowMs + 30 * 60_000, ReminderParser.parse("Remind me in half an hour to stretch", nowMs, zone)!!.dueAt)
    }

    @Test fun clockTimesRollToTheNextOccurrence() {
        assertEquals(at(18, 30), ReminderParser.parse("תזכיר לי ב-18:30 אימון", nowMs, zone)!!.dueAt)
        assertEquals(at(9, 0, 1), ReminderParser.parse("remind me at 9am to send the invoice", nowMs, zone)!!.dueAt)
        assertEquals(at(18, 0), ReminderParser.parse("remind me at 6pm to leave", nowMs, zone)!!.dueAt)
        assertEquals(at(8, 15, 1), ReminderParser.parse("תזכיר לי מחר ב-8:15 להתקשר לרופא", nowMs, zone)!!.dueAt)
        assertEquals(at(9, 0, 1), ReminderParser.parse("remind me tomorrow to water the plants", nowMs, zone)!!.dueAt)
        assertEquals("water the plants", ReminderParser.parse("remind me tomorrow to water the plants", nowMs, zone)!!.title)
    }

    @Test fun tasksAndNonRequests() {
        val t = ReminderParser.parse("add task buy batteries", nowMs, zone)!!
        assertTrue(t.task); assertNull(t.dueAt); assertEquals("buy batteries", t.title)
        val h = ReminderParser.parse("הוסף משימה לקנות סוללות", nowMs, zone)!!
        assertTrue(h.task); assertEquals("לקנות סוללות", h.title)
        assertNull(ReminderParser.parse("what time is it", nowMs, zone))
        assertNull(ReminderParser.parse("remind me", nowMs, zone))
        assertFalse(ReminderParser.isReminderRequest("open chrome"))
    }

    @Test fun quietHoursWrapPastMidnight() {
        assertTrue(AlertPolicy.inQuietHours(23 * 60 + 30, 23 * 60, 7 * 60))
        assertTrue(AlertPolicy.inQuietHours(6 * 60, 23 * 60, 7 * 60))
        assertFalse(AlertPolicy.inQuietHours(7 * 60, 23 * 60, 7 * 60))
        assertTrue(AlertPolicy.inQuietHours(13 * 60, 12 * 60, 14 * 60))
        assertFalse(AlertPolicy.inQuietHours(13 * 60, 12 * 60, 12 * 60))
        assertFalse("priority still waits when alerts are off", AlertPolicy.shouldAnnounce(false, true, 600, 0, 1, true))
        assertTrue("priority contacts break through", AlertPolicy.shouldAnnounce(true, true, 23 * 60 + 30, 23 * 60, 7 * 60, true))
        assertFalse(AlertPolicy.shouldAnnounce(true, true, 23 * 60 + 30, 23 * 60, 7 * 60, false))
        assertTrue(AlertPolicy.isPriority("Maya Cohen", listOf("maya")))
        assertFalse(AlertPolicy.isPriority("Dana", listOf("maya")))
        assertFalse(AlertPolicy.isPriority(null, listOf("maya")))
    }

    @Test fun briefingUsesOnlyRealDataAndHidesCodes() {
        val events = listOf(CalendarEvent(1, "Training", at(18, 30), at(19, 30), false, null),
            CalendarEvent(2, "Dentist", at(10, 0, 1), at(11, 0, 1), false, "Clinic"))
        val items = listOf(
            NotificationItem("1", "k", "com.whatsapp", "WhatsApp", "Maya", "Maya", "Running late", nowMs, null, false, true),
            NotificationItem("2", "k2", "com.google.android.gm", "Gmail", "Bank", "Bank", "Your code is 123456", nowMs, null, true, false))
        val text = Briefing.compose(nowMs, zone, events, reminders = listOf("Call the bank" to at(17, 0)), waiting = items,
            priority = listOf("maya"), pcName = "DESK", pcConnected = true, glasses = null)
        assertTrue(text, text.contains("Training at 18:30"))
        assertFalse(text, text.contains("Dentist"))
        assertTrue(text, text.contains("Call the bank at 17:00"))
        assertTrue(text, text.contains("2 notifications"))
        assertTrue(text, text.contains("Maya"))
        assertFalse(text, text.contains("123456"))
        val empty = Briefing.compose(nowMs, zone, emptyList(), emptyList(), emptyList(), emptyList(), "", false, null)
        assertTrue(empty, empty.contains("nothing in your calendar"))
        assertTrue(empty, empty.contains("PC is not connected"))
    }

    @Test fun speechHelpers() {
        assertTrue(SpeechIO.isHebrew("מה המצב?"))
        assertFalse(SpeechIO.isHebrew("Good evening, sir."))
        assertFalse(SpeechIO.isHebrew("12:30"))
        assertEquals(1, SpeechIO.wordIndexAt("Good evening, sir.", 0))
        assertEquals(2, SpeechIO.wordIndexAt("Good evening, sir.", 5))
        assertEquals(3, SpeechIO.wordIndexAt("Good evening, sir.", 14))
    }

    @Test fun parsedReminderHasTitle() { assertNotNull(ReminderParser.parse("תזכורת: לשלם חשבון חשמל", nowMs, zone)) }
}
