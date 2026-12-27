package com.jarvis.glasses

import com.jarvis.glasses.camera.*
import com.jarvis.glasses.camera.PhotoAction.*
import com.jarvis.glasses.core.Scheduler
import org.junit.Assert.*
import org.junit.Test

class FakeTimer : Scheduler {
    var now = 0L
    private data class Task(val at: Long, val run: () -> Unit)
    private val tasks = mutableListOf<Task>()
    override fun after(ms: Long, task: () -> Unit): Any = Task(now + ms, task).also { tasks += it }
    override fun cancel(token: Any) { tasks.removeAll { it === token } }
    fun advance(ms: Long) {
        val end = now + ms
        while (true) { val t = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break; tasks.removeAll { it === t }; now = t.at; t.run() }
        now = end
    }
}

class StillFlowTest {
    private val timer = FakeTimer()
    private val calls = mutableListOf<String>()
    private val said = mutableListOf<String>()
    private val signals = mutableListOf<StillFlow.Signal>()
    private var refuse: String? = null
    private var ids = 0
    private val flow: StillFlow = StillFlow({ timer.now }, timer, { "p${++ids}" }, object : StillFlow.Io {
        override fun shoot(id: String): String? { if (refuse == null) calls += "shoot $id"; return refuse }
        override fun perform(id: String, action: PhotoAction, albumId: String?) { calls += "do $id $action ${albumId ?: ""}".trim() }
        override fun ask(id: String) { calls += "ask $id" }
        override fun askSend(id: String) { calls += "askSend $id" }
        override fun discard(id: String) { calls += "drop $id" }
        override fun signal(s: StillFlow.Signal) { signals += s }
        override fun tell(text: String) { said += text }
        override fun changed() {}
    })
    private fun count(prefix: String) = calls.count { it.startsWith(prefix) }

    @Test fun withoutContextOnePictureAndOneQuestion() {
        assertTrue(flow.shoot())
        assertEquals(listOf("shoot p1"), calls)
        assertTrue("no signal before the camera reported", signals.isEmpty())
        flow.taken("p1"); flow.taken("p1")
        timer.advance(8_000)                       // a slow transfer
        flow.captured("p1"); flow.captured("p1")   // completion delivered twice
        assertEquals(listOf("shoot p1", "ask p1"), calls)
        assertTrue(flow.instruct(Save))
        assertTrue(flow.instruct(Save))            // a second tap
        assertEquals(1, count("do p1"))
        flow.done("p1", true, "שמרתי", kept = true); flow.done("p1", true, "שמרתי", kept = true)
        assertNull(flow.current)
        assertEquals(1, count("drop p1"))
        assertEquals(listOf(StillFlow.Signal.ACCEPTED, StillFlow.Signal.READY, StillFlow.Signal.SAVED), signals)
    }

    @Test fun instructionBeforeIsUsedOnceThenTheNextPictureAsks() {
        flow.arm(Save)
        assertEquals(120, flow.view()!!.secondsLeft)
        flow.shoot(); flow.captured("p1")
        assertEquals("do p1 Save", calls.last())
        flow.done("p1", true, "", kept = true)
        flow.shoot(); flow.captured("p2")
        assertEquals("ask p2", calls.last())
    }

    @Test fun oneShotExpiresAndAFailedShotClearsIt() {
        flow.arm(Save); timer.advance(StillFlow.ARM_MS)
        flow.shoot(); flow.captured("p1")
        assertEquals("ask p1", calls.last())
        flow.instruct(Discard)
        flow.arm(Colour); flow.shoot(); flow.failed("p2", "נכשל.")
        assertTrue(said.last().contains("בוטלה"))
        flow.shoot(); flow.captured("p3")
        assertEquals("ask p3", calls.last())
    }

    @Test fun shutterThatWasRefusedKeepsTheOneShotAndTakesNothingLater() {
        flow.arm(Save); refuse = "אין חיבור."
        assertFalse(flow.shoot())
        assertNull(flow.current); assertEquals(Save, flow.armed)
        refuse = null; timer.advance(30_000)
        assertEquals(0, count("shoot"))
    }

    @Test fun instructionsDuringTransferLatestWins() {
        flow.shoot()
        flow.instruct(Album("נובי גוד")); flow.instruct(Colour)
        assertEquals("nothing before the bytes", 1, calls.size)
        flow.captured("p1")
        assertEquals("do p1 Colour", calls.last())
        assertEquals(1, count("do"))
    }

