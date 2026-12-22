package dev.freedive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenGrantTest {
    @Test fun aRunWithoutAgentModeAsksOnce() {
        val grant = ScreenGrant(agentMode = false, draft = false, call = false)
        assertTrue(grant.canAsk(sameModel = true, agentModeNow = false))
        assertFalse(grant.shares(sameModel = true, agentModeNow = false))
        assertTrue(grant.allow(sameModel = true, agentModeNow = false))
        assertTrue(grant.shares(sameModel = true, agentModeNow = false))
        assertFalse(grant.canAsk(sameModel = true, agentModeNow = false))
        assertFalse(grant.allow(sameModel = true, agentModeNow = false))
    }

    @Test fun agentModeCallsAndDraftsNeverAsk() {
        assertFalse(ScreenGrant(agentMode = true, draft = false, call = false).canAsk(true, true))
        assertFalse(ScreenGrant(agentMode = false, draft = false, call = true).canAsk(true, false))
        assertFalse(ScreenGrant(agentMode = false, draft = true, call = false).canAsk(true, false))
        val call = ScreenGrant(agentMode = false, draft = false, call = true)
        assertFalse(call.allow(true, false))
        assertFalse(call.shares(true, false))
    }

    @Test fun aChangedModelOrAgentModeNeverAsksAndEndsTheGrant() {
        val grant = ScreenGrant(agentMode = false, draft = false, call = false)
        assertFalse(grant.canAsk(sameModel = false, agentModeNow = false))
        assertFalse(grant.allow(sameModel = false, agentModeNow = false))
        assertFalse(grant.canAsk(sameModel = true, agentModeNow = true))
        assertTrue(grant.allow(sameModel = true, agentModeNow = false))
        assertFalse(grant.shares(sameModel = false, agentModeNow = false))
        assertFalse(grant.shares(sameModel = true, agentModeNow = true))
    }

    @Test fun aNewRunStartsWithoutTheGrant() {
        val first = ScreenGrant(agentMode = false, draft = false, call = false)
        assertTrue(first.allow(true, false))
        val next = ScreenGrant(agentMode = false, draft = false, call = false)
        assertFalse(next.allowed)
        assertFalse(next.shares(true, false))
        assertTrue(next.canAsk(true, false))
    }
}
