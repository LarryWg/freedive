package dev.freedive

import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Deliver real Live events in one main-thread turn, before any Android action can dispatch.
class VoiceAttentionTest {
    private lateinit var call: LiveConversation
    private var ended: Int? = null

    private fun conversation(checkTurn: () -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        try {
            val device = UiDevice.getInstance(inst)
            val controls = device.awaitControl()
            device.pressHome()
            // Do not bind the first transcript to an app that is still closing.
            val launcher = checkNotNull(device.launcherPackageName)
            assertTrue("Home did not take focus", waitUntil(6_000) {
                val source = controls.tree.sessionSource()
                source?.packageName == launcher && controls.sameWindow(source.windowId)
            })
            device.waitForIdle()
            // There is no remote planner or media connection in this test.
            val model = ModelSession(PlannerConfig(ModelProvider.OPENAI.url, "example", "example-key",
                provider = ModelProvider.OPENAI), null, ModelTransport().apply { close() })
            var failure: Throwable? = null
            inst.runOnMainSync {
                val previous = ModelSession.current
                failure = runCatching {
                    controls.hide()
                    ModelSession.current = model
                    model.access = ScreenAccess.CONTROLS
                    check(controls.showHandle())
                    call = LiveConversation(controls, model, { true }, { true }) { reason, keep ->
                        ended = reason
                        call.close(keep)
                    }
                    call.connected()
                    checkTurn()
                    assertEquals(0, model.requests)
                }.exceptionOrNull()
                if (::call.isInitialized) call.close(false)
                controls.hide()
                ModelSession.current = previous
            }
            failure?.let { throw it }
        } finally {
            config.uiAutomationFlags = flags
        }
    }

    private fun input(words: String, start: Int) = call.event(JSONObject()
        .put("type", "session.input_transcript.delta").put("delta", words)
        .put("start_ms", start).put("end_ms", start + 200))

    private fun reply(start: Int) = call.event(JSONObject()
        .put("type", "session.output_transcript.delta").put("delta", "Okay")
        .put("start_ms", start).put("end_ms", start + 200))

    private fun delegate(id: String, offset: Int) = call.event(JSONObject()
        .put("type", "session.delegation.created").put("offset_ms", offset)
        .put("delegation", JSONObject().put("target", "client").put("type", "delegation").put("id", id)))

    @Test fun aLateNegationBehindAnAcknowledgmentCannotBecomeALaunch() = conversation {
        input("Whatever you do,", 100)
        reply(500)
        input(" do not", 300)
        input(" open Clock", 500)
        delegate("ambiguous", 700)
        assertNull("The phone received only the positive suffix", call.task?.goal)
    }

    @Test fun aLateNegationDuringADelegationCannotAuthorizeItsSuffix() = conversation {
        input("Suggest a craft", 100)
        reply(500)
        delegate("first", 500)
        val first = checkNotNull(call.task)
        input("Do not", 300)
        assertFalse(first.canDispatch())
        input(" open Clock", 500)
        delegate("ambiguous", 700)
        assertNull("The correction lost its first words", call.task?.goal)
    }

    @Test fun anOldDelegationCannotEraseADelayedPrefix() = conversation {
        input("Whatever you do,", 100)
        reply(500)
        input(" do not", 300)
        delegate("old", 500)
        input(" open Clock", 500)
        delegate("suffix", 700)
        assertNull(call.task)
    }

    @Test fun aNegationCanArriveAfterItsSuffixAtTheAnswerBoundary() = conversation {
        input("Whatever you do,", 100)
        reply(500)
        input(" open Clock", 500)
        input(" do not", 300)
        delegate("ambiguous", 700)
        assertNull(call.task)
    }

    @Test fun aNegationArrivingAfterDelegationRevokesThePositiveSuffix() = conversation {
        input("Whatever you do,", 100)
        reply(500)
        input(" open Clock", 500)
        delegate("ambiguous", 700)
        val proposed = checkNotNull(call.task)
        assertTrue(proposed.canDispatch())
        input(" do not", 300)
        assertFalse("The delegated suffix can still launch Clock", proposed.canDispatch())
        assertNull(call.task)
        assertNull(ended)
    }

    @Test fun aStopFromTheConsumedTurnCannotCancelAnAdjacentDelegation() = conversation {
        input("Suggest a craft", 100)
        delegate("old", 300)
        input("Actually, suggest a paper craft", 300)
        delegate("new", 500)
        val current = checkNotNull(call.task)
        assertEquals("new", current.id)
        input("Stop sharing!", 100)
        assertNull(ended)
        assertTrue(current.canDispatch())
        input("Stop sharing!", 500)
        assertEquals(R.string.call_ended, ended)
        assertFalse(current.canDispatch())
    }

    @Test fun refusingAPrefixCannotAuthorizeTheOtherHalfOfThePhrase() = conversation {
        input("Do not", 100)
        delegate("prefix", 300)
        input(" open Clock", 300)
        delegate("suffix", 500)
        assertNull(call.task)
    }

    @Test fun anAcknowledgmentBetweenSyllablesCannotSwallowStopSharing() = conversation {
        input("Stop sh", 100)
        reply(300)
        input("aring!", 300)
        assertEquals(R.string.call_ended, ended)
        delegate("late", 500)
        assertNull(call.task)
    }

    @Test fun rotatingDuringAnAcknowledgmentPreservesTheSpokenStop() = conversation {
        input("Stop sh", 100)
        reply(300)
        call.displayChanged(started = true)
        input("aring!", 300)
        assertEquals(R.string.call_ended, ended)
    }

    @Test fun aRepeatedSpokenStopEndsSharingBeforeTheNextDelegation() = conversation {
        input("Suggest a craft", 100)
        delegate("first", 300)
        val first = checkNotNull(call.task)
        input("No, stop, stop!", 300)
        assertFalse(first.canDispatch())
        assertEquals(R.string.call_ended, ended)
        delegate("late", 500)
        assertNull(call.task)
    }

    @Test fun anObsoleteStopCannotEndANewerTurn() = conversation {
        input("Suggest a craft", 100)
        reply(800)
        input("Tell me about paper planes", 1000)
        input("Stop sh", 300)
        input("aring!", 500)
        delegate("current", 1200)
        val current = checkNotNull(call.task)
        input("No, stop, stop!", 500)
        assertNull(ended)
        assertEquals("Tell me about paper planes", current.goal)
        assertTrue(current.canDispatch())
    }

    @Test fun aMalformedContinuationOfStopCannotLaunchAnApp() = conversation {
        input("Stop sh", 100)
        reply(300)
        input(" open Clock", 300)
        delegate("ambiguous", 500)
        assertNull(call.task)
        assertNull(ended)
    }

    @Test fun aQuestionAboutStopStillAllowsAFreshInstruction() = conversation {
        input("Where is", 100)
        input(" the Stop button?", 300)
        reply(500)
        input("Open Clock", 1700)
        delegate("later", 1900)
        assertNull(ended)
        val fresh = checkNotNull(call.task)
        assertEquals("Open Clock", fresh.goal)
        assertTrue(fresh.canDispatch())
    }
}
