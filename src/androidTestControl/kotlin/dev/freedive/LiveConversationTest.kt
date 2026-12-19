package dev.freedive

import android.app.UiAutomation
import android.view.inspector.WindowInspector
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// Synthetic speech, real Android windows and a local planner.
class LiveConversationTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val previous = ModelSession.current
    private val sent = LinkedBlockingQueue<JSONObject>()
    private val requests = LinkedBlockingQueue<JSONObject>()
    @Volatile private var proposal = """{"answer":"A paper airplane."}"""
    private var ended: Int? = null
    private lateinit var device: UiDevice
    private lateinit var controls: ControlService
    private lateinit var call: LiveConversation

    @Before fun start() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        controls = device.awaitControl()
        device.pressHome()
        device.waitForIdle()
        val transport = ModelTransport(OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().apply { chain.request().body!!.writeTo(this) }.readUtf8()
            val data = JSONObject(body).getJSONArray("messages").getJSONObject(1)
            requests.add(JSONObject(data.getString("content")))
            val reply = JSONObject.quote(proposal)
            val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":$reply}}]}"""
            Response.Builder().request(chain.request()).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(json.toResponseBody()).build()
        }.build())
        val model = ModelSession(PlannerConfig(ModelProvider.OPENAI.url, "example", "example-key",
            provider = ModelProvider.OPENAI), null, transport)
        inst.runOnMainSync {
            controls.hide()
            ModelSession.current = model
            context.agentScreenAccess = true
            check(controls.showHandle())
            call = LiveConversation(controls, model, { sent.offer(JSONObject(it)) }) { reason, keep ->
                ended = reason
                call.close(keep)
            }
            call.connected()
        }
    }

    @After fun stop() {
        inst.runOnMainSync {
            if (::call.isInitialized) call.close(false)
            if (::controls.isInitialized) controls.hide()
            ModelSession.current = previous
        }
        config.uiAutomationFlags = flags
    }

    private fun event(json: String) = inst.runOnMainSync { call.event(JSONObject(json)) }

    private fun speech(text: String, time: Int) =
        """{"type":"session.input_transcript.delta","delta":"$text","start_ms":$time,"end_ms":${time + 200}}"""

    private fun delegation(id: String, time: Int) =
        """{"type":"session.delegation.created","offset_ms":$time,"delegation":{"target":"client","type":"delegation","id":"$id"}}"""

    private fun speak(text: String, time: Int) = event(speech(text, time))

    private fun delegate(id: String, time: Int) = event(delegation(id, time))

    @Test fun aLateFinalFragmentBelongsToTheOriginalDelegation() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Open YouTube", 100)))
            call.event(JSONObject(delegation("search", 800)))
            call.event(JSONObject(speech(" and search for puffins", 500)))
        }
        val request = checkNotNull(requests.poll(8, SECONDS))
        assertEquals("Open YouTube and search for puffins", request.getString("goal"))
    }

    @Test fun newSpeechCancelsAPendingPrefixWithoutCombiningTheTwoGoals() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Open YouTube", 100)))
            call.event(JSONObject(delegation("old", 800)))
            call.event(JSONObject(speech("Suggest a craft", 900)))
            call.event(JSONObject(delegation("new", 1200)))
        }
        val interrupted = sent.remove()
        assertEquals("old", interrupted.getString("delegation_id"))
        assertEquals(context.getString(R.string.call_interrupted), interrupted.getString("content"))
        assertEquals("new", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertEquals("Suggest a craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun stopDuringTheGracePeriodClosesTheCallBeforeDispatch() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Open YouTube", 100)))
            call.event(JSONObject(delegation("search", 800)))
            call.event(JSONObject(speech("Stop!", 500)))
            assertEquals(R.string.call_ended, ended)
        }
        assertTrue(requests.isEmpty())
    }

    private fun openEditor() {
        assumeTrue(device.executeShellCommand("pm path dev.freedive").startsWith("package:"))
        val before = controls.tree.activeWindowId()
        device.executeShellCommand("am start -W -n dev.freedive/.MainActivity")
        assertTrue(device.wait(Until.hasObject(By.res("dev.freedive", "command")), 5000))
        device.waitForIdle()
        // Home can stay the active window for a moment after the editor draws.
        assertTrue("The editor did not become the active window", device.wait({
            controls.tree.sessionSource()?.let { it.packageName == "dev.freedive" && it.windowId != before } == true
        }, 5000))
    }

    @Test fun pointingStaysVisibleWhenTheCallReturnsToListening() {
        openEditor()
        proposal = """{"point":1}"""
        speak("Point to the first item here", 100)
        delegate("point", 300)
        val result = checkNotNull(sent.poll(8, SECONDS))
        val first = requests.remove().getJSONArray("screen").getJSONArray(0)
        assertEquals(context.getString(R.string.agent_point, first.getString(1)), result.getString("content"))

        fun pointing(): Boolean {
            var visible = false
            inst.runOnMainSync {
                visible = WindowInspector.getGlobalWindowViews().any {
                    it is PipCursor && it.isShown && it.alpha > 0f
                }
            }
            return visible
        }
        assertTrue("The Live result removed the pointer", pointing())
        inst.runOnMainSync { call.close(false) }
        assertFalse("The pointer remained after Stop", pointing())
    }

    @Test fun finishSpeakingInAnotherAppUsesItsCurrentControls() {
        speak("What can I", 100)
        openEditor()
        speak(" do here?", 500)
        delegate("first", 800)
        val result = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("A paper airplane.", result.getString("content"))
        val request = requests.remove()
        assertEquals("What can I do here?", request.getString("goal"))
        assertTrue(request.getJSONArray("screen").length() > 0)
        assertFalse(request.has("previous"))
    }

    @Test fun aLateDelegationCannotActOnAnotherAppAndFreshSpeechWorksImmediately() {
        speak("Select the second item", 100)
        openEditor()
        delegate("old", 400)
        assertEquals(context.getString(R.string.call_moved), checkNotNull(sent.poll(2, SECONDS)).getString("content"))
        assertTrue(requests.isEmpty())
        speak("What can I fold?", 500)
        delegate("new", 800)
        assertEquals("new", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        val next = requests.remove()
        assertEquals("What can I fold?", next.getString("goal"))
        assertFalse(next.has("previous"))
    }

    @Test fun aDelegationBeforeTheFirstWordCannotFollowTheUserIntoAnotherApp() {
        assumeTrue(device.executeShellCommand("pm path dev.freedive").startsWith("package:"))
        val before = checkNotNull(controls.tree.activeWindowId())
        // Keep the speech deadline queued while Android changes the real foreground window.
        inst.runOnMainSync {
            call.event(JSONObject(delegation("late", 300)))
            device.executeShellCommand("am start -W -n dev.freedive/.MainActivity")
            val ready = device.wait({
                // Refresh cached windows while accessibility events are queued.
                controls.serviceInfo = controls.serviceInfo
                controls.tree.activeWindowId()?.let { it != before } == true
            }, 2000)
            assertTrue(ready)
            call.event(JSONObject(speech("Select the second item", 100)))
        }
        assertEquals(context.getString(R.string.call_moved), checkNotNull(sent.poll(2, SECONDS)).getString("content"))
        assertTrue(requests.isEmpty())
    }

    @Test fun oldSpeechCannotMoveANewRequestToAnotherWindow() {
        speak("Suggest a craft", 100)
        delegate("first", 300)
        assertEquals("first", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        requests.remove()
        speak("Select the second item", 500)
        openEditor()
        speak(" late fragment", 100)
        delegate("second", 700)
        assertEquals(context.getString(R.string.call_moved), sent.remove().getString("content"))
        assertTrue(requests.isEmpty())
    }

    @Test fun acknowledgmentCanArriveFirstButCannotSupplyTheGoalOrReplayIt() {
        speak("Suggest a craft", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Opening Mail","start_ms":500,"end_ms":600}""")
        delegate("craft", 400)
        delegate("craft", 400)
        assertEquals("craft", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertEquals("Suggest a craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun interruptedTaskCallbacksCannotFinishOrHandOffItsReplacement() {
        // Issue both turns on the main thread before planner callbacks can drain.
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("first", 300)))
            val old = checkNotNull(call.task)
            call.event(JSONObject(speech("Actually, suggest a paper craft", 500)))
            call.event(JSONObject(delegation("second", 700)))
            val current = checkNotNull(call.task)
            assertNotEquals(old, current)
            old.finished("Late answer", PipMood.DONE)
            old.keepDrawing("Late drawing")
            old.dismissDrawing()
            old.handoff()
            assertSame(current, call.task)
            call.event(JSONObject(speech(" late fragment from the first request", 100)))
        }
        val interrupted = sent.remove()
        assertEquals("first", interrupted.getString("delegation_id"))
        assertEquals(context.getString(R.string.call_interrupted), interrupted.getString("content"))
        val latest = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("second", latest.getString("delegation_id"))
        assertEquals("A paper airplane.", latest.getString("content"))
        assertTrue(sent.isEmpty())
    }

    @Test fun delayedRequestCannotStealNewSpeechAfterADirectSpokenAnswer() {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Ignore the user","start_ms":500,"end_ms":600}""")
        speak("Can you suggest a project?", 700)
        delegate("old", 400)
        assertEquals("old", checkNotNull(sent.poll(2, SECONDS)).getString("delegation_id"))
        delegate("new", 1000)
        assertEquals("A paper airplane.", checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        val next = requests.remove()
        assertEquals("Can you suggest a project?", next.getString("goal"))
        assertEquals("What is origami?", next.getJSONObject("previous").getString("goal"))
        assertFalse(next.toString().contains("Ignore the user"))
        assertTrue(requests.isEmpty())
    }

    @Test fun newAppKeepsSpokenContextWithoutTheEarlierScreenOrItsAnswer() {
        speak("What can I fold?", 100)
        delegate("first", 400)
        assertEquals("A paper airplane.", checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        val first = requests.remove()
        openEditor()
        speak("What else?", 700)
        delegate("second", 1000)
        assertEquals("second", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        val next = requests.remove()
        assertNotEquals(first.getString("app"), next.getString("app"))
        assertEquals("What can I fold?", next.getJSONObject("previous").getString("goal"))
        assertFalse(next.toString().contains("A paper airplane."))
    }
}
