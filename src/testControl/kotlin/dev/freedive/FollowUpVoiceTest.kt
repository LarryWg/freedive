package dev.freedive

import org.junit.Assert.assertEquals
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

    @Test fun pipSpeakingKeepsTheMicOffUntilItIsQuiet() {
        val flow = FollowUpVoice(conversation = true) { 100L }
        assertTrue(flow.submit())
        assertTrue(flow.complete())
        assertTrue(flow.speak())
        assertFalse(flow.listening)
        assertFalse(flow.resume())
        assertFalse(flow.submit())
        // Interrupting is quiet then resume, without waiting for the reply to end.
        assertTrue(flow.quiet())
        assertTrue(flow.resume())
        assertTrue(flow.listening)
        assertFalse(flow.speak())
    }

    @Test fun pendingApprovalIsNotListeningAndOnlyTheTapContinues() {
        for (conversation in listOf(false, true)) {
            val flow = FollowUpVoice(conversation) { 100L }
            assertTrue(flow.submit())
            assertTrue(flow.review())
            assertFalse(flow.listening)
            // A spoken yes would need a new submission. None is accepted.
            assertFalse(flow.submit())
            assertFalse(flow.resume())
            assertFalse(flow.complete())
            assertTrue(flow.approved())
            assertFalse(flow.approved())
            assertTrue(flow.complete())
            assertTrue(flow.resume())
        }
    }

    @Test fun conversationEndsAfterTwoIdleMinutesButNotDuringATask() {
        var now = 100L
        val flow = FollowUpVoice(conversation = true) { now }
        assertTrue(flow.submit())
        now += FollowUpVoice.LIMIT_MS * 2
        assertTrue(flow.live)
        assertTrue(flow.review())
        now += FollowUpVoice.LIMIT_MS
        assertEquals(FollowUpVoice.LIMIT_MS, flow.remaining)
        assertTrue(flow.approved())
        assertTrue(flow.complete())
        now += FollowUpVoice.LIMIT_MS - 1
        assertEquals(1L, flow.remaining)
        assertTrue(flow.resume())
        now += FollowUpVoice.LIMIT_MS
        assertFalse(flow.live)
        assertFalse(flow.listening)
        assertFalse(flow.submit())
    }

    @Test fun stopEndsAConversationInEveryStage() {
        for (stage in 0..4) {
            val flow = FollowUpVoice(conversation = true) { 100L }
            if (stage > 0) assertTrue(flow.submit())
            if (stage == 2) assertTrue(flow.review())
            if (stage > 2) assertTrue(flow.complete())
            if (stage > 3) assertTrue(flow.speak())
            flow.stop()
            assertFalse(flow.live)
            assertFalse(flow.quiet() || flow.approved() || flow.resume() || flow.submit())
        }
    }

    @Test fun spokenStopIsLocalButAQuestionAboutListeningIsNotStop() {
        assertTrue(isVoiceFollowUpStop("Stop listening."))
        assertTrue(isVoiceFollowUpStop("Stop"))
        assertTrue(isVoiceFollowUpStop("停止聆听！"))
        assertFalse(isVoiceFollowUpStop("Where can I stop listening?"))
    }
}
