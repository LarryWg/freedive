package dev.freedive

import android.app.UiAutomation
import android.graphics.Outline
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnPreDraw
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
    private val idleTimeout = config.waitForIdleTimeout
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val classic = context.classicPlanner
    private val sent = LinkedBlockingQueue<JSONObject>()
    private val acknowledged = LinkedBlockingQueue<String>()
    private val requests = LinkedBlockingQueue<JSONObject>()
    @Volatile private var proposal = """{"answer":"A paper airplane."}"""
    @Volatile private var plan: (JSONObject) -> String = { proposal }
    @Volatile private var online = true
    private var ended: Int? = null
    private lateinit var device: UiDevice
    private lateinit var controls: ControlService
    private lateinit var call: LiveConversation

    @Before fun start() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        // Clock can keep updating while the approval is visible.
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(inst)
        controls = device.awaitControl()
        device.pressHome()
        device.waitForIdle()
        val transport = ModelTransport(OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().apply { chain.request().body!!.writeTo(this) }.readUtf8()
            val data = JSONObject(body).getJSONArray("messages").getJSONObject(1)
            val request = JSONObject(data.getString("content"))
            requests.add(request)
            val reply = JSONObject.quote(plan(request))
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
            context.quickNavigation = true
            context.classicPlanner = true
            check(controls.showHandle())
            call = LiveConversation(controls, model, { online }, send@{ message ->
                if (!online) return@send false
                val event = JSONObject(message)
                if (event.getString("content").isEmpty()) {
                    assertEquals("session.thinking.append", event.getString("type"))
                    acknowledged.offer(event.getString("delegation_id"))
                } else sent.offer(event)
            }) { reason, keep ->
                ended = reason
                call.close(keep)
            }
            call.connected()
        }
    }

    @After fun stop() {
        if (::controls.isInitialized) inst.runOnMainSync {
            if (::call.isInitialized) call.close(false)
            controls.hide()
            context.classicPlanner = classic
            ModelSession.current = previous
            context.quickNavigation = quick
        }
        config.uiAutomationFlags = flags
        config.waitForIdleTimeout = idleTimeout
        if (::controls.isInitialized) context.flushControlOptions()
    }

    private fun event(json: String) = inst.runOnMainSync { call.event(JSONObject(json)) }

    private fun speech(text: String, time: Int) =
        """{"type":"session.input_transcript.delta","delta":"$text","start_ms":$time,"end_ms":${time + 200}}"""

    private fun delegation(id: String, time: Int) =
        """{"type":"session.delegation.created","offset_ms":$time,"delegation":{"target":"client","type":"delegation","id":"$id"}}"""

    private fun speak(text: String, time: Int) = event(speech(text, time))

    private fun delegate(id: String, time: Int) = event(delegation(id, time))

    @Test fun aLiveCorrectionUsesOnlyTheLatestDelegationWithNoImplicitScreenUpload() {
        inst.runOnMainSync { context.classicPlanner = false }
        proposal = """{"tool":"speak","reply":"Try a paper glider."}"""
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a paper craft", 100)))
            call.event(JSONObject(delegation("first", 500)))
            call.event(JSONObject(speech("Actually, something that flies", 600)))
            call.event(JSONObject(delegation("latest", 900)))
        }
        val input = checkNotNull(requests.poll(8, SECONDS))
        assertEquals("Actually, something that flies", input.getString("goal"))
        assertFalse(input.has("screen"))
        val results = List(2) { checkNotNull(sent.poll(8, SECONDS)) }
        assertEquals("latest", results.last().getString("delegation_id"))
        assertEquals("Try a paper glider.", results.last().getString("content"))
        assertTrue(requests.isEmpty())
    }

    @Test fun aDelegatedSearchUsesTheConfirmedWordsAndVerifiesTheResult() {
        try {
            device.enablePanel(true)
            val goal = "Search Orchard Gallery for amber"
            proposal = """{"appSearch":"Orchard Gallery","query":"amber","only":true}"""
            fun JSONObject.row(label: String): Int? {
                val rows = optJSONArray("screen") ?: return null
                return (0 until rows.length()).map(rows::getJSONArray).singleOrNull {
                    it.getString(1) == label
                }?.getInt(0)
            }
            // Older Android versions require a new decision on the visible Find button.
            if (Build.VERSION.SDK_INT < 33) plan = { request ->
                val find = request.row("Find")
                when {
                    request.optString("lastResult").contains("No Search key") && find != null -> """{"tap":$find}"""
                    request.row("Loading clips") != null -> """{"wait":true}"""
                    !request.has("lastResult") -> proposal
                    else -> """{"blocked":true}"""
                }
            }
            speak(goal, 100)
            delegate("lookup", 350)
            val result = checkNotNull(sent.poll(12, SECONDS))
            assertEquals("lookup", result.getString("delegation_id"))
            assertEquals(context.getString(R.string.agent_results, "amber"), result.getString("content"))
            assertTrue(device.hasObject(By.text("Amber orchard")))
            assertEquals(goal, requests.remove().getString("goal"))
            if (Build.VERSION.SDK_INT < 33) {
                val submit = requests.remove()
                assertEquals(goal, submit.getString("goal"))
                assertTrue(submit.getString("lastResult").contains("No Search key"))
                assertTrue(submit.row("Find") != null)
                requests.poll()?.let { loading ->
                    assertEquals(goal, loading.getString("goal"))
                    assertTrue(loading.row("Loading clips") != null)
                }
            }
            assertTrue(requests.isEmpty())
        } finally {
            device.enablePanel(false)
        }
    }

    @Test fun delayedDelegationsExpireEvenWhenTheRemoteClockStalls() {
        var elapsed = 0L
        val speech = LiveTranscript { elapsed }
        speech.append("Open Clock", 100, 300)
        elapsed += 3001
        assertEquals(null, speech.delegate("old", 300))
        speech.append("Open Clock", 400, 600)
        elapsed += 3001
        assertTrue(speech.answered(800))
        assertEquals(null, speech.delegate("acknowledged", 700))
        speech.append("Open Clock", 900, 1100)
        elapsed += 2500
        speech.append(".", 1100, 1200)
        elapsed += 501
        assertEquals(null, speech.delegate("punctuation", 1200))
        speech.append("Suggest a craft", 1300, 1500)
        elapsed += 3000
        assertEquals("Suggest a craft", speech.delegate("new", 1500))
    }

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

    @Test fun interruptingAPendingPrefixRetiresTheOlderPointedControl() {
        val fixture = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
        device.executeShellCommand("am start -W -S -n $fixture --es actionOutcome changed --ez observation false")
        assertTrue(device.wait(Until.hasObject(By.pkg(inst.context.packageName).text("Play")), 5000))
        val source = device.awaitFixtureSource(controls.tree)
        val screen = controls.tree.settledFixture(source).forAgent("Player")
        val play = screen.items.single { it.label == "Play" }
        proposal = """{"point":${play.id}}"""
        speak("Point to Play", 100)
        delegate("play", 300)
        assertEquals(context.getString(R.string.agent_point, "Play"), checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        assertEquals("Point to Play", requests.remove().getString("goal"))
        proposal = """{"blocked":true}"""
        inst.runOnMainSync {
            call.event(JSONObject(speech("Point to the other button", 500)))
            call.event(JSONObject(delegation("other", 1100)))
            call.event(JSONObject(speech("Now open it", 1200)))
            call.event(JSONObject(delegation("new", 1400)))
        }
        assertEquals(context.getString(R.string.call_interrupted), sent.remove().getString("content"))
        val reply = checkNotNull(sent.poll(5, SECONDS))
        assertFalse("The old Play target was offered for approval", device.hasObject(By.res(context.packageName, "screen_approve")))
        assertEquals("new", reply.getString("delegation_id"))
        assertEquals(context.getString(R.string.agent_reference_unclear), reply.getString("content"))
        assertTrue(requests.isEmpty())
        assertTrue(device.hasObject(By.pkg(inst.context.packageName).text("Play")))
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

    @Test fun aFragmentedStopDuringDelegationClosesTheCallWithoutSendingTheGoal() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("craft", 800)))
            call.event(JSONObject(speech(" Stop sh", 400)))
            call.event(JSONObject(speech("aring!", 600)))
            assertEquals(R.string.call_ended, ended)
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun aStopAcrossTheDelegationOffsetEndsSharingDuringReview() {
        openEditor()
        inst.runOnMainSync { context.quickNavigation = false }
        proposal = """{"open":"Clock","only":true}"""
        speak("Open my time app", 100)
        delegate("open", 400)
        val approve = By.res(context.packageName, "screen_approve")
        assertTrue(device.wait(Until.hasObject(approve.enabled(true)), 6000))
        assertEquals("Open my time app", requests.remove().getString("goal"))
        speak("Stop sharing!", 350)
        assertEquals(R.string.call_ended, ended)
        assertTrue(device.wait(Until.gone(approve), 2000))
        assertEquals("dev.freedive", device.currentPackageName)
        speak("Open Clock", 700)
        delegate("late", 900)
        assertEquals(listOf("open"), acknowledged.toList())
        assertTrue(requests.isEmpty())
    }

    @Test fun aFragmentedStopAcrossAnAcceptedDelegationEndsSharing() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject("""{"type":"session.output_transcript.delta","delta":"Sure","start_ms":400,"end_ms":600}"""))
            call.event(JSONObject(delegation("craft", 400)))
            val active = checkNotNull(call.task)
            assertTrue(active.canDispatch())
            call.event(JSONObject(speech("Stop sh", 350)))
            call.event(JSONObject(speech("aring!", 550)))
            assertFalse(active.canDispatch())
            assertEquals(R.string.call_ended, ended)
            call.event(JSONObject(delegation("late", 750)))
        }
        assertEquals(listOf("craft"), acknowledged.toList())
        assertTrue(requests.isEmpty())
    }

    @Test fun aFragmentedStopAcrossAPendingDelegationEndsSharing() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("craft", 600)))
            call.event(JSONObject(speech(" Stop sh", 350)))
            call.event(JSONObject(speech("aring!", 600)))
            assertEquals(R.string.call_ended, ended)
            call.event(JSONObject(delegation("late", 800)))
        }
        assertEquals(listOf("craft"), acknowledged.toList())
        assertTrue(requests.isEmpty())
    }

    @Test fun delayedStopFromAnEarlierRequestCannotCancelItsReplacement() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("old", 300)))
            call.event(JSONObject(speech("Actually, suggest a paper craft", 600)))
            call.event(JSONObject(delegation("new", 800)))
            call.event(JSONObject(speech("Stop!", 100)))
        }
        assertEquals("An old Stop ended the new call", null, ended)
        assertEquals("old", sent.remove().getString("delegation_id"))
        val result = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("new", result.getString("delegation_id"))
        assertEquals("A paper airplane.", result.getString("content"))
        assertEquals("Actually, suggest a paper craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
    }

    @Test fun overlappingAssistantSpeechCannotSplitTheUserRequest() {
        speak("Suggest a", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Sure","start_ms":350,"end_ms":600}""")
        speak(" paper craft", 300)
        delegate("craft", 500)
        val result = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("A paper airplane.", result.getString("content"))
        assertEquals("Suggest a paper craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
    }

    @Test fun touchingStopEndsTheCallBeforeReleaseEvenWhenTheTouchIsCancelled() {
        speak("Explain the photo", 100)
        val stop = By.res(context.packageName, "agent_action").text(context.getString(R.string.stop))
        checkNotNull(device.wait(Until.findObject(stop), 3000)).whileHeld(cancel = true) {
            assertTrue("Stop waited for release", device.wait(Until.gone(stop), 1200))
            assertEquals(R.string.call_ended, ended)
        }
        assertFalse(device.hasObject(stop))
        assertTrue(requests.isEmpty())
    }

    @Test fun closingAnAnswerLeavesTheLiveControlsAndTheNextTurnAvailable() {
        val answer = "The trail starts by the river."
        speak("Where does it start?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"$answer","start_ms":450,"end_ms":630}""")
        fun item(id: String) = By.res(context.packageName, id)
        assertTrue(device.wait(Until.hasObject(item("pip_answer_text").text(answer)), 2_000))
        assertTrue(device.hasObject(item("control_handle")))
        assertTrue(device.hasObject(item("pip_redirect_input")))
        assertTrue(device.hasObject(item("screen_progress").text(context.getString(R.string.call_active))))
        device.findObject(item("pip_answer_close")).click()
        assertTrue(device.wait(Until.gone(item("pip_answer_text")), 2_000))
        event("""{"type":"session.output_transcript.delta","delta":" Near the bridge.","start_ms":630,"end_ms":890}""")
        assertFalse(device.hasObject(item("pip_answer_text")))
        speak("Which way next?", 950)
        assertTrue(device.wait(Until.hasObject(item("screen_progress").text("Which way next?")), 2_000))
        event("""{"type":"session.output_transcript.delta","delta":"Turn left.","start_ms":1260,"end_ms":1460}""")
        assertTrue(device.wait(Until.hasObject(item("pip_answer_text").text("Turn left.")), 2_000))
        assertTrue(device.hasObject(item("pip_redirect_input")))
        assertTrue(device.hasObject(item("control_handle")))
        device.findObject(item("agent_action")).click()
        assertTrue(device.wait(Until.gone(item("agent_action")), 2_000))
        assertFalse(device.hasObject(item("pip_answer_text")))
        assertEquals(R.string.call_ended, ended)
    }

    @Test fun liveSpeechKeepsStopAndTheComposerInPlaceThroughWrappedCaptions() {
        fun item(id: String) = By.res(context.packageName, id)
        fun bounds(id: String) = checkNotNull(device.wait(Until.findObject(item(id)), 3000)).visibleBounds
        val stop = bounds("agent_action")
        val input = bounds("pip_redirect_input")
        val pip = bounds("control_handle")
        val preview = InstrumentationRegistry.getArguments().getString("renderMotion") == "true"
        if (preview) SystemClock.sleep(900)
        val question = "Where should we watch the sunset?"
        speak(question, 100)
        assertTrue(device.wait(Until.hasObject(item("screen_progress").text(question)), 3000))
        assertEquals(stop, bounds("agent_action"))
        if (preview) SystemClock.sleep(1700)
        val first = "Try the hill by the river."
        val more = " Bring a blanket!"
        event("""{"type":"session.output_transcript.delta","delta":"$first","start_ms":450,"end_ms":800}""")
        assertTrue(device.wait(Until.hasObject(item("pip_answer_text").text(first)), 3000))
        if (preview) SystemClock.sleep(1400)
        event("""{"type":"session.output_transcript.delta","delta":"$more","start_ms":800,"end_ms":1100}""")
        assertTrue(device.wait(Until.hasObject(item("pip_answer_text").text(first + more)), 3000))
        inst.runOnMainSync {
            val windows = WindowInspector.getGlobalWindowViews()
            val handle = windows.firstNotNullOf { it.findViewById<PipButton>(R.id.control_handle) }
            val panel = windows.firstNotNullOf { it.findViewById<View>(R.id.agent_panel) }
            for (id in listOf(R.id.agent_state, R.id.screen_progress, R.id.agent_action)) {
                val label = panel.findViewById<TextView>(id)
                assertTrue("Clipped live label: ${label.text}", label.fullyReadable())
            }
            assertEquals(PipMood.SPEAKING, handle.mood)
        }
        assertEquals(pip, bounds("control_handle"))
        assertEquals(input, bounds("pip_redirect_input"))
        assertEquals(stop, bounds("agent_action"))
        val answer = bounds("pip_answer")
        for (control in listOf(stop, input, pip)) assertFalse(Rect.intersects(answer, control))
        if (preview) SystemClock.sleep(1900)
        device.findObject(item("agent_action")).whileHeld(cancel = true) {
            assertTrue(device.wait(Until.gone(item("pip_answer_text")), 1500))
            assertEquals(R.string.call_ended, ended)
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun captionsClearTheLiveControlsWhenPipWasDraggedToTheBottom() {
        val y = controls.anchorY
        fun move(dy: Int) = inst.runOnMainSync {
            val pip = WindowInspector.getGlobalWindowViews().firstNotNullOf {
                it.findViewById<PipButton>(R.id.control_handle)
            }
            pip.move(0, dy)
            call.displayChanged(true)
        }
        fun bounds(id: String) = checkNotNull(device.wait(
            Until.findObject(By.res(context.packageName, id)), 4000)) { "Missing $id" }.visibleBounds
        try {
            move(controls.area.height())
            val stop = bounds("agent_action")
            assertTrue(controls.area.contains(stop))
            assertTrue(stop.width() >= controls.size && stop.height() >= controls.size)
            speak("What time is it?", 100)
            event("""{"type":"session.output_transcript.delta","delta":"Almost noon.","start_ms":450,"end_ms":800}""")
            val answer = bounds("pip_answer")
            assertTrue(controls.area.contains(answer))
            assertTrue(answer.bottom < bounds("pip_redirect_input").top)
            assertFalse(Rect.intersects(answer, stop))
        } finally {
            move(y - controls.anchorY)
        }
    }

    @Test fun adjacentCaptionFragmentsFitTheBubbleFromItsFirstFrame() {
        val frames = LinkedBlockingQueue<String>()
        fun checkFrame(text: String, start: Int) {
            call.event(JSONObject().put("type", "session.output_transcript.delta")
                .put("delta", text).put("start_ms", start).put("end_ms", start + 200))
            val root = WindowInspector.getGlobalWindowViews().single { it.id == R.id.pip_answer }
            root.doOnPreDraw {
                val area = root.findViewById<ScrollView>(R.id.pip_answer_drag)
                val body = root.findViewById<TextView>(R.id.pip_answer_text)
                val bubble = area.parent as View
                val outline = Outline().also { bubble.outlineProvider.getOutline(bubble, it) }
                val edge = Rect()
                val complete = outline.getRect(edge) && edge == Rect(area.left, area.top, area.right, area.bottom)
                frames.offer(when {
                    !complete -> "Partial reveal at $edge"
                    area.scrollY != 0 || area.height < body.height -> "Clipped ${body.height}px in ${area.height}px"
                    else -> body.text.toString()
                })
            }
        }
        inst.runOnMainSync {
            call.event(JSONObject(speech("What word is here?", 100)))
            call.event(JSONObject("""{"type":"session.output_transcript.delta","delta":"That word ","start_ms":400,"end_ms":600}"""))
            checkFrame("is mango.", 600)
        }
        assertEquals("That word is mango.", frames.poll(2, SECONDS))
        inst.runOnMainSync { checkFrame(" A fruit from a tree.", 800) }
        assertEquals("That word is mango. A fruit from a tree.", frames.poll(2, SECONDS))
    }

    @Test fun liveCaptionsShowTheLatestWordsWithoutHidingStop() {
        fun checkCaption(words: String) {
            val suffix = words.takeLast(3)
            val progress = By.res(context.packageName, "screen_progress")
            assertTrue(device.wait(Until.hasObject(progress.textEndsWith(suffix)), 2_000))
            inst.runOnMainSync {
                val panel = WindowInspector.getGlobalWindowViews().single { it.id == R.id.agent_panel }
                val title = panel.findViewById<android.widget.TextView>(R.id.screen_progress)
                assertEquals(words, (title.contentDescription ?: title.text).toString())
                val layout = checkNotNull(title.layout)
                val last = layout.lineCount - 1
                assertEquals("The newest words were ellipsized", 0, layout.getEllipsisCount(last))
                assertEquals(title.text.length, layout.getLineEnd(last))
                val height = title.height - title.compoundPaddingTop - title.compoundPaddingBottom
                val bottom = layout.getLineBottom(last)
                assertTrue("The latest line ends at $bottom, visible height $height, scroll ${title.scrollY}",
                    bottom <= title.scrollY + height)
                val stop = panel.findViewById<View>(R.id.agent_action)
                assertTrue(stop.isShown && stop.isEnabled && stop.width >= controls.size)
            }
        }
        val question = "请告诉我在这个页面上看到的内容".repeat(5) + "最后呢"
        speak(question, 100)
        checkCaption(question)
        val answer = "这里有几张不同颜色的卡片".repeat(6) + "蓝色的"
        event("""{"type":"session.output_transcript.delta","delta":"$answer","start_ms":400,"end_ms":600}""")
        val text = By.res(context.packageName, "pip_answer_text")
        assertTrue(device.wait(Until.hasObject(By.copy(text).text(answer)), 2_000))
        val before = device.findObject(text)
        val extra = "和绿色的"
        event("""{"type":"session.output_transcript.delta","delta":"$extra","start_ms":600,"end_ms":800}""")
        assertTrue(device.wait(Until.hasObject(By.copy(text).text(answer + extra)), 2_000))
        assertEquals(answer + extra, before.text)
        assertTrue(device.hasObject(By.res(context.packageName, "control_handle")))
        val stop = device.findObject(By.res(context.packageName, "agent_action"))
        assertTrue(stop.isEnabled)
        assertFalse(android.graphics.Rect.intersects(stop.visibleBounds, before.visibleBounds))
        stop.click()
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "agent_action")), 2_000))
        assertEquals(R.string.call_ended, ended)
    }

    @Test fun transcriptReplaysAreIgnoredButRepeatingAWordIsAllowed() {
        val first = JSONObject(speech("Find", 100)).put("event_id", "first")
        val repeated = JSONObject(speech(" green", 300)).put("event_id", "next")
        inst.runOnMainSync {
            call.event(first)
            call.event(repeated)
            call.event(repeated)
            call.event(JSONObject(speech(" green", 500)).put("event_id", "last"))
            call.event(JSONObject(delegation("find", 700)))
            val run = checkNotNull(call.task)
            call.event(first)
            assertSame(run, call.task)
        }
        assertEquals("Find green green", checkNotNull(requests.poll(8, SECONDS)).getString("goal"))
        assertEquals("find", acknowledged.remove())
        assertTrue(acknowledged.isEmpty())
    }

    @Test fun delegationCanPrecedeTheSpeechThatInterruptsAnActiveRequest() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("old", 300)))
            call.event(JSONObject(delegation("new", 800)))
            call.event(JSONObject(speech("Pick a paper craft instead", 600)))
        }
        assertEquals(listOf("old", "new"), acknowledged.toList())
        val interrupted = sent.remove()
        assertEquals("session.thinking.append", interrupted.getString("type"))
        assertEquals("old", interrupted.getString("delegation_id"))
        val result = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("session.commentary.append", result.getString("type"))
        assertEquals("new", result.getString("delegation_id"))
        assertEquals("Pick a paper craft instead", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
    }

    @Test fun aCurrentStopDuringWorkTearsDownTheCallAndRetiresQueuedSpeech() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Suggest a craft", 100)))
            call.event(JSONObject(delegation("craft", 300)))
            val active = checkNotNull(call.task)
            assertTrue(active.canDispatch())
            call.event(JSONObject(speech("Stop listening!", 400)))
            assertFalse(active.canDispatch())
            call.event(JSONObject(speech("Open Clock", 700)))
            call.event(JSONObject(delegation("late", 900)))
        }
        assertEquals(R.string.call_ended, ended)
        assertEquals(listOf("craft"), acknowledged.toList())
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun rotationCannotTurnANegatedRequestIntoAnAction() {
        val window = controls.tree.activeWindowId()
        speak("Do not", 100)
        inst.runOnMainSync { call.displayChanged(started = true) }
        speak(" open Clock", 300)
        delegate("rotated", 500)
        val result = checkNotNull(sent.poll(6, SECONDS))
        assertTrue(requests.isEmpty())
        assertEquals(context.getString(R.string.call_repeat), result.getString("content"))
        assertEquals(window, controls.tree.activeWindowId())
        speak("Suggest a paper craft", 900)
        delegate("fresh", 1100)
        assertEquals("Suggest a paper craft", checkNotNull(requests.poll(8, SECONDS)).getString("goal"))
    }

    @Test fun aSpokenStopSurvivesRotationBetweenFragments() {
        speak("Stop sh", 100)
        inst.runOnMainSync { call.displayChanged(started = true) }
        speak("aring!", 300)
        assertEquals(R.string.call_ended, ended)
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun aPoliteSpokenStopEndsSharingWithoutWaitingForDelegation() {
        speak("Where can I stop listening?", 100)
        assertEquals(null, ended)
        event("""{"type":"session.output_transcript.delta","delta":"Tap Stop","start_ms":400,"end_ms":600}""")
        speak("Pip,", 700)
        speak(" please stop sharing.", 900)
        assertEquals(R.string.call_ended, ended)
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun delayedStopBeforeAnAssistantReplyStillEndsSharing() {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":1600,"end_ms":1900}""")
        speak("Pip, please stop sharing.", 1200)
        assertEquals(R.string.call_ended, ended)
        delegate("stale", 1400)
        assertTrue(acknowledged.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun aQuickStopOvertakenByTheAssistantStillEndsSharing() {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":700,"end_ms":900}""")
        speak("Stop sharing!", 400)
        assertEquals(R.string.call_ended, ended)
        speak("Open Clock", 1100)
        delegate("late", 1300)
        assertTrue(acknowledged.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun aQuickStopBeforeAnyReplyEndsSharing() = stopBeforeReply("Stop sharing!")

    @Test fun aFragmentedStopBeforeAnyReplyEndsSharing() = stopBeforeReply("Stop sh", "aring!")

    private fun stopBeforeReply(vararg fragments: String) {
        speak("What is origami?", 100)
        fragments.forEachIndexed { index, fragment -> speak(fragment, 400 + 200 * index) }
        assertEquals(R.string.call_ended, ended)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":900,"end_ms":1100}""")
        delegate("late", 1200)
        assertTrue(acknowledged.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun aStopOverlappingTheStartOfTheAnswerEndsSharing() =
        stopAcrossAnswer("Stop sharing!")

    @Test fun aFragmentedStopOverlappingTheStartOfTheAnswerEndsSharing() =
        stopAcrossAnswer("Stop sh", "aring!")

    private fun stopAcrossAnswer(vararg words: String) {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":500,"end_ms":900}""")
        words.forEachIndexed { index, word -> speak(word, 400 + 200 * index) }
        assertEquals(R.string.call_ended, ended)
        delegate("late", 900)
        assertTrue(acknowledged.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun stopFragmentsCanArriveTogetherBehindTheAnswer() {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":900,"end_ms":1100}""")
        speak("Pip, please", 400)
        speak(" stop sharing.", 600)
        assertEquals(R.string.call_ended, ended)
        assertTrue(requests.isEmpty())
    }

    @Test fun aStopFromBeforeAnAnswerCannotStealNewSpeech() {
        speak("What is origami?", 100)
        event("""{"type":"session.output_transcript.delta","delta":"Folding paper","start_ms":700,"end_ms":900}""")
        speak("Suggest a craft", 1000)
        speak("Stop sharing!", 400)
        delegate("current", 1200)
        assertEquals(null, ended)
        assertEquals("current", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertEquals("Suggest a craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
    }

    @Test fun separateStopAfterSilenceDoesNotBecomePartOfTheQuestion() {
        speak("What is origami?", 100)
        speak("Pip,", 2600)
        speak(" please stop sharing.", 2800)
        assertEquals(R.string.call_ended, ended)
        assertTrue(requests.isEmpty())
    }

    @Test fun disconnectAfterApprovalPreventsDispatchBeforeUiCleanup() {
        openEditor()
        inst.runOnMainSync { context.quickNavigation = false }
        proposal = """{"open":"Clock","only":true}"""
        speak("Open my time app", 100)
        delegate("open", 300)
        assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "screen_approve").enabled(true)), 6000))
        val disclosure = context.getString(R.string.agent_live_active, context.getString(R.string.agent_review))
        assertTrue(device.hasObject(By.res(context.packageName, "agent_state").text(disclosure)))
        assertTrue(device.hasObject(By.res(context.packageName, "screen_cancel")))
        inst.runOnMainSync {
            val approve = WindowInspector.getGlobalWindowViews()
                .mapNotNull { it.findViewById<View>(R.id.screen_approve) }.single { it.isShown }
            assertTrue(approve.performClick())
            // The peer is down, but the main-thread failure callback hasn't drained yet.
            online = false
        }
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "screen_cancel")), 8000))
        assertEquals("dev.freedive", device.currentPackageName)
        assertEquals(R.string.call_lost, ended)
        assertTrue(sent.isEmpty())
    }

    @Test fun applicationContextCannotSupplyACommandOrStopTheUser() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Open Clock", 100)).put("client_event_id", "app"))
            call.event(JSONObject(speech("Suggest a craft", 400)))
            call.event(JSONObject(delegation("craft", 600)))
            call.event(JSONObject(speech("Stop", 700)).put("client_event_id", "app2"))
        }
        assertEquals(null, ended)
        assertEquals("craft", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertEquals("Suggest a craft", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
    }

    @Test fun theNextDrawingUsesTheOriginalPaperAndAnAppSwitchDropsIt() {
        proposal = """{"draw":[[0,3,9,31,89,9,58,85,43,57,9,31],[3,2,43,57,89,9]]}"""
        speak("Sketch a paper plane", 100)
        delegate("draw", 300)
        val first = checkNotNull(sent.poll(10, SECONDS))
        assertEquals(context.resources.getQuantityString(R.plurals.agent_drew, 2, 2), first.getString("content"))
        assertFalse(requests.remove().has("paper"))
        proposal = """{"addInk":[[2,2,20,15,24,5,28,15,19,8,29,8,20,15]]}"""
        speak("Add a star above it", 500)
        delegate("edit", 700)
        val second = checkNotNull(sent.poll(10, SECONDS))
        assertEquals(context.resources.getQuantityString(R.plurals.agent_drew, 3, 3), second.getString("content"))
        assertEquals(2, requests.remove().getJSONArray("paper").length())
        openEditor()
        proposal = """{"answer":"A paper airplane."}"""
        speak("Suggest a craft", 900)
        delegate("other", 1100)
        assertEquals("other", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertFalse(requests.remove().has("paper"))
    }

    @Test fun extendedConversationRecoversContextButNeverReusesApproval() {
        openEditor()
        var time = 0
        fun ask(id: String, goal: String, reply: String): JSONObject {
            proposal = reply
            time += 500
            // Deliver the two events for one utterance in the same main loop turn.
            inst.runOnMainSync {
                call.event(JSONObject(speech(goal, time)))
                call.event(JSONObject(delegation(id, time + 200)))
            }
            val request = checkNotNull(requests.poll(8, SECONDS)) { "No planner turn for $id. Reply ${sent.peek()?.optString("content")}" }
            assertEquals(goal, request.getString("goal"))
            return request
        }
        // A redraw can repeat the read, but must not change the goal, app or history.
        fun verifyRepeatedReads(original: JSONObject) {
            while (true) {
                val retry = requests.poll() ?: return
                for (key in listOf("goal", "app", "previous", "earlier")) {
                    assertEquals(key, original.opt(key)?.toString(), retry.opt(key)?.toString())
                }
                assertTrue(retry.getString("lastResult").startsWith("The screen changed"))
            }
        }
        fun finish(id: String, read: JSONObject? = null): String {
            val result = checkNotNull(sent.poll(10, SECONDS)) { "No response for $id" }
            assertEquals(id, result.getString("delegation_id"))
            if (read != null) verifyRepeatedReads(read)
            return result.getString("content")
        }
        val intro = ask("intro", "What can I fold?", """{"answer":"A paper airplane."}""")
        assertFalse(intro.has("previous"))
        assertEquals("A paper airplane.", finish("intro", intro))
        val question = ask("clarify", "Which one here?", """{"answer":"Do you mean the first item?"}""")
        assertEquals("A paper airplane.", question.getJSONObject("previous").getString("answer"))
        assertEquals("Do you mean the first item?", finish("clarify", question))
        val point = ask("point", "Point to the first item here", """{"point":1}""")
        assertEquals("A paper airplane.", point.getJSONArray("earlier").getJSONObject(0).getString("answer"))
        assertEquals("Do you mean the first item?", point.getJSONObject("previous").getString("answer"))
        assertEquals("blocked", point.getJSONObject("previous").getString("status"))
        val label = point.getJSONArray("screen").getJSONArray(0).getString(1)
        assertEquals(context.getString(R.string.agent_point, label), finish("point", point))

        val launch = """{"open":"Clock","only":true}"""
        inst.runOnMainSync { context.quickNavigation = false }
        val open = ask("open", "Open my time app", launch)
        assertEquals(2, open.getJSONArray("earlier").length())
        val approve = By.res(context.packageName, "screen_approve")
        assertTrue(device.wait(Until.hasObject(approve), 6000))
        lateinit var abandoned: LiveConversation.Delegation
        fun composer() = WindowInspector.getGlobalWindowViews().firstNotNullOf {
            it.findViewById<View>(R.id.pip_redirect_input)
        }
        lateinit var input: View
        inst.runOnMainSync {
            abandoned = checkNotNull(call.task)
            input = composer()
        }
        val explanation = ask("why", "Can you explain why that happened?", """{"answer":"The request was interrupted."}""")
        assertEquals(context.getString(R.string.call_interrupted), finish("open"))
        assertEquals("The request was interrupted.", finish("why", explanation))
        inst.runOnMainSync { assertSame(input, composer()) }
        assertFalse(device.hasObject(approve))
        assertEquals("dev.freedive", device.currentPackageName)
        val interrupted = explanation.getJSONObject("previous")
        assertEquals("Open my time app", interrupted.getString("goal"))
        assertEquals("interrupted", interrupted.getString("status"))
        assertFalse(explanation.toString().contains("paper airplane"))

        val resume = ask("resume", "Continue what you were doing", launch)
        assertEquals("interrupted", resume.getJSONArray("earlier").getJSONObject(1).getString("status"))
        val fresh = checkNotNull(device.wait(Until.findObject(approve), 6000))
        inst.runOnMainSync {
            val current = checkNotNull(call.task)
            assertNotEquals(abandoned, current)
            abandoned.finished("Late reply", PipMood.DONE)
            abandoned.handoff()
            assertSame(current, call.task)
        }
        assertEquals("dev.freedive", device.currentPackageName)
        proposal = """{"answer":"Clock."}"""
        fresh.click()
        val receipt = finish("resume")
        assertTrue("Expected a verified Clock launch, got $receipt", receipt.contains("Clock"))
        // Let Clock and the launch caption draw before starting the next utterance.
        device.waitForIdle(1200)
        assertTrue(device.currentPackageName in setOf("com.android.deskclock", "com.google.android.deskclock"))
        requests.poll()?.let { checked ->
            assertEquals("Continue what you were doing", checked.getString("goal"))
            assertNotEquals(intro.getString("app"), checked.getString("app"))
            assertFalse(checked.has("previous"))
            verifyRepeatedReads(checked)
        }
        val current = ask("where", "What app did we open?", """{"answer":"Clock."}""")
        assertEquals("Clock.", finish("where", current))
        assertFalse(current.has("earlier"))
        assertNotEquals(intro.getString("app"), current.getString("app"))
        speak("Stop sharing", time + 500)
        assertEquals(R.string.call_ended, ended)
        speak("Open Contacts", time + 1000)
        delegate("stale", time + 1200)
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun refusalIsKeptAsAStatusWithoutInventingAResult() {
        proposal = """{"blocked":true}"""
        speak("Open my time app", 100)
        delegate("attempt", 300)
        assertEquals("attempt", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        requests.remove()
        proposal = """{"answer":"I could not proceed."}"""
        speak("Can you explain why that happened?", 600)
        delegate("explain", 800)
        assertEquals("explain", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        val prior = requests.remove().getJSONObject("previous")
        assertEquals("blocked", prior.getString("status"))
        assertEquals("", prior.getString("answer"))
        assertTrue(requests.peek()?.optString("lastResult"), requests.isEmpty())
    }

    @Test fun anInferredLiveLaunchDoesNotAskForApprovalOrLeaveTheApp() {
        openEditor()
        val initial = device.currentPackageName
        proposal = """{"open":"Clock","only":true}"""
        speak("Open my time app", 100)
        delegate("open", 300)
        val result = checkNotNull(sent.poll(8, SECONDS))
        assertEquals("open", result.getString("delegation_id"))
        assertEquals(context.getString(R.string.agent_name_destination), result.getString("content"))
        assertEquals("Open my time app", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
        assertFalse(device.hasObject(By.res(context.packageName, "screen_approve")))
        assertEquals(initial, device.currentPackageName)
    }

    @Test fun liveReturnIsLocalAndStopRetiresItsApproval() {
        openEditor()
        val original = context.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        proposal = """{"open":"Clock","only":true}"""
        speak("Open Clock", 100)
        delegate("open", 300)
        assertEquals(context.getString(R.string.agent_evidence, "Clock"), checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        assertEquals("Open Clock", requests.remove().getString("goal"))
        inst.runOnMainSync { context.quickNavigation = false }
        proposal = """{"back":true}"""
        speak("Go back to where I was", 500)
        delegate("return", 700)
        val review = By.res(context.packageName, "screen_approve")
        assertTrue(device.wait(Until.hasObject(review), 6000))
        assertTrue(device.hasObject(By.text(context.getString(R.string.agent_open, original.label))))
        speak("Stop sharing!", 900)
        assertEquals(R.string.call_ended, ended)
        assertTrue(device.wait(Until.gone(review), 4000))
        assertTrue(device.currentPackageName in setOf("com.android.deskclock", "com.google.android.deskclock"))
        assertTrue(requests.isEmpty())
    }

    @Test fun anInterruptedRequestCannotBeResumedAsVerifiedInAnotherApp() {
        inst.runOnMainSync {
            call.event(JSONObject(speech("Open Clock", 100)))
            call.event(JSONObject(delegation("first", 300)))
            call.event(JSONObject(speech("Can you explain", 500)))
        }
        assertEquals(context.getString(R.string.call_interrupted), sent.remove().getString("content"))
        openEditor()
        proposal = """{"answer":"I did not finish checking."}"""
        speak(" why that happened?", 900)
        delegate("explain", 1100)
        assertEquals("explain", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        val prior = requests.remove().getJSONObject("previous")
        assertEquals("Open Clock", prior.getString("goal"))
        assertEquals("unverified", prior.getString("status"))
        assertEquals("", prior.getString("answer"))
        assertTrue(requests.isEmpty())
    }

    @Test fun aLateNegationWithdrawsTheReviewAndCannotResumeItsSuffix() = lateCorrection(prefix = true)

    @Test fun aLateSuffixWithdrawsTheReviewAndCannotResumeItsPrefix() = lateCorrection(prefix = false)

    private fun lateCorrection(prefix: Boolean) {
        openEditor()
        val initial = device.currentPackageName
        val review = By.res(context.packageName, "screen_approve")
        inst.runOnMainSync { context.quickNavigation = false }
        proposal = """{"search":"YOUTUBE","query":"amber","only":true}"""
        if (prefix) {
            speak("Whatever you do,", 100)
            event("""{"type":"session.output_transcript.delta","delta":"Okay","start_ms":500,"end_ms":700}""")
            speak(" Search YouTube for amber", 500)
            delegate("search", 700)
        } else {
            speak("Search YouTube for amber", 100)
            delegate("search", 500)
        }
        assertTrue(device.wait(Until.hasObject(review), 6_000))
        assertEquals("Search YouTube for amber", requests.remove().getString("goal"))
        val abandoned = checkNotNull(call.task)
        speak(if (prefix) " do not" else " actually no", 300)
        assertFalse("A negated search can still dispatch", abandoned.canDispatch())
        assertTrue(device.wait(Until.gone(review), 4_000))
        assertEquals("search", checkNotNull(sent.poll(4, SECONDS)).getString("delegation_id"))
        inst.runOnMainSync { abandoned.finished("Late answer", PipMood.DONE) }
        speak("Continue what you were doing", 2200)
        delegate("resume", 2400)
        val reply = checkNotNull(sent.poll(6, SECONDS))
        assertEquals("resume", reply.getString("delegation_id"))
        assertEquals(context.getString(R.string.agent_resume_unclear), reply.getString("content"))
        assertTrue(requests.isEmpty())
        assertFalse(device.hasObject(review))
        assertEquals(initial, device.currentPackageName)
        assertEquals(null, ended)
    }

    @Test fun aSpokenSideQuestionCanPreserveTheTaskButNeverItsApproval() {
        openEditor()
        val initial = device.currentPackageName
        val review = By.res(context.packageName, "screen_approve")
        val search = "Search YouTube for amber"
        val suggested = """{"search":"YOUTUBE","query":"amber","only":true}"""
        // Hold at a preview and interrupt it with a question in the same app.
        inst.runOnMainSync { context.quickNavigation = false }
        proposal = suggested
        speak(search, 100)
        delegate("start", 300)
        assertTrue(device.wait(Until.hasObject(review), 6_000))
        assertEquals(search, requests.remove().getString("goal"))
        proposal = """{"answer":"It depends on the connection."}"""
        speak("How long would that take?", 700)
        delegate("question", 900)
        assertEquals(context.getString(R.string.call_interrupted), checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        assertEquals("It depends on the connection.", checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        val reply = requests.remove().getJSONObject("previous")
        assertEquals("interrupted", reply.getString("status"))
        assertFalse(device.hasObject(review))
        assertEquals(initial, device.currentPackageName)
        proposal = suggested
        speak("Continue what you were doing", 1300)
        delegate("return", 1500)
        assertTrue(device.wait(Until.hasObject(review), 6_000))
        assertTrue(device.hasObject(By.text(context.getString(R.string.agent_search, "YouTube", "amber"))))
        val resumed = requests.remove()
        assertEquals(search, resumed.getJSONArray("earlier").getJSONObject(0).getString("goal"))
        speak("Stop sharing!", 1900)
        assertEquals(R.string.call_ended, ended)
        assertTrue(device.wait(Until.gone(review), 4_000))
        assertEquals(initial, device.currentPackageName)
        assertTrue(requests.isEmpty())
    }

    @Test fun interruptingALaunchBeforeVerificationPreservesUncertaintyAcrossApps() {
        proposal = """{"open":"Clock","only":true}"""
        speak("Open Clock", 100)
        delegate("launch", 300)
        val initial = checkNotNull(requests.poll(8, SECONDS))
        val until = SystemClock.uptimeMillis() + 6000
        var interrupted = false
        while (!interrupted && SystemClock.uptimeMillis() < until) {
            inst.runOnMainSync {
                if (call.task != null && controls.interruptionStatus == ExchangeStatus.UNVERIFIED) {
                    call.event(JSONObject(speech("Can you explain", 600)))
                    interrupted = true
                }
            }
            if (!interrupted) SystemClock.sleep(10)
        }
        assertTrue("Missed the launch verification interval", interrupted)
        val abandoned = sent.remove()
        assertEquals("launch", abandoned.getString("delegation_id"))
        assertEquals(context.getString(R.string.agent_unverified), abandoned.getString("content"))
        val app = AppDirectory(context).entries().single {
            it.packageName in setOf("com.android.deskclock", "com.google.android.deskclock")
        }
        assertTrue(device.wait(Until.hasObject(By.pkg(app.packageName)), 6000))
        device.waitForIdle()
        proposal = """{"answer":"I did not finish checking."}"""
        speak(" why that happened?", 900)
        delegate("explain", 1100)
        assertEquals("explain", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        val next = requests.remove()
        assertEquals("Can you explain why that happened?", next.getString("goal"))
        assertEquals("unverified", next.getJSONObject("previous").getString("status"))
        assertEquals("", next.getJSONObject("previous").getString("answer"))
        assertNotEquals(initial.optString("app"), next.getString("app"))
        assertTrue(requests.isEmpty())
        assertTrue(sent.isEmpty())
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

    @Test fun aQuestionSplitAcrossAppsCannotAuthorizeALaunch() {
        proposal = """{"open":"Clock","only":true}"""
        speak("What can I", 100)
        openEditor()
        speak(" do here?", 500)
        delegate("read", 800)
        assertEquals(context.getString(R.string.agent_read_only), checkNotNull(sent.poll(8, SECONDS)).getString("content"))
        assertEquals("What can I do here?", requests.remove().getString("goal"))
        assertTrue(requests.isEmpty())
        assertFalse(device.hasObject(By.res(context.packageName, "screen_approve")))
        assertEquals("dev.freedive", device.currentPackageName)
    }

    @Test fun aSplitControlRequestCannotTransferTheTargetToAnotherWindow() {
        speak("Tap Menu", 100)
        openEditor()
        speak(" button", 500)
        delegate("moved", 800)
        assertEquals(context.getString(R.string.call_moved), checkNotNull(sent.poll(6, SECONDS)).getString("content"))
        assertTrue(requests.isEmpty())
        speak("What can I fold?", 900)
        delegate("fresh", 1200)
        assertEquals("fresh", checkNotNull(sent.poll(8, SECONDS)).getString("delegation_id"))
        assertEquals("What can I fold?", requests.remove().getString("goal"))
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
            assertFalse(old.canDispatch())
            assertTrue(current.canDispatch())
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
        // A changing Home widget can trigger a separate screen recheck.
        openEditor()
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
