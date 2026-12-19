package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStepTest {
    private val fresh = SetupProgress(model = false, access = false)
    private val ready = SetupProgress(model = true, access = true)

    @Test fun aFreshInstallStartsWithTheWelcome() {
        for (progress in listOf(fresh, ready, SetupProgress(true, false), SetupProgress(false, true))) {
            assertEquals(SetupStep.WELCOME, progress.start(seen = false))
        }
    }

    @Test fun reopeningSkipsToTheFirstUnfinishedStep() {
        assertEquals(SetupStep.MODEL, fresh.start(seen = true))
        assertEquals(SetupStep.MODEL, SetupProgress(model = false, access = true).start(seen = true))
        assertEquals(SetupStep.ACCESS, SetupProgress(model = true, access = false).start(seen = true))
        assertEquals(SetupStep.TRY, ready.start(seen = true))
    }

    @Test fun requestsWaitForAModelAndAccessibility() {
        assertEquals(SetupStep.MODEL, fresh.missing)
        assertEquals(SetupStep.ACCESS, SetupProgress(model = true, access = false).missing)
        assertNull(ready.missing)
        assertFalse(fresh.done(SetupStep.MODEL) || fresh.done(SetupStep.ACCESS))
        assertTrue(fresh.done(SetupStep.WELCOME) && fresh.done(SetupStep.TRY))
        assertTrue(ready.done(SetupStep.MODEL) && ready.done(SetupStep.ACCESS))
    }

    @Test fun stepsMoveInOrderAndEndAfterTryIt() {
        assertNull(SetupStep.WELCOME.previous)
        assertEquals(SetupStep.MODEL, SetupStep.WELCOME.next)
        assertEquals(SetupStep.ACCESS, SetupStep.MODEL.next)
        assertEquals(SetupStep.TRY, SetupStep.ACCESS.next)
        assertNull(SetupStep.TRY.next)
        assertEquals(SetupStep.ACCESS, SetupStep.TRY.previous)
    }

    @Test fun onlyAFreshLauncherOpenShowsTheGuide() {
        assertTrue(opensSetup(seen = false, launcher = true, restored = false))
        assertFalse(opensSetup(seen = true, launcher = true, restored = false))
        assertFalse(opensSetup(seen = false, launcher = false, restored = false))
        assertFalse(opensSetup(seen = false, launcher = true, restored = true))
    }
}
