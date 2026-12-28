package com.jarvis.glasses

import com.jarvis.glasses.notify.*
import com.jarvis.glasses.voice.SpeechRuns
import org.junit.Assert.*
import org.junit.Test

class FollowupTest {
    private val milk = MessageFollowup.describe("תוכל להביא חלב?", "")
    @Test fun question() {
        assertTrue(MessageFollowup.isQuestion("על מה זה?"))
        assertTrue(MessageFollowup.isQuestion("מה היא כתבה"))
        assertFalse(MessageFollowup.isQuestion("מה היא כתבה ושלח הודעה"))
        assertEquals("חלב", milk.product)
        assertNull(milk.hint)
        assertEquals("לחם", MessageFollowup.describe("תקנה לנו לחם בבקשה","").product)
        assertEquals("היא שואלת מתי תגיע.", MessageFollowup.describe("מתי תגיע?", "").title)
    }
    @Test fun hiddenByDefault() {
        for (text in listOf("דחוף תביא חלב", "תביא קוד 123456", "ג׳רוויס, תביא חלב", "אל תביא חלב",
            "תביא חלב והפעל טיימר", "תקנה תרופות", "תביא חלב...", "תביא חלב…", "תביא חלב במחיר 15"))
            assertEquals(text,MessageFollowup.PRIVATE,MessageFollowup.describe(text,""))
        assertEquals(MessageFollowup.PRIVATE, MessageFollowup.describe("תביא חלב","אורז, חלב"))
        assertEquals(MessageFollowup.PRIVATE, MessageFollowup.describe("תביא חלב","",true))
    }
    @Test fun indirectNeedsClassification() {
        val m=MessageFollowup.describe("אם אתה עובר ליד הסופר, נגמר לנו החלב","")
        assertEquals("חלב",m.product)
        assertEquals("אם אתה עובר ליד הסופר נגמר לנו מוצר",m.hint)
        assertEquals(MessageFollowup.PRIVATE.title,m.title)
        assertEquals(MessageFollowup.PRIVATE, MessageFollowup.describe("אם אתה עובר ליד הסופר, נגמר לנו החלב","סופר"))
    }
    @Test fun expiresAndConsumes() {
        val f = MessageFollowup()
        f.remember(milk,0L)
        assertEquals(milk,f.take(89_999))
        assertNull(f.take(89_999))
        f.remember(milk,1L)
        assertNull(f.take(90_001))
        f.remember(milk,100_000L)
        f.remember(milk,101_000L)
        assertEquals(MessageFollowup.PRIVATE,f.take(102_000L))
    }
    @Test fun scope() {
        val raw = RawNotification("mock","com.whatsapp",1,1,title="Person",text="תביא חלב")
        assertTrue(MessageFollowup.selected(raw,"Person"))
        assertFalse(MessageFollowup.selected(raw,"Per"))
        assertFalse(MessageFollowup.selected(raw.copy(groupChat=true),"Person"))
        assertFalse(MessageFollowup.selected(raw.copy(pkg="example.app"),"Person"))
        assertFalse(MessageFollowup.selected(raw.copy(messages=listOf(RawMessage(null,"hi",1))),"Person"))
        assertFalse(MessageFollowup.selected(raw.copy(conversationTitle="family"),"Person"))
    }
    @Test fun shortHebrewNames() {
        assertEquals(listOf("A message from","משפחה,","sir."), SpeechRuns.split("A message from משפחה, sir."))
        assertEquals(listOf("הודעה בקבוצת","Office 2","היום"), SpeechRuns.split("הודעה בקבוצת Office 2 היום"))
        assertEquals(listOf("Hi","קן"),SpeechRuns.split("Hiקן"))
        assertEquals(listOf("מְשׁפָּחָה 2"),SpeechRuns.split("מְשׁפָּחָה 2"))
    }

    @Test fun rePostsAndCollisionsAreDistinct() {
        val w = AlertWindow()
        assertEquals(AlertWindow.Decision.IGNORE,w.accept("one",1,90_001,milk))
        assertEquals(AlertWindow.Decision.ACCEPT,w.accept("one",90_000,90_001,milk))
        assertEquals(AlertWindow.Decision.IGNORE,w.accept("one",90_000,90_002,milk))
        assertEquals(AlertWindow.Decision.AMBIGUOUS,w.accept("two",90_000,90_002,milk))
        assertEquals(AlertWindow.Decision.AMBIGUOUS,w.accept("one",90_000,90_002,MessageFollowup.PRIVATE))
        assertEquals(AlertWindow.Decision.IGNORE,w.accept("one",99_999,90_002,milk))
        assertEquals(AlertWindow.Decision.ACCEPT,w.accept("two",90_003,90_005,milk))
    }
}

class WhatsAppNoiseTest {
    private val n = RawNotification("chat","com.whatsapp",100,100,title="Example",text="hello")
    @Test fun repostsStaySilentEvenAfterCooldown() {
        val u = ChatUpdates()
        assertTrue(u.accept(n))
        repeat(180) {
            val time = 1000L + it * 1000L
            assertFalse(u.accept(n.copy(postTime=time,whenTime=time)))
        }
        assertTrue(u.accept(n.copy(text="new")))
        u.remove("chat")
        assertTrue(u.accept(n))
    }
    @Test fun reminderRequiresSameLiveMessage() {
        val u = ChatUpdates()
        assertTrue(u.accept(n))
        assertTrue(u.matches(n.copy(postTime=12345)))
        assertFalse(u.matches(n.copy(text="other")))
        u.remove(n.key)
        assertFalse(u.matches(n))
        assertEquals("later",MessageFollowup.alertChoice("תזכיר לי על ההודעה"))
        assertEquals("mute",MessageFollowup.alertChoice("השתק את הקבוצה הזאת"))
        assertNull(MessageFollowup.alertChoice("כן"))
    }
    @Test fun noTransferOrSummary() {
        for (raw in listOf(n.copy(transfer=true), n.copy(isOngoing=true), n.copy(isGroupSummary=true))) {
            assertFalse(ChatUpdates().accept(raw))
            assertTrue(NotificationParser.parse(raw).isEmpty())
        }
    }
    @Test fun keepsRealRepeatedMessageAndRejectsOlderSnapshot() {
        val u = ChatUpdates()
        fun message(t: Long) = n.copy(messages=listOf(RawMessage("Example","ok",t)))
        assertTrue(u.accept(message(100)))
        assertTrue(u.accept(message(200)))
        assertFalse(u.accept(message(100)))
        assertFalse(u.accept(n.copy(messages=listOf(RawMessage(null,"reply",201)))))
        assertFalse(u.accept(message(200)))
    }
    @Test fun independentChatClocksDoNotSlide() {
        val w = VoiceCooldown()
        assertTrue(w.allow("a",0))
        assertTrue(w.allow("b",1))
        assertFalse(w.allow("a",14_999))
        assertTrue(w.allow("a",15_000))
        assertFalse(w.allow("b",15_000))
    }
    @Test fun genericAnnouncementsShareOneMinute() {
        val w = VoiceCooldown()
        assertTrue(w.allow(null,0))
        repeat(59) { assertFalse(w.allow("WhatsApp",1000L*(it+1))) }
        assertTrue(w.allow("private chat",59_999))
        assertTrue(w.allow("",60_000))
    }
}
