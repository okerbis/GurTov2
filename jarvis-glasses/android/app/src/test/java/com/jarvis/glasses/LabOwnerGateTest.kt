package com.jarvis.glasses

import com.jarvis.glasses.glasses.LabOwnerGate
import com.jarvis.glasses.glasses.LensMooSession.OwnerResult
import org.junit.Assert.*
import org.junit.Test

class LabOwnerGateTest {
    private val sample = "a".repeat(32)
    @Test fun invalidShapesNeverStartACheck() {
        val g = LabOwnerGate()
        for (text in listOf("", "a".repeat(64), "a".repeat(31), "x".repeat(32), "mock@invalid.test")) {
            assertNull(g.begin(text))
            assertFalse(g.allowsFull(text))
        }
    }
    @Test fun formatAloneIsNotAcceptance() {
        val g = LabOwnerGate()
        for (reply in OwnerResult.values()) {
            val ticket = g.begin(sample)!!
            assertFalse(g.allowsFull(sample))
            g.finish(ticket, reply)
            assertEquals(reply == OwnerResult.ACCEPTED, g.allowsFull(sample))
        }
    }
    @Test fun editReselectAndLateResultsInvalidateAcceptance() {
        val g = LabOwnerGate()
        val first = g.begin(sample)!!
        g.reset()
        g.finish(first, OwnerResult.ACCEPTED)
        assertFalse(g.allowsFull(sample))
        val second = g.begin(sample)!!
        g.finish(second, OwnerResult.NOT_ACCEPTED)
        g.finish(second, OwnerResult.ACCEPTED)
        assertFalse(g.allowsFull(sample))
        g.finish(g.begin(sample)!!, OwnerResult.ACCEPTED)
        assertTrue(g.allowsFull(sample))
        g.reset()
        assertFalse(g.allowsFull(sample))
    }
}
