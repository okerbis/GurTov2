package com.jarvis.glasses

import com.jarvis.glasses.notify.MemoryNotificationRepo
import com.jarvis.glasses.notify.MonitoredApps
import com.jarvis.glasses.notify.NotificationHub
import com.jarvis.glasses.notify.NotificationParser
import com.jarvis.glasses.notify.RawMessage
import com.jarvis.glasses.notify.RawNotification
import com.jarvis.glasses.notify.SensitiveFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** All notification content below is synthetic test data. */
class NotificationHubTest {
    private val wa = "com.whatsapp"
    private val all = MonitoredApps.SUPPORTED.map { it.pkg }.toSet()
    private val repo = MemoryNotificationRepo()
    private var now = 1_800_000_000_000L
    private val hub = NotificationHub(repo) { now }

    private fun chat(key: String, vararg msgs: RawMessage, conv: String? = null, title: String = "Test Contact") =
        RawNotification(key = key, pkg = wa, postTime = now, whenTime = now, title = title, text = msgs.last().text,
            conversationTitle = conv, messages = msgs.toList(), hasReplyAction = true)

    @Test fun groupSummariesAndOngoingAreIgnored() {
        val summary = RawNotification("k0", wa, now, now, isGroupSummary = true, title = "WhatsApp", text = "5 messages from 2 chats")
        val ongoing = RawNotification("k1", wa, now, now, isOngoing = true, title = "Checking for new messages")
        assertTrue(hub.onPosted(summary, all).newItems.isEmpty())
        assertTrue(hub.onPosted(ongoing, all).newItems.isEmpty())
        assertEquals(0, repo.waitingCount())
    }

    @Test fun updatedConversationAddsOnlyNewMessages() {
        val m1 = RawMessage("Test Contact", "Running ten minutes late", 1000)
        val first = hub.onPosted(chat("k", m1), all)
        assertEquals(1, first.newItems.size)
        val m2 = RawMessage("Test Contact", "Order me a coffee?", 2000)
        val second = hub.onPosted(chat("k", m1, m2), all)            // WhatsApp re-posts the whole thread
        assertEquals(listOf("Order me a coffee?"), second.newItems.map { it.text })
        val again = hub.onPosted(chat("k", m1, m2), all)             // identical re-post (e.g. re-grouping)
        assertTrue(again.newItems.isEmpty())
        assertEquals(2, repo.waitingCount())
    }

    @Test fun ownRepliesAreNotNewItemsButAreReportedForConfirmation() {
        val m1 = RawMessage("Test Contact", "Are you coming?", 1000)
        hub.onPosted(chat("k", m1), all)
        val mine = RawMessage(null, "On my way", 3000)
        val posted = hub.onPosted(chat("k", m1, mine), all)
        assertTrue(posted.newItems.isEmpty())
        assertEquals(listOf("On my way"), posted.ownMessages.map { it.text })
        assertEquals(1, repo.waitingCount())
    }

    @Test fun groupChatKeepsSenderAndConversation() {
        val items = NotificationParser.parse(chat("g", RawMessage("Dana", "Tonight at 8?", 5), conv = "Family", title = "Family"))
        assertEquals("Dana", items.single().sender)
        assertEquals("Family", items.single().conversation)
    }

    @Test fun dismissedNotificationsAreKeptAsHistoryButNotWaiting() {
        hub.onPosted(chat("k", RawMessage("Test Contact", "hi", 1)), all)
        assertEquals(1, hub.onRemoved("k"))
        assertEquals(0, repo.waitingCount())
        assertEquals(1, repo.recent(10).size)
        assertEquals(0, hub.onRemoved("k"))
    }

    @Test fun reconcileDismissesWhatAndroidNoLongerShows() {
        hub.onPosted(chat("a", RawMessage("A", "one", 1)), all)
        hub.onPosted(chat("b", RawMessage("B", "two", 2)), all)
        assertEquals(1, hub.reconcile(setOf("b")))
        assertEquals(setOf("b"), repo.activeKeys())
    }

    @Test fun unselectedAppsAreNotCaptured() {
        val posted = hub.onPosted(chat("k", RawMessage("X", "secret plans", 1)), setOf("com.google.android.gm"))
        assertTrue(posted.newItems.isEmpty())
        assertEquals(0, repo.recent(10).size)
    }

    @Test fun gmailInboxLinesAndSingleMail() {
        val inbox = RawNotification("m", "com.google.android.gm", now, 42, title = "2 new messages",
            textLines = listOf("Bank   Your statement is ready", "School   Trip on Thursday"))
        assertEquals(2, hub.onPosted(inbox, all).newItems.size)
        val single = RawNotification("m2", "com.microsoft.office.outlook", now, 43, title = "Boss", text = "Budget",
            bigText = "Budget\nPlease review the numbers")
        val item = hub.onPosted(single, all).newItems.single()
        assertEquals("Boss", item.sender)
        assertEquals("Budget Please review the numbers", item.text)
        assertEquals("Outlook", item.app)
        assertTrue(hub.onPosted(single.copy(postTime = now + 5), all).newItems.isEmpty())   // updated, same content
    }

