package dev.freedive

import android.Manifest
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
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
    private var onCancel: ((VoiceInput.Listener) -> Unit)? = null
    @Volatile private var stopReady = false
    private var savedQuick: Boolean? = null
    private val voice = LocalVoice(context::getString) {
        object : VoiceInput {
            private lateinit var events: VoiceInput.Listener
            override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
                stopReady = WindowInspector.getGlobalWindowViews().any {
                    val stop = it.findViewById<View>(R.id.pill_stop)
                    stop != null && stop.isShown && stop.width > 0 && stop.getGlobalVisibleRect(Rect())
                }
                events = listener
                latest = listener
            }
            override fun cancel() {
                events.result("Open Clock")
                onCancel?.invoke(events)
            }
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
        val launcher = checkNotNull(device.launcherPackageName)
        val returningHome = device.currentPackageName != launcher
        device.pressHome()
        service = device.awaitControl()
        // Launcher search can briefly take focus after Home first becomes visible.
        var candidate: SelectionSource? = null
        assertTrue("Home did not take focus", device.wait({
            val focused = service.tree.sessionSource()?.takeIf {
                it.packageName == launcher && service.sameWindow(it.windowId)
            }
            val settled = focused != null && (!returningHome || candidate == focused)
            candidate = focused
            settled
        }, 6000))
        device.waitForIdle()
        main {
            savedQuick = context.quickNavigation
            context.quickNavigation = true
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
        if (::service.isInitialized) main {
            service.hide()
            savedQuick?.let { context.quickNavigation = it }
        }
        if (::device.isInitialized) device.setCompressedLayoutHierarchy(false)
        config.uiAutomationFlags = previous
        config.waitForIdleTimeout = idleTimeout
        if (::service.isInitialized) context.flushControlOptions()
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

    @Test fun stoppingDuringLauncherHandoffCannotReopenThePanel() {
        // Typed and microphone launches share the same delayed handoff.
        val previous = ModelSession.current
        try {
            main {
                ModelSession.current = null
                check(service.startGoal("What is on the screen?"))
                check(service.showHandle())
            }
            visible("control_handle")
            assertFalse(device.wait(Until.hasObject(view("screen_panel")), 1400))
            assertTrue(device.hasObject(view("control_handle")))
        } finally {
            main { ModelSession.current = previous }
        }
    }

    @Test fun aSlowLauncherTransitionStartsVoiceOnlyAfterStopIsVisible() {
        try {
            main {
                service.chatVisible = true
                check(service.startListening(voice))
            }
            SystemClock.sleep(650)
            main {
                assertFalse(voice.isListening)
                service.chatVisible = false
            }
            val recognizer = awaitRecognizer()
            assertTrue(stopReady)
            visible("pill_stop").click()
            main {
                assertFalse(voice.isListening)
                recognizer.result("Open Clock")
            }
            assertFalse(device.hasObject(By.pkg(clock)))
        } finally {
            main { service.chatVisible = false }
        }
    }

    @Test fun cancelledLauncherVoiceDoesNotStartOnReturnToThePhone() {
        try {
            main {
                service.chatVisible = true
                check(service.startListening(voice))
                check(service.showHandle())
                service.chatVisible = false
            }
            visible("control_handle")
            visible("pip_redirect_input")
            assertFalse(device.wait(Until.hasObject(view("pill_stop")), 1400))
            main { assertFalse(voice.isListening || stopReady) }
        } finally {
            main { service.chatVisible = false }
        }
    }

    @Test fun microphoneOpensOnlyOnTapAndStopIgnoresLateSpeech() {
        val editor = visible("screen_panel").visibleBounds
        val microphone = visible("screen_voice").visibleBounds
        visible("screen_voice").click()
        assertEquals("Starting voice…", visible("pill_message").text)
        awaitRecognizer()
        assertTrue("Microphone opened before Stop was visible", stopReady)
        val target = visible("pill_stop").visibleBounds
        assertEquals(microphone.centerX(), target.centerX())
        assertFalse(device.hasObject(view("pill_logo")))
        main { latest.ready() }
        check(device.wait(Until.hasObject(view("pill_message").text("Listening")), 4000))
        val listening = visible("screen_panel").visibleBounds
        assertEquals(editor.width(), listening.width())
        assertEquals(editor.top, listening.top)
        assertTrue(listening.height() <= maxOf(editor.height(), target.height() * 2))
        assertFalse(device.hasObject(view("screen_voice")))
        assertFalse(device.hasObject(view("pill_logo")))
        val pip = visible("control_handle").visibleBounds
        assertFalse(Rect.intersects(pip, listening))
        visible("pill_options")
        assertEquals(target, visible("pill_stop").visibleBounds)
        visible("pill_stop").whileHeld {
            main { assertFalse("Stop must act on touch down", voice.isListening) }
        }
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
        visible("control_handle")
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
        val followUp = context.followUpVoiceEnabled
        val original = ModelSession.current
        try {
            main {
                service.hide()
                ModelSession.current = ModelSession(model, null, ModelTransport(http))
                context.quickNavigation = true
                context.followUpVoiceEnabled = false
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
                context.followUpVoiceEnabled = followUp
                ModelSession.current = original
            }
        }
    }

    @Test fun aSpokenStopInTheFirstTurnCannotBecomeAPlan() = withLiveVoice { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial("Stop listening") }
            service.requests.submit {}.get(5, TimeUnit.SECONDS)
            main { latest.result("Stop listening") }
            assertTrue("The Stop command went to the planner", peer.disconnected())
            assertFalse(voice.isListening)
            assertFalse(device.hasObject(view("agent_panel")))
        }
    }

    @Test fun aPartialStopCanStillBecomeAStopwatchRequest() = withLiveVoice { server ->
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.item()
            main { latest.partial("Stop") }
            assertTrue(peer.disconnected())
            assertTrue(voice.isListening)
        }
        val goal = "Stop the stopwatch"
        main { latest.result(goal) }
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            val input = peer.begin(whileListening = true)
            val message = input.getJSONObject(input.length() - 1).getJSONArray("content").getJSONObject(0)
            assertEquals(goal, JSONObject(message.getString("text")).getString("goal"))
            peer.done("""{"blocked":true}""")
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

    @Test fun liveVoiceShowsTheRealRecognizerStageAndKeepsStopVisible() = withLiveVoice { server ->
        server.accept().use { socket ->
            RealtimeChannelTest.Peer(socket).item()
            val start = visible("pill_message").text
            val stop = visible("pill_stop").visibleBounds
            assertTrue(stopReady)
            main { latest.ready() }
            assertEquals(context.getString(R.string.agent_live_listening), visible("pill_message").text)
            main { latest.partial("Find the label under the river crossing, actually the second field") }
            assertEquals(stop, visible("pill_stop").visibleBounds)
            assertEquals("Find the label under the river crossing, actually the second field", visible("pill_message").text)
            renderSyntheticResult(31)
            main {
                val label = WindowInspector.getGlobalWindowViews().mapNotNull {
                    it.findViewById<android.widget.TextView>(R.id.pill_message)
                }.single { it.isShown }
                val layout = label.layout
                val start = label.text.indexOf("second")
                val line = layout.getLineForOffset(start)
                assertTrue("The correction is cut in half", layout.getEllipsisCount(line) == 0 ||
                    layout.getLineStart(line) + layout.getEllipsisCount(line) <= start)
                assertTrue(layout.getLineTop(line) >= label.scrollY - label.paddingTop)
                assertTrue(layout.getLineBottom(layout.lineCount - 1) <= label.scrollY + label.height)
            }
            main { latest.processing() }
            val end = visible("pill_message").text
            renderSyntheticResult(32)
            assertEquals(context.getString(R.string.agent_live_active, context.getString(R.string.pill_finishing)), end)
            assertEquals(context.getString(R.string.agent_live_active, context.getString(R.string.pill_starting)), start)
            assertEquals(stop, visible("pill_stop").visibleBounds)
            visible("pill_stop").whileHeld { main { assertFalse(voice.isListening) } }
        }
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

    private fun answerProposal(text: String) = JSONObject().put("answer", text)
    private fun spokenReply(text: String) = JSONObject().put("tool", "speak").put("reply", text)

    private fun withSignedInFollowUp(
        replyFor: (String) -> JSONObject,
        interruptible: Boolean = false,
        shareScreen: Boolean = true,
        classic: Boolean = false,
        test: (LinkedBlockingQueue<String>) -> Unit
    ) {
        val original = ModelSession.current
        val enabled = context.followUpVoiceEnabled
        val interrupted = context.interruptibleVoiceEnabled
        val quick = context.quickNavigation
        val oldPlanner = context.classicPlanner
        val bodies = LinkedBlockingQueue<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val input = JSONObject(buffer.readUtf8()).getJSONArray("input")
            val payload = input.getJSONObject(0).getString("content")
            bodies.add(payload)
            val goal = JSONObject(payload).getString("goal")
            val text = JSONObject.quote(replyFor(goal).toString())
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
                context.agentScreenAccess = shareScreen
                context.classicPlanner = classic
                context.quickNavigation = true
                context.earlyPlanning = true
                context.followUpVoiceEnabled = true
                context.interruptibleVoiceEnabled = interruptible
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
                context.interruptibleVoiceEnabled = interrupted
                context.classicPlanner = oldPlanner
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
        fun message(id: Int) = view("pill_message").text(context.getString(id))
        assertTrue(device.wait(Until.hasObject(message(R.string.pip_follow_up_starting)), 3000))
        val active = awaitRecognizer()
        main { active.ready() }
        assertTrue(device.wait(Until.hasObject(message(R.string.pip_follow_up_listening)), 3000))
    }

    private fun openVoiceFixture() {
        main { service.hide() }
        // The launcher can briefly expose no readable tree. Use the stable typed test app.
        device.openTypedApp()
        assertTrue(device.wait(Until.hasObject(By.res("dev.freedive", "command")), 6000))
        device.waitForIdle()
        if (service.keyboardVisible(onFailure = false)) device.pressBack()
        service.awaitKeyboard(false)
        // The IME can disappear before the app regains its active window.
        assertTrue("The typed app did not regain focus", device.wait({
            val active = service.tree.selectionSource()
            active?.packageName == "dev.freedive" && service.sameWindow(active.windowId)
        }, 5000))
        val source = service.reads.submit<Pair<SelectionSource?, Boolean>> {
            val observed = service.tree.selectionSource()
            val readable = observed?.let { service.tree.initialScreen(it.windowId) }
                ?.let { !it.requiresPerson() } == true
            observed to readable
        }.get(5, TimeUnit.SECONDS)
        assertEquals("The fixture must own the active window", "dev.freedive", source.first?.packageName)
        assertTrue("The fixture must have a readable, unprotected window", source.second)
    }

    @Test fun aCompactHandsFreePillLeavesTheWholeStopTargetOnScreen() {
        openVoiceFixture()
        withSignedInFollowUp({ spokenReply("No speech yet.") }) {
            visible("screen_voice").click()
            expectFollowUpIndicator()
            val panel = visible("screen_panel").visibleBounds
            assertFalse(Rect.intersects(panel, visible("control_handle").visibleBounds))
            assertFalse(device.hasObject(view("screen_text")))
            val stop = visible("pill_stop")
            renderSyntheticResult(33)
            val size = (48 * context.resources.displayMetrics.density).toInt()
            assertTrue("Stop at ${stop.visibleBounds} needs $size pixels",
                stop.visibleBounds.width() >= size && stop.visibleBounds.height() >= size)
            main {
                val label = WindowInspector.getGlobalWindowViews().mapNotNull {
                    it.findViewById<android.widget.TextView>(R.id.pill_message)
                }.single { it.isShown }
                assertTrue("Truncated hands-free status",
                    (0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
            }
            stop.click()
            assertFalse(voice.isListening)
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

        openVoiceFixture()
        withSignedInFollowUp({ goal -> spokenReply(if (goal == firstGoal) firstAnswer else secondAnswer) }) { bodies ->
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

    @Test fun tappingTheAnswerToTypeRetiresHandsFreeSpeechAndKeepsTheConversation() {
        openVoiceFixture()
        val goal = "How far is one lap of a running track?"
        val answer = "400 meters."
        val typed = "And two laps?"
        withSignedInFollowUp({ spokenReply(if (it == goal) answer else "800 meters.") }) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            main { first.result(goal) }
            bodies.expectGoal(goal)
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
            expectFollowUpIndicator()
            val listening = awaitRecognizer(first)
            visible("pip_follow_up").click()
            assertTrue("Tapping the answer closed its composer",
                device.wait(Until.hasObject(view("pip_follow_up").focused(true)), 3000))
            visible("pip_follow_up").text = typed
            assertTrue(device.wait(Until.gone(view("pill_stop")), 3000))
            main {
                assertFalse(voice.isListening)
                listening.result("Open Clock")
            }
            assertEquals(null, bodies.poll(600, TimeUnit.MILLISECONDS))
            assertFalse(device.hasObject(By.pkg(clock)))
            assertEquals(typed, visible("pip_follow_up").text)
            visible("pip_follow_up_send").click()
            val next = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
            assertEquals(typed, next.getString("goal"))
            assertEquals(goal, next.getJSONObject("previous").getString("goal"))
            assertEquals(answer, next.getJSONObject("previous").getString("answer"))
            assertEquals("replied", next.getJSONObject("previous").getString("status"))
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text("800 meters.")), 6000))
            assertFalse(voice.isListening)
            assertTrue(bodies.isEmpty())
        }
    }

    @Test fun speakingWhileTheModelWorksRetiresItsAnswerAndOnlyTheFinalCorrectionRuns() {
        openVoiceFixture()
        val firstGoal = "Suggest something to make with paper"
        val correction = "Actually, something with wings"
        val answer = "Try folding a paper airplane."
        val release = CountDownLatch(1)
        withSignedInFollowUp({ goal ->
            if (goal == firstGoal) {
                release.await(10, TimeUnit.SECONDS)
                spokenReply("Fold a paper boat.")
            } else spokenReply(answer)
        }, interruptible = true) { bodies ->
            try {
                visible("screen_voice").click()
                val first = awaitRecognizer()
                expectFollowUpIndicator()
                main { first.result(firstGoal) }
                bodies.expectGoal(firstGoal)
                val next = awaitRecognizer(first)
                fun notice(id: Int) = view("agent_state").text(
                    context.getString(R.string.pip_voice_working, context.getString(id), "demo"))
                assertTrue(device.wait(Until.hasObject(notice(R.string.pill_starting)), 4000))
                main { next.ready() }
                assertTrue(device.wait(Until.hasObject(notice(R.string.pill_listening)), 4000))
                main { next.speechStarted() }
                visible("screen_cancel")
                main { next.partial("Actually") }
                assertTrue(device.wait(Until.hasObject(view("screen_progress").text("Actually")), 3000))
                release.countDown()
                assertEquals(null, bodies.poll(500, TimeUnit.MILLISECONDS))
                assertFalse(device.hasObject(view("pip_answer_text")))
                main {
                    first.result("Open Clock")
                    next.result(correction)
                }
                val request = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
                assertEquals(correction, request.getString("goal"))
                assertEquals(firstGoal, request.getJSONObject("previous").getString("goal"))
                assertEquals("", request.getJSONObject("previous").getString("answer"))
                assertEquals("interrupted", request.getJSONObject("previous").getString("status"))
                assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
                expectFollowUpIndicator()
                val third = awaitRecognizer(next)
                main { third.result("How do I make it?") }
                val followUp = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
                assertEquals("How do I make it?", followUp.getString("goal"))
                assertEquals(answer, followUp.getJSONObject("previous").getString("answer"))
                assertEquals(firstGoal, followUp.getJSONArray("earlier").getJSONObject(0).getString("goal"))
                assertEquals("interrupted", followUp.getJSONArray("earlier").getJSONObject(0).getString("status"))
                assertFalse(device.hasObject(By.pkg(clock)))
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun anExplicitFinalVoiceLaunchCanStayOnThePhone() {
        openVoiceFixture()
        withSignedInFollowUp({ spokenReply("Unexpected reply") }, interruptible = true) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            expectFollowUpIndicator()
            main { first.partial("Open Clock") }
            assertFalse(device.wait(Until.hasObject(By.pkg(clock)), 500))
            main { first.result("Open Clock") }
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
            assertTrue(device.wait(Until.hasObject(view("pill_stop")), 6000))
            val next = awaitRecognizer(first)
            main {
                first.result("Open Settings")
                next.result("Stop listening")
            }
            visible("control_handle")
            assertEquals(clock, device.currentPackageName)
            assertFalse(voice.isListening)
            assertTrue(bodies.isEmpty())
        }
    }

    @Test fun aVerifiedLaunchCanBeCorrectedWhilePlanningInTheNewWindow() =
        interruptInDestination(resume = false)

    @Test fun resumedSpeechRechecksTheVerifiedDestinationBeforeContinuing() =
        interruptInDestination(resume = true)

    private fun interruptInDestination(resume: Boolean) {
        openVoiceFixture()
        val launch = "Open Clock then describe the screen"
        val correction = if (resume) "Continue what you were doing" else "Actually, what did I ask you to open?"
        val releaseLaunch = CountDownLatch(1)
        val releaseAnswer = CountDownLatch(1)
        var first = true
        withSignedInFollowUp({ goal ->
            if (goal != launch) answerProposal("Clock.")
            else if (first) {
                first = false
                releaseLaunch.await(12, TimeUnit.SECONDS)
                JSONObject().put("open", "Clock")
            } else {
                releaseAnswer.await(15, TimeUnit.SECONDS)
                answerProposal("Stale description.")
            }
        }, interruptible = true, classic = true) { bodies ->
            try {
                visible("screen_voice").click()
                val command = awaitRecognizer()
                main { command.result(launch) }
                bodies.expectGoal(launch)
                val old = awaitRecognizer(command)
                releaseLaunch.countDown()
                val arrival = JSONObject(checkNotNull(bodies.poll(8, TimeUnit.SECONDS)))
                assertEquals("Clock", arrival.getString("app"))
                assertTrue(arrival.has("screen"))
                assertTrue(device.hasObject(By.pkg(clock)))
                val current = awaitRecognizer(old)
                main {
                    old.result("Open Settings")
                    current.speechStarted()
                    current.result(correction)
                }
                releaseAnswer.countDown()
                val next = JSONObject(checkNotNull(bodies.poll(8, TimeUnit.SECONDS)))
                assertEquals(correction, next.getString("goal"))
                if (resume) {
                    assertEquals("Clock", next.getString("app"))
                    assertTrue(next.has("screen"))
                    val history = next.getJSONArray("history").toString()
                    assertTrue(history.contains("Observed:"))
                    assertTrue(history.contains("Pending: describe the screen"))
                }
                val previous = next.getJSONObject("previous")
                assertEquals(launch, previous.getString("goal"))
                assertEquals("interrupted", previous.getString("status"))
                assertEquals("", previous.getString("answer"))
                assertFalse(next.has("earlier"))
                assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text("Clock.")), 6000))
                assertEquals(clock, device.currentPackageName)
            } finally {
                releaseLaunch.countDown()
                releaseAnswer.countDown()
            }
        }
    }

    @Test fun returningByVoiceUsesTheVerifiedPreviousAppHandsFree() {
        openVoiceFixture()
        val original = context.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        withSignedInFollowUp({ JSONObject().put("back", true) }, interruptible = true, classic = true) { bodies ->
            main { context.earlyPlanning = false }
            visible("screen_voice").click()
            val initial = awaitRecognizer()
            main { initial.result("Open Clock") }
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
            visible("pill_stop")
            val followUp = awaitRecognizer(initial)
            assertTrue(bodies.isEmpty())
            assertEquals(clock, device.currentPackageName)
            main { followUp.result("Go back to where I was") }
            assertEquals("The previous app stays local", null, bodies.poll(1, TimeUnit.SECONDS))
            assertTrue(device.wait(Until.hasObject(By.res(original.packageName, "command")), 8000))
            assertFalse(device.hasObject(view("screen_approve")))
            assertTrue(bodies.isEmpty())
        }
    }

    @Test fun aSpokenReferenceUsesOnlyTheVerifiedControlWithoutAnotherModelCall() =
        followPointAfterLaunch(changedPage = false)

    @Test fun aChangedDestinationPageCannotReuseASpokenReference() =
        followPointAfterLaunch(changedPage = true)

    private fun followPointAfterLaunch(changedPage: Boolean) {
        fun selected(tab: String): Boolean {
            val source = service.tree.selectionSource()?.takeIf { it.packageName == clock } ?: return false
            return service.tree.agentSnapshot(source) { true }?.targets?.any { it.label == tab && it.selected } == true
        }
        fun selectTab(tab: String) {
            val button = checkNotNull(device.wait({
                val source = service.tree.selectionSource()?.takeIf { it.packageName == clock }
                service.windows.singleOrNull { it.id == source?.windowId }?.root
                    ?.findAccessibilityNodeInfosByText(tab)
                    ?.flatMap { node -> generateSequence(node) { it.parent }.take(4).toList() }
                    ?.firstOrNull { it.isVisibleToUser && (it.isClickable || it.isSelected) }
            }, 4000)) { "Clock did not show the $tab tab" }
            if (selected(tab)) return
            assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertTrue(device.wait({ selected(tab) }, 4000))
            device.waitForIdle()
        }
        main { service.hide() }
        // Begin on a known page even if the previous visit left a popup open.
        device.executeShellCommand("am start -S -W -a android.intent.action.SHOW_ALARMS -p $clock")
        assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 6000))
        device.waitForIdle()
        selectTab("Timer")
        // Android 12 exposes duplicate tab labels. Use a unique control on the same stable page.
        val window = checkNotNull(service.tree.selectionSource())
        val page = checkNotNull(service.tree.agentSnapshot(window) { true }).forAgent("Clock")
        val target = listOf("Stopwatch", "More options", "4").first { label ->
            val button = page.source.resolve(ControlStep.Point(label))
            button != null && button.clickable && !button.hasDetails &&
                page.namedTarget("Open Clock then point to $label", label, point = true) != null
        }
        openVoiceFixture()
        val goal = "Open Clock then point to $target"
        withSignedInFollowUp({ request ->
            if (request == goal) JSONObject().put("open", "Clock").put("pointAt", target)
            else JSONObject().put("blocked", true)
        }, interruptible = true, classic = true) { bodies ->
            visible("screen_voice").click()
            val initial = awaitRecognizer()
            main { initial.result(goal) }
            bodies.expectGoal(goal)
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
            visible("pill_stop")
            val followUp = awaitRecognizer(initial)
            assertTrue(selected("Timer"))
            assertTrue(voice.isListening)
            val destination = checkNotNull(service.tree.selectionSource())
            val idle = checkNotNull(service.tree.agentSnapshot(destination) { true })
            assertTrue("Clock has an editable timer", idle.editorSizes.isEmpty())
            val button = checkNotNull(idle.resolve(ControlStep.Point(target))) { "Ambiguous $target control" }
            assertFalse("Clock exposes a compound $target control", button.hasDetails)
            if (changedPage) selectTab("Stopwatch")
            assertEquals(destination, service.tree.selectionSource())
            main { followUp.result("Now open it") }
            if (changedPage) {
                // Some Clock versions retire the microphone during the tab transition.
                val refused = By.text(context.getString(R.string.agent_focus))
                assertTrue(device.wait({
                    var idle = false
                    main { idle = service.idle }
                    device.hasObject(refused) || idle
                }, 5000))
                assertFalse(device.hasObject(view("screen_approve")))
                assertFalse(voice.isListening)
            } else if (idle.tabGroupContains(button)) {
                assertTrue("Pip did not select the pointed tab", device.wait({ selected(target) }, 5_000))
                assertFalse(device.hasObject(view("screen_approve")))
                val next = awaitRecognizer(followUp)
                visible("pill_stop").click()
                assertTrue(device.wait(Until.gone(view("pill_stop")), 3_000))
                main { next.result("Open Settings") }
                assertFalse(voice.isListening)
                assertTrue(selected(target))
            } else if (button.navigationOnly(idle)) {
                // A menu can open in its own window. It cannot authorize another step.
                val receipt = context.getString(R.string.agent_tapped, target)
                assertTrue("Missing one-tap receipt", device.wait({
                    var shown = false
                    main {
                        shown = WindowInspector.getGlobalWindowViews().any { panel ->
                            val progress = panel.findViewById<android.widget.TextView>(R.id.screen_progress)
                            progress?.isShown == true && progress.text.toString() == receipt &&
                                panel.findViewById<View>(R.id.screen_approve)?.isShown != true
                        }
                    }
                    shown
                }, 4000))
                assertTrue(device.wait({ service.tree.selectionSource()?.let { current ->
                    current.packageName == destination.packageName &&
                        service.tree.agentSnapshot(current) { true }?.let { after ->
                            after != idle && after.targets.none { it == button } &&
                                after.targets.any { it.clickable && it !in idle.targets }
                        } == true
                } == true }, 4000))
                assertFalse(device.hasObject(view("screen_approve")))
                assertFalse(device.hasObject(By.text(context.getString(R.string.agent_done))))
                device.pressBack()
            } else {
                val message = context.getString(R.string.agent_finish_in_app)
                assertTrue(device.wait(Until.hasObject(view("screen_progress").text(message)), 5000))
                assertFalse(device.hasObject(view("screen_approve")))
                assertTrue(selected("Timer"))
                assertFalse(voice.isListening)
                main { followUp.result("Open Settings") }
                assertTrue(selected("Timer"))
            }
            assertEquals("A local reference cannot be guessed by the planner", null, bodies.poll(1, TimeUnit.SECONDS))
        }
    }

    @Test fun afterAVerifiedAppSwitchOnlyTheLastSpokenGoalFollows() {
        openVoiceFixture()
        val launch = "Open Clock"
        val answer = "Fold a paper airplane."
        withSignedInFollowUp({ goal ->
            if (goal == launch) JSONObject().put("open", "Clock").put("only", true)
            else spokenReply(answer)
        }, interruptible = true) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            main { first.result("What can I fold?") }
            bodies.expectGoal("What can I fold?")
            assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
            visible("pill_stop")
            val second = awaitRecognizer(first)
            main { second.result(launch) }
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 8000))
            visible("pill_stop")
            assertTrue("An exact launch needs no transcript or history upload", bodies.isEmpty())
            val third = awaitRecognizer(second)
            main { third.result("Which app did I ask you to open?") }
            val next = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
            val context = next.getJSONObject("previous")
            assertEquals(setOf("goal", "answer"), context.keys().asSequence().toSet())
            assertEquals(launch, context.getString("goal"))
            assertEquals("", context.getString("answer"))
            assertFalse(next.has("earlier"))
            assertFalse(next.has("paper"))
            assertFalse(next.toString().contains(answer))
        }
    }

    @Test fun revokingScreenAccessAfterAppArrivalPreventsTheNextMicrophone() =
        checkVoiceArrival { context.agentScreenAccess = false }

    @Test fun aSpokenFollowUpKnowsOnlyTheAppOpenedWithScreenAccessOff() {
        try {
            device.enableIndex(true)
            openVoiceFixture()
            val launch = "Open Meadow Index then select Tracks"
            withSignedInFollowUp({ goal ->
                if (goal == launch) JSONObject().put("open", "Meadow Index").put("target", "Tracks")
                else answerProposal("Only the app was opened.")
            }, interruptible = true, shareScreen = false) { bodies ->
                visible("screen_voice").click()
                val first = awaitRecognizer()
                main { first.result(launch) }
                bodies.expectGoal(launch)
                assertTrue(device.wait(Until.hasObject(By.pkg(instrumentation.context.packageName)), 8_000))
                visible("pill_stop")
                val next = awaitRecognizer(first)
                main { next.result("What did you manage to verify?") }
                val request = JSONObject(checkNotNull(bodies.poll(6, TimeUnit.SECONDS)))
                val prior = request.getJSONObject("previous")
                assertEquals(launch, prior.getString("goal"))
                assertEquals("", prior.getString("answer"))
                assertEquals("unverified", prior.optString("status"))
                assertFalse(request.has("screen"))
            }
        } finally {
            device.enableIndex(false)
        }
    }

    @Test fun aProtectedDestinationCannotRestartTheMicrophone() {
        var denied: Int? = null
        try {
            checkVoiceArrival {
                // Simulate an Android screen capture denial for this exact window.
                val id = checkNotNull(service.tree.activeWindowId())
                service.tree.protect(ControlScreen(clock, id, emptyList()))
                denied = id
            }
        } finally {
            denied?.let { id ->
                device.pressHome()
                assertTrue(device.wait({ service.tree.activeWindowId()?.let { it != id } == true }, 5000))
                main { service.tree.windowRemoved(id) }
            }
        }
    }

    private fun checkVoiceArrival(intervene: () -> Unit) {
        openVoiceFixture()
        withSignedInFollowUp({ spokenReply("Unexpected reply") }, interruptible = true) { bodies ->
            main { context.earlyPlanning = false }
            visible("screen_voice").click()
            val first = awaitRecognizer()
            main { first.result("Open Clock") }
            val deadline = SystemClock.uptimeMillis() + 8000
            var arrived = false
            while (!arrived && SystemClock.uptimeMillis() < deadline) {
                main {
                    if (service.checkingVoiceDestination) {
                        intervene()
                        arrived = true
                    }
                }
                if (!arrived) SystemClock.sleep(16)
            }
            assertTrue("The launch was never verified", arrived)
            visible("control_handle")
            main { latest.result("Open Settings") }
            assertFalse(device.wait(Until.hasObject(view("pill_stop")), 1000))
            assertFalse(voice.isListening)
            assertTrue(bodies.isEmpty())
            assertEquals(clock, device.currentPackageName)
        }
    }

    @Test fun speakingDuringApprovalRetiresTheButtonWithoutApprovingAnything() {
        openVoiceFixture()
        withSignedInFollowUp({ JSONObject().put("open", "Clock").put("only", true) }, interruptible = true) { bodies ->
            main { context.quickNavigation = false }
            visible("screen_voice").click()
            val first = awaitRecognizer()
            main { first.result("Open Clock") }
            visible("screen_approve")
            assertEquals("Open Clock", JSONObject(bodies.remove()).getString("goal"))
            val next = awaitRecognizer(first)
            main { next.partial("Stop listening") }
            assertTrue(device.wait(Until.gone(view("screen_approve")), 3000))
            main { next.processing() }
            val finishing = context.getString(R.string.pill_finishing)
            assertTrue(device.wait(Until.hasObject(view("screen_progress").text(finishing)), 3000))
            main {
                next.result("Stop listening")
                next.result("Open Clock")
            }
            visible("control_handle")
            assertFalse(voice.isListening)
            assertFalse(device.hasObject(By.pkg(clock)))
            assertTrue(bodies.isEmpty())
        }
    }

    @Test fun switchingModelsWhileCorrectingDiscardsDelayedFinalSpeech() {
        openVoiceFixture()
        val release = CountDownLatch(1)
        withSignedInFollowUp({
            release.await(8, TimeUnit.SECONDS)
            spokenReply("Fold a paper crane.")
        }, interruptible = true) { bodies ->
            try {
                visible("screen_voice").click()
                val first = awaitRecognizer()
                main { first.result("Suggest a paper craft") }
                bodies.expectGoal("Suggest a paper craft")
                val next = awaitRecognizer(first)
                main {
                    next.partial("Actually")
                    ModelSession.current = null
                    next.result("Open Clock")
                }
                release.countDown()
                visible("control_handle")
                assertFalse(voice.isListening)
                assertEquals(null, bodies.poll(500, TimeUnit.MILLISECONDS))
                assertFalse(device.hasObject(view("pip_answer_text")))
                assertFalse(device.hasObject(By.pkg(clock)))
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun silenceWhileWorkingDisarmsTheMicWithoutCancellingTheAnswer() {
        openVoiceFixture()
        val release = CountDownLatch(1)
        val answer = "Fold a paper boat."
        withSignedInFollowUp({
            release.await(10, TimeUnit.SECONDS)
            spokenReply(answer)
        }, interruptible = true) { bodies ->
            try {
                visible("screen_voice").click()
                val first = awaitRecognizer()
                main { first.result("Suggest a paper craft") }
                bodies.expectGoal("Suggest a paper craft")
                val monitor = awaitRecognizer(first)
                main {
                    monitor.timeout()
                    monitor.result("Open Clock")
                }
                assertEquals("demo", visible("agent_state").text)
                release.countDown()
                assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
                assertFalse(device.wait(Until.hasObject(view("pill_stop")), 800))
                assertFalse(voice.isListening)
                assertTrue(bodies.isEmpty())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun editingTheUnderlyingWindowRetiresHandsFreeSpeech() =
        editWhileListening(interruptible = true)

    @Test fun editingRetiresStandardHandsFreeSpeech() =
        editWhileListening(interruptible = false)

    @Test fun editingRetiresTheStandardFollowUpAfterAnAnswer() =
        editWhileListening(interruptible = false, afterAnswer = true)

    private fun editWhileListening(interruptible: Boolean, afterAnswer: Boolean = false) {
        openVoiceFixture()
        val answer = "Fold a paper boat."
        withSignedInFollowUp({ spokenReply(answer) }, interruptible) { bodies ->
            visible("screen_voice").click()
            val first = awaitRecognizer()
            val listener = if (afterAnswer) {
                main { first.result("What can I make with paper?") }
                bodies.expectGoal("What can I make with paper?")
                assertTrue(device.wait(Until.hasObject(view("pip_answer_text").text(answer)), 6000))
                awaitRecognizer(first)
            } else first
            visible("pill_stop")
            main { listener.partial("Suggest a craft") }
            val field = checkNotNull(device.findObject(By.res("dev.freedive", "command")))
            val edit = if (field.text == "dog") "cat" else "dog"
            field.text = edit
            assertEquals(edit, field.text)
            assertTrue(device.wait(Until.gone(view("pill_stop")), 3000))
            main { listener.result("Open Clock") }
            visible("control_handle")
            assertFalse(voice.isListening)
            assertEquals(null, bodies.poll(500, TimeUnit.MILLISECONDS))
            assertFalse(device.hasObject(By.pkg(clock)))
        }
    }

    @Test fun closingTheKeyboardDuringWorkRestartsOnlyTheCurrentInterruptionListener() {
        main { service.hide() }
        device.executeShellCommand("am start -W -S -n ${instrumentation.context.packageName}/dev.freedive.EditorInputActivity --ez autoKeyboard true")
        val source = device.awaitFixtureSource(service.tree)
        service.tree.settledFixture(source)
        service.awaitKeyboard(false)
        val release = CountDownLatch(1)
        withSignedInFollowUp({
            release.await(20, TimeUnit.SECONDS)
            spokenReply("Try folding it.")
        }, interruptible = true) { bodies ->
            try {
                visible("screen_voice").click()
                val first = awaitRecognizer()
                main { first.result("Suggest a paper craft") }
                bodies.expectGoal("Suggest a paper craft")
                val monitor = awaitRecognizer(first)
                val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
                val editor = root.findAccessibilityNodeInfosByViewId("android:id/input").single()
                val paused = CountDownLatch(1)
                main { onCancel = { if (it === monitor) paused.countDown() } }
                // Let the app raise its keyboard without injecting an outside tap.
                assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_SELECT))
                service.awaitKeyboard(true)
                assertTrue("The keyboard did not pause the active listener", paused.await(4, TimeUnit.SECONDS))
                main { assertFalse(voice.isListening) }
                device.pressBack()
                service.awaitKeyboard(false)
                val resumed = awaitRecognizer(monitor)
                main {
                    monitor.result("Open Clock")
                    assertTrue(voice.isListening)
                    resumed.result("Stop")
                }
                visible("control_handle")
                assertFalse(voice.isListening)
                assertTrue(bodies.isEmpty())
                assertFalse(device.hasObject(By.pkg(clock)))
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun editingAfterTheAnswerCannotReopenTheMicrophone() {
        openVoiceFixture()
        val release = CountDownLatch(1)
        withSignedInFollowUp({
            release.await(8, TimeUnit.SECONDS)
            spokenReply("Fold a paper airplane.")
        }, interruptible = true) { bodies ->
            try {
                val field = checkNotNull(device.findObject(By.res("dev.freedive", "command")))
                val edit = if (field.text == "dog") "cat" else "dog"
                visible("screen_voice").click()
                val first = awaitRecognizer()
                main { first.result("Suggest a craft") }
                bodies.expectGoal("Suggest a craft")
                val monitor = awaitRecognizer(first)
                config.waitForIdleTimeout = 0
                release.countDown()
                // Edit as soon as the old recognizer retires, before the next listening pill.
                val deadline = SystemClock.uptimeMillis() + 4000
                var retired = false
                while (!retired && SystemClock.uptimeMillis() < deadline) {
                    main { retired = !voice.isListening }
                    if (!retired) SystemClock.sleep(8)
                }
                assertTrue("The first task did not finish", retired)
                field.text = edit
                assertEquals(edit, field.text)
                assertFalse("The listening pill reappeared", device.wait(Until.hasObject(view("pill_stop")), 900))
                visible("control_handle")
                main { assertTrue(monitor === latest) }
                assertFalse(voice.isListening)
                assertTrue(bodies.isEmpty())
            } finally {
                release.countDown()
            }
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
        withSignedInFollowUp({ spokenReply("Air scatters blue light.") }) { bodies ->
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
        visible("control_handle")
        assertFalse(device.hasObject(view("pill_logo")))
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
