package com.jarvis.glasses

import com.jarvis.glasses.glasses.Gesture
import com.jarvis.glasses.glasses.GestureAction
import com.jarvis.glasses.glasses.GestureMap
import com.jarvis.glasses.glasses.KeyHit
import com.jarvis.glasses.glasses.MappingWizard
import com.jarvis.glasses.glasses.MediaKeys
import com.jarvis.glasses.glasses.Signal
import com.jarvis.glasses.glasses.TapGrouper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGesturesTest {
    @Test fun playAndPauseAreOneSignal() {
        for (code in listOf(MediaKeys.PLAY, MediaKeys.PAUSE, MediaKeys.PLAY_PAUSE, MediaKeys.HEADSETHOOK)) {
            assertEquals(Signal.TOGGLE, MediaKeys.signal(code))
        }
        assertEquals(Signal.NEXT, MediaKeys.signal(MediaKeys.FAST_FORWARD))
        assertEquals(Signal.PREVIOUS, MediaKeys.signal(MediaKeys.REWIND))
        assertEquals(Signal.VOICE, MediaKeys.signal(MediaKeys.VOICE_COMMAND))
        assertNull(MediaKeys.signal(24))   // volume up is never taken
        assertEquals("MEDIA_PLAY_PAUSE", MediaKeys.name(85))
        assertEquals("KEY_24", MediaKeys.name(24))
    }

    @Test fun gestureEncodingRoundTripsAndRejectsJunk() {
        for (g in listOf(Gesture(Signal.TOGGLE), Gesture(Signal.NEXT, 2), Gesture(Signal.TOGGLE, 1, long = true))) {
            assertEquals(g, Gesture.decode(g.encode()))
        }
        assertEquals("TOGGLE:1L", Gesture(Signal.TOGGLE, 1, true).encode())
        for (bad in listOf("", "TOGGLE", "TOGGLE:0", "TOGGLE:9", "NOPE:1", "toggle:1", "TOGGLE:1X")) assertNull(bad, Gesture.decode(bad))
        assertEquals("next ×2", Gesture(Signal.NEXT, 2).describe())
        assertEquals("long toggle", Gesture(Signal.TOGGLE, 1, true).describe())
    }

    @Test fun longPressIsMeasuredFromHoldTime() {
        assertFalse(KeyHit(85, 0, 120).long)
        assertTrue(KeyHit(85, 0, KeyHit.LONG_PRESS_MS).long)
    }

    @Test fun immediateGrouperEmitsOneGesturePerKey() {
        val g = TapGrouper(0)
        assertEquals(listOf(Gesture(Signal.TOGGLE)), g.add(KeyHit(MediaKeys.PAUSE, 0)))
        assertEquals(listOf(Gesture(Signal.NEXT)), g.add(KeyHit(MediaKeys.NEXT, 50)))
        assertEquals(listOf(Gesture(Signal.TOGGLE, 1, true)), g.add(KeyHit(MediaKeys.PLAY, 100, 900)))
        assertTrue(g.add(KeyHit(24, 200)).isEmpty())
    }

    @Test fun windowedGrouperCountsTapsAndClosesOnTimeoutOrNewSignal() {
        val g = TapGrouper(500)
        assertTrue(g.add(KeyHit(MediaKeys.PLAY, 1000)).isEmpty())
        assertTrue(g.add(KeyHit(MediaKeys.PAUSE, 1300)).isEmpty())
        assertTrue(g.poll(1700).isEmpty())
        assertEquals(listOf(Gesture(Signal.TOGGLE, 2)), g.poll(1900))
        assertTrue(g.poll(5000).isEmpty())

        assertTrue(g.add(KeyHit(MediaKeys.PLAY, 6000)).isEmpty())
        assertEquals(listOf(Gesture(Signal.TOGGLE, 1)), g.add(KeyHit(MediaKeys.NEXT, 6100)))
        assertEquals(listOf(Gesture(Signal.NEXT, 1)), g.flush())

        // A slow second tap starts a new run instead of counting as a double tap.
        g.add(KeyHit(MediaKeys.PLAY, 9000))
        assertEquals(listOf(Gesture(Signal.TOGGLE, 1)), g.add(KeyHit(MediaKeys.PLAY, 9700)))
        // A held key closes the run and is reported on its own.
        assertEquals(listOf(Gesture(Signal.TOGGLE, 1), Gesture(Signal.TOGGLE, 1, true)), g.add(KeyHit(MediaKeys.PLAY, 9800, 800)))
        // Runs are capped at five taps.
        for (i in 0 until 4) assertTrue(g.add(KeyHit(MediaKeys.PLAY, 20_000L + i * 100)).isEmpty())
        assertEquals(listOf(Gesture(Signal.TOGGLE, 5)), g.add(KeyHit(MediaKeys.PLAY, 20_400)))
    }

    @Test fun mapIsEmptyByDefaultAndKeepsOneGesturePerAction() {
        assertTrue(GestureMap.decode(null).isEmpty)
        assertEquals(GestureAction.NONE, GestureMap().action(Gesture(Signal.TOGGLE)))
        val m = GestureMap().with(Gesture(Signal.TOGGLE), GestureAction.TALK).with(Gesture(Signal.NEXT, 2), GestureAction.TALK)
        assertEquals(GestureAction.NONE, m.action(Gesture(Signal.TOGGLE)))
        assertEquals(GestureAction.TALK, m.action(Gesture(Signal.NEXT, 2)))
        val both = m.with(Gesture(Signal.STOP), GestureAction.STOP_SPEAKING)
        assertEquals(both.encode(), GestureMap.decode(both.encode()).encode())
        assertEquals("NEXT:2=TALK;STOP:1=STOP_SPEAKING", both.encode())
        assertTrue(both.with(Gesture(Signal.NEXT, 2), GestureAction.NONE).with(Gesture(Signal.STOP), GestureAction.NONE).isEmpty)
        assertEquals(GestureMap.decode("TOGGLE:1=TALK").encode(), GestureMap.decode("TOGGLE:1=TALK;bad;NEXT:1=NONE;X:1=TALK;STOP:1=FLY").encode())
    }

    @Test fun wizardFindsDistinctAndAmbiguousGestures() {
        val w = MappingWizard()
        // Single tap: PAUSE; double: PLAY (same signal, so double = single → ambiguous); triple: nothing;
        // long: held PLAY; swipe forward: NEXT; swipe back: PREVIOUS.
        w.hit(KeyHit(MediaKeys.PAUSE, 0)); w.next()
        w.hit(KeyHit(MediaKeys.PLAY, 5000)); w.next()
        w.next()
        w.hit(KeyHit(MediaKeys.PLAY, 15000, 1800)); w.next()
        w.hit(KeyHit(MediaKeys.NEXT, 20000)); w.next()
        assertFalse(w.done)
        w.hit(KeyHit(MediaKeys.PREVIOUS, 25000)); w.next()
        assertTrue(w.done)
        w.hit(KeyHit(MediaKeys.NEXT, 30000))   // ignored after the last step
        assertEquals(6, w.recorded.size)
        assertEquals(setOf(Gesture(Signal.TOGGLE)), w.ambiguous())   // PAUSE and PLAY are the same signal
        val distinct = w.distinctGestures().toMap()
        assertNull(distinct[MappingWizard.Step.SINGLE_TAP])
        assertNull(distinct[MappingWizard.Step.DOUBLE_TAP])
        assertEquals(Gesture(Signal.TOGGLE, 1, true), distinct[MappingWizard.Step.LONG_PRESS])
        assertEquals(Gesture(Signal.NEXT), distinct[MappingWizard.Step.SWIPE_FORWARD])
        assertNull(distinct[MappingWizard.Step.TRIPLE_TAP])
        val report = w.report()
        assertTrue(report, "Tap three times quickly: nothing" in report)
        assertTrue(report, "Touch and hold for two seconds: MEDIA_PLAY (held)" in report)
        assertTrue(report, "Same signal for several gestures: toggle" in report)
    }

    @Test fun wizardFlagsSameKeyForDifferentGesturesAndCountsPerTapKeys() {
        val w = MappingWizard(listOf(MappingWizard.Step.SINGLE_TAP, MappingWizard.Step.DOUBLE_TAP, MappingWizard.Step.SWIPE_FORWARD))
        w.hit(KeyHit(MediaKeys.PLAY_PAUSE, 0)); w.next()
        w.hit(KeyHit(MediaKeys.PLAY_PAUSE, 3000)); w.hit(KeyHit(MediaKeys.PLAY_PAUSE, 3250)); w.next()
        w.hit(KeyHit(MediaKeys.PLAY_PAUSE, 6000)); w.next()
        assertEquals(setOf(Gesture(Signal.TOGGLE)), w.ambiguous())
        assertEquals(listOf(MappingWizard.Step.DOUBLE_TAP to Gesture(Signal.TOGGLE, 2)), w.distinctGestures())
        assertEquals(listOf(250L), w.recorded[1].gaps)
        assertTrue(w.report().contains("gaps 250 ms"))
    }

    @Test fun reportHoldsOnlyKeyNamesAndTimes() {
        val w = MappingWizard(listOf(MappingWizard.Step.SINGLE_TAP))
        w.hit(KeyHit(MediaKeys.PLAY, 1, 0, "session")); w.next()
        val r = w.report()
        assertFalse(Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}").containsMatchIn(r))   // no Bluetooth address
        assertEquals(3, r.lines().size)
    }

    @Test fun mixedOrSlowHitsCannotBeOfferedAsOneShortcut() {
        val w = MappingWizard()
        w.hit(KeyHit(MediaKeys.PLAY, 0)); w.next()
        w.hit(KeyHit(MediaKeys.PLAY, 1000)); w.hit(KeyHit(MediaKeys.NEXT, 1200)); w.next()
        w.hit(KeyHit(MediaKeys.PREVIOUS, 2000)); w.hit(KeyHit(MediaKeys.PREVIOUS, 2800)); w.next()
        assertTrue(w.distinctGestures().isEmpty())
        assertEquals(0L, w.tapWindowMs())
    }

    @Test fun tripleTapAloneCanEnableCountingInCurrentSession() {
        val w = MappingWizard()
        w.next(); w.next()
        for (i in 1L..3L) w.hit(KeyHit(MediaKeys.PLAY, 200L * i))
        w.next()
        assertEquals(600L, w.tapWindowMs())
        assertEquals(Gesture(Signal.TOGGLE, 3), w.distinctGestures().single().second)
    }
}
