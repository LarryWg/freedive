package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunClockTest {
    private var time = 1_000L
    private val clock = RunClock(100) { time }

    @Test fun workingTimeRunsOut() {
        time += 60
        assertEquals(40, clock.remaining)
        time += 40
        assertTrue(clock.expired)
    }

    @Test fun pausesAndReviewsDoNotCount() {
        time += 30
        clock.hold()
        time += 150
        assertEquals(70, clock.remaining)
        assertFalse(clock.expired)
        clock.hold()
        time += 10
        clock.resume()
        clock.resume()
        time += 50
        assertEquals(20, clock.remaining)
        time += 20
        assertTrue(clock.expired)
    }

    @Test fun waitingCannotOutlastTheWallClock() {
        clock.hold()
        time += 299
        assertEquals(1, clock.remaining)
        time += 1
        assertTrue(clock.expired)
        clock.resume()
        assertTrue(clock.expired)
    }

    @Test fun shortWorkNearTheWallLimitStillEnds() {
        time += 90
        clock.hold()
        time += 205
        clock.resume()
        assertEquals(5, clock.remaining)
        time += 5
        assertTrue(clock.expired)
    }
}
