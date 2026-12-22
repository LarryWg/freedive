package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorSpeedTest {
    private val distances = listOf(0f, 1f, 40f, 180f, 333f, 500f, 2_000f)

    @Test fun normalKeepsTheOriginalFlight() {
        for (d in distances) assertEquals((90 + d * 0.12f).toLong().coerceAtMost(160), CursorSpeed.NORMAL.flightMs(d))
        assertEquals(0L, CursorSpeed.NORMAL.dwellMs)
    }

    @Test fun calmIsTwiceAsSlowAndPausesBeforeActing() {
        for (d in distances) assertEquals(2 * CursorSpeed.NORMAL.flightMs(d), CursorSpeed.CALM.flightMs(d))
        assertTrue(CursorSpeed.CALM.dwellMs in 200L..500L)
        assertEquals(320L, CursorSpeed.CALM.flightMs(2_000f))
    }

    @Test fun quickIsShorterWithoutAPause() {
        assertEquals(54L, CursorSpeed.QUICK.flightMs(0f))
        assertEquals(96L, CursorSpeed.QUICK.flightMs(2_000f))
        for (d in distances) assertTrue(CursorSpeed.QUICK.flightMs(d) < CursorSpeed.NORMAL.flightMs(d))
        assertEquals(0L, CursorSpeed.QUICK.dwellMs)
    }

    @Test fun slowerChoicesNeverArriveSooner() {
        for (d in distances) {
            val arrival = CursorSpeed.entries.map { it.flightMs(d) + it.dwellMs }
            assertEquals(arrival.sortedDescending(), arrival)
        }
    }
}
