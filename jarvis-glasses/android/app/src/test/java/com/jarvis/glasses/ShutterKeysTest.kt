package com.jarvis.glasses

import com.jarvis.glasses.glasses.*
import com.jarvis.glasses.glasses.GestureBindings.*
import com.jarvis.glasses.glasses.ShutterKeys.*
import org.junit.Assert.*
import org.junit.Test

class ShutterKeysTest {
    private var now = 1_000_000L
    private val keys = ShutterKeys { now }
    private val next = Gesture(Signal.NEXT); private val toggle = Gesture(Signal.TOGGLE); private val side = Gesture(Signal.SPP)
    private val b = GestureBindings(talk = toggle, photo = next)
    private val ok = Context(connected = true, visionAllowed = true, musicPlaying = false, talkOn = true)

    @Test fun offUntilTheUserStartsItAndEndsByItself() {
        assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok))
        keys.start(); assertEquals(30, keys.minutesLeft)
        assertEquals(Decision.PHOTO, keys.decide(next, Source.ONLY_GLASSES, b, ok))
        now += ShutterKeys.MODE_MS
        assertFalse(keys.active); assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok))
        keys.start(); keys.stop(); now += 5_000
        assertEquals(Decision.IGNORE, keys.decide(next, Source.GLASSES, b, ok))
    }
    @Test fun unknownSourceOnlyAsks() {
        keys.start()
        assertEquals(Decision.ASK_PHOTO, keys.decide(next, Source.UNKNOWN, b, ok))
        assertEquals(Source.UNKNOWN, ShutterKeys.source(true, 1)); assertEquals(Source.UNKNOWN, ShutterKeys.source(false, 0))
        assertEquals(Source.ONLY_GLASSES, ShutterKeys.source(true, 0))
    }
    @Test fun repeatsAndDoubleDeliveryAreOnePicture() {
        keys.start()
        val got = List(6) { keys.decide(next, Source.ONLY_GLASSES, b, ok).also { now += 400 } }
        assertEquals(1, got.count { it == Decision.PHOTO })
        now += 2_000
        assertEquals(Decision.PHOTO, keys.decide(next, Source.ONLY_GLASSES, b, ok))
    }
    @Test fun musicPrivacyAndDisconnectBlockIt() {
        keys.start()
        assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok.copy(musicPlaying = true)))
        assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok.copy(visionAllowed = false)))
        assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok.copy(connected = false)))
        assertEquals("the glasses' own channel is not a music key", Decision.PHOTO,
            keys.decide(side, Source.GLASSES, b.with(Slot.PHOTO, side), ok.copy(musicPlaying = true)))
    }
    @Test fun oneGestureNeverDoesTwoThings() {
        assertEquals(Change.Conflict(Slot.TALK), GestureBindings(talk = next).bind(Slot.PHOTO, next))
        assertEquals(Change.Ok(GestureBindings(photo = next)), GestureBindings(talk = next).bind(Slot.PHOTO, next, replace = true))
        assertEquals(Change.Ok(b), GestureBindings(talk = toggle).bind(Slot.PHOTO, next))
        assertNull(b.with(Slot.PHOTO, null).photo)
        keys.start()
        assertEquals(Decision.TALK, keys.decide(toggle, Source.UNKNOWN, b, ok)); now += 2_000
        assertEquals(Decision.IGNORE, keys.decide(Gesture(Signal.PREVIOUS), Source.ONLY_GLASSES, b, ok))
        assertEquals("held is another gesture", Decision.IGNORE, keys.decide(next.copy(long = true), Source.ONLY_GLASSES, b, ok))
    }
    @Test fun teachingKeyDoesNotAct() {
        keys.start(); keys.swallow(); now += 300
        assertEquals(Decision.IGNORE, keys.decide(next, Source.ONLY_GLASSES, b, ok))
    }
}
