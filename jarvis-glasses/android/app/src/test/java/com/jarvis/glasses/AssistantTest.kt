package com.jarvis.glasses

import com.jarvis.glasses.core.Assistant
import com.jarvis.glasses.core.AssistantView
import com.jarvis.glasses.core.CcAction
import com.jarvis.glasses.core.Phase
import com.jarvis.glasses.core.Scheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTest {
    /** Manual clock: timers fire only when the test advances time. */
    private class FakeScheduler : Scheduler {
        var now = 0L
        private val tasks = mutableListOf<Triple<Long, Any, () -> Unit>>()
        override fun after(ms: Long, task: () -> Unit): Any = Any().also { tasks += Triple(now + ms, it, task) }
        override fun cancel(token: Any) { tasks.removeAll { it.second === token } }
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = tasks.filter { it.first <= end }.minByOrNull { it.first } ?: break
                tasks.remove(next); now = next.first; next.third()
            }
            now = end
        }
    }

    private val clock = FakeScheduler()
    private val seen = mutableListOf<AssistantView>()
    private val a = Assistant(clock) { seen += it }
    private val phases get() = seen.map { it.phase }

    @Test fun voiceRequestGoesListeningThinkingSpeakingIdle() {
        a.listeningStarted()
        a.partialTranscript("מה ה")
        a.partialTranscript("מה המצב")
        assertEquals("מה המצב", a.view.ask)
        assertTrue(a.view.askLive)
        a.userRequest("מה המצב", "req-1", pcReachable = true)
        assertEquals(Phase.THINKING, a.view.phase)
        a.reply("req-1", "הכול תקין.", speak = true)
        assertEquals(Phase.SPEAKING, a.view.phase)
        assertEquals("הכול תקין.", a.view.reply)
        a.speechFinished()
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("הכול תקין.", a.view.reply)
        assertEquals(listOf(Phase.LISTENING, Phase.LISTENING, Phase.LISTENING, Phase.THINKING, Phase.SPEAKING, Phase.IDLE), phases)
    }

    @Test fun successOnlyAfterTheExecutingRequestIsAnswered() {
        a.working("desktop", "צילום מסך", "cmd-1")
        assertEquals(Phase.EXECUTING, a.view.phase)
        a.reply("other", "unrelated", speak = false)
        assertEquals("an unrelated answer must not complete the action", Phase.EXECUTING, a.view.phase)
        a.reply("cmd-1", "צילמתי את המסך.", speak = true)
        assertEquals(Phase.SUCCESS, a.view.phase)
        clock.advance(Assistant.SUCCESS_HOLD_MS)
        assertEquals(Phase.SPEAKING, a.view.phase)
        a.speechFinished()
        assertEquals(Phase.IDLE, a.view.phase)
    }

    @Test fun executingWithoutAnswerEndsAsUnconfirmedNotSuccess() {
        a.working("desktop", "פתח כרום", "cmd-2")
        clock.advance(Assistant.WORK_TIMEOUT_MS)
        assertEquals(Phase.ERROR, a.view.phase)
        assertTrue(a.view.reply.contains("no confirmation"))
        assertTrue(Phase.SUCCESS !in phases)
        clock.advance(Assistant.ERROR_HOLD_MS)
        assertEquals(Phase.IDLE, a.view.phase)
    }

    @Test fun thinkingTimesOutHonestly() {
        a.userRequest("ספר לי משהו", "req-2", pcReachable = true)
        clock.advance(Assistant.THINK_TIMEOUT_MS)
        assertEquals(Phase.ERROR, a.view.phase)
        assertEquals("No answer yet", a.view.status)
    }

    @Test fun offlineRequestIsQueuedNotThinking() {
        a.userRequest("פתח כרום", "req-3", pcReachable = false)
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("Waiting for the PC", a.view.status)
        a.userRequest("x", null, pcReachable = false)
        assertEquals("Not sent", a.view.status)
    }

    @Test fun confirmationFlow() {
        a.userRequest("פתח כרום", "req-4", pcReachable = true)
        a.confirmNeeded("לפתוח את כרום במחשב?", listOf(CcAction("approve", "Approve"), CcAction("deny", "Cancel", true)))
        assertEquals(Phase.NOTICE, a.view.phase)
        assertEquals(2, a.view.actions.size)
        a.confirmAnswered(true)
        assertEquals(Phase.EXECUTING, a.view.phase)
        a.reply("req-4", "פותח את כרום.", speak = false)
        assertEquals(Phase.SUCCESS, a.view.phase)
        clock.advance(Assistant.SUCCESS_HOLD_MS)
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("פותח את כרום.", a.view.reply)
    }

    @Test fun rejectedConfirmationIsNotReportedAsDone() {
        a.confirmNeeded("לסגור את החלון?", emptyList())
        a.confirmAnswered(false)
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("Cancelled", a.view.status)
    }

    @Test fun errorsHoldThenReturnToIdle() {
        a.userRequest("x", "req-5", pcReachable = true)
        a.failed("המחשב החזיר שגיאה", "req-5")
        assertEquals(Phase.ERROR, a.view.phase)
        assertEquals(0, a.pendingCount())
        clock.advance(Assistant.ERROR_HOLD_MS)
        assertEquals(Phase.IDLE, a.view.phase)
    }

    @Test fun noticesNeverInterruptAConversation() {
        a.listeningStarted()
        a.notice("notifications", "New message", "From someone", "text")
        assertEquals(Phase.LISTENING, a.view.phase)
        a.listeningStopped(heard = false)
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("I didn't catch that", a.view.hint)
        a.notice("notifications", "New message", "From someone", "text")
        assertEquals(Phase.NOTICE, a.view.phase)
        clock.advance(Assistant.NOTICE_HOLD_MS)
        assertEquals(Phase.IDLE, a.view.phase)
    }

    @Test fun describedLabelKeepsItsActionsAfterSpeech() {
        a.describe("glasses", "Glasses", "The glasses are not connected.", listOf(CcAction("connect", "Connect")), speak = true)
        assertEquals(Phase.SPEAKING, a.view.phase)
        a.speechFinished()
        assertEquals(Phase.IDLE, a.view.phase)
        assertEquals("glasses", a.view.target)
        assertEquals(1, a.view.actions.size)
    }

    @Test fun missedVoiceAnswerKeepsQuestionAndButtons() {
        a.working("desktop","Claude · my actual question", "request-1")
        val buttons = listOf(CcAction("confirm.yes", "Approve"), CcAction("confirm.no","Cancel",true))
        a.confirmNeeded("Send?", buttons)
        a.listeningStarted()
        a.partialTranscript("background speech")
        a.listeningStopped(false)
        assertEquals(Phase.NOTICE, a.view.phase)
        assertEquals("Claude · my actual question", a.view.ask)
        assertEquals("Send?", a.view.reply)
        assertEquals(buttons,a.view.actions)
    }

    @Test fun expiredCardHidesPrivateContentWithoutOverwritingAnApproval() {
        a.local("הודעות", "synthetic item", false, actions=listOf(CcAction("follow.add:4","add")))
        a.expireFollowup()
        assertTrue(a.view.actions.isEmpty() && a.view.reply.isEmpty())
        a.local("תזכורות","saved",false,actions=listOf(CcAction("follow.cancel:8","cancel"),CcAction("r.list","list")))
        a.expireFollowup()
        assertEquals(listOf("r.list"), a.view.actions.map { it.id })
        a.confirmNeeded("approval",listOf(CcAction("confirm.no","decline")))
        a.expireFollowup()
        assertEquals("approval",a.view.reply)
        assertEquals("confirm.no",a.view.actions.single().id)
    }
}
