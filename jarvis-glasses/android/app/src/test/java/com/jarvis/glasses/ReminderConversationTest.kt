package com.jarvis.glasses

import com.jarvis.glasses.assist.Reminder
import com.jarvis.glasses.assist.ReminderConversation
import com.jarvis.glasses.assist.ReminderConversation.Choice
import com.jarvis.glasses.assist.ReminderConversation.Ref
import com.jarvis.glasses.assist.ReminderParser
import com.jarvis.glasses.notify.MessageFollowup
import org.junit.Assert.*
import org.junit.Test

class ReminderConversationTest {
    private val d = ReminderConversation()
    private val ref = Ref(8L, 4_000_000L)

    @Test fun groceryConversation() {
        val inbox = MessageFollowup()
        inbox.remember(MessageFollowup.describe("תוכל להביא חלב?", ""), 100)
        assertTrue(MessageFollowup.isQuestion("ג׳ארוויס, מה היא כתבה לי?"))
        d.offer(inbox.take(250)!!.product!!, 250)
        assertEquals(Choice.Create("חלב",3600), d.input("תזכיר לי בעוד שעה", 900))
        assertEquals(Choice.Stale, d.input("תזכיר לי בעוד שעה", 901))
        d.saved(ref.id,ref.due,902)
        assertEquals(Choice.Move(ref,7200), d.input("בעצם בעוד שעתיים", 1500))
        d.saved(ref.id,7_260_000,1501)
        assertEquals(Choice.Cancel(Ref(8,7_260_000)),d.input("תבטל את התזכורת",1600))
        assertEquals(Choice.Stale,d.input("תבטל את התזכורת",1601))
        assertNull(inbox.take(1602))
    }

    @Test fun additionsAreScoped() {
        for (s in listOf("כן תוסיף","כן, תוסיף את זה", "תוסיף את זה לרשימת הקניות", "yes add it")) {
            d.offer("חלב",0)
            assertEquals(Choice.Add("חלב"),d.input(s,29_999))
            assertEquals(Choice.Stale,d.input(s,29_999))
            d.offer("לחם",0)
            assertEquals(Choice.Stale,d.input(s,30_000))
        }
    }

    @Test fun olderButtonCannotAffectNewerOffer() {
        d.offer("חלב",0)
        val old = "follow.add:"+d.generation
        d.offer("לחם",500)
        assertEquals(Choice.Stale,d.button(old,501))
        assertEquals(Choice.Create("לחם",3600),d.button("follow.hour:"+d.generation,502))
        assertEquals(Choice.Stale,d.button(old,503))
    }

    @Test fun deadlineButtonIsSingleUse() {
        d.saved(ref.id,ref.due,0)
        val key = "follow.two:"+d.generation
        assertEquals(Choice.Move(ref,7200),d.button(key,119_999))
        d.saved(ref.id,8_000_000L,120_000)
        assertEquals(Choice.Stale, d.button(key,120_001))
        assertEquals(Choice.Cancel(Ref(8,8_000_000)), d.button("follow.cancel:"+d.generation,120_002))
    }

    @Test fun expiryAndNewTurnsDoNotGuess() {
        d.saved(1,200_000,0)
        assertEquals(Choice.Stale, d.input("בעצם בעוד שעתיים",120_000))
        d.saved(1,200_000,110)
        assertEquals(Choice.Stale, d.input("בעצם בעוד שעתיים",109))
        d.offer("ביצים",0)
        assertNull(d.input("איזה יום היום",1))
        assertEquals(Choice.Stale, d.input("תזכיר לי בעוד שעה",2))
        d.saved(2,200_000,3)
        d.offer("ביצים",4)
        assertEquals(Choice.Stale,d.input("בעצם בעוד שעה",5))
    }

    @Test fun explicitSubjectWins() {
        d.offer("חלב",1)
        val text = "תזכיר לי בעוד 20 שניות לבדוק את המשקפיים"
        assertNull(d.input(text,10))
        val other = ReminderParser.parse(text,123)!!
        assertEquals(20_123L, other.dueAt)
        assertEquals("לבדוק את המשקפיים",other.title)
        assertEquals(Choice.Stale,d.input("כן תוסיף",11))
    }

