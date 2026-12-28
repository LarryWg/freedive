package dev.freedive

import android.app.Activity
import android.app.Instrumentation
import android.app.SearchManager
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private fun UiDevice.visibleNavigationBar() = executeShellCommand("dumpsys window visible")
    .lineSequence().firstOrNull { it.endsWith(" NavigationBar0}:") }?.substringAfter("Window{")

internal fun UiDevice.withPreviewSetting(key: String, value: String, test: () -> Unit) {
    assumeTrue(executeShellCommand("getprop ro.boot.qemu").trim() == "1")
    val previous = executeShellCommand("settings get $key").trim()
    val fontScale = if (key == "system font_scale") previous.toFloatOrNull() ?: 1f else null
    var oldBar: String? = null
    try {
        executeShellCommand("settings put $key $value")
        test()
        if (Build.VERSION.SDK_INT == 31 && fontScale != null && fontScale != value.toFloat()) {
            oldBar = visibleNavigationBar()
        }
    } finally {
        executeShellCommand(if (previous == "null") "settings delete $key" else "settings put $key $previous")
        if (fontScale != null) {
            val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
            check(waitUntil(5_000) { resources.configuration.fontScale == fontScale })
            // Android 12 can crash if accessibility reconnects while the navigation bar is detached.
            if (oldBar != null) check(waitUntil(5_000) {
                visibleNavigationBar()?.let { it != oldBar } == true
            }) { "The navigation bar did not return after restoring text size" }
            waitForIdle(5_000)
        }
    }
}

internal fun Instrumentation.interceptSearches(test: (LinkedBlockingQueue<Intent>) -> Unit) {
    val launches = LinkedBlockingQueue<Intent>()
    val monitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
            launches.add(intent)
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }
    addMonitor(monitor)
    try {
        test(launches)
    } finally {
        removeMonitor(monitor)
    }
}

class ModelReviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val previous = ModelSession.current
    private val previousQuick = context.quickNavigation
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
    private lateinit var host: Activity
    private val prompt get() = host.findViewById<EditText>(R.id.model_prompt)
    private val ask get() = host.findViewById<View>(R.id.model_ask)
    private val review get() = host.findViewById<TextView>(R.id.model_review)
    private val status get() = host.findViewById<TextView>(R.id.model_status).text.toString()

    @Before fun start() {
        ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "demo"),
            TokenRates.parse("0.50", "2"))
        host = instrumentation.startActivitySync(Intent(context, ControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        host.awaitCommandFocus()
    }

    @After fun close() {
        server.close()
        instrumentation.runOnMainSync {
            if (::host.isInitialized) host.finish()
            ModelSession.current = previous
            context.quickNavigation = previousQuick
        }
    }

    private fun submit(goal: String) {
        instrumentation.runOnMainSync {
            prompt.setText(goal)
            assertTrue(ask.performClick())
            assertFalse(ask.isEnabled)
            assertFalse(review.isShown)
        }
    }

    private fun request(goal: String = "Open calendar"): Socket {
        submit(goal)
        val socket = server.accept()
        socket.soTimeout = 5_000
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val length = headers.single { it.startsWith("Content-Length:", ignoreCase = true) }
            .substringAfter(':').trim().toInt()
        val body = JSONObject(ByteArray(length) { reader.read().toByte() }.decodeToString())
        assertEquals(ModelSession.current?.config?.model, body.getString("model"))
        val sent = JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals(goal, sent.getString("goal"))
        assertEquals(setOf("goal"), sent.keys().asSequence().toSet())
        return socket
    }

    private fun reply(id: String) = respond("Open calendar", """{"open":"$id"}""")

    private fun respond(goal: String, content: String) {
        request(goal).use { socket ->
            val body = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(content)}}}],"usage":{"prompt_tokens":1000,"completion_tokens":250}}"""
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$body".toByteArray())
        }
        waitForReply()
    }

    private fun waitForReply() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var returned = false
            instrumentation.runOnMainSync { returned = ask.isEnabled }
            if (returned) return
            SystemClock.sleep(25)
        }
        error("No response from the model screen")
    }

    @Test fun standaloneRealtimeSendsOnlyTheGoalAndStopsOnEdit() {
        val config = PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "realtime/demo")
        instrumentation.runOnMainSync { ModelSession.current = ModelSession(config, null) }
        val goal = "three pints in cups"
        submit(goal)
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            val messages = peer.begin()
            assertEquals(1, messages.length())
            val content = messages.getJSONObject(0).getJSONArray("content")
            assertEquals(1, content.length())
            val payload = JSONObject(content.getJSONObject(0).getString("text"))
            assertEquals(setOf("goal"), payload.keys().asSequence().toSet())
            assertEquals(goal, payload.getString("goal"))
            peer.done("""{"answer":"Six cups."}""")
            waitForReply()
            instrumentation.runOnMainSync { assertEquals("Six cups.", status) }
            assertTrue(peer.disconnected())
        }
        submit("Open calendar")
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            peer.begin()
            instrumentation.runOnMainSync { prompt.setText("Different goal") }
            assertTrue(peer.disconnected())
            instrumentation.runOnMainSync {
                assertTrue(ask.isEnabled)
                assertFalse(review.isShown)
                assertTrue(status.isEmpty())
            }
        }
    }

    @Test fun anExactAppRequestUsesQuickNavigationAndRespectsRevocation() = instrumentation.interceptSearches { launches ->
        context.quickNavigation = true
        reply("CALENDAR")
        instrumentation.runOnMainSync {
            assertFalse(review.isShown)
            context.quickNavigation = false
        }
        assertNull(launches.poll(SEARCH_PREVIEW_MS + 250, TimeUnit.MILLISECONDS))
        instrumentation.runOnMainSync {
            assertTrue(review.isShown)
            prompt.setText("")
            context.quickNavigation = true
        }
        reply("CALENDAR")
        val launched = requireNotNull(launches.poll(4, TimeUnit.SECONDS))
        assertEquals(Destination.CALENDAR.intent(host).action, launched.action)
        assertNull(launches.poll(350, TimeUnit.MILLISECONDS))
    }

    @Test fun aPersonalQueryStillWaitsForPermission() = instrumentation.interceptSearches { launches ->
        context.quickNavigation = true
        respond("Search Google for lab results", """{"search":"GOOGLE","query":"lab results"}""")
        instrumentation.runOnMainSync { assertTrue(review.isShown) }
        assertNull(launches.poll(SEARCH_PREVIEW_MS + 250, TimeUnit.MILLISECONDS))
        instrumentation.runOnMainSync { review.performClick() }
        val launched = requireNotNull(launches.poll(4, TimeUnit.SECONDS))
        assertEquals("lab results", launched.getStringExtra(SearchManager.QUERY) ?: launched.data?.getQueryParameter("q"))
        assertNull(launches.poll(350, TimeUnit.MILLISECONDS))
    }

    @Test fun quickSearchesPreviewAndStopCancelsTheLaunch() = instrumentation.interceptSearches { launches ->
        val previousQuick = context.quickNavigation
        fun search() = respond("Search Google for puffins", """{"search":"GOOGLE","query":"puffins"}""")
        try {
            context.quickNavigation = false
            search()
            instrumentation.runOnMainSync { assertTrue(review.isShown) }
            assertNull(launches.poll(SEARCH_PREVIEW_MS + 250, TimeUnit.MILLISECONDS))

            context.quickNavigation = true
            search()
            instrumentation.runOnMainSync {
                assertFalse(review.isShown)
                assertTrue(status.contains("puffins"))
                host.findViewById<View>(R.id.model_stop).performClick()
            }
            assertNull(launches.poll(SEARCH_PREVIEW_MS + 250, TimeUnit.MILLISECONDS))

            // Launch last because Android pauses the host while delivering the intercepted result.
            search()
            val intent = requireNotNull(launches.poll(4, TimeUnit.SECONDS))
            assertEquals("puffins", intent.getStringExtra(SearchManager.QUERY) ?: intent.data?.getQueryParameter("q"))
        } finally {
            context.quickNavigation = previousQuick
        }
    }

    @Test fun quickSearchLeavesTimeToStopAtTheAndroidActionTimeout() {
        val device = UiDevice.getInstance(instrumentation)
        val quick = context.quickNavigation
        device.withPreviewSetting("secure accessibility_interactive_ui_timeout_ms", "10000") {
            check(waitUntil(5_000) { context.feedbackTimeout(900) >= 10_000 })
            instrumentation.interceptSearches { launches ->
                try {
                    context.quickNavigation = true
                    respond("Search Google for puffins", """{"search":"GOOGLE","query":"puffins"}""")
                    instrumentation.runOnMainSync { assertTrue(status.contains("puffins")) }
                    assertNull("Launched before the user could stop", launches.poll(1_500, TimeUnit.MILLISECONDS))
                    instrumentation.runOnMainSync {
                        val stop = host.findViewById<View>(R.id.model_stop)
                        assertTrue(stop.isShown && stop.performClick())
                        assertEquals(context.getString(R.string.model_cancelled), status)
                    }
                    assertNull(launches.poll(250, TimeUnit.MILLISECONDS))
                } finally {
                    context.quickNavigation = quick
                }
            }
        }
    }

    @Test fun listSelectAndAskUseTheSameServerWithoutSharingAGoalDuringSetup() {
        context.quickNavigation = false
        val device = UiDevice.getInstance(instrumentation)
        fun field(id: String) = checkNotNull(device.wait(Until.findObject(By.res(context.packageName, id)), 5000)) { id }
        instrumentation.runOnMainSync { host.findViewById<View>(R.id.control_model).performClick() }
        field("model_list").click()
        server.accept().use { socket ->
            socket.soTimeout = 5000
            val reader = socket.getInputStream().bufferedReader()
            assertEquals("GET /v1/models HTTP/1.1", reader.readLine())
            val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            assertFalse(headers.any { it.startsWith("Authorization:", true) || it.startsWith("Content-Length:", true) })
            val body = """{"data":[{"id":"first"},{"id":"chosen-model","input_modalities":["text"]}]}"""
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$body".toByteArray())
        }
        field("model_filter").text = "chosen"
        assertTrue(device.wait(Until.gone(By.text("first")), 5000))
        checkNotNull(device.wait(Until.findObject(By.text("chosen-model")), 5000)).click()
        assertEquals("chosen-model", field("model_id").text)
        field("model_apply").click()
        field("control_model")
        host.awaitCommandFocus()
        assertEquals("chosen-model", ModelSession.current?.config?.model)
        assertEquals(ImageSupport.UNSUPPORTED, ModelSession.current?.config?.imageSupport)
        assertFalse(context.agentVision)
        reply("CALENDAR")
        instrumentation.runOnMainSync { assertTrue(review.isShown) }
    }

    @Test fun estimateAndReviewAreVisibleUntilAnEdit() {
        context.quickNavigation = false
        reply("CALENDAR")
        instrumentation.runOnMainSync {
            assertTrue(host.hasWindowFocus())
            assertTrue(status.contains("USD 0.001"))
            assertTrue(review.isShown)
            assertEquals(host.getString(R.string.model_open, Destination.CALENDAR.displayName(host)), review.text)
            prompt.setText("Open Files")
            assertFalse(review.isShown)
            assertTrue(status.isEmpty())
        }
    }

    @Test fun rejectMismatchedReplyAndKeepTheUsageEstimate() {
        reply("CAMERA")
        instrumentation.runOnMainSync {
            assertTrue(status.contains(host.getString(R.string.model_format)))
            assertTrue(status.contains("USD 0.001"))
            assertFalse(review.isShown)
        }
    }

    @Test fun modelCanClarifyACommandOrSuggestAHandoffWithoutSpecialWording() {
        respond("Open calendar", """{"answer":"Which calendar do you mean?"}""")
        instrumentation.runOnMainSync {
            assertEquals("Which calendar do you mean?", status)
            assertFalse(review.isShown)
        }
        respond("Calendar would be handy right now", """{"open":"Calendar"}""")
        instrumentation.runOnMainSync {
            assertTrue(review.isShown)
            assertEquals(host.getString(R.string.model_open, Destination.CALENDAR.displayName(host)), review.text)
        }
    }

    @Test fun standaloneMessagesCanGetRepliesButCannotStartActions() {
        respond("three pints in cups", """{"answer":"Six cups."}""")
        instrumentation.runOnMainSync {
            assertEquals("Six cups.", status)
            assertFalse(review.isShown)
        }
        respond("hi", """{"open":"Calendar"}""")
        instrumentation.runOnMainSync {
            assertTrue(status.contains(host.getString(R.string.model_format)))
            assertFalse(review.isShown)
        }
        respond("Help me find a shortcut", """{"inspect":true}""")
        instrumentation.runOnMainSync {
            assertEquals(host.getString(R.string.agent_ask_over_app), status)
            assertFalse(review.isShown)
        }
    }

    @Test fun aQuestionCannotTriggerAnUnreviewedSearch() {
        val previousQuick = context.quickNavigation
        try {
            context.quickNavigation = true
            respond("Where can I learn about puffins?", """{"search":"GOOGLE","query":"puffins"}""")
            instrumentation.runOnMainSync {
                assertTrue(review.isShown || status.contains(host.getString(R.string.model_format)))
            }
        } finally {
            context.quickNavigation = previousQuick
        }
    }

    @Test fun aStandaloneQuestionCannotInventAnObservation() {
        instrumentation.runOnMainSync {
            prompt.setText("Can you read the labels on this screen?")
            assertTrue(ask.performClick())
            assertEquals(host.getString(R.string.agent_ask_over_app), status)
            assertTrue(ask.isEnabled)
            assertFalse(review.isShown)
        }
        server.soTimeout = 450
        try {
            server.accept().use { error("A visual question was sent without a screen") }
        } catch (_: java.net.SocketTimeoutException) {
            // No request should leave the phone.
        }
    }

    @Test fun multiActionProposalsCannotLaunchEvenWhenTheFirstTargetMatches() {
        respond("Open calendar", """[{"open":"Calendar"},{"open":"Camera"}]""")
        instrumentation.runOnMainSync {
            assertTrue(status.contains(host.getString(R.string.model_format)))
            assertFalse(review.isShown)
        }
    }

    @Test fun stopAndRefusalLeaveNoActionToReview() {
        request().use {
            instrumentation.runOnMainSync {
                host.findViewById<View>(R.id.model_stop).performClick()
                assertTrue(ask.isEnabled)
                assertFalse(review.isShown)
                assertEquals(host.getString(R.string.model_cancelled), status)
            }
        }
        instrumentation.runOnMainSync {
            prompt.setText("Please do not open the calendar")
            ask.performClick()
            assertEquals(host.getString(R.string.model_refused), status)
            assertTrue(ask.isEnabled)
            assertFalse(review.isShown)
        }
    }
}
