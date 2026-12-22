package dev.freedive

import android.app.UiAutomation
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.core.widget.doAfterTextChanged
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

// A controlled local response lets the test stop the real overlay during a request.
class AgentSessionTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val limit = runLimitMs
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val delay = config.waitForIdleTimeout
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket
    private lateinit var lastRequest: JSONObject

    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun view(id: String) = By.res(context.packageName, id)
    private fun status() = "Pip status ${device.findObject(view("screen_progress"))?.text}"
    private fun visible(id: String) = checkNotNull(device.wait(Until.findObject(view(id)), 6_000)) { "Missing $id. ${status()}" }
    private fun shows(selector: BySelector, timeout: Long = 6_000) =
        assertTrue("Missing $selector. ${status()}", device.wait(Until.hasObject(selector), timeout))
    private fun ready(label: Int) = checkNotNull(device.wait(
        Until.findObject(view(if (label == R.string.agent_allow) "screen_approve" else "agent_action").text(context.getString(label)).enabled(true)), 6_000
    ))

    private val tryAgain get() = view("agent_action").text(context.getString(R.string.agent_try_again))

    // Try again reopens the goal. Sending it must start a new run.
    private fun retry(goal: String) {
        ready(R.string.agent_try_again).click()
        assertNotNull(device.wait(Until.findObject(view("screen_text").text(goal)), 6_000))
        checkNotNull(device.wait(Until.findObject(view("screen_submit").enabled(true)), 6_000)).click()
    }

    private fun Socket.fail(status: String) =
        getOutputStream().write("HTTP/1.1 $status\r\nConnection: close\r\n\r\n{}".toByteArray())

    private fun assertFresh() {
        for (key in listOf("previous", "lastResult", "history")) assertFalse(key, lastRequest.has(key))
    }

    @Before fun connect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 8_000 }
        main {
            service.hide()
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            context.agentScreenAccess = false
            context.quickNavigation = true
        }
        device.pressHome()
        val launcher = checkNotNull(device.launcherPackageName)
        assertTrue("Home did not take focus", waitUntil(6_000) { service.tree.sessionSource()?.packageName == launcher })
        // A review stops when the screen changes, so let the Home animation finish first.
        device.waitForIdle(3_000)
    }

    private fun typedApp(): LaunchableApp {
        assumeTrue("Install the typed debug APK", device.executeShellCommand("pm path dev.freedive").startsWith("package:"))
        return context.agentDirectory().entries().single { it.packageName == "dev.freedive" }
    }

    @After fun restore() {
        if (::server.isInitialized) {
            server.close()
            main {
                service.hide()
                ModelSession.current = previous
                context.quickNavigation = quick
                runLimitMs = limit
            }
        }
        config.uiAutomationFlags = flags
        config.waitForIdleTimeout = delay
    }

    private fun request(goal: String, start: Boolean = true): Socket {
        if (start) main { check(service.startGoal(goal)) }
        // A cold launch and its screen check can outlast the first model turn.
        server.soTimeout = if (start) 8_000 else 18_000
        val socket = try {
            server.accept()
        } catch (timeout: SocketTimeoutException) {
            val status = device.findObject(view("screen_progress"))?.text
            throw AssertionError("No request for $goal. Pip status $status", timeout)
        }
        return socket.apply { readGoal(goal) }
    }

    private fun Socket.readGoal(goal: String) {
        soTimeout = 5_000
        val input = getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
        val json = JSONObject(ByteArray(length) { input.read().toByte() }.decodeToString())
        val sent = JSONObject(json.getJSONArray("messages").getJSONObject(1).getString("content"))
        lastRequest = sent
        assertEquals(goal, sent.getString("goal"))
        if (!context.agentScreenAccess) assertFalse(sent.has("screen"))
        if (!context.agentScreenAccess) assertFalse(sent.has("namedApps"))
    }

    private fun Socket.reply(action: String) {
        val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(action)}}}]}"""
        getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$json".toByteArray())
    }

    // Launcher suggestions may arrive while the model is replying.
    private fun answerCard(goal: String, reply: String) {
        val app = lastRequest.getString("app")
        val until = SystemClock.uptimeMillis() + 6_000
        server.soTimeout = 160
        while (!device.hasObject(view("pip_answer_text")) && SystemClock.uptimeMillis() < until) {
            val next = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            next.use {
                it.readGoal(goal)
                assertEquals(app, lastRequest.getString("app"))
                assertTrue(lastRequest.getString("lastResult").startsWith("The screen changed"))
                it.reply(reply)
            }
        }
        assertEquals(JSONObject(reply).getString("answer"), visible("pip_answer_text").text)
    }

    private fun Socket.lateReply() {
        try {
            reply("""{"open":"Clock"}""")
        } catch (_: IOException) {
            // Android may already have disconnected the cancelled request.
        }
    }

    private fun assertWatching(expected: Boolean) {
        main {
            val mask = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SELECTED or AccessibilityEvent.TYPE_VIEW_SCROLLED
            val types = service.serviceInfo.eventTypes
            assertEquals(if (expected) mask else 0, types and mask)
            assertTrue(types and AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED != 0)
        }
    }

    @Test fun leaveAnEditorWithTheKeyboardOpenAndVerifyHome() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        editor.click()
        device.waitForIdle()
        service.awaitKeyboard(true)
        val goal = "Take me out to the launcher without changing the draft"
        request(goal).use { it.reply("""{"home":true}""") }
        assertTrue("Home did not reach the launcher", device.wait(
            Until.hasObject(By.pkg(device.launcherPackageName).depth(0)), 6_000
        ))
        assertFalse(device.hasObject(view("screen_approve")))
        device.openTypedApp()
        val restored = device.wait(Until.findObject(By.res("dev.freedive", "command")), 5_000)
        assertEquals("cat", restored?.text)
    }

    @Test fun backCannotDiscardAnUnrelatedDraftInQuickMode() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        assertFalse(service.keyboardVisible())
        request("How many words are in a haiku?").use { it.reply("""{"back":true}""") }
        ready(R.string.agent_allow)
        assertEquals("cat", editor.text)
        visible("screen_cancel").click()
        assertEquals("cat", editor.text)
    }

    @Test fun hideKeyboardLeavesTheEditorAndItsDraftIntact() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        editor.click()
        device.waitForIdle()
        service.awaitKeyboard(true)
        request("Put the keyboard away").use { it.reply("""{"hideKeyboard":true}""") }
        shows(By.text(context.getString(R.string.agent_keyboard_hidden)))
        assertFalse(service.keyboardVisible())
        assertEquals("cat", editor.text)
    }

    @Test fun backCanContinueWithoutSendingTheUnexpectedApp() {
        val launcher = checkNotNull(device.launcherPackageName)
        val target = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
        device.executeShellCommand("am start -W -S -n $target --ez slowBack true")
        shows(By.text("Ready"), 5_000)
        device.awaitFixtureSource(service.tree)
        service.awaitKeyboard(false)
        val goal = "Go back and then bring up the display settings"
        main {
            val config = PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "realtime/demo")
            ModelSession.current = ModelSession(config, null)
            context.agentScreenAccess = true
            context.agentLive = true
            check(service.startGoal(goal))
        }
        server.accept().use { socket ->
            val peer = RealtimeChannelTest.Peer(socket)
            socket.soTimeout = 8_000
            peer.begin(whileListening = true)
            fun JSONArray.turn() = JSONObject(getJSONObject(length() - 1).getJSONArray("content").getJSONObject(0).getString("text"))
            var input: JSONArray
            var replans = 0
            // A fixture change before Back is checked replans on the same app.
            do {
                peer.done("""{"back":true,"continue":true}""")
                input = peer.begin(whileListening = true)
                val replanned = !input.turn().has("history")
                if (replanned) assertTrue(input.turn().getString("lastResult").startsWith("The screen changed"))
            } while (replanned && ++replans < 3)
            val fixture = context.packageManager.getApplicationLabel(inst.context.applicationInfo).toString()
            for (item in peer.skipped) item.optJSONObject("item")?.let {
                val app = JSONObject(it.getJSONArray("content").getJSONObject(0).getString("text"))
                assertEquals(fixture, JSONObject(app.getString("untrusted_screen")).getString("app"))
            }
            assertEquals("Turn after Back: $input, items ${peer.skipped}".take(4_000), 1, input.length())
            val turn = input.turn()
            assertEquals(goal, turn.getString("goal"))
            assertFalse(turn.has("app"))
            assertFalse(turn.has("screen"))
            assertTrue(turn.getJSONArray("history").length() > 0)
            shows(By.pkg(launcher).depth(0), 5_000)
            peer.done("""{"settings":"display"}""")
            shows(By.pkg("com.android.settings").textStartsWith("Display"))
            assertTrue("Unexpected Realtime update after Back", peer.disconnected())
        }
    }

    @Test fun backFromAnEmptyEditorRequiresNoExtraTapInQuickMode() {
        main { context.agentScreenAccess = true }
        // A first-run wizard in an installed app can consume Back before the app exits.
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.EditorInputActivity")
        shows(By.text("Idle"), 5_000)
        device.waitForIdle()
        service.awaitKeyboard(false)
        val goal = "Return to the previous screen"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"back":true}""") }
        assertTrue("Back should leave the app", device.wait(
            Until.hasObject(By.pkg(device.launcherPackageName).depth(0)), 6_000
        ))
        assertFalse(device.hasObject(view("screen_approve")))
    }

    private fun proposeSwipe(goal: String) {
        main { context.agentScreenAccess = true }
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.GestureTargetActivity")
        shows(By.text("Ready"), 5_000)
        device.awaitFixtureSource(service.tree)
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"swipe":"up"}""") }
    }

    private fun row(label: String): JSONArray {
        val rows = lastRequest.getJSONArray("screen")
        return (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == label }
    }

    @Test fun replacingARowBeforeReviewReplansAndDuringReviewCancels() {
        val goal = "Choose a color"
        val fixture = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
        fun replaceWith(label: String) {
            device.executeShellCommand("am start -W --activity-single-top -n $fixture --es row $label")
            shows(By.text(label), 5_000)
        }
        device.executeShellCommand("am start -W -S -n $fixture --es row Ochre")
        device.awaitFixtureSource(service.tree)
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        val old = request(goal, false).use {
            val id = row("Ochre").getInt(0)
            replaceWith("Indigo")
            device.waitForIdle()
            it.reply("""{"tap":$id}""")
            id
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertEquals(old, row("Indigo").getInt(0))
            assertFalse(device.hasObject(view("screen_approve")))
            it.reply("""{"tap":$old}""")
        }
        ready(R.string.agent_allow)
        assertEquals(context.getString(R.string.agent_tap, "Indigo"), visible("screen_progress").text)
        replaceWith("Ochre")
        shows(view("screen_progress").text(context.getString(R.string.agent_focus)))
        assertFalse(device.hasObject(view("screen_approve")))
        assertFalse(device.hasObject(By.text("Opened")))
    }

    @Test fun aGestureNeedsItsOwnReviewAndAnObservedResult() {
        fun allowAfter(label: String) {
            val review = ready(R.string.agent_allow)
            assertTrue(device.hasObject(By.text(label)))
            review.click()
        }
        val canDrag = android.os.Build.VERSION.SDK_INT >= 32
        val goal = if (canDrag) "Swipe up, move Draft to Folder, then hold Folder" else "Swipe up then hold Folder"
        proposeSwipe(goal)
        allowAfter("Ready")
        if (canDrag) {
            request(goal, false).use { next ->
                row("Up")
                val draft = row("Draft")
                assertTrue("drag" in draft.getString(2))
                next.reply("""{"drag":${draft.getInt(0)},"to":${row("Folder").getInt(0)}}""")
            }
            allowAfter("Up")
        }
        val result = if (canDrag) "Moved" else "Up"
        request(goal, false).use { next ->
            row(result)
            val folder = row("Folder")
            assertTrue("hold" in folder.getString(2))
            next.reply("""{"hold":${folder.getInt(0)}}""")
        }
        allowAfter(result)
        request(goal, false).use { next ->
            row("Held")
            next.reply("""{"done":"Held"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_done)), 5_000)
        assertTrue(device.hasObject(By.text("Held")))
    }

    @Test fun stoppingAtGestureReviewLeavesTheAppUntouched() {
        proposeSwipe("Swipe up")
        ready(R.string.agent_allow)
        visible("screen_cancel").click()
        visible("control_handle")
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Ready")))
    }

    @Test fun screenObservationStopsOnPauseAndOnAnswer() {
        val question = "Explain this screen"
        assertWatching(false)
        main { context.agentScreenAccess = true }
        request(question).use {
            assertFalse(lastRequest.has("screen"))
            assertWatching(false)
            it.reply("""{"inspect":true}""")
        }
        request(question, start = false).use {
            assertTrue(lastRequest.has("screen"))
            assertWatching(true)
            ready(R.string.pause).click()
            ready(R.string.resume)
            assertWatching(false)
        }
        ready(R.string.resume).click()
        val reply = """{"answer":"This is your home screen."}"""
        request(question, start = false).use {
            assertWatching(true)
            it.reply(reply)
        }
        answerCard(question, reply)
        assertWatching(false)
        visible("pip_answer_close").click()
        visible("control_handle")
        assertWatching(false)
    }

    @Test fun aMissingAppDoesNotExposeTheUnrelatedScreenOnRetry() {
        main { context.agentScreenAccess = true }
        val goal = "Open ZephyrApp"
        request(goal).use { it.reply("""{"open":"ZephyrApp","only":true}""") }
        request(goal, start = false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertFalse(lastRequest.has("screen"))
            assertFalse(lastRequest.has("app"))
            assertWatching(false)
            it.reply("""{"blocked":true}""")
        }
    }

    @Test fun pausingALaunchPreviewDoesNotShareThePreviousAppOnResume() {
        val app = typedApp()
        val goal = "Open ${app.label}"
        main { context.agentScreenAccess = true }
        request(goal).use {
            // Pause on the preview's first frame, before Android dispatches the launch.
            main {
                val panel = WindowInspector.getGlobalWindowViews().single { it.id == R.id.agent_panel }
                val progress = panel.findViewById<TextView>(R.id.screen_progress)
                progress.doAfterTextChanged { text ->
                    if (text.toString() == context.getString(R.string.agent_open, app.label)) {
                        panel.doOnPreDraw { panel.findViewById<TextView>(R.id.agent_action).performClick() }
                    }
                }
            }
            it.reply("""{"open":"${app.label}","only":true}""")
        }
        ready(R.string.resume).click()
        request(goal, start = false).use {
            assertFalse(lastRequest.has("screen"))
            assertFalse(lastRequest.has("app"))
            assertWatching(false)
            it.reply("""{"blocked":true}""")
        }
        assertFalse(device.hasObject(By.pkg(app.packageName)))
    }

    @Test fun anUnexpectedAppProposalCannotLaunchWithoutReview() {
        val home = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.agentVision = true
        }
        request("hi").use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            assertWatching(false)
            it.reply("""{"open":"Clock"}""")
        }
        shows(view("screen_approve").enabled(true))
        assertEquals(home, device.currentPackageName)
        main { service.hide() }
        assertWatching(false)
    }

    @Test fun anImperativeCanBeAnsweredWithoutUsingThePhone() {
        val goal = "Show me a haiku about rain"
        val text = "Rain taps on the glass."
        main { context.agentScreenAccess = true }
        request(goal).use {
            it.reply("""{"answer":"$text"}""")
        }
        assertEquals(text, visible("pip_answer_text").text)
        assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
        assertWatching(false)
    }

    @Test fun aFragmentCanBeAnsweredOrClarifiedWithoutScreenAccess() {
        for ((goal, answer) in listOf(
            "hi" to "Hey there!",
            "the other one" to "Which one do you mean?"
        )) {
            request(goal).use {
                assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
                it.reply("""{"answer":"$answer"}""")
            }
            assertEquals(answer, visible("pip_answer_text").text)
            visible("pip_answer_close").click()
            visible("control_handle")
        }
    }

    @Test fun anInspectionCannotGrantItselfScreenAccess() {
        val home = device.currentPackageName
        request("the button at the top").use { it.reply("""{"inspect":true}""") }
        shows(By.text(context.getString(R.string.agent_needs_screen)))
        assertWatching(false)
        assertEquals(home, device.currentPackageName)
    }

    private fun openSettings() {
        device.executeShellCommand("am start -W -a android.settings.SETTINGS")
        assertTrue(device.wait({ service.tree.sessionSource()?.let(service.tree::isSettings) == true }, 6_000))
        device.waitForIdle()
        main { context.agentScreenAccess = true }
    }

    @Test fun recentsFromSettingsDoesNotGrantAccessToThePage() {
        val launcher = checkNotNull(device.launcherPackageName)
        openSettings()
        try {
            request("Read the page").use {
                assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
                it.reply("""{"inspect":true}""")
            }
            shows(By.text(context.getString(R.string.agent_settings_private)))
            ready(R.string.close).click()
            visible("control_handle")
            request("Show my recent apps").use {
                assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
                it.reply("""{"recents":true}""")
            }
            // Android 12 keeps Settings focused while the launcher shows Recents.
            assertTrue(device.wait({ service.windows.any { it.root?.packageName == launcher } }, 6_000))
            assertWatching(false)
        } finally {
            device.pressHome()
        }
    }

    @Test fun listingInstalledAppsRequiresOneApprovalAndCannotActOnItsOwn() {
        val goal = "Which editors could I use here?"
        openSettings()
        val page = service.tree.sessionSource()
        request(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"apps":true}""")
        }
        ready(R.string.agent_allow).click()
        request(goal, start = false).use {
            val labels = lastRequest.getJSONArray("availableApps")
            assertTrue(labels.length() > 0)
            assertEquals(setOf("goal", "availableApps"), lastRequest.keys().asSequence().toSet())
            it.reply(JSONObject().put("locateApp", labels.getString(0)).toString())
        }
        ready(R.string.agent_allow)
        visible("screen_cancel").click()
        assertEquals(page, service.tree.sessionSource())
    }

    @Test fun aQuestionCannotLaunchAnUnrequestedSearch() {
        val home = device.currentPackageName
        request("Why do bees dance?").use { it.reply("""{"search":"GOOGLE","query":"bees"}""") }
        ready(R.string.agent_allow)
        assertEquals(home, device.currentPackageName)
    }

    @Test fun openingAnAppWithoutSearchSupportIsNotASearchResult() {
        main { context.agentScreenAccess = true }
        val app = typedApp()
        device.executeShellCommand("am start -W -a android.settings.SETTINGS")
        shows(By.pkg("com.android.settings").depth(0), 5_000)
        device.waitForIdle()
        val goal = "Search ${app.label} for alder"
        request(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply(JSONObject().put("appSearch", app.label).put("query", "alder").toString())
        }
        request(goal, false).use {
            assertEquals(app.label, lastRequest.getString("app"))
            it.reply("""{"answer":"Tap Search yourself."}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.getString("lastResult").contains("search", ignoreCase = true))
            it.reply("""{"blocked":true}""")
        }
        shows(By.text(context.getString(R.string.agent_unverified)))
        assertFalse(device.hasObject(view("pip_answer_text")))
    }

    private val draftGoal = "Draft an email to Jo asking to move rehearsal to Friday at six"
    private val subject = "Rehearsal on Friday"
    private val body = "Hi Jo,\n\nCould we move rehearsal to Friday at six?"
    private val draft = JSONObject().put("subject", subject).put("body", body).toString()

    @Test fun aDraftUsesOnlyTheGoalAndStaysOnHomeUntilDismissed() {
        val home = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.agentVision = true
        }
        request(draftGoal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            assertWatching(false)
            it.reply(draft)
        }
        assertEquals(subject, visible("pip_draft_subject").text)
        assertEquals(body, visible("pip_answer_text").text)
        assertTrue(visible("pip_draft_copy").isEnabled)
        visible("pip_draft_open")
        assertEquals(home, device.currentPackageName)
        visible("pip_answer_close").click()
        visible("control_handle")
        assertFalse(device.hasObject(view("pip_draft_subject")))
        assertEquals(home, device.currentPackageName)
    }

    @Test fun draftContentCannotAuthorizeAnAppOrScreenAction() {
        val home = device.currentPackageName
        main { context.agentScreenAccess = true }
        val refused = view("screen_progress").text(context.getString(R.string.agent_manual))
        for ((goal, action) in listOf(
            draftGoal to """{"open":"Clock"}""",
            draftGoal to """{"tap":1}""",
            draftGoal to """{"inspect":true}"""
        )) {
            request(goal).use { it.reply(action) }
            assertTrue(goal, device.wait(Until.hasObject(refused), 6_000))
            assertFalse(device.hasObject(view("pip_draft_subject")))
            assertEquals(home, device.currentPackageName)
            ready(R.string.close).click()
            visible("control_handle")
        }
    }

    @Test fun aSiteSearchCannotBeReplacedWithALauncherTapOrAnotherSite() {
        val home = device.currentPackageName
        main { context.agentScreenAccess = true }
        val refused = view("screen_progress").text(context.getString(R.string.agent_manual))
        for (action in listOf(
            """{"tap":1}""",
            """{"search":"GOOGLE","query":"meteor showers"}""",
            """{"search":"YOUTUBE","query":"comets"}"""
        )) {
            request("Find meteor showers on YouTube").use {
                assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
                it.reply(action)
            }
            assertTrue(action, device.wait(Until.hasObject(refused), 6_000))
            assertEquals(home, device.currentPackageName)
            ready(R.string.close).click()
            visible("control_handle")
        }
    }

    @Test fun explainingAnInstalledAppDoesNotLaunchIt() {
        val goal = "What does Clock do?"
        val before = device.currentPackageName
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        val reply = """{"answer":"It keeps time."}"""
        request(goal, start = false).use {
            assertTrue(lastRequest.has("screen"))
            it.reply(reply)
        }
        answerCard(goal, reply)
        assertEquals(before, device.currentPackageName)
    }

    @Test fun oneReplyCanNameTheAppAndItsVerifiedFinalTab() {
        val clock = checkNotNull(resolveApp("Clock", AppDirectory(context).entries()))
        val goal = "Show me the Timer tab in Clock"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","target":"Timer"}""") }
        val done = context.getString(R.string.agent_evidence, "Timer")
        // A cold start can outlast a fixed wait. Wait for the result or the next turn instead.
        server.soTimeout = 100
        var next: Socket? = null
        val seen = linkedSetOf<String?>()
        assertTrue("Neither a result nor another turn. Pip showed $seen", waitUntil(18_000) {
            val progress = runCatching { device.findObject(view("screen_progress"))?.text }.getOrNull()
            seen += progress
            progress == done || try {
                next = server.accept()
                true
            } catch (_: SocketTimeoutException) {
                false
            }
        })
        assertEquals(clock.packageName, device.currentPackageName)
        // Some Clock versions expose plain buttons instead of a verifiable tab group.
        next?.use {
            val source = checkNotNull(service.tree.selectionSource())
            val page = checkNotNull(service.tree.agentSnapshot(source) { true }).forAgent("Clock")
            assertEquals(clock.packageName, source.packageName)
            it.readGoal(goal)
            val rows = lastRequest.getJSONArray("screen")
            assertTrue("A native Timer tab should finish in one reply. The model saw $rows",
                page.namedTarget(goal, "Timer") == null)
            assertEquals("Clock", lastRequest.getString("app"))
            assertTrue((0 until rows.length()).any { rows.getJSONArray(it).getString(1).equals("Timer", true) })
            it.reply("""{"blocked":true}""")
            return
        }
        val selected = By.pkg(clock.packageName).selected(true)
        assertTrue(device.hasObject(selected.desc("Timer")) ||
            device.hasObject(By.selected(true).text("Timer")) ||
            device.hasObject(By.selected(true).hasDescendant(By.text("Timer"))))
    }

    @Test fun aTargetFromTheWrongRequestIsNotTapped() {
        val goal = "Where is the calendar in my gallery?"
        val home = device.currentPackageName
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Gallery","pointAt":"Share"}""") }
        request(goal, start = false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        assertEquals(home, device.currentPackageName)
    }

    @Test fun liveModeNeedsFreshConsentAfterRevocationOrModelChange() {
        fun session() = ModelSession(PlannerConfig("http://127.0.0.1:8080/v1", "realtime/demo"), null)
        main {
            ModelSession.current = session()
            context.agentLive = true
            assertFalse(context.agentLive)
            context.agentScreenAccess = true
            assertFalse(context.agentLive)
            context.agentLive = true
            assertTrue(context.agentLive)
            context.agentScreenAccess = false
            context.agentScreenAccess = true
            assertFalse(context.agentLive)
            context.agentLive = true
            ModelSession.current = session()
            context.agentScreenAccess = true
            assertFalse(context.agentLive)
        }
    }

    @Test fun anUnverifiedScreenQuoteDoesNotFinishAfterARealAppSwitch() {
        val goal = "Could you bring up Files and locate my imaginary archive?"
        main { context.agentScreenAccess = true }
        request(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"open":"Files"}""")
        }
        request(goal, start = false).use {
            assertEquals("Files", lastRequest.getString("app"))
            assertTrue(lastRequest.has("screen"))
            it.reply("""{"done":"UnseenArchive.bin"}""")
        }
        request(goal, start = false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        shows(By.text(context.getString(R.string.agent_unverified)))
    }

    @Test fun aSelectedTabDoesNotProveAnActivityHasStarted() {
        val goal = "Open Clock, then start the stopwatch"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock"}""") }
        fun stopwatch(): JSONArray {
            val rows = lastRequest.getJSONArray("screen")
            val matches = (0 until rows.length()).map(rows::getJSONArray).filter {
                it.getString(1).equals("Stopwatch", true)
            }
            return matches.firstOrNull { "selected" in it.getString(2) }
                ?: checkNotNull(matches.singleOrNull { "tap" in it.getString(2) }) {
                    "Expected a stopwatch control, found ${matches.map { it.getString(2) }}"
                }
        }
        val next = request(goal, start = false)
        val row = stopwatch()
        val result = if ("selected" in row.getString(2)) next else {
            next.use { it.reply("""{"select":${row.getInt(0)}}""") }
            request(goal, start = false)
        }
        result.use {
            assertTrue("Stopwatch is not selected after ${lastRequest.optString("lastResult")}: $lastRequest",
                "selected" in stopwatch().getString(2))
            it.reply("""{"done":"Stopwatch"}""")
        }
        request(goal, start = false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        shows(By.text(context.getString(R.string.agent_unverified)))
    }

    @Test fun stopDiscardsAnOutstandingReply() {
        val before = device.currentPackageName
        request("Open Clock").use { request ->
            assertWatching(false)
            visible("screen_cancel").click()
            visible("control_handle")
            request.lateReply()
        }
        assertTrue("The late reply reopened the panel or an app", holds(1_300) {
            !device.hasObject(view("agent_panel")) && device.currentPackageName == before
        })
    }

    @Test fun pauseCancelsTheFirstTurnAndResumeMakesANewRequest() {
        val goal = "Open Clock"
        request(goal).use { stale ->
            ready(R.string.pause).click()
            ready(R.string.resume)
            stale.lateReply()
        }
        ready(R.string.resume).click()
        request(goal, start = false).use { it.reply("""{"blocked":true}""") }
        shows(By.text(context.getString(R.string.agent_declined)))
        assertFalse(device.hasObject(By.pkg("com.google.android.deskclock")))
    }

    @Test fun pausedTimeDoesNotCountTowardTheRunLimit() {
        main { runLimitMs = 6_000 }
        val goal = "Open Clock"
        request(goal).use { stale ->
            ready(R.string.pause).click()
            ready(R.string.resume)
            stale.lateReply()
        }
        SystemClock.sleep(7_000)
        assertFalse(device.hasObject(By.text(context.getString(R.string.agent_limit))))
        ready(R.string.resume).click()
        request(goal, start = false).use { it.reply("""{"blocked":true}""") }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_declined))), 6_000))
    }

    @Test fun aFailureOffersTryAgainWithTheGoalReadyToEdit() {
        val goal = "Find my camera"
        request(goal).use { it.fail("503 Service Unavailable") }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.model_busy))), 6_000))
        assertTrue(device.hasObject(view("screen_cancel").desc(context.getString(R.string.close))))
        ready(R.string.agent_try_again).click()
        assertNotNull(device.wait(Until.findObject(view("screen_text").text(goal)), 6_000))
        server.soTimeout = 1_500
        assertThrows(SocketTimeoutException::class.java) { server.accept().close() }
        assertTrue(device.hasObject(view("screen_text").text(goal)))
    }

    @Test fun tryAgainAfterARefusalChecksAndAsksForApprovalAgain() {
        main { context.quickNavigation = false }
        val goal = "Open Clock"
        request(goal).use { it.reply("""{"blocked":true}""") }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_declined))), 6_000))
        retry(goal)
        request(goal, start = false).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"open":"Clock"}""")
        }
        ready(R.string.agent_allow)
        assertFalse(device.hasObject(By.pkg("com.google.android.deskclock")))
        visible("screen_cancel").click()
        visible("control_handle")
    }

    @Test fun aGoalRefusedOnThePhoneIsCheckedAgain() {
        val goal = "Open Clock without asking"
        val refused = view("screen_progress").text(context.getString(R.string.model_refused))
        main { check(service.startGoal(goal)) }
        assertTrue(device.wait(Until.hasObject(refused), 6_000))
        retry(goal)
        assertTrue(device.wait(Until.hasObject(refused), 6_000))
        server.soTimeout = 1_500
        assertThrows(SocketTimeoutException::class.java) { server.accept().close() }
    }

    @Test fun tryAgainAfterASafetyStopAsksForApprovalAgain() = device.withTypedEditor(service) { editor ->
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        val goal = "Open Clock"
        request(goal).use { it.reply("""{"open":"Clock"}""") }
        ready(R.string.agent_allow)
        editor.text = "dog"
        assertTrue(device.wait(Until.hasObject(view("screen_progress").text(context.getString(R.string.agent_focus))), 3_000))
        retry(goal)
        request(goal, start = false).use {
            assertFresh()
            it.reply("""{"open":"Clock"}""")
        }
        ready(R.string.agent_allow)
        assertFalse(device.hasObject(By.pkg("com.google.android.deskclock")))
        visible("screen_cancel").click()
        assertEquals("dog", editor.text)
    }

    @Test fun previewUsesOneApprovalAndRejectsAChangedModel() {
        main { context.quickNavigation = false }
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        val allow = checkNotNull(device.wait(Until.findObject(view("screen_approve").enabled(true)), 6_000))
        main { ModelSession.current = previous }
        if (device.hasObject(view("screen_approve"))) allow.click()
        assertTrue(device.wait(Until.gone(view("screen_approve")), 5_000))
        assertFalse(device.hasObject(By.pkg("com.google.android.deskclock")))
    }

    @Test fun replacingTextWithTheSameLengthCancelsPendingApproval() = device.withTypedEditor(service) { editor ->
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        shows(view("screen_approve").enabled(true))
        editor.text = "dog"
        val stopped = view("screen_progress").text(context.getString(R.string.agent_focus))
        shows(stopped, 3_000)
        assertFalse(device.hasObject(view("screen_approve")))
        assertEquals("dog", editor.text)
        assertWatching(false)
    }

    @Test fun goalOnlySessionDoesNotAcceptScreenActions() {
        request("Find my camera").use { it.reply("""{"tap":1}""") }
        shows(By.text(context.getString(R.string.agent_needs_screen)))
        assertFalse(device.hasObject(view("screen_approve")))
        ready(R.string.close)
        assertFalse(device.hasObject(tryAgain))
    }

    private fun Socket.sendInk(last: Boolean) {
        val data = if (last) ",[4,3,20,65,80,65]]}" else """{"draw":[[0,3,20,35,80,35]"""
        val reason = if (last) "\"stop\"" else "null"
        val message = buildString {
            if (!last) append("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
            append("""data: {"choices":[{"index":0,"delta":{"content":${JSONObject.quote(data)}},"finish_reason":$reason}]}""")
            append("\n\n")
            if (last) append("data: [DONE]\n\n")
        }
        getOutputStream().write(message.toByteArray())
    }

    private fun paper() = WindowInspector.getGlobalWindowViews().filterIsInstance<PipInkView>().singleOrNull()

    private fun Socket.previewInk(): PipInkView {
        sendInk(last = false)
        val preview = waitFor(6_000) {
            var shown: PipInkView? = null
            main { shown = paper()?.takeIf { it.isShown && it.lines.size == 1 } }
            shown
        }
        assertFalse(device.hasObject(view("agent_action").text(context.getString(R.string.agent_save))))
        return checkNotNull(preview) { "The first stroke never appeared while the stream was open" }
    }

    @Test fun streamingInkStopsImmediatelyAndOnlyOffersSaveForACompleteDrawing() {
        val goal = "Draw two parallel lines"
        request(goal).use { socket ->
            val preview = socket.previewInk()
            visible("screen_cancel").click()
            visible("control_handle")
            main { assertFalse(preview.isAttachedToWindow) }
            try {
                socket.sendInk(last = true)
            } catch (_: IOException) {
                // Stop can close the connection before the last line.
            }
        }
        openSettings()
        val page = request(goal).use { socket ->
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            socket.previewInk().also { socket.sendInk(last = true) }
        }
        ready(R.string.agent_save)
        main {
            assertTrue(paper() === page)
            assertEquals(2, page.lines.size)
        }
    }

    @Test fun losingThePaperStopsStreamingAndDiscardsLateStrokes() {
        request("Draw two parallel lines").use { socket ->
            val paper = socket.previewInk()
            main { service.getSystemService(WindowManager::class.java).removeViewImmediate(paper) }
            val error = context.getString(R.string.agent_paper_lost)
            shows(view("screen_progress").text(error))
            try {
                socket.sendInk(last = true)
            } catch (_: IOException) {
                // Cancelling the request may already have closed the socket.
            }
        }
        device.waitForIdle()
        main { assertTrue(paper() == null) }
        assertFalse(device.hasObject(view("agent_action").text(context.getString(R.string.agent_save))))
    }

    @Test fun anAnswerWithoutScreenAccessCanBeMovedAndDismissed() {
        val text = "A waggle dance tells the hive where to find food."
        request("Why do bees dance?").use { it.reply("""{"answer":"$text"}""") }
        assertEquals(text, visible("pip_answer_text").text)
        assertFalse(device.hasObject(view("screen_approve")))
        val handle = visible("pip_answer_drag")
        val start = handle.visibleCenter.y
        handle.click()
        assertTrue(waitUntil(3_000) { visible("pip_answer_drag").visibleCenter.y != start })
        visible("pip_answer_close").click()
        visible("control_handle")
        assertFalse(device.hasObject(view("pip_answer_text")))
    }
}