    @Test fun noActionForPrivateOrConflictingAlerts() {
        for (m in listOf(MessageFollowup.describe("דחוף, תביא חלב", ""),
            MessageFollowup.describe("תביא חלב","חלב"), MessageFollowup.PRIVATE)) {
            val inbox=MessageFollowup()
            inbox.remember(m,1)
            assertNull(inbox.take(2)!!.product)
            assertEquals(Choice.Stale,d.input("תזכיר לי על זה בעוד שעה",3))
        }
    }

    @Test fun twoLanguagesAndSpokenTimes() {
        for ((s,n) in mapOf("תזכיר לי על זה בעוד חצי שעה" to 1800, "תזכיר לי בעוד 20 שניות" to 20,
            "remind me in two hours" to 7200, "Jarvis, remind me about it in 10 minutes" to 600)) {
            d.offer("לחם",2)
            assertEquals(s,Choice.Create("לחם",n), d.input(s,3))
        }
        for ((s,n) in mapOf("בעצם בעוד שעה וחצי" to 5400,"לא, התכוונתי בעוד שתי דקות" to 120,
            "Actually, in 2 hours" to 7200, "make it 10 minutes" to 600)) {
            d.saved(ref.id,ref.due,1)
            assertEquals(s, Choice.Move(ref,n), d.input(s,10))
        }
    }

    @Test fun malformedRequestsDoNotChangeTheAlarm() {
        for (s in listOf("בעצם בעוד -2 דקות","בעצם בעוד 0 שעות","בעצם בעוד 25 שעות",
            "בעצם בעוד שעתיים ואז תפעיל מוזיקה","בעצם התכוונתי למשהו אחר")) {
            d.saved(ref.id,ref.due,1)
            assertFalse(s, d.input(s,2) is Choice.Move)
        }
        assertNull(ReminderParser.parse("תזכיר לי בעוד 0 שניות לבדוק",0))
    }

    @Test fun dueAndChangeEligibility() {
        val r=Reminder(ref.id, "synthetic",ref.due,0,false,"followup")
        assertTrue(r.fromMessage)
        assertTrue(r.ready(ref.due))
        assertFalse(r.ready(ref.due-1))
        assertFalse(r.copy(posted=true).ready(ref.due))
        assertTrue(r.matches(ref,ref.due-1))
        assertFalse(r.matches(ref,ref.due))
        assertFalse(r.copy(id=1).matches(ref,0))
        assertFalse(r.copy(due=ref.due+1).matches(ref,0))
        assertFalse(r.copy(done=true).matches(ref,0))
        assertFalse(r.copy(posted=true).matches(ref,0))
    }

    @Test fun cancellationNeverSubstitutesThePcJobId() {
        assertEquals(Choice.ListPhone,d.input("רשימת התזכורות",0))
        assertEquals(Choice.ListPhone,d.input("בטל תזכורת 2",1))
        assertNull(d.input("cancel task 3",2))
    }

    @Test fun timeWithNewSubjectAndInvalidTime() {
        for ((text, seconds) in mapOf("תזכיר לי בעוד שעה וחצי לבדוק" to 5400,
            "תזכיר לי עוד חמש עשרה דקות לבדוק" to 900, "תזכיר לי בעוד 30 שניות לבדוק" to 30)) {
            assertEquals("לבדוק",ReminderParser.parse(text, 20)!!.title)
            assertEquals(20L+seconds*1000L, ReminderParser.parse(text, 20)!!.dueAt)
        }
        assertNull(ReminderParser.parse("תזכיר לי בעוד כמה דקות לבדוק", 10))
        assertNull(ReminderParser.parse("תזכיר לי בעוד -5 דקות לבדוק", 10))
        assertNull(ReminderParser.parse("reminders for the weekend", 10))
        d.offer("חלב",0)
        assertEquals(Choice.Create("חלב",60), d.input("תזכיר לי את זה בעוד דקה",1))
    }

    @Test fun manyOverlappingCardsAcceptOnlyTheNewest() {
        repeat(500) { i ->
            d.offer("חלב", i*10L)
            val old = d.generation
            d.offer("לחם",i*10L+1)
            val current = d.generation
            assertEquals(Choice.Stale, d.button("follow.hour:$old", i*10L+2))
            assertEquals(Choice.Add("לחם"), d.button("follow.add:$current", i*10L+3))
            assertEquals(Choice.Stale,d.button("follow.add:$current", i*10L+4))
        }
    }
}
