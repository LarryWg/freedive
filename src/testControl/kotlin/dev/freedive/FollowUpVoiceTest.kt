package dev.freedive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpVoiceTest {
    @Test fun oneUtteranceAndOneFollowUpPerCompletedTask() {
        val flow = FollowUpVoice { 100L }
        assertTrue(flow.listening)
        assertFalse(flow.complete())
        assertFalse(flow.resume())
        repeat(2) {
            assertTrue(flow.submit())
            assertFalse(flow.listening)
            assertFalse(flow.submit())
            assertTrue(flow.complete())
            assertFalse(flow.complete())
            assertFalse(flow.listening)
            assertTrue(flow.resume())
            assertFalse(flow.resume())
            assertTrue(flow.listening)
        }
    }

    @Test fun stopDoesNotAllowPendingCallbacksToRestart() {
        for (stage in 0..2) {
            val flow = FollowUpVoice { 100L }
            if (stage > 0) assertTrue(flow.submit())
            if (stage > 1) assertTrue(flow.complete())
            flow.stop()
            assertFalse(flow.live)
            assertFalse(flow.listening)
            assertFalse(flow.submit())
            assertFalse(flow.complete())
            assertFalse(flow.resume())
        }
    }

    @Test fun successfulTurnsCannotExtendTheOriginalDeadline() {
        var now = 100L
        val flow = FollowUpVoice { now }
        now += FollowUpVoice.LIMIT_MS - 1
        assertTrue(flow.submit())
        assertTrue(flow.complete())
        now++
        assertFalse(flow.live)
        assertFalse(flow.resume())
        assertFalse(flow.listening)
    }

    @Test fun spokenStopIsLocalButAQuestionAboutListeningIsNotStop() {
        assertTrue(isVoiceFollowUpStop("Stop listening."))
        assertTrue(isVoiceFollowUpStop("Stop"))
        assertTrue(isVoiceFollowUpStop("停止聆听！"))
        assertFalse(isVoiceFollowUpStop("Where can I stop listening?"))
    }
}
