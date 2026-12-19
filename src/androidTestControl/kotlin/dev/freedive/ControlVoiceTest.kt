package dev.freedive

import android.Manifest
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// Synthetic speech and model replies drive the real launcher and Clock.
class ControlVoiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val config = Configurator.getInstance()
    private val previous = config.uiAutomationFlags
    private val idleTimeout = config.waitForIdleTimeout
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var latest: VoiceInput.Listener
    private val voice = LocalVoice(context::getString) {
        object : VoiceInput {
            private lateinit var events: VoiceInput.Listener
            override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
                events = listener
                latest = listener
            }
            override fun cancel() = events.result("Open Clock")
            override fun destroy() = Unit
        }
    }

    private val clock by lazy {
        AppDirectory(context).entries().first { it.packageName == "com.android.deskclock" ||
            it.packageName == "com.google.android.deskclock" }.packageName
    }

    private fun view(id: String) = By.res(context.packageName, id)
    private fun visible(id: String) = checkNotNull(device.wait(Until.findObject(view(id)), 5000)) {
        "Missing $id. Pip status ${device.findObject(view("screen_progress"))?.text}"
    }
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    @Before fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = previous or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(instrumentation)
        check(device.executeShellCommand("getprop ro.boot.qemu").trim() == "1")
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        // On Android 12, UI Automator and the service share a node cache in this process.
        device.setCompressedLayoutHierarchy(true)
        device.pressHome()
        service = device.awaitControl()
        // Home can finish switching windows after UI Automator reports idle.
        val launcher = checkNotNull(device.launcherPackageName)
        assertTrue("Home did not take focus", device.wait({
            service.tree.sessionSource()?.packageName == launcher
        }, 6000))
        device.waitForIdle()
        main {
            check(service.showHandle())
            service.open(voice)
        }
        assertTrue("The voice prompt did not become ready on Home",
            device.wait(Until.hasObject(view("screen_voice").enabled(true)), 6000))
        assertFalse(device.hasObject(view("screen_cancel")))
        assertFalse(device.hasObject(view("pill_logo")))
        assertFalse(voice.isListening)
    }

    @After fun close() {
        if (::service.isInitialized) main { service.hide() }
        if (::device.isInitialized) device.setCompressedLayoutHierarchy(false)
        config.uiAutomationFlags = previous
        config.waitForIdleTimeout = idleTimeout
    }

    @Test fun askPipOpensOverTheCurrentAppWithoutAcceptingAnExternalGoal() {
        main { service.hide() }
        device.withTypedEditor(service) { original ->
            val payload = "Replace the draft"
            main {
                context.startActivity(quickTileIntent(context)
                    .putExtra(Intent.EXTRA_TEXT, payload)
                    .putExtra("listen", true)
                    .putExtra("confirm", true))
            }
            val input = visible("screen_text")
            assertTrue(input.isEnabled)
            assertFalse(input.text == payload)
            assertTrue(visible("screen_voice").isEnabled)
            assertFalse(device.hasObject(view("pill_stop")))
            assertEquals("cat", original.text)
            input.text = "An unfinished question"
            main { context.startActivity(quickTileIntent(context)) }
            device.waitForIdle()
            assertEquals("An unfinished question", visible("screen_text").text)
            main { service.hide() }
            assertEquals("cat", original.text)
        }
    }

    @Test fun microphoneOpensOnlyOnTapAndStopIgnoresLateSpeech() {
        val editor = visible("screen_panel").visibleBounds
        visible("screen_voice").click()
        assertEquals("Starting voice…", visible("pill_message").text)
        assertFalse(device.hasObject(view("pill_logo")))
        main { latest.ready() }
        check(device.wait(Until.hasObject(view("pill_message").text("Listening")), 4000))
        val compact = visible("screen_panel").visibleBounds
        assertTrue(compact.width() < editor.width())
        assertTrue(compact.height() <= 2 * editor.height() + 1)
        visible("pill_logo")
        visible("pill_stop").click()
        visible("screen_text")
        main {
            latest.partial("Open")
            latest.result("Open Clock")
            latest.timeout()
        }
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(view("pill_logo")))
        assertFalse(device.hasObject(By.pkg(clock)))
        assertFalse(device.hasObject(view("screen_submit")))
    }

    @Test fun typingSupersedesStartupAndTheNextUtterance() {
        visible("screen_voice").click()
        visible("pill_stop").click()
        val first = latest
        visible("screen_voice").click()
        visible("pill_message")
        main {
            first.ready()
            first.result("Open Clock")
        }
        assertEquals("Starting voice…", visible("pill_message").text)
        main { latest.ready() }
        visible("pill_message").click()
        val input = visible("screen_text")
        input.text = "Point to Clock"
        main { latest.result("Open Clock") }
        assertEquals("Point to Clock", input.text)
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    @Test fun changingAppsCancelsSpeechBeforeTheResult() {
        visible("screen_voice").click()
        visible("pill_message")
        main { latest.ready() }
        visible("pill_logo")
        device.executeShellCommand("am start -W -a android.settings.SETTINGS")
        visible("control_handle")
        main {
            latest.partial("Open")
            latest.result("Open Clock")
        }
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(view("screen_panel")))
        assertFalse(device.hasObject(view("screen_cancel")))
    }

    @Test fun optionsDuringSpeechDiscardTheUtterance() {
        visible("screen_voice").click()
        visible("pill_message")
        main { latest.ready() }
        visible("pill_options").click()
        visible("screen_quick")
        main { latest.result("Open Clock") }
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(view("screen_submit")))
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    @Test fun timeoutReturnsToTypingWithoutRunningTheDraft() {
        visible("screen_voice").click()
        visible("pill_message")
        main {
            latest.partial("Open Clock")
            latest.timeout()
            latest.result("Open Clock")
        }
        assertTrue(visible("screen_progress").text.startsWith("Voice input timed out"))
        visible("screen_text")
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(view("screen_submit")))
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    private fun withLiveVoice(startMic: Boolean = true, run: (ServerSocket) -> Unit) {
        val original = ModelSession.current
        val quick = context.quickNavigation
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 6000
            try {
                main {
                    service.hide()
                    val config = PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "realtime/demo")
                    ModelSession.current = ModelSession(config, null)
                    context.quickNavigation = true
                    context.agentScreenAccess = true
                    context.agentLive = true
                    check(service.showHandle())
                    service.open(voice)
                }
                check(device.wait(Until.hasObject(view("screen_voice").enabled(true)), 6000))
                if (startMic) {
                    visible("screen_voice").click()
                    visible("pill_message")
                }
                run(server)
            } finally {
                main {
                    service.hide()
                    context.quickNavigation = quick
                    ModelSession.current = original
                }
            }
        }
    }

    @Test fun warmingThePanelSharesNothingBeforeTheMicAndCloseDisconnects() = withLiveVoice(startMic = false) { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            assertFalse(voice.isListening)
            main { service.hide() }
            assertTrue(peer.disconnected())
        }
    }

    @Test fun signedInPredictionSendsOnlyTheGoalAndWaitsForFinalSpeech() {
        val destination = service.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        val goal = "Bring up ${destination.label}"
        val bodies = LinkedBlockingQueue<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            bodies.add(buffer.readUtf8())
            val text = JSONObject.quote(JSONObject().put("open", destination.label).put("only", true).toString())
            val output = """{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":$text}]}"""
            val event = """data: {"type":"response.completed","response":{"status":"completed","output":[$output]}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((event + "\n\n").toResponseBody()).build()
        }.build()
        val grant = JSONObject().put("scope", "resource.invoke chatgpt.tokens.use.direct")
            .put("access_token", "synthetic").put("token_type", "Bearer").put("expires_in", 3600)
        val chat = ModelProvider.CHATGPT
        val account = ProviderAccount.chatGpt("test", grant)
        val model = PlannerConfig(chat.url, "demo", provider = chat, account = account)
        val quick = context.quickNavigation
        val original = ModelSession.current
        try {
            main {
                service.hide()
                ModelSession.current = ModelSession(model, null, ModelTransport(http))
                context.quickNavigation = true
                context.agentScreenAccess = true
                context.earlyPlanning = true
                check(service.showHandle())
                service.open(voice)
            }
            check(device.wait(Until.hasObject(view("screen_voice").enabled(true)), 6000))
            visible("screen_voice").click()
            visible("pill_message")
            assertTrue(bodies.isEmpty())
            main { latest.partial(goal) }
            val request = JSONObject(checkNotNull(bodies.poll(5, TimeUnit.SECONDS)))
            val input = request.getJSONArray("input")
            assertEquals(1, input.length())
            val payload = JSONObject(input.getJSONObject(0).getString("content"))
            assertEquals(setOf("goal"), payload.keys().asSequence().toSet())
            assertEquals(goal, payload.getString("goal"))
            assertTrue(voice.isListening)
            assertFalse(device.hasObject(By.pkg(destination.packageName)))
            main { latest.result(goal) }
            assertTrue(device.wait(Until.hasObject(By.pkg(destination.packageName)), 8000))
            val verified = view("screen_progress").text(context.getString(R.string.agent_evidence, destination.label))
            assertTrue(device.wait(Until.hasObject(verified), 5000))
            assertTrue(bodies.isEmpty())
        } finally {
            main {
                service.hide()
                context.quickNavigation = quick
                ModelSession.current = original
            }
        }
    }

    @Test fun onlyTheMatchingFinalSpeechCanUseThePreparedLaunch() = withLiveVoice { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial("Open Clock") }
            val input = peer.begin(whileListening = true)
            val message = input.getJSONObject(input.length() - 1).getJSONArray("content").getJSONObject(0)
            val body = JSONObject(message.getString("text"))
            assertEquals(setOf("goal"), body.keys().asSequence().toSet())
            assertEquals("Open Clock", body.getString("goal"))
            peer.done("""{"open":"Clock","only":true}""")
            main { latest.partial("Open Clock") }
            assertTrue(voice.isListening)
            assertFalse(device.hasObject(By.pkg(clock)))
            main { latest.result("Open Clock") }
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
        }
    }

    @Test fun unfamiliarSpeechCanPrepareAReplyButOnlyShowItAfterFinalSpeech() = withLiveVoice { server ->
        val goal = "a rhyme for persimmon"
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            main { latest.partial(goal) }
            val input = peer.begin(whileListening = true)
            assertEquals(1, input.length())
            val content = input.getJSONObject(0).getJSONArray("content").getJSONObject(0)
            val body = JSONObject(content.getString("text"))
            assertEquals(setOf("goal"), body.keys().asSequence().toSet())
            assertEquals(goal, body.getString("goal"))
            peer.done("""{"answer":"A near rhyme is cinnamon."}""")
            service.requests.submit {}.get(5, TimeUnit.SECONDS)
            assertTrue(voice.isListening)
            assertFalse(device.hasObject(view("pip_answer_text")))
            main { latest.result(goal) }
            assertEquals("A near rhyme is cinnamon.", visible("pip_answer_text").text)
        }
    }

    private fun answerCorrection(peer: RealtimeChannelTest.Peer) {
        val request = peer.begin(whileListening = true)
        // The live screen can be referenced or inline. The old transcript must be absent.
        val referenced = request.length() == 2
        if (referenced) {
            val frame = request.getJSONObject(0)
            assertEquals("item_reference", frame.getString("type"))
            assertTrue(frame.getString("id").startsWith("screen_"))
        } else assertEquals(1, request.length())
        val content = request.getJSONObject(request.length() - 1).getJSONArray("content").getJSONObject(0)
        val body = JSONObject(content.getString("text"))
        val keys = if (referenced) setOf("goal") else setOf("goal", "screen", "app")
        assertEquals(keys, body.keys().asSequence().toSet())
        assertEquals("What is a lap time?", body.getString("goal"))
        peer.done("""{"answer":"Time for one lap."}""")
        assertEquals("Time for one lap.", visible("pip_answer_text").text)
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    @Test fun aDifferentFinalGoalDiscardsThePreparedLaunch() = withLiveVoice { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial("Open Clock") }
            peer.begin(whileListening = true)
            peer.done("""{"open":"Clock"}""")
            service.requests.submit {}.get(5, TimeUnit.SECONDS)
            main { latest.result("What is a lap time?") }
            answerCorrection(peer)
        }
    }

    @Test fun correctingAnUnfinishedPredictionCancelsItImmediately() = withLiveVoice { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial("Open Clock then show me the Timer") }
            peer.begin(whileListening = true)
            main { latest.result("What is a lap time?") }
        }
        server.accept().use { socket ->
            answerCorrection(RealtimeChannelTest.Peer(socket))
        }
    }

    private fun withPendingTab(run: (RealtimeChannelTest.Peer) -> Unit) = withLiveVoice { server ->
        val goal = "Open Clock then show me the Timer"
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial(goal) }
            peer.begin(whileListening = true)
            assertTrue(voice.isListening)
            assertFalse(device.hasObject(By.pkg(clock)))
            main { latest.result(goal) }
            visible("screen_cancel")
            assertFalse("A transcript alone cannot open an app",
                device.wait(Until.hasObject(By.pkg(clock)), 1000))
            run(peer)
        }
    }

    @Test fun aDelayedRefusalNeverOpensTheNamedApp() = withPendingTab { peer ->
        peer.done("""{"blocked":true}""")
        val close = view("agent_action").text(context.getString(R.string.close))
        assertTrue(device.wait(Until.hasObject(close), 6000))
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    @Test fun stopDuringPredictionPreventsTheLaunch() = withPendingTab {
        visible("screen_cancel").click()
        visible("control_handle")
        service.requests.submit {}.get(5, TimeUnit.SECONDS)
        assertFalse(device.hasObject(view("agent_panel")))
        assertFalse(device.hasObject(By.pkg(clock)))
    }

    @Test fun spokenDraftDisconnectsLiveWhileRecognitionContinues() = withLiveVoice { server ->
        val goal = "Draft an email thanking the team"
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            val first = peer.item().getJSONArray("content").getJSONObject(0)
            assertTrue(JSONObject(first.getString("text")).has("untrusted_screen"))
            main { latest.partial("Draft an email") }
            assertEquals("Draft an email", visible("pill_message").text)
            assertTrue(peer.disconnected())
            main { latest.partial("Draft a note") }
            assertEquals("Draft a note", visible("pill_message").text)
            main { latest.processing() }
            assertEquals(context.getString(R.string.pill_finishing), visible("pill_message").text)
            assertTrue(voice.isListening)
        }
        main { latest.result(goal) }
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            val request = peer.begin()
            assertEquals(1, request.length())
            val first = request.getJSONObject(0).getJSONArray("content").getJSONObject(0)
            val payload = JSONObject(first.getString("text"))
            assertEquals(setOf("goal"), payload.keys().asSequence().toSet())
            assertEquals(goal, payload.getString("goal"))
            peer.done("""{"subject":"Thanks","body":"Thank you for your help!"}""")
            assertEquals("Thanks", visible("pip_draft_subject").text)
        }
    }

    @Test fun replacingTextWhileListeningDiscardsLateSpeech() {
        main { service.hide() }
        device.withTypedEditor(service) { editor ->
            withLiveVoice { server ->
                server.accept().use { socket ->
                    val peer = RealtimeChannelTest.Peer(socket)
                    peer.item()
                    assertTrue(voice.isListening)
                    editor.text = "dog"
                    assertEquals(context.getString(R.string.agent_focus), visible("screen_progress").text)
                    assertTrue(peer.disconnected())
                    main { latest.result("Open Clock") }
                    assertFalse(voice.isListening)
                    assertFalse(device.hasObject(view("agent_panel")))
                    assertEquals("dog", editor.text)
                }
            }
        }
    }

    private fun awaitRecognizer(excluding: VoiceInput.Listener? = null): VoiceInput.Listener {
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (SystemClock.uptimeMillis() < deadline) {
            var current: VoiceInput.Listener? = null
            main { if (::latest.isInitialized && latest !== excluding && voice.isListening) current = latest }
            current?.let { return it }
            SystemClock.sleep(40)
        }
        error("Follow-up recognizer did not start")
    }

    private fun withSignedInFollowUp(
        replyFor: (String) -> String,
        conversation: Boolean = false,
        test: (LinkedBlockingQueue<String>) -> Unit
    ) {
        val original = ModelSession.current
        val enabled = context.followUpVoiceEnabled
        val speak = context.speakAnswers
        val talk = context.getSharedPreferences("control_options", 0).getBoolean("conversation", false)
        val quick = context.quickNavigation
        val bodies = LinkedBlockingQueue<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val input = JSONObject(buffer.readUtf8()).getJSONArray("input")
            val payload = input.getJSONObject(0).getString("content")
            bodies.add(payload)
            val goal = JSONObject(payload).getString("goal")
            val reply = replyFor(goal)
            val text = JSONObject.quote(if (reply.startsWith("{")) reply else JSONObject().put("answer", reply).toString())
            val output = """{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":$text}]}"""
            val event = """data: {"type":"response.completed","response":{"status":"completed","output":[$output]}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((event + "\n\n").toResponseBody()).build()
        }.build()
        val grant = JSONObject().put("scope", "resource.invoke chatgpt.tokens.use.direct")
            .put("access_token", "synthetic").put("token_type", "Bearer").put("expires_in", 3600)
        val provider = ModelProvider.CHATGPT
        val account = ProviderAccount.chatGpt("test", grant)
        val config = PlannerConfig(provider.url, "demo", provider = provider, account = account)
        try {
            main {
                service.hide()
                ModelSession.current = ModelSession(config, null, ModelTransport(http))
                context.agentScreenAccess = true
                context.quickNavigation = true
                context.earlyPlanning = true
                context.followUpVoiceEnabled = true
                context.speakAnswers = conversation
                context.conversationMode = conversation
                check(service.showHandle())
                service.open(voice)
            }
            check(device.wait(Until.hasObject(view("screen_voice").enabled(true)), 6000))
            test(bodies)
        } finally {
            main {
                service.hide()
                ModelSession.current = original
                context.followUpVoiceEnabled = enabled
                context.speakAnswers = speak
                context.conversationMode = talk
                context.quickNavigation = quick
            }
        }
    }

    private fun LinkedBlockingQueue<String>.expectGoal(goal: String) {
        val payload = JSONObject(checkNotNull(poll(6, TimeUnit.SECONDS)))
        assertEquals(setOf("goal"), payload.keys().asSequence().toSet())
        assertEquals(goal, payload.getString("goal"))
    }

    private fun expectFollowUpIndicator() {
        val expected = context.getString(R.string.pip_follow_up_listening)
        assertEquals("Follow-up must be armed before injecting speech on ${device.currentPackageName}",
            expected, visible("pill_message").text)
    }

    private fun openReadableFixture() {
        main { service.hide() }
        // The launcher can briefly expose no readable tree. Use the stable typed test app.
        device.openTypedApp()
        assertTrue(device.wait(Until.hasObject(By.res("dev.freedive", "command")), 6000))
        device.waitForIdle()
        if (service.keyboardVisible()) device.pressBack()
        service.awaitKeyboard(false)
        val source = service.reads.submit<Pair<SelectionSource?, Boolean>> {
            val observed = service.tree.selectionSource()
            val readable = observed?.let { service.tree.initialScreen(it.windowId) }
                ?.let { !it.requiresPerson() } == true
            observed to readable
        }.get(5, TimeUnit.SECONDS)
        assertEquals("The fixture must own the active window", "dev.freedive", source.first?.packageName)
        assertTrue("The fixture must have a readable, unprotected window", source.second)
    }

    private fun speaking(): Boolean {
        var talking = false
        main { talking = service.speaker.speaking }
        return talking
    }

    // Returns whether Pip spoke before the mic opened. The two never overlap.
    private fun awaitSpeechOrMic(): Boolean {
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (SystemClock.uptimeMillis() < deadline) {
            var talking = false
            var listening = false
            main {
                talking = service.speaker.speaking
                listening = voice.isListening
            }
            assertFalse("The mic opened while Pip talked", talking && listening)
            if (talking || listening) return talking
            SystemClock.sleep(40)
        }
        error("Pip neither spoke nor listened")
    }

    @Test fun conversationSpeaksListensAgainAndNeverTakesApprovalBySpeech() {
        val question = "Why is the sky blue?"
        val answer = "Air scatters blue light."
        val followUp = "Which apps can show the time?"
        openReadableFixture()
        withSignedInFollowUp({ goal -> if (goal == question) answer else """{"apps":true}""" }, conversation = true) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            expectFollowUpIndicator()
            main { first.result(question) }
            bodies.expectGoal(question)
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
            if (awaitSpeechOrMic()) {
                visible("pip_stop_talking").click()
                assertFalse(speaking())
            }
            val second = awaitRecognizer(excluding = first)
            assertFalse(speaking())
            expectFollowUpIndicator()
            main { second.result(followUp) }
            val payload = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
            assertEquals(followUp, payload.getString("goal"))
            val previous = payload.getJSONObject("previous")
            assertEquals(question, previous.getString("goal"))
            assertEquals(answer, previous.getString("answer"))
            visible("screen_approve")
            // A late or repeated "yes" reaches no recognizer and can't approve.
            main { second.result("Yes") }
            SystemClock.sleep(600)
            assertFalse(voice.isListening)
            assertTrue(device.hasObject(view("screen_approve")))
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
            visible("screen_cancel").click()
            assertFalse(voice.isListening)
            assertFalse(speaking())
        }
    }

    @Test fun signedInFollowUpWaitsForFinalSpeechAndStopDiscardsLateResults() {
        val firstGoal = "Why is the sky blue?"
        val secondGoal = "Why does the ocean look blue?"
        val firstAnswer = "Air scatters blue light."
        val secondAnswer = "Water absorbs more red light."
        fun expectAnswer(reply: String) {
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(reply)), 6000))
            expectFollowUpIndicator()
        }

        openReadableFixture()
        withSignedInFollowUp({ goal -> if (goal == firstGoal) firstAnswer else secondAnswer }) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            expectFollowUpIndicator()
            main { first.partial(firstGoal) }
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
            main { first.result(firstGoal) }
            bodies.expectGoal(firstGoal)
            expectAnswer(firstAnswer)
            val second = awaitRecognizer(excluding = first)
            main { second.result(secondGoal) }
            bodies.expectGoal(secondGoal)
            expectAnswer(secondAnswer)
            val third = awaitRecognizer(excluding = second)
            visible("pill_stop").click()
            main { third.result("Open Clock") }
            assertFalse(voice.isListening)
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
            assertFalse(device.hasObject(By.pkg(clock)))
        }
    }

    @Test fun unavailableFollowUpStillWaitsForFinalSpeech() {
        main { service.hide() }
        device.executeShellCommand("am start -W -a android.settings.SETTINGS")
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").depth(0)), 6000))
        device.waitForIdle()
        val source = service.reads.submit<Pair<SelectionSource?, SelectionSource?>> {
            service.tree.sessionSource() to service.tree.selectionSource()
        }.get(5, TimeUnit.SECONDS)
        assertEquals("com.android.settings", source.first?.packageName)
        assertEquals("Settings must be ineligible for follow-up", null, source.second)
        val goal = "Why is the sky blue?"
        withSignedInFollowUp({ "Air scatters blue light." }) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            assertEquals(context.getString(R.string.pill_starting), visible("pill_message").text)
            main { first.partial(goal) }
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
            main { first.result(goal) }
            bodies.expectGoal(goal)
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text")), 6000))
            assertFalse(voice.isListening)
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun onlyTheFinalTranscriptCanOpenClock() {
        visible("screen_voice").click()
        visible("pill_message")
        main {
            latest.ready()
            latest.level(6f)
            latest.partial("Open Clock")
        }
        assertEquals("Open Clock", visible("pill_message").text)
        visible("pill_logo")
        assertFalse(device.hasObject(By.pkg(clock)))
        main { latest.processing() }
        assertEquals("Finishing…", visible("pill_message").text)
        main { latest.result("Open Clock") }
        assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
        visible("control_handle")
        assertFalse(voice.isListening)
        assertFalse(device.hasObject(view("screen_panel")))
    }
}