    @Test fun cancelDuringTransferNeverUsesTheLatePicture() {
        flow.shoot(); flow.instruct(Save); flow.instruct(Discard)
        assertNull(flow.current)
        flow.shoot()                       // a new picture is already on its way
        flow.captured("p1")                // the old one arrives late
        assertEquals(StillFlow.Phase.TRANSFER, flow.phase)
        assertEquals(0, count("do")); assertEquals("drop p1", calls.last())
        flow.captured("p2")
        assertEquals("ask p2", calls.last())
    }

    @Test fun waitsForTheEndOfASentenceThatStartedBeforeThePicture() {
        flow.shoot(); flow.speechStarted(); flow.captured("p1")
        assertEquals(0, count("ask")); assertEquals(0, count("do"))
        timer.advance(3_000)
        flow.instruct(Album("נובי גוד")); flow.speechEnded()
        timer.advance(60_000)
        assertEquals(1, count("do p1")); assertEquals(0, count("ask"))
        assertTrue(calls.any { it.startsWith("do p1 Album") })
    }

    @Test fun sentenceWithoutAnInstructionLeadsToOneQuestion() {
        flow.shoot(); flow.speechStarted(); flow.captured("p1"); flow.speechEnded()
        assertEquals(0, count("ask"))
        timer.advance(StillFlow.AFTER_SPEECH_MS)
        assertEquals(1, count("ask"))
        // A recogniser that never reports back cannot hold the picture for ever.
        flow.instruct(Discard); flow.shoot(); flow.speechStarted(); flow.captured("p2")
        timer.advance(StillFlow.SPEECH_MS)
        assertEquals("ask p2", calls.last())
    }

    @Test fun noAnswerDeletesThePictureAndSaysSo() {
        flow.shoot(); flow.captured("p1")
        assertEquals(30, flow.view()!!.secondsLeft)
        timer.advance(StillFlow.ASK_MS)
        assertNull(flow.current); assertEquals("drop p1", calls.last())
        assertTrue(said.last().contains("נמחקה"))
        assertFalse("a late answer has nothing to act on", flow.instruct(Save))
        assertEquals(1, count("ask")); assertEquals(0, count("do"))
    }

    @Test fun oldButtonCannotActOnANewerPicture() {
        flow.shoot(); flow.captured("p1"); flow.instruct(Discard)
        flow.shoot(); flow.captured("p2")
        assertFalse(flow.instruct(Save, "p1"))
        flow.done("p1", true, "", kept = true); flow.send("p1", true); flow.failed("p1", "")
        assertEquals("p2", flow.current); assertEquals(StillFlow.Phase.ASK, flow.phase)
        assertTrue(flow.instruct(Save, "p2"))
        assertEquals("do p2 Save", calls.last())
    }

    @Test fun pendingPictureIsNotReplacedByAnotherPress() {
        flow.shoot(); assertFalse(flow.shoot())
        flow.captured("p1"); assertFalse(flow.shoot())
        assertEquals(1, count("shoot"))
        flow.instruct(Colour); flow.done("p1", true, "אדום")
        assertEquals(StillFlow.Phase.HOLD, flow.phase)
        assertTrue("its request was done", flow.shoot())
        assertTrue(calls.contains("drop p1")); assertEquals("shoot p2", calls.last())
    }

    @Test fun samePictureCanBeUsedAgainAfterAnAnswer() {
        flow.shoot(); flow.captured("p1"); flow.instruct(Colour); flow.done("p1", true, "אדום")
        flow.instruct(Save)
        assertEquals("do p1 Save", calls.last()); assertEquals(1, count("shoot"))
    }

    @Test fun describingNeedsItsOwnApprovalAndAPcApprovalEndsIt() {
        flow.shoot(); flow.captured("p1"); flow.instruct(Describe)
        assertEquals("askSend p1", calls.last()); assertEquals(0, count("do"))
        flow.pcApprovalArrived()
        flow.send("p1", true)
        assertEquals("the question was withdrawn", 0, count("do"))
        flow.instruct(Describe); timer.advance(StillFlow.SEND_MS)
        flow.send("p1", true)
        assertEquals(0, count("do"))
        flow.instruct(Describe); flow.send("p1", true)
        assertEquals("do p1 Describe", calls.last())
    }