    @Test fun retentionPurgesOldItems() {
        hub.retentionDays = 7
        hub.onPosted(chat("old", RawMessage("A", "old news", now - 8 * 86_400_000L)), all)
        hub.onPosted(chat("new", RawMessage("B", "fresh", now - 1_000)), all)
        assertEquals(1, hub.purge())
        assertEquals(listOf("fresh"), repo.recent(10).map { it.text })
    }

    @Test fun authenticationCodesAreDetected() {
        val codes = listOf(
            "Your verification code is 482913", "G-583920 is your Google verification code",
            "קוד האימות שלך הוא 5521", "Use 123-456 to sign in", "Your OTP: 90817", "קוד כניסה: 7781",
            "Card 4580 1234 5678 9012 was charged")
        codes.forEach { assertTrue(it, SensitiveFilter.isSensitive(it)) }
        val normal = listOf("Meeting moved to 14:30", "Running ten minutes late", "See you at 8", "Budget for 2027 is attached",
            "Order 12345 has shipped")
        normal.forEach { assertFalse(it, SensitiveFilter.isSensitive(it)) }
    }

    @Test fun aiContextExcludesSensitiveItemsAndRedactsTheRest() {
        hub.onPosted(RawNotification("otp", wa, now, 1, title = "Bank", text = "Your verification code is 482913"), all)
        hub.onPosted(chat("k", RawMessage("Test Contact", "Call me at 054-1234567 or mail test@example.com, see https://example.com/x", 2)), all)
        val lines = SensitiveFilter.forAi(repo.recent(10))
        assertEquals(1, lines.size)
        assertFalse(lines.single().contains("482913"))
        assertFalse(lines.single().contains("1234567"))
        assertFalse(lines.single().contains("example.com"))
        assertTrue(lines.single().contains("[number]") && lines.single().contains("[email]") && lines.single().contains("[link]"))
    }

    @Test fun secretVisibilityMarksItemsSensitive() {
        val item = NotificationParser.parse(RawNotification("s", wa, now, 1, title = "X", text = "hello", visibilitySecret = true)).single()
        assertTrue(item.sensitive)
    }

    @Test fun selectionStartsEmpty() {
        val m = chat("k", RawMessage("Dana", "hello", now))
        assertTrue(hub.onPosted(m, MonitoredApps.DEFAULT_SELECTION).newItems.isEmpty())
        assertTrue(repo.recent(10).isEmpty())
    }

    @Test fun secretsNeverReachTheStoreOrReplyTracker() {
        val m = chat("k", RawMessage("Dana", "hello", now))
        val secret = "Your OTP: 548921."
        for (raw in listOf(m.copy(title = secret), m.copy(conversationTitle = secret),
            m.copy(visibilitySecret = true), m.copy(subText = secret), m.copy(messages = emptyList(), text = secret),
            chat("k", RawMessage(null, "123456", now)), chat("k", RawMessage("password: example", "hi", now)))) {
            val result = hub.onPosted(raw, all)
            assertTrue(result.newItems.isEmpty() && result.ownMessages.isEmpty())
            val hidden = NotificationParser.parse(raw).single()
            assertTrue(hidden.sensitive && hidden.sender == null && hidden.title == null &&
                hidden.conversation == null && hidden.text.isEmpty() && hidden.destination() == null)
        }
        assertTrue(repo.recent(10).isEmpty())
    }

    @Test fun groupReplyIncludesDestinationAndAuthorAndRejectsUnnamedGroup() {
        val raw = chat("g", RawMessage("Dana", "OK?", now), conv = "Family").copy(groupChat = true)
        val item = NotificationParser.parse(raw).single()
        assertEquals("Chat: Family\nMessage from: Dana", item.destination())
        assertEquals(null, NotificationParser.parse(raw.copy(conversationTitle = null)).single().destination())
        assertEquals(null, item.copy(dismissed = true).destination())
    }

    @Test fun replyEchoMustBelongToTheSameChatAndBeNew() {
        val m = chat("g", RawMessage("Dana", "OK?", now), conv = "Family")
        val item = hub.onPosted(m, all).newItems.single()
        val raw = chat("g", RawMessage(null, "Yes", now + 1), conv = "Family")
        val mine = hub.onPosted(raw, all).ownMessages.single()
        assertTrue(item.matchesEcho(mine, "Yes"))
        assertFalse(item.matchesEcho(mine.copy(conversation = "Team"), "Yes"))
        assertFalse(item.matchesEcho(mine.copy(key = "other"), "Yes"))
        assertTrue(hub.onPosted(raw, all).ownMessages.isEmpty())
    }

    @Test fun postingAnAlertDoesNotCompleteTheTask() {
        val due = com.jarvis.glasses.assist.Reminder(1, "Example", now, now, false, "reminder")
        assertTrue(due.needsAlarm)
        val posted = due.copy(posted = true)
        assertFalse(posted.needsAlarm)
        assertFalse(posted.done)
        assertFalse(due.copy(done = true).needsAlarm)
        assertFalse(due.copy(due = null).needsAlarm)
    }
}
