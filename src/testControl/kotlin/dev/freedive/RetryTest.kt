package dev.freedive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryTest {
    @Test fun refusalsAndFailuresCanBeTriedAgain() {
        for (id in listOf(
            R.string.agent_declined, R.string.model_refused, R.string.model_provider_refused, R.string.preview_expired,
            R.string.agent_private, R.string.agent_focus, R.string.agent_limit, R.string.model_busy
        )) assertTrue(offersRetry(id))
    }

    @Test fun stepsLeftToThePersonOnlyClose() {
        for (id in listOf(
            R.string.agent_manual, R.string.agent_challenge, R.string.agent_settings_private, R.string.agent_needs_screen
        )) assertFalse(offersRetry(id))
    }
}
