package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundGoalTest {
    @Test fun controlCharactersBecomeSingleSpaces() {
        assertEquals("Open Clock then set a timer", inboundGoal("  Open Clock\n\tthen\u0000set a\r\ntimer \u0007"))
        assertEquals("Search for lupins", inboundGoal("Search\u2028for\u00A0lupins"))
    }

    @Test fun invisibleFormattingIsDropped() {
        assertEquals("Open Files", inboundGoal("Open \u202EFiles\u200B\u2066"))
        assertEquals("Call Jo", inboundGoal("Call\uFEFF Jo\uD800"))
    }

    @Test fun visibleTextIsKept() {
        for (text in listOf("打开时钟", "Busca “orquídeas” en Archivos", "Draw a 🐙", "Was ist 7 × 9?")) {
            assertEquals(text, inboundGoal(text))
        }
    }

    @Test fun emptyAndOverlongGoalsAreRejected() {
        for (text in listOf(null, "", "   ", "\n\u0000\t", "\u200B\u202E")) assertNull(inboundGoal(text))
        val longest = "a".repeat(MAX_GOAL)
        assertEquals(longest, inboundGoal(longest))
        assertNull(inboundGoal(longest + "a"))
        // The limit applies before spaces are collapsed.
        assertNull(inboundGoal("Open Clock" + " ".repeat(MAX_GOAL)))
    }

    @Test fun gateAllowsOneRequestEveryTwoSecondsAndFivePerMinute() {
        val gate = InboundGate()
        assertTrue(gate.allow(0))
        assertFalse(gate.allow(1_999))
        for (at in listOf(2_000L, 4_000L, 6_000L, 8_000L)) assertTrue(gate.allow(at))
        assertFalse(gate.allow(30_000))
        assertFalse(gate.allow(59_999))
        assertTrue(gate.allow(60_000))
        assertFalse(gate.allow(61_000))
        assertTrue(gate.allow(62_000))
    }

    @Test fun refusedRequestsDoNotExtendTheWait() {
        val gate = InboundGate()
        assertTrue(gate.allow(10_000))
        repeat(10) { assertFalse(gate.allow(10_500L + it * 100)) }
        assertTrue(gate.allow(12_000))
    }
}
