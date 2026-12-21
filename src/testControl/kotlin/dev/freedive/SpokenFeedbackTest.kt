package dev.freedive

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenFeedbackTest {
    private val strings = mapOf(
        R.string.agent_done to "Done",
        R.string.agent_handed_off to "Check the result",
        R.string.agent_stopped to "Pip stopped",
        R.string.agent_review to "Needs your approval",
        R.string.pip_conversation_allow to "Tap Allow once to continue",
        R.string.agent_focus to "The app or target changed.",
        R.string.pip_speak_stopped to "%1\$s. %2\$s"
    )
    private fun say(event: SpokenEvent) = spokenText(event) { strings.getValue(it) }

    @Test fun runEndsUseOnlyPipsOwnWords() {
        assertEquals("Done", say(SpokenEvent.Ended(PipMood.DONE)))
        assertEquals("Check the result", say(SpokenEvent.Ended(PipMood.PAUSED)))
        assertEquals("Pip stopped", say(SpokenEvent.Ended(PipMood.PAUSED, state = R.string.agent_stopped)))
        assertEquals("Pip stopped", say(SpokenEvent.Ended(PipMood.ERROR)))
        assertEquals("Pip stopped. The app or target changed.", say(SpokenEvent.Ended(PipMood.ERROR, R.string.agent_focus)))
        assertEquals("Needs your approval", say(SpokenEvent.Review))
        assertEquals("Tap Allow once to continue", say(SpokenEvent.Allow))
        for (mood in listOf(PipMood.IDLE, PipMood.LISTENING, PipMood.THINKING, PipMood.WORKING)) {
            assertNull(say(SpokenEvent.Ended(mood)))
        }
    }

    @Test fun answersAreSpokenOnlyAfterValidation() {
        assertEquals("Tide is low at noon. Bring boots.", say(SpokenEvent.Answer("Tide is low at noon.\nBring boots.")))
        for (text in listOf(
            "", " padded ", "Mail river@example.test", "Call 555 010 9999", "Open https://example.test",
            "a".repeat(ANSWER_LIMIT + 1), "one\ntwo\nthree\nfour\nfive"
        )) assertNull(text, say(SpokenEvent.Answer(text)))
    }

    @Test fun offlineVoicesMatchTheInterfaceLanguage() {
        assertTrue(sameLanguage(Locale.UK, Locale.US))
        assertTrue(sameLanguage(Locale("cmn", "CN"), Locale.SIMPLIFIED_CHINESE))
        assertTrue(sameLanguage(Locale.CHINA, Locale.SIMPLIFIED_CHINESE))
        assertFalse(sameLanguage(Locale.FRANCE, Locale.US))
        assertFalse(sameLanguage(Locale.JAPAN, Locale.SIMPLIFIED_CHINESE))
    }
}