    @Test fun pcApprovalGivesMoreTimeAndNeverAnswersForThePicture() {
        flow.shoot(); flow.captured("p1"); timer.advance(20_000); flow.pcApprovalArrived()
        assertEquals(60, flow.view()!!.secondsLeft)
        assertTrue(flow.keep("p1")); assertFalse(flow.keep("p0"))
        assertEquals(1, count("ask")); assertEquals(0, count("do"))
    }

    @Test fun retakeUsesANewPicture() {
        flow.shoot(); flow.captured("p1"); flow.instruct(Retake)
        assertEquals(listOf("shoot p1", "ask p1", "drop p1", "shoot p2"), calls)
    }

    @Test fun storageFailureKeepsThePictureForAnotherChoice() {
        flow.shoot(Save); flow.captured("p1"); flow.done("p1", false, "אין מקום.")
        assertEquals("p1", flow.current); assertEquals(0, count("ask"))
        flow.instruct(Album("א")); flow.done("p1", true, "", true)
        assertNull(flow.current)
    }

    // -------------------------------------------------------------------------------- collection
    @Test fun collectionSavesEveryPressWithoutQuestions() {
        flow.collect("a1", "נובי גוד", 0)
        for (n in 1..10) {
            assertTrue(flow.shoot()); flow.captured("p$n")
            assertEquals("do p$n Album(name=נובי גוד) a1", calls.last())
            flow.done("p$n", true, "", true, "a1", n)
            assertEquals(n, flow.collection!!.count)
        }
        assertEquals(0, count("ask"))
        flow.shoot(); flow.failed("p11", "נכשל."); assertEquals(10, flow.collection!!.count)
        flow.shoot(); flow.captured("p12"); flow.done("p12", false, "אין מקום."); assertEquals(10, flow.collection!!.count)
    }

    @Test fun explicitInstructionOverridesOnePictureAndTheAlbumStaysActive() {
        flow.collect("a1", "נובי גוד", 3)
        flow.shoot(); flow.instruct(Save); flow.captured("p1")
        assertEquals("do p1 Save", calls.last())
        flow.done("p1", true, "", true)
        assertEquals(3, flow.collection!!.count)
        flow.arm(Save); flow.shoot(); flow.captured("p2"); assertEquals("do p2 Save", calls.last()); flow.done("p2", true, "", true)
        flow.shoot(); flow.captured("p3"); assertTrue(calls.last().endsWith("a1"))
        flow.done("p3", true, "", true, "other", 9); assertEquals(3, flow.collection!!.count)
    }

    @Test fun pictureStaysInTheAlbumThatWasActiveAtThePress() {
        flow.collect("a1", "א", 0); flow.shoot(); flow.finish(); flow.collect("a2", "ב", 5)
        flow.captured("p1")
        assertTrue(calls.last().endsWith("a1"))
        flow.done("p1", true, "", true, "a1", 1)
        assertEquals(5, flow.collection!!.count)
    }

    @Test fun pauseFinishAndInactivityReturnToAsking() {
        flow.collect("a1", "א", 0)
        assertTrue(flow.pause()); assertFalse(flow.pause())
        flow.shoot(); flow.captured("p1"); assertEquals("ask p1", calls.last()); flow.instruct(Discard)
        assertTrue(flow.resume())
        timer.advance(StillFlow.IDLE_MS)
        assertNull(flow.collection); assertTrue(said.last().contains("שמור"))
        flow.shoot(); flow.captured("p2"); assertEquals("ask p2", calls.last())
    }

    @Test fun disconnectStopsCollectingAndTheTransferButKeepsAReceivedPicture() {
        flow.collect("a1", "א", 2); flow.shoot(); flow.disconnected()
        assertNull(flow.current); assertNull(flow.collection)
        flow.captured("p1"); assertEquals(0, count("do"))
        flow.shoot(); flow.captured("p2"); flow.arm(Save); flow.disconnected()
        assertEquals("p2", flow.current); assertNull(flow.armed)
    }

    @Test fun visionOffForgetsEverything() {
        flow.collect("a1", "א", 0); flow.shoot(); flow.arm(Save); flow.stopAll()
        flow.captured("p1"); timer.advance(1_000_000)
        assertNull(flow.view()); assertEquals(0, count("do")); assertEquals(1, count("shoot"))
    }

    @Test fun transferTimeoutEndsAndALatePictureIsDeleted() {
        flow.shoot(); timer.advance(StillFlow.TRANSFER_MS)
        assertNull(flow.current); assertEquals(StillFlow.Signal.FAILED, signals.last())
        flow.captured("p1"); assertEquals("drop p1", calls.last()); assertEquals(0, count("do"))
    }
}
