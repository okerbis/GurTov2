package com.jarvis.glasses

import com.jarvis.glasses.assist.NotificationReminder
import com.jarvis.glasses.notify.NotificationItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Remind me about this" (R-C2): a notification becomes a local reminder, privacy first. */
class NotificationReminderTest {
    private val now = 1_766_000_000_000L

    private fun item(
        text: String, sender: String? = "Dana", app: String = "WhatsApp",
        sensitive: Boolean = false, fromSelf: Boolean = false,
    ) = NotificationItem(
        id = "id1", key = "k", pkg = "com.whatsapp", app = app, sender = sender, title = sender,
        text = text, timestamp = now, conversation = sender, sensitive = sensitive,
        replyable = true, fromSelf = fromSelf,
    )

    @Test fun buildsReminderFromNotification() {
        val r = NotificationReminder.from(item("can you call me back?"), now)!!
        assertEquals("Dana: can you call me back?", r.title)
        assertEquals(now + 60 * 60_000L, r.dueAt)         // default one hour
        assertTrue(!r.task)
    }

    @Test fun sensitiveNotificationIsNeverARemind() {
        assertNull(NotificationReminder.from(item("123456 is your code", sensitive = true), now))
    }

    @Test fun ownOutgoingMessageIsNotARemind() {
        assertNull(NotificationReminder.from(item("on my way", fromSelf = true), now))
    }

    @Test fun missingBodyFallsBackToTheApp() {
        val r = NotificationReminder.from(item("", sender = null), now)!!
        assertEquals("Follow up on WhatsApp", r.title)
    }

    @Test fun longBodyIsTruncatedAndWhitespaceCollapsed() {
        val r = NotificationReminder.from(item("a  b\n\nc " + "x".repeat(200)), now)!!
        assertTrue(r.title.startsWith("Dana: a b c "))
        assertTrue(r.title.length <= 200)
    }

    @Test fun delayIsRespectedAndClamped() {
        assertEquals(now + 5 * 60_000L, NotificationReminder.from(item("hi"), now, 5)!!.dueAt)
        assertEquals(now + 60_000L, NotificationReminder.from(item("hi"), now, 0)!!.dueAt)          // floor 1 min
        val max = 7 * 24 * 60 * 60_000L
        assertEquals(now + max, NotificationReminder.from(item("hi"), now, 999_999)!!.dueAt)        // ceil 7 days
    }

    @Test fun emptyEverythingYieldsNoReminder() {
        assertNull(NotificationReminder.from(item("   ", sender = null, app = ""), now))
    }
}
