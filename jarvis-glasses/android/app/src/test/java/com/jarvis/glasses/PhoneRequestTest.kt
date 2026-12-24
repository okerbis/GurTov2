package com.jarvis.glasses

import com.jarvis.glasses.assist.PhoneRequest
import com.jarvis.glasses.assist.RunningTimer
import org.junit.Assert.*
import org.junit.Test

class PhoneRequestTest {
    private fun parse(s: String) = PhoneRequest.parse(s)
    @Test fun spokenHebrew() {
        for ((s,n) in listOf("ג׳רוויס, תפעיל לי טיימר לחמש דקות" to 300,"טיימר לדקה וחצי" to 90,
            "טיימר ל־30 שניות" to 30, "טיימר ל-5 דקות" to 300,"טיימר לרבע שעה בבקשה" to 900, "טיימר לעשרים וחמש דקות" to 1500,
            "הפעל טימר למשך דקה" to 60,
            "טיימר ל24 שעות" to 86400, "set a timer for 2 minutes" to 120,"טיימר לשעתיים" to 7200))
            assertEquals(s,PhoneRequest.Start(n),parse(s))
    }
    @Test fun noGuess() {
        for (s in listOf("טיימר", "טיימר ל-0 שניות","טיימר 3.5 דקות","טיימר -3 דקות","טיימר 1:25 דקות",
            "טיימר ל־25 שעות","טיימר ל־999999999999 שעות","טיימר לחמש", "טיימר לחמש דקות ופתח יוטיוב"))
            assertEquals(s,PhoneRequest.TimerHelp,parse(s))
        assertNull(parse("אל תפעיל טיימר לחמש דקות"))
        assertNull(parse("תוסיף טיימר לרשימת הקניות"))
    }
    @Test fun statusAndStop() {
        assertEquals(PhoneRequest.Stop,parse("תבטל את הטיימר בבקשה"))
        assertEquals(PhoneRequest.Remaining,parse("כמה זמן נשאר בטיימר?"))
        assertEquals("שעה ו־2 דקות ו־שנייה", PhoneRequest.duration(3721))
    }
    @Test fun explicitClaudeOnly() {
        assertEquals(PhoneRequest.Claude,parse("פתח את קלוד"))
        assertEquals(PhoneRequest.Claude,parse("ask Claude"))
        assertEquals(PhoneRequest.AskClaude("טיימר לחמש דקות?"),parse("שאל את קלוד טיימר לחמש דקות?"))
        assertEquals(PhoneRequest.AskClaude("Why API?"),parse("Ask Claude: Why API?"))
        assertNull(parse("מי זה קלוד"))
    }
    @Test fun elapsedClockAndBoot() {
        val t = RunningTimer(1456, 42)
        assertEquals(2,t.left(455,42))
        assertEquals(1,t.left(456,42))
        assertEquals(0,t.left(1456,42))
        assertEquals(0,t.left(0,43))
        assertFalse(t.due(1456,1455,42))
        assertFalse(t.due(1456,1555,43))
        assertFalse(t.due(1455,1555,42))
        assertTrue(t.due(1456,1456,42))
        assertFalse(RunningTimer(0,42).due(0,1555,42))
    }

    @Test fun noDeliveryOrRetryWhenOffline() {
        val endpoint = com.jarvis.glasses.protocol.Endpoint(listOf("localhost"),8765,"fp","pc","phone")
        val link = com.jarvis.glasses.net.JarvisConnection(endpoint, "test",
            object : com.jarvis.glasses.net.JarvisConnection.Listener {})
        try {
            assertNull(link.sendOnce(com.jarvis.glasses.protocol.Messages.command("claude.ask")))
            assertEquals(0, link.pendingCount)
        } finally { link.stop() }
    }
}
