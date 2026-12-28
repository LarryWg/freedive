package dev.freedive

import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.core.widget.doAfterTextChanged
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS

// These sessions exercise the original model contract, including optional reviews.
class AgentSessionTest : SessionFixture(classic = true) {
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

    private fun Socket.lateReply(action: String = """{"open":"Clock"}""") {
        try {
            reply(action)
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

    @Test fun aQuestionWithAPrepositionCannotNavigateAwayFromAnEditor() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        request("How many words are in a haiku?").use { it.reply("""{"back":true}""") }
        assertActionRefused(R.string.agent_read_only)
        assertEquals("cat", editor.text)
    }

    @Test fun backCannotDiscardAnUnrelatedDraftInQuickMode() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        assertFalse(service.keyboardVisible())
        request("Go back").use { it.reply("""{"back":true}""") }
        assertActionRefused(R.string.agent_finish_in_app)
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

    @Test fun hidingTheKeyboardCanRevealOptionsWithoutAnApproval() = revealOptions(true)

    @Test fun hidingTheKeyboardStillHonorsReviewMode() = revealOptions(false)

    private fun revealOptions(quickNavigation: Boolean) =
        device.withTypedEditor(service) { editor ->
            main {
                context.agentScreenAccess = true
                context.quickNavigation = quickNavigation
            }
            editor.click()
            service.awaitKeyboard(true)
            val goal = "Find the pronunciation control"
            request(goal).use { it.reply("""{"inspect":true}""") }
            request(goal, false).use {
                assertTrue(lastRequest.getBoolean("keyboardVisible"))
                it.reply("""{"hideKeyboard":true,"continue":true}""")
            }
            if (quickNavigation) service.awaitKeyboard(false) else ready(R.string.screen_allow).click()
            request(goal, false).use {
                assertTrue(lastRequest.has("screen"))
                assertFalse(lastRequest.optBoolean("keyboardVisible"))
                assertFalse(lastRequest.toString().contains("\"cat\""))
                it.reply("""{"blocked":true}""")
            }
            assertEquals("cat", editor.text)
            assertFalse(service.keyboardVisible())
            assertFalse(device.hasObject(view("agent_state").text(context.getString(R.string.agent_done))))
            assertNoRequest()
        }

    @Test fun backCannotClaimThePreviousAppByHidingAKeyboard() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        editor.click()
        device.waitForIdle()
        service.awaitKeyboard(true)
        request("Go back to where I was").use { it.reply("""{"back":true}""") }
        val stopped = view("screen_progress").text(context.getString(R.string.agent_unverified))
        assertTrue(device.wait(Until.hasObject(stopped), 5_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertEquals("cat", editor.text)
        assertNoRequest()
    }

    @Test fun pressingBackWithTheKeyboardOpenOnlyConfirmsKeyboardDismissal() = device.withTypedEditor(service) { editor ->
        main { context.agentScreenAccess = true }
        editor.click()
        device.waitForIdle()
        service.awaitKeyboard(true)
        request("Press Back").use { it.reply("""{"back":true}""") }
        val hidden = view("screen_progress").text(context.getString(R.string.agent_keyboard_hidden))
        assertTrue(device.wait(Until.hasObject(hidden), 5_000))
        assertFalse(service.keyboardVisible())
        assertEquals("cat", editor.text)
        assertTrue("Pip covered the draft", waitUntil(3_000) {
            val draft = editor.visibleBounds
            listOf("agent_panel", "pip_redirect_input", "control_handle").none {
                Rect.intersects(visible(it).visibleBounds, draft)
            }
        })
        assertNoRequest()
    }

    @Test fun aNamedReturnCannotReportSuccessAtHome() {
        val launcher = checkNotNull(device.launcherPackageName)
        openButtonFixture("changed")
        main { context.quickNavigation = true }
        val goal = "Go back to Clock"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"back":true}""") }
        assertTrue(device.wait(Until.hasObject(By.pkg(launcher).depth(0)), 6_000))
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 6_000))
        assertNoRequest()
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
                input = try {
                    peer.begin(whileListening = true)
                } catch (early: EOFException) {
                    throw AssertionError("Channel closed after Back. ${status()}", early)
                }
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

    private fun gestureRequest(goal: String): Socket {
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.GestureTargetActivity")
        shows(By.text("Ready"), 5_000)
        device.awaitFixtureSource(service.tree)
        request(goal).use { it.reply("""{"inspect":true}""") }
        return request(goal, false)
    }

    private fun proposeSwipe(goal: String) {
        gestureRequest(goal).use { it.reply("""{"swipe":"up"}""") }
    }

    @Test fun stalledReadCannotDispatchAnExpiredApproval() {
        gestureRequest("Hold Folder").use { next ->
            val rows = lastRequest.getJSONArray("screen")
            val folder = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == "Folder" }
            next.reply("""{"hold":${folder.getInt(0)}}""")
        }
        val allow = ready(R.string.screen_allow)
        val blocked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val expired = By.text(context.getString(R.string.preview_expired))
        try {
            // Leave the target unchanged while the final check waits past the 25 second approval.
            service.reads.execute {
                blocked.countDown()
                resume.await(35_000, MILLISECONDS)
            }
            assertTrue(blocked.await(2_000, MILLISECONDS))
            allow.click()
            assertTrue(device.wait(Until.gone(view("screen_approve")), 1_500))
            device.wait(Until.hasObject(expired), 25_500)
        } finally {
            resume.countDown()
        }
        assertFalse("Held Folder after approval expired", device.wait(Until.hasObject(By.text("Held")), 2_000))
        assertTrue(device.wait(Until.hasObject(expired), 3_000))
        assertTrue(device.hasObject(By.text("Ready")))
    }

    @Test fun aMovingListSettlesBeforeSendingTheNextObservation() {
        openFixture("--ez movingList true", "Ready")
        val goal = "Tell me the tree shown after one scroll"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val rows = lastRequest.getJSONArray("screen")
            val list = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == "Ready" }
            assertTrue(list.getString(2).contains("scroll down"))
            next.reply("""{"scroll":"down","id":${list.getInt(0)}}""")
        }
        ready(R.string.screen_allow).click()
        request(goal, false).use { settled ->
            val rows = lastRequest.getJSONArray("screen").toString()
            assertTrue("Sent while moving: $rows", rows.contains("Birch"))
            settled.reply("""{"answer":"Birch."}""")
        }
        assertTrue(device.wait(Until.hasObject(By.text("Birch.")), 5_000))
        assertNoRequest()
    }

    @Test fun aNamedScrollCannotMoveTheOtherList() = scrollInbox("Archive", "down", accepted = false)

    @Test fun aNamedScrollCannotMoveInReverse() = scrollInbox("Inbox", "up", accepted = false)

    @Test fun aTranslatedScrollCannotMoveInReverse() =
        scrollInbox("Inbox", "up", false, "向下滑动")

    @Test fun aTranslatedScrollCanMoveInTheRequestedDirection() =
        scrollInbox("Inbox", "down", true, "向下滑动")

    @Test fun aSingleScrollDoesNotProveTheRequestedLabelAppeared() =
        scrollInbox("Inbox", "down", true, "Scroll down until Birch", incomplete = true)

    @Test fun aNamedScrollMovesOnlyTheRequestedList() = scrollInbox("Inbox", "down", accepted = true)

    @Test fun aScrollWithTheNameFirstCannotMoveAnotherList() =
        scrollInbox("Archive", "down", false, "Scroll Inbox down")

    @Test fun aLongerScrollLabelCannotFallBackToAnExistingPrefix() =
        scrollInbox("Inbox", "down", false, "Scroll down in Inbox threads")

    private fun scrollInbox(
        surface: String, direction: String, accepted: Boolean, goal: String = "Scroll down in Inbox",
        incomplete: Boolean = false
    ) {
        val single = if (goal.contains("Inbox")) "" else " --ez singleList true"
        val origin = openFixture("--ez scrollAreas true$single", "No movement")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val list = row(surface)
            assertTrue(list.getString(2).contains("scroll"))
            next.reply("""{"scroll":"$direction","id":${list.getInt(0)}}""")
        }
        val receipt = if (accepted) "Inbox down" else "No movement"
        request(goal, false).use { next ->
            assertTrue("Expected $receipt, saw ${lastRequest.getJSONArray("screen")}",
                device.hasObject(By.pkg(origin.packageName).text(receipt)))
            row(receipt)
            assertEquals(!accepted, lastRequest.has("lastResult"))
            next.reply(if (accepted) """{"done":"Inbox down"}""" else """{"blocked":true}""")
        }
        if (incomplete) {
            request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                assertTrue(lastRequest.toString().contains("Birch"))
                it.reply("""{"blocked":true}""")
            }
        }
        val status = if (accepted && !incomplete) R.string.agent_done else R.string.agent_stopped
        shows(view("agent_state").text(context.getString(status)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text(receipt)))
        assertNoRequest()
    }

    @Test fun aShorterButtonCannotReplaceTheWholeRequestedLabel() {
        val goal = "Tap Play trailer"
        val origin = correctButton(goal, "Play", "Play trailer", operation = false)
        request(goal, false).use {
            row("Playing trailer")
            it.reply("""{"done":"Playing trailer"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Playing trailer")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
        assertNoRequest()
    }

    @Test fun aMissingFullLabelCannotFallBackToItsFirstWord() =
        rejectButton("--ez pairedButtons false", "Tap Play preview", "Play")

    @Test fun oneUnrelatedStartButtonStillCannotFulfillASpecificRequest() =
        rejectButton("--ez pairedButtons true --ez singleButton true", "Start stopwatch", "Start timer")

    private fun rejectButton(options: String, goal: String, wrong: String) {
        val origin = openFixture(options, "No taps")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            it.reply("""{"tap":${row(wrong).getInt(0)}}""")
        }
        assertFalse("Offered $wrong", device.wait(Until.hasObject(view("screen_approve")), 1_000))
        request(goal, false).use {
            row("No taps")
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("No taps")))
        assertNoRequest()
    }

    @Test fun pressAndHoldNeedsOneReviewAndOneObservedLongPress() {
        val goal = "Press and hold Folder"
        gestureRequest(goal).use { it.reply("""{"hold":${row("Folder").getInt(0)}}""") }
        allowAfter("Ready")
        request(goal, false).use { next ->
            row("Held")
            next.reply("""{"done":"Held"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.text("Held")))
        assertNoRequest()
    }

    @Test fun aMatchingVerbCannotStartTheWrongActivity() {
        val origin = correctButton("Start stopwatch", "Start timer", "Start stopwatch", operation = true)
        val allow = ready(R.string.screen_allow)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("No taps")))
        allow.click()
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Stopwatch running")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause stopwatch")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Start timer")))
        assertNoRequest()
    }

    private fun correctButton(goal: String, wrong: String, correct: String, operation: Boolean): SelectionSource {
        val origin = openFixture("--ez pairedButtons $operation", "No taps")
        main { context.quickNavigation = !operation }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            row(correct)
            next.reply("""{"tap":${row(wrong).getInt(0)}}""")
        }
        assertFalse("Offered a review for $wrong", device.wait(Until.hasObject(view("screen_approve")), 1_000))
        request(goal, false).use { next ->
            assertTrue("Unexpected tap on $wrong", device.hasObject(By.pkg(origin.packageName).text("No taps")))
            assertTrue(lastRequest.has("lastResult"))
            next.reply("""{"tap":${row(correct).getInt(0)}}""")
        }
        return origin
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
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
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
        ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_tap, "Indigo"), visible("screen_progress").text)
        replaceWith("Ochre")
        shows(view("screen_progress").text(context.getString(R.string.agent_focus)))
        assertFalse(device.hasObject(view("screen_approve")))
        assertFalse(device.hasObject(By.text("Opened")))
    }

    @Test @SdkSuppress(minSdkVersion = 32)
    fun aDragReviewKeepsBothEndsClearOfTheControls() {
        val origin = openFixture("--ez topDrop true", "Ready")
        val screen = checkNotNull(service.tree.agentSnapshot(origin) { true })
        val goal = "Move Draft to Folder"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            next.reply("""{"drag":${row("Draft").getInt(0)},"to":${row("Folder").getInt(0)}}""")
        }
        val allow = ready(R.string.screen_allow)
        main {
            val panel = WindowInspector.getGlobalWindowViews().single { it.id == R.id.agent_panel }
            val xy = IntArray(2).also(panel::getLocationOnScreen)
            val bounds = android.graphics.Rect(xy[0], xy[1], xy[0] + panel.width, xy[1] + panel.height)
            for (label in listOf("Draft", "Folder")) {
                val target = screen.targets.single { it.label == label }
                assertFalse("Review covers $label", bounds.intersects(target.left, target.top, target.right, target.bottom))
            }
        }
        assertTrue(device.hasObject(By.text("Ready")))
        allow.click()
        assertTrue("The app did not receive the approved drag",
            device.wait(Until.hasObject(By.pkg(origin.packageName).text("Moved")), 5_000))
    }

    private fun allowAfter(label: String) {
        val review = ready(R.string.screen_allow)
        assertTrue(device.hasObject(By.text(label)))
        review.click()
    }

    @Test fun aGestureNeedsItsOwnReviewAndAnObservedResult() {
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
        ready(R.string.screen_allow)
        visible("screen_cancel").click()
        visible("control_handle")
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Ready")))
    }

    @Test fun pauseDuringScreenReadPreventsTheNextUpload() {
        main { context.agentScreenAccess = true }
        val goal = "Explain this screen"
        val scanning = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            PipTiming.onStage = { stage ->
                if (stage == "tree_start") {
                    scanning.countDown()
                    release.await(10_000, MILLISECONDS)
                }
            }
            main { check(service.startGoal(goal)) }
            assertTrue(scanning.await(3_000, MILLISECONDS))
            ready(R.string.pause).click()
            main {}
        } finally {
            PipTiming.onStage = null
            release.countDown()
        }
        server.soTimeout = 600
        assertTrue("Sent screen after Pause", runCatching { server.accept().close() }.exceptionOrNull() is SocketTimeoutException)
        ready(R.string.resume)
        assertWatching(false)
        ready(R.string.resume).click()
        request(goal, start = false).use {
            assertTrue(lastRequest.has("screen"))
            it.reply("""{"blocked":true}""")
        }
    }

    @Test fun aGoalWithoutAScreenReferenceWaitsForInspectionAndStopsAfterTheAnswer() {
        val question = "What options are there?"
        main { context.agentScreenAccess = true }
        request(question).use {
            assertFalse(lastRequest.has("screen"))
            assertWatching(false)
            it.reply("""{"inspect":true}""")
        }
        val reply = """{"answer":"Could you point out the menu?"}"""
        request(question, start = false).use {
            assertTrue(lastRequest.has("screen"))
            assertWatching(true)
            it.reply(reply)
        }
        answerCard(question, reply)
        assertWatching(false)
    }

    @Test fun screenObservationStopsOnPauseAndOnAnswer() {
        val question = "Explain this screen"
        assertWatching(false)
        main { context.agentScreenAccess = true }
        request(question).use {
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

    private fun submitTimer(goal: String) {
        main { check(service.showHandle()) }
        visible("control_handle").click()
        visible("screen_text").text = goal
        visible("screen_submit").click()
    }

    @Test fun timerFromHome() {
        inst.interceptSearches { launches ->
            submitTimer("set 4 min timer")
            val intent = checkNotNull(launches.poll(5_000, MILLISECONDS)) { status() }
            assertEquals(android.provider.AlarmClock.ACTION_SET_TIMER, intent.action)
            assertEquals(240, intent.getIntExtra(android.provider.AlarmClock.EXTRA_LENGTH, -1))
            assertTrue(intent.getBooleanExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false))
            assertNotNull(intent.component)
            shows(view("screen_progress").text(context.getString(R.string.agent_timer_sent, "04:00")))
            assertFalse(status(), device.hasObject(view("screen_approve")))
            assertNoRequest()
            assertTrue(launches.isEmpty())
        }
    }

    @Test fun cancelTimerInReviewMode() {
        main { context.quickNavigation = false }
        inst.interceptSearches { launches ->
            submitTimer("Start a timer for ninety seconds")
            ready(R.string.screen_allow)
            assertEquals(context.getString(R.string.agent_timer, "01:30"), visible("screen_progress").text)
            visible("screen_cancel").click()
            visible("control_handle")
            assertNull(launches.poll(500, MILLISECONDS))
            assertNoRequest()
        }
    }

    @Test fun anUnexpectedAppProposalCannotLaunchWithoutReview() {
        val origin = openButtonFixture("unchanged")
        main {
            context.quickNavigation = true
            context.agentScreenAccess = true
            context.agentVision = true
        }
        request("hi").use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            assertWatching(false)
            it.reply("""{"open":"Clock"}""")
        }
        assertActionRefused(R.string.agent_name_destination)
        assertEquals(origin, service.tree.sessionSource())
        main { service.hide() }
        assertWatching(false)
    }

    @Test fun aProposedTabCannotTurnAnObservationIntoAnAuthorizedLaunch() {
        val home = device.currentPackageName
        main {
            context.quickNavigation = true
            context.agentScreenAccess = true
        }
        request("The Clock icon is blue").use {
            it.reply("""{"objective":"Check time","requirements":[{"goal":"Timer","check":"selected","value":"Timer"}],"action":{"open":"Clock"}}""")
        }
        assertActionRefused(R.string.agent_name_destination)
        assertEquals(home, device.currentPackageName)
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

    @Test fun quickNavigationKeepsInstalledAppsPrivate() {
        openSettings()
        val page = service.tree.sessionSource()
        request("Which editors could I use here?").use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"apps":true}""")
        }
        assertActionRefused(R.string.agent_apps_private)
        assertEquals(page, service.tree.sessionSource())
    }

    @Test fun listingInstalledAppsRequiresOneApprovalAndCannotActOnItsOwn() {
        val goal = "Which editors could I use here?"
        openSettings()
        main { context.quickNavigation = false }
        val page = service.tree.sessionSource()
        request(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"apps":true}""")
        }
        ready(R.string.screen_allow).click()
        request(goal, start = false).use {
            val labels = lastRequest.getJSONArray("availableApps")
            assertTrue(labels.length() > 0)
            assertEquals(setOf("goal", "availableApps"), lastRequest.keys().asSequence().toSet())
            it.reply(JSONObject().put("locateApp", labels.getString(0)).toString())
        }
        ready(R.string.screen_allow)
        visible("screen_cancel").click()
        assertEquals(page, service.tree.sessionSource())
    }

    @Test fun aQuestionCannotLaunchAnUnrequestedSearch() {
        val home = device.currentPackageName
        request("Why do bees dance?").use { it.reply("""{"search":"GOOGLE","query":"bees"}""") }
        assertActionRefused(R.string.agent_read_only)
        assertEquals(home, device.currentPackageName)
    }

    @Test fun proceedingOnTheCurrentPageNeedsScreenConsentAndAFreshObservation() {
        val goal = "Proceed on this screen"
        request(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"blocked":true}""")
        }
        shows(By.text(context.getString(R.string.agent_declined)))
        main {
            service.hide()
            context.agentScreenAccess = true
        }
        request(goal).use {
            assertTrue(lastRequest.has("screen"))
            it.reply("""{"blocked":true}""")
        }
    }

    @Test fun aQuestionAboutThisScreenNeedsAnObservationBeforeAnyAnswer() {
        val goal = "What am I looking at?"
        main { check(service.startGoal(goal)) }
        server.soTimeout = 1_500
        try {
            server.accept().use {
                it.readGoal(goal)
                it.reply("""{"answer":"It shows a weather map."}""")
            }
        } catch (_: SocketTimeoutException) {
            // Pip can explain the missing permission without asking the provider.
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_needs_screen)))
        assertFalse(device.hasObject(view("pip_answer_text")))
        assertNoRequest()
    }

    @Test fun aParaphrasedScreenQuestionUsesTheCurrentPage() {
        openFixture("", "Ready")
        request("Can you read the labels on this screen?").use {
            assertTrue(lastRequest.has("screen"))
            row("Ready")
            it.reply("""{"answer":"Draft, Ready, Folder."}""")
        }
        shows(view("pip_answer_text").text("Draft, Ready, Folder."))
        assertNoRequest()
    }

    @Test fun anUnnamedIconNeverGetsAnActionIdInControlsOnlyMode() {
        openFixture("--ez icons true", "Waiting")
        request("What is visible?").use {
            assertFalse(receivedImage)
            assertFalse(lastRequest.has("icons"))
            assertEquals(2, lastRequest.getJSONArray("screen").length())
            it.reply("""{"blocked":true}""")
        }
        assertNoRequest()
    }

    @Test @SdkSuppress(minSdkVersion = 34)
    fun anUnrelatedAnimationDoesNotRetireAReviewedIcon() = visualButton()

    @Test fun aPlainLabelCannotHideAConsequentialNativeId() =
        guardedButton("", "More", manual = true)

    @Test fun anUnexpectedCustomUploadActionCannotHideBehindMore() =
        guardedButton("--ez customAction true", "More", manual = true)

    @Test fun quickNavigationLeavesUploadsToTheUserEvenWhenNamed() =
        guardedButton("--ez upload true", "Upload", manual = false)

    private fun guardedButton(options: String, label: String, manual: Boolean) {
        val source = openFixture("--ez buttonSignal true $options", label)
        main { context.quickNavigation = true }
        val goal = "Tap $label"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val id = row(label).getInt(0)
            it.reply("""{"tap":$id}""")
        }
        assertActionRefused(if (manual) R.string.agent_manual else R.string.agent_finish_in_app)
        assertTrue(device.hasObject(By.pkg(source.packageName).text(label)))
        assertFalse(device.hasObject(By.pkg(source.packageName).text("Changed")))
    }

    @Test @SdkSuppress(minSdkVersion = 34)
    fun quickNavigationCannotActOnAnUnlabelledIcon() = visualButton(quick = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun theSameNodeWithAChangedIconCannotUseAnEarlierApproval() = visualButton(replace = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun stoppingAtAnIconReviewCannotActivateIt() = visualButton(stop = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun aChangedLandmarkInvalidatesASpatialInstruction() = visualButton(spatial = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun unlabelledTextIsReadOnlyWithSeparateConsent() = readPoster("Olive", enabled = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun imageConsentAloneDoesNotStartTextRecognition() = readPoster("Cloud", enabled = false)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun sensitiveRecognizedTextWithholdsTheImage() = readPoster("Passcode", enabled = true, sensitive = true)

    @Test @SdkSuppress(minSdkVersion = 34)
    fun stoppingWhileReadingPixelsCancelsTheUploadAndLateCallback() {
        openFixture("--es poster Forest", "Poster")
        main {
            context.agentVision = true
            checkNotNull(ModelSession.current).recognizeText = true
        }
        val stopped = CountDownLatch(1)
        val returned = CountDownLatch(1)
        PipTiming.onStage = { stage ->
            if (stage == "ocr_start") {
                val stop = WindowInspector.getGlobalWindowViews()
                    .firstNotNullOfOrNull { it.findViewById<android.view.View>(R.id.screen_cancel) }
                if (stop?.performClick() == true) stopped.countDown()
            }
            if (stage in setOf("ocr_complete", "ocr_skipped", "ocr_timeout")) returned.countDown()
        }
        try {
            request("Read the words on this poster").use { it.reply("""{"inspect":true}""") }
            assertTrue(stopped.await(5_000, MILLISECONDS))
            assertTrue(returned.await(3_000, MILLISECONDS))
            visible("control_handle")
            assertWatching(false)
            assertNoRequest()
        } finally {
            PipTiming.onStage = null
        }
    }

    private fun readPoster(title: String, enabled: Boolean, sensitive: Boolean = false) {
        val goal = "Read the word on this poster"
        openFixture("--es poster $title", "Poster")
        main {
            context.agentVision = true
            checkNotNull(ModelSession.current).recognizeText = enabled
        }
        val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        PipTiming.onStage = { stages.add(it) }
        try {
            request(goal).use { it.reply("""{"inspect":true}""") }
            if (sensitive) {
                shows(view("screen_progress").text(context.getString(R.string.agent_private)))
                assertTrue(stages.toString(), stages.contains("ocr_restricted"))
                assertNoRequest()
                return
            }
            request(goal, false).use {
                assertTrue(stages.toString(), receivedImage)
                assertEquals(enabled, stages.contains("ocr_start"))
                assertEquals(stages.toString(), enabled, lastRequest.has("ocr"))
                assertFalse(lastRequest.getJSONArray("screen").toString().contains(title))
                if (enabled) {
                    val box = lastRequest.getJSONArray("ocr").getJSONArray(0)
                    assertEquals(title, box.getString(0))
                    assertEquals(5, box.length())
                }
                it.reply("""{"answer":"The poster says $title."}""")
            }
            shows(view("pip_answer_text").text("The poster says $title."))
            assertNoRequest()
        } finally {
            PipTiming.onStage = null
        }
    }

    private fun visualButton(replace: Boolean = false, stop: Boolean = false, spatial: Boolean = false, quick: Boolean = false) {
        val goal = if (spatial) "Tap the magnifying glass below the yellow banner" else "Tap the magnifying glass"
        val options = if (replace) " --ez replaceIcon true" else ""
        val origin = openFixture("--ez icons true$options", "Waiting")
        main {
            context.agentVision = true
            context.quickNavigation = quick
        }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertTrue(receivedImage)
            val native = checkNotNull(service.tree.agentSnapshot(origin) { true })
            assertEquals(1, native.visualTargets().size)
            val icons = lastRequest.getJSONArray("icons")
            assertEquals(1, icons.length())
            val rect = icons.getJSONArray(0)
            assertEquals(5, rect.length())
            assertTrue((1..4).all { index -> rect.getInt(index) in 0..1000 })
            assertTrue(rect.getInt(3) > rect.getInt(1) && rect.getInt(4) > rect.getInt(2))
            it.reply("""{"tap":${rect.getInt(0)}}""")
        }
        if (quick) {
            assertActionRefused(R.string.agent_finish_in_app)
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Waiting")))
            assertFalse(device.hasObject(By.text("Repeated")))
            return
        }
        val allow = ready(R.string.screen_allow)
        if (stop) {
            visible("screen_cancel").click()
            visible("control_handle")
        } else {
            val root = checkNotNull(service.windows.single { it.id == origin.windowId }.root)
            val banner = root.findAccessibilityNodeInfosByText("Index").single()
            check(banner.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            device.waitForIdle()
            allow.click()
            if (replace || spatial) shows(view("screen_progress").text(context.getString(R.string.agent_focus)))
            else {
                shows(By.pkg(origin.packageName).text("Lookup"))
                request(goal, false).use { it.reply("""{"done":"Lookup"}""") }
                shows(view("agent_state").text(context.getString(R.string.agent_done)))
            }
        }
        assertFalse(device.hasObject(By.text("Repeated")))
        if (replace || spatial || stop) assertTrue(device.hasObject(By.pkg(origin.packageName).text("Waiting")))
        assertNoRequest()
    }

    @Test fun invalidWebSearchForAnAppCanOnlyRetryWithAnotherProposal() {
        val home = device.currentPackageName
        main { context.agentScreenAccess = true }
        val goal = "Look for cedar in the Forest Journal app"
        request(goal).use { it.reply("""{"search":"FOREST JOURNAL","query":"cedar"}""") }
        request(goal, false).use {
            assertTrue(lastRequest.getString("lastResult").contains("appSearch"))
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"blocked":true}""")
        }
        assertEquals(home, device.currentPackageName)
    }

    @Test fun newWindowContentWakesThePendingNativeSearch() = withSearchFixture {
        val wake = CountDownLatch(1)
        try {
            PipTiming.onStage = { if (it == "launch_content_wake") wake.countDown() }
            request("Search Meadow Index for birch").use {
                it.reply("""{"appSearch":"Meadow Index","query":"birch","only":true}""")
            }
            assertTrue(device.wait(Until.hasObject(By.text("birch grove")), 8_000))
            shows(By.text(context.getString(R.string.agent_results, "birch")))
            assertNoRequest()
            assertEquals("No wake from content in the launched window", 0L, wake.count)
        } finally {
            PipTiming.onStage = null
        }
    }

    @Test fun anAppAliasDisabledAfterPreviewIsNoLongerALaunchTarget() {
        try {
            device.enablePanel(true)
            val app = "Orchard Gallery"
            val launch = checkNotNull(context.agentLaunch("Open $app", AgentAction.Open(app),
                context.agentDirectory().entries(), null))
            assertNotNull(launch.checkedIntent(context))
            device.enablePanel(false)
            assertNull(launch.checkedIntent(context))
        } finally {
            device.enablePanel(false)
        }
    }

    @Test @SdkSuppress(minSdkVersion = 34)
    fun anUnambiguousInAppSearchCanSkipUnneededImages() {
        try {
            device.enablePanel(true)
            main {
                context.agentScreenAccess = true
                context.agentVision = true
            }
            val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
            PipTiming.onStage = { stages.add(it) }
            request("Search Orchard Gallery for amber").use {
                it.reply("""{"appSearch":"Orchard Gallery","query":"amber","only":true}""")
            }
            shows(By.text("Amber orchard"), 10_000)
            shows(By.text(context.getString(R.string.agent_results, "amber")))
            assertFalse(device.hasObject(view("screen_approve")))
            assertNoRequest()
            assertEquals(2, stages.count { it == "local_action" })
            assertEquals(0, stages.count { it == "capture_start" })
        } finally {
            PipTiming.onStage = null
            main { context.agentVision = false }
            device.enablePanel(false)
        }
    }

    @Test fun aNamedControlBeyondTheFirstPageOfLabelsCanBeSelected() = crowdedScreen(false)

    @Test fun movingASiblingCannotRebindAGroupedButton() {
        val origin = openFixture("--ez crowded true", "Hazel")
        fun snapshot() = checkNotNull(service.tree.agentSnapshot(origin) { true })
        val original = snapshot()
        val page = original.forAgent("Grid")
        val detail = checkNotNull(page.inGroup(page.groups().last().id))
        val item = detail.items.single { it.label == "Hazel" }
        assertFalse(page.item(item.id)?.target == item.target)
        val fixture = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
        device.executeShellCommand("am start -W --activity-single-top -n $fixture --ez nudge true")
        assertTrue(waitUntil(4_000) { snapshot().targets != original.targets })
        val fresh = snapshot()
        assertEquals(item.target, fresh.targets.single { it.label == "Hazel" })
        val changed = detail.afterLayout(fresh, item)
        if (changed != null) assertEquals(item.target, changed.item(item.id)?.target)
        assertFalse(device.hasObject(By.text("Wrong tile")))
    }

    @Test fun leavingADetailedGroupCannotVerifyATapWithNoEffect() {
        openFixture("--ez crowded true --ez unchanged true", "Hazel")
        main { context.quickNavigation = true }
        val goal = "Tap Hazel"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val groups = lastRequest.getJSONArray("groups")
            val last = groups.getJSONObject(groups.length() - 1)
            it.reply("""{"group":${last.getInt("id")}}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.has("groups"))
            it.reply("""{"tap":${row("Hazel").getInt(0)}}""")
        }
        shows(By.text(context.getString(R.string.agent_unverified)), 8_000)
        assertTrue(device.hasObject(By.text("Hazel")))
        assertNoRequest()
    }

    @Test fun aQuestionCanInspectAnOmittedBranchWithoutActivatingIt() {
        openFixture("--ez crowded true", "Hazel")
        val goal = "What word appears among the numbered tiles near the end?"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Hazel"))
            val groups = lastRequest.getJSONArray("groups")
            val group = groups.getJSONObject(groups.length() - 1)
            it.reply("""{"group":${group.getInt("id")}}""")
        }
        request(goal, false).use {
            row("Hazel")
            assertFalse(lastRequest.has("groups"))
            assertTrue(lastRequest.getJSONArray("screen").length() <= 24)
            it.reply("""{"answer":"Hazel"}""")
        }
        shows(view("pip_answer_text").text("Hazel"))
        assertTrue(device.hasObject(By.text("Tile 72")))
        assertNoRequest()
    }

    @Test fun inventedCompletionCannotSkipTheRequestedNativeTransition() {
        openButtonFixture("changed")
        val goal = "Play the current track"
        request(goal).use {
            it.reply("""{"objective":"Start playback","requirements":[{"goal":"Play current selection","status":"completed","check":"transition","value":"Play"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            val requirement = lastRequest.getJSONArray("requirements").getJSONObject(0)
            assertEquals("pending", requirement.getString("status"))
            assertEquals(goal, lastRequest.getString("goal"))
            it.reply("""{"done":"Ready"}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertTrue(device.hasObject(By.text("Play")))
            it.reply("""{"tap":${row("Play").getInt(0)}}""")
        }
        ready(R.string.screen_allow).click()
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.text("Pause")))
        assertNoRequest()
    }

    @Test fun anIdenticallyNamedControlBeyondTheLimitStillMakesTheTargetAmbiguous() = crowdedScreen(true)

    private fun crowdedScreen(duplicate: Boolean) {
        val options = if (duplicate) " --ez duplicate true" else ""
        openFixture("--ez crowded true$options", "Hazel")
        main { context.quickNavigation = true }
        val goal = "Tap Hazel"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val rows = lastRequest.getJSONArray("screen")
            assertEquals(AGENT_MAX_ITEMS, rows.length())
            val match = (0 until rows.length()).map(rows::getJSONArray).firstOrNull { item ->
                item.getString(1) == "Hazel"
            }
            assertNotNull("The requested control was omitted", match)
            it.reply("""{"tap":${checkNotNull(match).getInt(0)}}""")
        }
        request(goal, false).use {
            if (duplicate) {
                assertTrue(lastRequest.has("lastResult"))
                assertTrue(device.hasObject(By.text("Hazel")))
                assertFalse(device.hasObject(view("screen_approve")))
                it.reply("""{"blocked":true}""")
            } else {
                row("Canopy")
                it.reply("""{"done":"Canopy"}""")
            }
        }
        if (!duplicate) shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertFalse(device.hasObject(By.text("Wrong tile")))
        assertNoRequest()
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
        val refused = view("screen_progress").text(context.getString(R.string.agent_draft_only))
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
        val refused = view("screen_progress").text(context.getString(R.string.agent_search_scope))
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

    @Test fun aDictatedTopicCanStartWithAQuestionWord() {
        val goal = "Find why bees dance on YouTube"
        val origin = openFixture("", "Ready")
        request(goal).use { it.reply("""{"search":"YOUTUBE","query":"why bees dance","only":true}""") }
        ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_search, "YouTube", "why bees dance"),
            visible("screen_progress").text)
        visible("screen_cancel").click()
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
    }

    @Test fun aQuestionNamingAnAppCannotUseAnAnswerFromTheLauncher() {
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        val goal = "What time is shown in the Clock app?"
        val before = device.currentPackageName
        request(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"answer":"It is noon."}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.has("screen"))
            assertFalse(lastRequest.has("namedApps"))
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"open":"Clock","only":true}""")
        }
        ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_open, "Clock"), visible("screen_progress").text)
        assertFalse(device.hasObject(view("pip_answer_text")))
        assertEquals(before, device.currentPackageName)
        visible("screen_cancel").click()
        assertNoRequest()
    }

    @Test fun aFreshReadUsesTheNamedAppWithoutAnApprovalOrUnusedScreen() {
        main { context.agentScreenAccess = true }
        val goal = "In Clock, what is visible?"
        request(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"open":"Clock","only":true}""")
        }
        val answer = """{"answer":"The clock tabs are visible."}"""
        request(goal, false).use {
            assertEquals("Clock", lastRequest.getString("app"))
            assertTrue(lastRequest.getJSONArray("screen").length() > 0)
            it.reply(answer)
        }
        answerCard(goal, answer)
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun aResumedQuestionStillNeedsTheRightAppAndFreshApproval() {
        val origin = openFixture("", "Ready")
        val goal = "Continue what you were doing"
        val original = "What time is shown in the Clock app?"
        val previous = PreviousExchange(original, "", status = ExchangeStatus.INTERRUPTED)
            .followedBy("Why did you stop?", "You interrupted me.")
        main {
            service.showHandle()
            check(service.beginAgent(goal, checkNotNull(ModelSession.current), origin.windowId, previous = previous))
        }
        request(goal, false).use {
            assertFalse(lastRequest.has("screen"))
            assertTrue(lastRequest.toString().contains(original))
            it.reply("""{"answer":"It is noon."}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"open":"Clock","only":true}""")
        }
        ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_open, "Clock"), visible("screen_progress").text)
        assertEquals(origin, service.tree.sessionSource())
        visible("screen_cancel").click()
        assertNoRequest()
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
        val goal = "Show me the Timer tab in Clock"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","target":"Timer"}""") }
        verifyTimer(goal)
    }

    @Test fun aSlowWindowCanRecoverAfterOnePromptHint() {
        val launch = AgentLaunch("Library", "example.app", Decision.REVIEW, android.content.Intent())
        val pending = PendingLaunch(launch, AgentAction.Open("Library"), 1)
        val opening = ControlTree.LaunchWindow(null, 3, waitingForRoot = true, layout = null)
        assertNull(pending.interruption(opening, now = 1))
        assertNull(pending.interruption(opening, now = 500))
        assertEquals(PendingLaunch.Interruption.HINT, pending.interruption(opening, now = 501))
        assertNull(pending.interruption(opening, now = 900))
        val arrived = opening.copy(destination = SelectionSource(3, launch.packageName), inaccessible = null)
        assertNull(pending.interruption(arrived, now = 1200))
        val replacement = opening.copy(inaccessible = 5)
        assertNull(pending.interruption(replacement, now = 2000))
        assertNull(pending.interruption(replacement, now = 2000 + SETTLE_MS - 1))
        assertEquals(PendingLaunch.Interruption.HANDOFF, pending.interruption(replacement, now = 2000 + SETTLE_MS))
    }

    @Test fun aTranslatedDefaultRoleStillNeedsReviewAndOnlyVerifiesTheLaunch() {
        val apps = service.agentDirectory().entries()
        val (handler, goal) = listOf(
            AndroidHandler.CONTACTS to "Abre los contactos",
            AndroidHandler.CALENDAR to "Abre el calendario",
            AndroidHandler.FILES to "Abre los archivos",
            AndroidHandler.CALCULATOR to "Abre la calculadora"
        ).first { (role, words) -> service.defaultLaunch(role, apps, words)?.decision == Decision.REVIEW }
        val app = checkNotNull(service.defaultLaunch(handler, apps, goal)?.app)
        val origin = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        request(goal).use { it.reply("""{"defaultApp":"${handler.tool}","only":true}""") }
        val review = ready(R.string.screen_allow)
        assertEquals(origin, device.currentPackageName)
        assertEquals(context.getString(R.string.agent_open, app.label), visible("screen_progress").text)
        review.click()
        val evidence = context.getString(R.string.agent_evidence, app.label)
        val prompts = setOf(context.getString(R.string.agent_challenge), context.getString(R.string.agent_protected_handoff))
        var handoff = false
        var arrived = false
        assertTrue("Expected launch evidence or a permission handoff for ${app.label}", waitUntil(6_000) {
            // A permission dialog can hide the panel before UI Automator sees an idle frame.
            main {
                val panel = WindowInspector.getGlobalWindowViews().singleOrNull { it.id == R.id.agent_panel && it.isShown }
                    ?: return@main
                val message = panel.findViewById<TextView>(R.id.screen_progress)
                if (!message.isShown) return@main
                when (panel.findViewById<TextView>(R.id.agent_state).text) {
                    context.getString(R.string.agent_handed_off) -> {
                        assertTrue(message.text.toString() in prompts)
                        handoff = true
                    }
                    context.getString(R.string.agent_done) -> {
                        assertEquals(evidence, message.text.toString())
                        arrived = true
                    }
                }
                if (handoff || arrived) assertFalse(panel.findViewById<android.view.View>(R.id.screen_approve)?.isShown == true)
            }
            handoff || arrived
        })
        if (handoff) {
            val focused = device.executeShellCommand("dumpsys window").lineSequence()
                .firstOrNull { it.trimStart().startsWith("mCurrentFocus=") }.orEmpty()
            assertTrue("Missing permission prompt. $focused", focused.contains(".permissioncontroller/"))
            assertFalse(device.hasObject(view("screen_progress").text(evidence)))
        } else {
            // A splash window can lose focus while Android attaches the app window.
            val destination = waitFor(2_000) { service.tree.launchWindow().destination }
            assertEquals(app.packageName, destination?.packageName)
        }
        assertNoRequest()
    }

    @Test fun aNamedInAppDestinationCannotCompleteOnPackageArrival() {
        val goal = "Open the Timer in Clock"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","only":true}""") }
        verifyTimer(goal)
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun navigationThroughAnUnfamiliarSectionNeedsNoApproval() = openSection(true)

    @Test fun decliningSectionNavigationLeavesTheAppUntouched() = openSection(false)

    private fun openSection(quickNavigation: Boolean) {
        val origin = openFixture("--ez pairedButtons false --es section Waterways --es actionLabel Open", "No taps")
        val section = checkNotNull(service.tree.agentSnapshot(origin) { true }).targets.single { it.label == "Waterways" }
        assertEquals("Open", section.clickAction)
        main { context.quickNavigation = quickNavigation }
        val goal = "Find the canal map"
        request(goal).use {
            if (!lastRequest.has("screen")) it.reply("""{"inspect":true}""")
            else it.reply("""{"tap":${row("Waterways").getInt(0)}}""")
        }
        if (!lastRequest.has("screen")) request(goal, false).use {
            it.reply("""{"tap":${row("Waterways").getInt(0)}}""")
        }
        if (quickNavigation) {
            shows(By.pkg(origin.packageName).text("First section"))
            request(goal, false).use {
                row("First section")
                it.reply("""{"answer":"Which map did you want?"}""")
            }
            assertFalse(device.hasObject(By.pkg(origin.packageName).text("Repeated")))
        } else {
            ready(R.string.screen_allow)
            visible("screen_cancel").click()
            visible("control_handle")
            shows(By.pkg(origin.packageName).text("No taps"))
        }
        assertNoRequest()
    }

    @Test fun aSingleNamedNativeTabNeedsNoRemoteDecision() = selectNativeTab()

    @Test fun aStalledTabCannotBeReportedAsSelected() = selectNativeTab(stalled = true)

    @Test fun aNativeTabStillRequiresReviewAfterOptOut() = selectNativeTab(review = true)

    private fun selectNativeTab(stalled: Boolean = false, review: Boolean = false) {
        val options = if (stalled) " --ez unchanged true" else ""
        val origin = openFixture("--ez sections true$options", "Instruments")
        val page = checkNotNull(service.tree.agentSnapshot(origin) { true })
        val target = page.targets.single { it.label == "Instruments" }
        assertTrue("Missing native tab group", page.tabGroupContains(target, requireCollection = true))
        main {
            context.agentScreenAccess = true
            context.quickNavigation = !review
            check(service.showHandle())
        }
        val goal = "Tap Instruments"
        visible("control_handle").click()
        shows(view("screen_text").enabled(true))
        visible("screen_text").text = goal
        shows(view("screen_submit").enabled(true))
        visible("screen_submit").click()
        val selected = By.pkg(origin.packageName).text("Instruments").selected(true)
        if (review) {
            request(goal, false).use { it.reply("""{"select":${row("Instruments").getInt(0)}}""") }
            ready(R.string.screen_allow)
            assertFalse(device.hasObject(selected))
            visible("screen_cancel").click()
            visible("control_handle")
            assertFalse(device.hasObject(selected))
        } else {
            val state = if (stalled) R.string.agent_stopped else R.string.agent_done
            shows(view("agent_state").text(context.getString(state)), 8_000)
            assertEquals(!stalled, device.hasObject(selected))
        }
        assertNoRequest()
    }

    @Test fun anExplicitLaunchAndTabNeedNoRemoteDecision() {
        val goal = "Open Clock then show me the Timer"
        main {
            context.agentScreenAccess = true
            context.earlyPlanning = false
            check(service.startGoal(goal))
        }
        verifyTimer(goal)
        assertNoRequest()
    }

    @Test fun anExplicitNewTaskCanUseTheTabShortcutAfterAConversation() {
        main { context.agentScreenAccess = true }
        val question = "Name a shape with six sides"
        request(question).use { it.reply("""{"answer":"A hexagon."}""") }
        val goal = "Open Clock then show me the Timer"
        visible("pip_follow_up").text = goal
        visible("pip_follow_up_send").click()
        assertNoRequest()
        verifyTimer(goal)
        assertNoRequest()
    }

    @Test fun aSecondInstructionCannotUseTheTabShortcut() {
        val goal = "Open Clock then show me the Timer and start it"
        main {
            context.agentScreenAccess = true
            context.earlyPlanning = false
        }
        val home = device.currentPackageName
        request(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"blocked":true}""")
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_declined))), 5000))
        assertEquals(home, device.currentPackageName)
    }

    private fun verifyTimer(goal: String) {
        val clock = checkNotNull(resolveApp("Clock", AppDirectory(context).entries()))
        val done = context.getString(R.string.agent_evidence, "Timer")
        val next = nextTurnOrResult(view("screen_progress").text(done))
        assertEquals(clock.packageName, device.currentPackageName)
        // Some Clock versions expose plain buttons instead of a verifiable tab group.
        if (next != null) {
            val source = checkNotNull(service.tree.selectionSource())
            assertEquals(clock.packageName, source.packageName)
            fun decline(socket: Socket): String = socket.use {
                it.readGoal(goal)
                val rows = lastRequest.getJSONArray("screen")
                val page = checkNotNull(waitFor(2_000) { service.tree.agentSnapshot(source) { true } })
                assertTrue("A native Timer tab should finish in one reply. The model saw $rows",
                    page.forAgent("Clock").namedTarget(goal, "Timer") == null)
                assertEquals("Clock", lastRequest.getString("app"))
                assertTrue((0 until rows.length()).any { rows.getJSONArray(it).getString(1).equals("Timer", true) })
                it.lateReply("""{"blocked":true}""")
                rows.toString()
            }
            val initial = decline(next)
            // Clock's notification banner can disappear while the first read is in flight.
            server.soTimeout = 500
            val replacement = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                return
            }
            assertTrue("Clock rows did not change", decline(replacement) != initial)
            assertTrue(lastRequest.getString("lastResult").startsWith("The screen changed"))
            return
        }
        val selected = By.pkg(clock.packageName).selected(true)
        assertTrue(device.hasObject(selected.desc("Timer")) ||
            device.hasObject(By.selected(true).text("Timer")) ||
            device.hasObject(By.selected(true).hasDescendant(By.text("Timer"))))
    }

    @Test fun anAppOnlyReplyCanLocateTheRequestedTabWithoutActivatingIt() {
        val clock = checkNotNull(resolveApp("Clock", AppDirectory(context).entries()))
        device.executeShellCommand("am start -W -a android.intent.action.SHOW_ALARMS -p " + clock.packageName)
        device.pressHome()
        device.waitForIdle()
        val goal = "Where is the timer in Clock?"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","only":true}""") }
        val result = view("screen_progress").text(context.getString(R.string.agent_point, "Timer"))
        val further = nextTurnOrResult(view("agent_action").text(context.getString(R.string.agent_continue)))
        val source = checkNotNull(service.tree.selectionSource())
        val screen = checkNotNull(service.tree.agentSnapshot(source) { true }).forAgent("Clock")
        assertEquals(clock.packageName, source.packageName)
        val target = screen.namedTarget(goal, "Timer", point = true) as? AgentAction.Point
        if (further != null) {
            further.use {
                it.readGoal(goal)
                it.reply("""{"blocked":true}""")
            }
            assertNull("A unique visible control should not need another request", target)
        } else {
            assertTrue(device.hasObject(result))
            assertFalse(checkNotNull(screen.item(checkNotNull(target).id)).target.selected)
            assertNoRequest()
        }
    }

    @Test fun aControlInsideAnAppCannotResolveToTheLauncherIcon() {
        val goal = "Where is the timer in Clock?"
        val home = device.currentPackageName
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"locateApp":"Clock"}""") }
        request(goal, start = false).use {
            assertTrue(lastRequest.getString("lastResult").contains("pointAt"))
            it.reply("""{"blocked":true}""")
        }
        assertEquals(home, device.currentPackageName)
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

    @Test fun aSelectedTabDoesNotProveAnActivityHasStarted() =
        verifyOnlyTheTab("Open Clock, then start the stopwatch", expectLocalTab = false)

    @Test fun anExplicitIntermediateTabCanUseTheApprovedLaunchButCannotFinishTheTask() =
        verifyOnlyTheTab("Open Clock then go to the Stopwatch and start it", expectLocalTab = true)

    // Cold launch can finish locally or require a fresh observation.
    private fun nextTurnOrResult(done: BySelector): Socket? {
        server.soTimeout = 100
        var next: Socket? = null
        val seen = linkedSetOf<String?>()
        val matched = waitUntil(18_000) {
            val progress = runCatching { device.findObject(view("screen_progress"))?.text }.getOrNull()
            seen += progress
            device.hasObject(done) || try {
                next = server.accept()
                true
            } catch (_: SocketTimeoutException) {
                false
            }
        }
        assertTrue("Neither a result nor another turn. Pip showed $seen", matched)
        return next
    }

    @Test fun anExplicitNativeTabCanStartAndVerifyWithoutAnotherRequest() {
        val goal = "Open Clock then go to the Stopwatch and start it"
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","target":"Stopwatch"}""") }
        val started = view("screen_progress").text(context.getString(R.string.agent_transition, "Start", "Pause"))
        nextTurnOrResult(started)?.use {
            it.readGoal(goal)
            val current = checkNotNull(service.tree.selectionSource())
            val page = checkNotNull(service.tree.agentSnapshot(current) { true }).forAgent("Clock")
            assertEquals("Clock", lastRequest.getString("app"))
            // Older Clock builds lack tab identity. A running stopwatch also has no Start.
            assertTrue(page.namedTarget(goal, "Stopwatch") == null ||
                page.items.none { row -> row.target.label == "Start" })
            it.reply("""{"blocked":true}""")
            assertFalse(device.hasObject(view("screen_approve")))
            return
        }
        assertFalse(device.hasObject(view("screen_approve")))
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.desc("Pause")) || device.hasObject(By.text("Pause")))
        assertNoRequest()
    }

    // Opt in on a disposable emulator with a paused, blinking stopwatch.
    @Test fun approvingWhileACounterBlinksStillNeedsTheOriginalScreen() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pausedCounter") == "true")
        val app = checkNotNull(context.agentDirectory().entries().uniqueApp("Clock"))
        check(app.packageName == "com.google.android.deskclock")
        val deferred = CountDownLatch(1)
        val goal = "Open Clock then go to the Stopwatch and start it"
        fun verify(from: String, to: String) {
            shows(view("screen_progress").text(context.getString(R.string.agent_transition, from, to)), 12_000)
            assertEquals(app.packageName, service.tree.selectionSource()?.packageName)
            assertTrue(device.hasObject(By.desc(to)) || device.hasObject(By.text(to)))
            assertNoRequest()
        }
        try {
            main { context.agentScreenAccess = true }
            PipTiming.onStage = { stage ->
                if (stage == "review_readout_hidden") deferred.countDown()
                // Hold the final read until the real countdown blinks during the preview.
                if (stage == "local_action") service.reads.execute {
                    val origin = service.tree.selectionSource() ?: return@execute
                    val before = service.tree.agentSnapshot(origin) { true } ?: return@execute
                    val start = before.targets.singleOrNull { it.label == "Start" } ?: return@execute
                    val review = StartReview(before, start)
                    waitUntil(2_000) { review.blink(before, service.tree.agentSnapshot(origin) { true }) }
                }
            }
            request(goal).use { it.reply("""{"open":"Clock","target":"Stopwatch"}""") }
            verify("Start", "Pause")
            assertEquals("Start never waited for the original screen", 0L, deferred.count)
            main { context.quickNavigation = false }
            request("Pause it").use { it.reply("""{"inspect":true}""") }
            request("Pause it", false).use { it.reply("""{"tap":${row("Pause").getInt(0)}}""") }
            val approved = ready(R.string.screen_allow)
            assertEquals(context.getString(R.string.agent_tap, "Pause"), visible("screen_progress").text)
            approved.click()
            verify("Pause", "Start")
        } finally {
            PipTiming.onStage = null
        }
    }

    private fun verifyOnlyTheTab(goal: String, expectLocalTab: Boolean) {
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
            if (expectLocalTab) {
                val current = checkNotNull(service.tree.selectionSource())
                val page = checkNotNull(service.tree.agentSnapshot(current) { true }).forAgent("Clock")
                assertTrue("A named native tab should not require a planner turn",
                    page.namedTarget(goal, "Stopwatch") == null)
            }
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

    @Test fun namingTheAppFirstStillRequiresVerification() =
        refuseShortenedTask("In Clock, set an alarm for seven", "alarm", "Your alarm is set.")

    @Test fun aLaterQueryCannotSkipTheRequestedTextEntry() =
        refuseGoogleSearch("Type cedar in the title then search Google for amber")

    @Test fun openingAnAppAloneCannotFulfillAnUnfamiliarRequest() =
        refuseShortenedTask("Set an alarm for seven in Clock", "alarm", "Done. The alarm is set.")

    @Test fun aLaunchFlagAndAnAnswerCannotFinishALongerGoal() =
        refuseShortenedTask("Open Clock, go to the stopwatch and start it", "start it", "The stopwatch is running.")

    private fun refuseShortenedTask(goal: String, pending: String, answer: String) {
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"open":"Clock","only":true}""") }
        request(goal, false).use {
            assertEquals("Clock", lastRequest.getString("app"))
            assertTrue(lastRequest.getJSONArray("history").toString().contains(pending))
            it.reply("""{"answer":"$answer"}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        assertFalse(device.hasObject(view("pip_answer_text")))
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 6_000))
    }

    private fun requestButton(goal: String, outcome: String, label: String, quick: Boolean = false) {
        openButtonFixture(outcome)
        main { context.quickNavigation = quick }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val rows = lastRequest.getJSONArray("screen")
            val button = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == label }
            next.reply("""{"tap":${button.getInt(0)}}""")
        }
        if (!quick) {
            assertTrue(device.hasObject(By.text("Ready")))
            ready(R.string.screen_allow).click()
        }
    }

    private fun openButtonFixture(outcome: String, evaluation: Boolean = false): SelectionSource {
        val options = if (evaluation) " --ez evaluation true" else ""
        return openFixture("--es actionOutcome $outcome$options", "Ready")
    }

    @Test fun quickNavigationCannotTapAnUnrelatedPlus() = refuseSymbol("+")

    @Test fun quickNavigationCannotTapAnUnrelatedDigit() = refuseSymbol("7")

    private fun refuseSymbol(symbol: String) {
        val origin = openFixture("--es row $symbol", symbol)
        val opened = By.pkg(origin.packageName).text("Opened")
        val goal = "Find red coats"
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"tap":${row(symbol).getInt(0)}}""") }
        assertActionRefused(R.string.agent_finish_in_app)
        assertFalse("Tapped $symbol without approval", device.hasObject(opened))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Draft")))
    }

    @Test fun anOverlayQuestionCannotSilentlyLaunchAWebSearch() =
        panelSearch("Where can I learn about puffins?", "puffins", ask = true, confirm = true)

    @Test fun askAndConfirmStayAccessibleAtLargeTextSizes() =
        device.withPreviewSetting("system font_scale", "2.0") {
            check(waitUntil(5_000) { service.resources.configuration.fontScale == 2f })
            panelSearch("Where can I learn about puffins?", "puffins", ask = true, confirm = true)
        }

    @Test fun aClearOverlaySearchRunsHandsFreeWithQuickNavigation() =
        panelSearch("Search Google for puffins", "puffins", ask = true, confirm = false)

    @Test fun aPersonalSearchEnteredInTheCommandPanelStillRequiresReview() =
        panelSearch("Search Google for lab results", "lab results", ask = false, confirm = true)

    @Test fun aPublicSearchEnteredInTheCommandPanelStillUsesRun() =
        panelSearch("Search Google for moss", "moss", ask = false, confirm = false)

    private fun panelSearch(goal: String, query: String, ask: Boolean, confirm: Boolean) {
        openFixture("", "Ready")
        inst.interceptSearches { launches ->
            main {
                context.agentScreenAccess = false
                context.quickNavigation = true
                check(service.showHandle())
                service.open()
            }
            shows(view("screen_text").enabled(true))
            visible("screen_options").click()
            visible("agent_enabled").click()
            if (!ask) visible("screen_options").click()
            visible("screen_text").text = goal
            device.waitForIdle()
            if (ask) {
                val submit = visible("screen_model")
                main {
                    val askButton = WindowInspector.getGlobalWindowViews().firstNotNullOf {
                        it.findViewById<TextView>(R.id.screen_model)
                    }
                    assertTrue(askButton.fullyReadable())
                }
                assertTrue(submit.isEnabled)
                submit.click()
                request(goal, false).use {
                    assertEquals(0, lastRequest.getJSONArray("labels").length())
                    it.reply("""[{"search":"GOOGLE","query":"$query"}]""")
                }
            } else {
                shows(view("screen_progress").textContains(query))
                visible("screen_submit").click()
            }
            if (confirm) {
                shows(view("screen_approve").enabled(true))
                assertNull(launches.poll(SEARCH_PREVIEW_MS + 250, MILLISECONDS))
                visible("screen_approve").click()
            }
            val intent = checkNotNull(launches.poll(5_000, MILLISECONDS)) { status() }
            assertEquals(query, intent.getStringExtra(android.app.SearchManager.QUERY) ?: intent.data?.getQueryParameter("q"))
            assertNull(launches.poll(350, MILLISECONDS))
            assertNoRequest()
        }
    }

    private fun openFixture(options: String, initial: String, activity: String = "GestureTargetActivity"): SelectionSource {
        val pkg = inst.context.packageName
        val component = "$pkg/dev.freedive.$activity"
        device.executeShellCommand("am start -W -S -n $component $options")
        assertTrue(device.wait(Until.hasObject(By.pkg(pkg).text(initial)), 5_000))
        val origin = device.awaitFixtureSource(service.tree)
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        return origin
    }

    private val viewerGoal = "Find my alpine calendar in Downloads and tell me what month it is for"
    private val viewerTitle = "Alpine calendar.txt"

    // Start the fresh read that follows the user's viewer confirmation.
    private fun openViewer(
        matching: Boolean = true, empty: Boolean = false, vision: Boolean = false, option: String = ""
    ): SelectionSource {
        val options = if (empty) " --ez emptyViewer true" else option
        val title = if (matching) viewerTitle else "Second calendar.txt"
        val origin = openFixture("--ez viewer $matching$options", title)
        main {
            context.agentVision = vision
            check(service.showHandle())
            check(service.beginAgent(viewerGoal, checkNotNull(ModelSession.current), origin.windowId,
                viewer = ViewerRead(viewerTitle, null)))
        }
        return origin
    }

    private fun assertNoRequest() {
        server.soTimeout = 350
        assertTrue(runCatching { server.accept().close() }.exceptionOrNull() is SocketTimeoutException)
    }

    private fun assertViewerStopped(origin: SelectionSource, reason: Int) {
        val status = view("screen_progress").text(context.getString(reason))
        assertTrue(device.wait(Until.hasObject(status), 6_000))
        assertWatching(false)
        assertEquals(origin, service.tree.sessionSource())
        assertFalse(device.hasObject(view("screen_approve")))
        assertFalse(device.hasObject(view("pip_answer_text")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Unexpected tap")))
        assertNoRequest()
    }

    @Test fun aConfirmedViewerAnswersFromTheRequestedDocument() = answerDocument("")

    @Test fun aLateDocumentBodyIsNotConfusedWithItsLoadingIndicator() =
        answerDocument(" --ez slow true")

    private fun answerDocument(option: String) {
        val origin = openViewer(option = option)
        request(viewerGoal, start = false).use {
            assertEquals(setOf("goal", "document"), lastRequest.keys().asSequence().toSet())
            val text = lastRequest.getJSONArray("document")
            assertEquals(setOf(viewerTitle, "March"), (0 until text.length()).map(text::getString).toSet())
            it.reply("""{"answer":"March."}""")
        }
        assertEquals("March.", visible("pip_answer_text").text)
        assertWatching(false)
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
    }

    @Test fun aDocumentCanReadWrappedTextWithoutRelaxingActionLabels() {
        val origin = openViewer(option = " --ez wrappedDocument true")
        request(viewerGoal, start = false).use {
            assertFalse(receivedImage)
            val lines = lastRequest.getJSONArray("document")
            assertEquals("Activity schedule March Friday Climbing wall", lines.getString(1))
            it.reply("""{"answer":"March."}""")
        }
        assertEquals("March.", visible("pip_answer_text").text)
        val regular = checkNotNull(service.tree.agentSnapshot(origin) { true })
        assertFalse(regular.visionSafe)
        assertFalse(regular.forAgent("Test").items.any { it.label.contains("March") })
        assertNoRequest()
    }

    @Test fun aPrivateValueSplitAcrossLinesStopsBeforeDocumentUpload() {
        val origin = openViewer(vision = true, option = " --ez sensitiveDocument true")
        assertViewerStopped(origin, R.string.agent_private)
    }

    @Test fun aViewerCannotActOnAnOtherwiseValidControl() {
        val origin = openViewer()
        request(viewerGoal, start = false).use { request ->
            assertFalse(lastRequest.toString().contains("Next"))
            val page = checkNotNull(service.tree.agentSnapshot(origin) { true }).forAgent("Viewer")
            val next = page.items.single { it.label == "Next" && it.target.clickable }
            request.reply(JSONObject().put("tap", next.id).toString())
        }
        assertViewerStopped(origin, R.string.agent_read_only)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("March")))
    }

    @Test fun aViewerMustVerifyTheTitleBeforeUploading() {
        assertViewerStopped(openViewer(matching = false), R.string.agent_viewer_changed)
    }

    @Test fun aTitleAloneCannotAnswerAQuestionAboutTheDocument() {
        assertViewerStopped(openViewer(empty = true), R.string.agent_viewer_unreadable)
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val origin = openViewer(empty = true, vision = true)
        request(viewerGoal, start = false).use {
            assertTrue(receivedImage)
            assertEquals(setOf("goal", "document"), lastRequest.keys().asSequence().toSet())
            assertEquals(viewerTitle, lastRequest.getJSONArray("document").getString(0))
            it.reply("""{"blocked":true}""")
        }
        assertViewerStopped(origin, R.string.agent_viewer_unreadable)
    }

    @Test fun changingTheViewerTitleCancelsTheAnswerWithoutAnotherUpload() {
        val origin = openViewer()
        request(viewerGoal, start = false).use { pending ->
            val root = checkNotNull(service.windows.single { it.id == origin.windowId }.root)
            check(root.packageName.toString() == origin.packageName)
            val body = root.findAccessibilityNodeInfosByText("March").single()
            check(body.packageName.toString() == origin.packageName && body.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            assertTrue(device.wait(Until.hasObject(By.pkg(origin.packageName).text("Second calendar.txt")), 3_000))
            pending.lateReply("""{"answer":"March."}""")
        }
        assertViewerStopped(origin, R.string.agent_viewer_changed)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("June")))
    }

    @Test fun aReviewedFilterChangeIsVerifiedFromTheWholeGroup() {
        val origin = openFixture("--ez filter true", "Coast")
        val goal = "Select Coast"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"select":${row("Coast").getInt(0)}}""") }
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Forest").checked(true)))
        approveIn(origin)
        val result = view("screen_progress").text(context.getString(R.string.agent_evidence, "Coast"))
        assertTrue(device.wait(Until.hasObject(result), 6_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Coast").checked(true)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Forest").checked(false)))
        assertNoRequest()
    }

    @Test fun aConsequentialSwitchIsNeverOfferedForApproval() {
        val origin = openFixture("--ez captions false --ez billing true", "Payments")
        main { context.quickNavigation = true }
        val goal = "Enable Payments"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"tap":${row("Payments").getInt(0)}}""") }
        assertActionRefused(R.string.agent_manual)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Payments").checked(false)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("No taps")))
    }

    @Test fun anOptionOnADifferentPageCannotBeChanged() {
        val origin = openFixture("--ez captions true --ez studio false", "Captions")
        val page = service.tree.settledFixture(origin)
        assertTrue(page.targets.any { it.label == "Track" && it.selected })
        val goal = "Go to Studio and enable Captions"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertTrue("selected" in row("Track").getString(2))
            it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        assertFalse("A different page cannot offer Tap Captions",
            device.wait(Until.hasObject(view("screen_approve")), 1_600))
        request(goal, false).use { it.reply("""{"blocked":true}""") }
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Captions").checked(true)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("No taps")))
    }

    @Test fun leavingTheRequestedPageCannotProveAnOptionChangedThere() {
        val origin = openFixture("--ez captions false --ez studio true --ez leave true", "Captions")
        val goal = "Go to Studio and enable Captions"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertTrue("selected" in row("Studio").getString(2))
            it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        val allow = ready(R.string.screen_allow)
        assertTrue(visible("screen_progress").text.contains("Captions"))
        allow.click()
        assertTrue(device.wait(Until.hasObject(By.pkg(origin.packageName).text("Track").selected(true)), 5000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("One tap")))
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 5_000))
        assertNoRequest()
    }

    @Test fun anObjectiveRechecksSelectedEvidenceAtCompletion() = checkSelectedEvidence(leave = true)

    @Test fun anObjectiveCanFinishWithSelectedEvidenceIntact() = checkSelectedEvidence(leave = false)

    @Test fun aNewlyObservedTabCanBeAddedToTheChecklist() = extendChecklist(false)

    @Test fun aRequestedVisitNeedsANativeSelectionBeforeTheNextStep() {
        val origin = openFixture("--ez captions false --ez studio true", "Captions")
        val goal = "Select Studio then enable Captions"
        val visit = """{"goal":"Visit","check":"visited","value":"Studio"}"""
        val setting = """{"goal":"Enable","check":"checked","value":"Captions"}"""
        request(goal).use {
            it.reply("""{"objective":"Update here","requirements":[$visit,$setting],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            row("Studio")
            val checks = lastRequest.getJSONArray("requirements")
            assertEquals("verified", checks.getJSONObject(0).getString("status"))
            assertEquals("pending", checks.getJSONObject(1).getString("status"))
            it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        ready(R.string.screen_allow).click()
        shows(By.pkg(origin.packageName).text("One tap"))
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertNoRequest()
    }

    @Test fun anAddedRequirementStillNeedsEvidenceAfterTheTap() = extendChecklist(true)

    private fun extendChecklist(leave: Boolean) {
        val origin = openFixture("--ez captions false --ez studio true --ez leave $leave", "Captions")
        val goal = "Enable Captions"
        val option = """{"goal":"Enable","check":"checked","value":"Captions"}"""
        request(goal).use {
            it.reply("""{"objective":"Use captions","requirements":[$option],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            row("Studio")
            val tap = row("Captions").getInt(0)
            val active = """{"goal":"Keep current view","check":"selected","value":"Studio","status":"verified"}"""
            it.reply("""{"objective":"Use captions","requirements":[$option,$active],"action":{"tap":$tap}}""")
        }
        ready(R.string.screen_allow).click()
        shows(By.pkg(origin.packageName).text("One tap"))
        val expected = if (leave) R.string.agent_stopped else R.string.agent_done
        shows(view("agent_state").text(context.getString(expected)))
        assertNoRequest()
    }

    @Test fun anUnfamiliarRequestShowsTheVerifiedTransitionForConfirmation() = unfamiliarTransition(true)

    @Test fun anUnfamiliarRequestCannotTreatAStalledTransitionAsSuccess() = unfamiliarTransition(false)

    @Test fun anUnfamiliarOptionRequestRequiresTheNamedSwitchAndTheNewNativeValue() =
        modelOption("J’aimerais avoir Captions", false, "checked")

    @Test fun anUnfamiliarOptionRequestCannotClaimSuccessWhenTheSwitchReverts() =
        modelOption("Captions bitte ausschalten", true, "unchecked", revert = true)

    private fun modelOption(goal: String, initial: Boolean, check: String, revert: Boolean = false) {
        val origin = openFixture("--ez captions $initial --ez revert $revert", "Captions")
        request(goal).use {
            it.reply("""{"objective":"Choose captions","requirements":[{"goal":"Check switch","check":"$check","value":"Captions","status":"completed"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            assertEquals("pending", lastRequest.getJSONArray("requirements").getJSONObject(0).getString("status"))
            it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        val allow = ready(R.string.screen_allow)
        val title = context.getString(if (initial) R.string.agent_disable else R.string.agent_enable, "Captions")
        assertEquals(title, visible("screen_progress").text)
        assertTrue(device.hasObject(By.text("No taps")))
        allow.click()
        shows(view("agent_state").text(context.getString(if (revert) R.string.agent_stopped else R.string.agent_done)), 8000)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Captions").checked(if (revert) initial else !initial)))
        assertTrue(device.hasObject(By.text("One tap")))
        assertNoRequest()
    }

    @Test fun anUnrelatedVerifiedButtonDoesNotEstablishTheUsersOutcome() {
        val origin = openButtonFixture("changed")
        val goal = "Alphabetize these titles"
        request(goal).use {
            it.reply("""{"objective":"Sort","requirements":[{"goal":"Reorder","check":"transition","value":"Play"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use { it.reply("""{"tap":${row("Play").getInt(0)}}""") }
        ready(R.string.screen_allow).click()
        shows(By.pkg(origin.packageName).text("Pause"))
        shows(view("agent_state").text(context.getString(R.string.agent_handed_off)))
        assertNoRequest()
    }

    private fun unfamiliarTransition(changed: Boolean) {
        val origin = openButtonFixture(if (changed) "changed" else "unchanged")
        val goal = "Que suene la canción"
        request(goal).use {
            it.reply("""{"objective":"Hear this song","requirements":[{"goal":"Playback begins","check":"transition","value":"Play"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            assertEquals("pending", lastRequest.getJSONArray("requirements").getJSONObject(0).getString("status"))
            it.reply("""{"tap":${row("Play").getInt(0)}}""")
        }
        val allow = ready(R.string.screen_allow)
        shows(By.pkg(origin.packageName).text("Ready"))
        allow.click()
        val status = if (changed) R.string.agent_handed_off else R.string.agent_stopped
        shows(view("agent_state").text(context.getString(status)), 8_000)
        if (changed) {
            shows(view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause")))
            ready(R.string.agent_continue)
        }
        shows(By.pkg(origin.packageName).text(if (changed) "Pause" else "Play"))
        assertNoRequest()
    }

    private fun checkSelectedEvidence(leave: Boolean) {
        val origin = openFixture("--ez captions false --ez studio true --ez leave $leave", "Captions")
        val goal = "Enable Captions"
        request(goal).use {
            it.reply("""{"objective":"Enable captions here","requirements":[{"goal":"Preserve current tab","check":"selected","value":"Studio"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            assertEquals("verified", lastRequest.getJSONArray("requirements").getJSONObject(0).getString("status"))
            it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        ready(R.string.screen_allow).click()
        shows(By.pkg(origin.packageName).text("One tap"))
        shows(view("agent_state").text(context.getString(if (leave) R.string.agent_stopped else R.string.agent_done)))
        assertNoRequest()
    }

    @Test fun anEnabledOptionIsNotTappedAgain() =
        checkCaptions(initial = true, desired = true, quick = true)

    @Test fun enablingAnOptionChecksTheResultAfterApproval() =
        checkCaptions(initial = false, desired = true)

    @Test fun disablingAnOptionChecksTheResultAfterApproval() =
        checkCaptions(initial = true, desired = false)

    @Test fun aRevertedOptionCannotBeVerifiedFromAnUnrelatedChange() =
        checkCaptions(initial = false, desired = true, revert = true)

    @Test fun quickNavigationLeavesAnOptionChangeToTheUser() =
        checkCaptions(initial = false, desired = true, quick = true)

    private fun checkCaptions(initial: Boolean, desired: Boolean, revert: Boolean = false, quick: Boolean = false) {
        val origin = openFixture("--ez captions $initial --ez revert $revert", "Captions")
        val page = service.tree.settledFixture(origin)
        assertEquals(initial, page.targets.single { it.label == "Captions" }.checked)
        main { context.quickNavigation = quick }
        val goal = if (desired) "Enable Captions" else "Disable Captions"
        fun assertFixture(checked: Boolean, receipt: String) {
            assertEquals(origin, service.tree.sessionSource())
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Captions").checked(checked)))
            assertTrue(device.hasObject(By.pkg(origin.packageName).text(receipt)))
        }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val option = row("Captions")
            val flags = option.getString(2).split(' ')
            assertTrue("tap" in flags && (if (initial) "on" else "off") in flags)
            next.reply("""{"tap":${option.getInt(0)}}""")
        }
        if (initial != desired) {
            if (quick) {
                assertActionRefused(R.string.agent_finish_in_app)
                assertFixture(initial, "No taps")
                return
            }
            val allow = ready(R.string.screen_allow)
            assertTrue(visible("screen_progress").text.contains("Captions"))
            assertFixture(initial, "No taps")
            allow.click()
        }
        val result = if (revert) view("screen_progress").text(context.getString(R.string.agent_unverified))
            else view("agent_state").text(context.getString(R.string.agent_done))
        assertTrue(goal, device.wait(Until.hasObject(result), 8_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertFixture(if (revert) initial else desired, if (initial == desired) "No taps" else "One tap")
        assertNoRequest()
    }

    @Test fun anOrderedResultWithASingleNestedTitleCanOpenHandsFree() {
        val origin = openFixture("--ez playlist true --ez nestedTitle true", "Birch")
        val page = checkNotNull(service.tree.agentSnapshot(origin) { true })
        val second = page.targets.single { it.label == "Birch" }
        assertNotNull(second.caption)
        assertEquals(ListRow(1, 3), second.listRow)
        main {
            context.quickNavigation = true
            check(service.startGoal("Open the second result"))
        }
        shows(By.text(context.getString(R.string.agent_evidence, "Birch")))
        shows(By.pkg(origin.packageName).text("Birch"))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    @Test fun openingAListResultNeedsTheRightItemAndFreshEvidence() {
        val goal = "Open the second result"
        val origin = openFixture("--ez playlist true", "Birch")
        for ((index, label) in listOf("Willow", "Birch").withIndex()) {
            request(goal, start = index == 0).use { next ->
                assertEquals(index > 0, lastRequest.has("lastResult"))
                next.reply("""{"tap":${row(label).getInt(0)}}""")
            }
        }
        assertEquals(context.getString(R.string.agent_tap, "Birch"), visible("screen_progress").text)
        approveIn(origin)
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_evidence, "Birch"))), 6_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Birch")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    @Test fun anOrdinalCannotBeGuessedFromVisualOrderAlone() {
        val origin = openFixture("--ez playlist false", "Maple")
        main {
            context.quickNavigation = true
            check(service.startGoal("Open the third one"))
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_order_ambiguous))), 5000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    @Test fun highlightingAListRowDoesNotProveItOpened() {
        val origin = openFixture("--ez playlist true --ez selectOnly true", "Birch")
        main {
            context.quickNavigation = true
            check(service.startGoal("Open the second result"))
        }
        shows(By.pkg(origin.packageName).text("Birch").selected(true))
        shows(By.text(context.getString(R.string.agent_unverified)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    @Test fun pointingAtAnOrderedResultNeverOpensItOrNeedsAnUpload() {
        val origin = openFixture("--ez playlist true", "Maple")
        main {
            context.quickNavigation = true
            check(service.startGoal("Point to the third item"))
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_point, "Maple"))), 5_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Birch")))
        assertNoRequest()
    }

    @Test fun aCorrectionAboveTheLastPointerRequiresASeparateOpen() {
        val origin = openFixture("--ez playlist true", "Maple")
        main {
            context.quickNavigation = true
            check(service.startGoal("Point to the third item"))
        }
        fun follow(label: String, request: String) {
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_point, label))), 5_000))
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
            ready(R.string.agent_continue).click()
            visible("pip_follow_up").text = request
            visible("pip_follow_up_send").click()
        }
        follow("Maple", "No, I meant the one above it")
        follow("Birch", "Now open it")
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_evidence, "Birch"))), 6_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Maple")))
        assertNoRequest()
    }

    @Test fun aPlaybackOrdinalUsesTheOrderedCollectionWithoutAnUploadOrApproval() = playSecond(false)

    @Test fun aLateOrderedCollectionCanSettleBeforeResolvingAnOrdinal() = playSecond(true)

    @Test fun aTitleCanArriveBeforeAnOrderedListWithoutALoadingIndicator() {
        val origin = openFixture("--ez playlist true --ez slow true --ez quiet true", "Playlist")
        main {
            context.quickNavigation = true
            check(service.startGoal("Play the second one"))
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_playing, "Birch")), 7_000)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    private fun playSecond(delayed: Boolean) {
        val origin = if (delayed) openFixture("--ez playlist true --ez slow true", "Loading")
            else openFixture("--ez playlist true", "Birch")
        main {
            context.quickNavigation = true
            check(service.startGoal("Play the second one"))
        }
        val playing = view("screen_progress").text(context.getString(R.string.agent_playing, "Birch"))
        assertTrue(device.wait(Until.hasObject(playing), 6_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        assertNoRequest()
    }

    @Test fun anOrdinalInATitleCannotSubstituteTheFirstRow() {
        val goal = "Play First Light"
        val origin = openFixture("--ez playlist true --ez ordinalTitle true", "First Light")
        main { context.quickNavigation = true }
        request(goal).use {
            assertFalse("Treated the title as a position", lastRequest.has("screen"))
            it.reply("""{"inspect":true}""")
        }
        request(goal, false).use { it.reply("""{"tap":${row("Willow").getInt(0)}}""") }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
            it.reply("""{"tap":${row("First Light").getInt(0)}}""")
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_playing, "First Light")))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertNoRequest()
    }

    @Test fun ordinalPlaybackRejectsAWrongProposalThenChecksThePlayer() {
        val goal = "Play the second one"
        val origin = openFixture("--ez playlist true", "Birch")
        for ((index, name) in listOf("Willow", "Birch").withIndex()) {
            request(goal, start = index == 0).use { next ->
                assertEquals(origin, service.tree.sessionSource())
                assertEquals(index > 0, lastRequest.has("lastResult"))
                val rows = lastRequest.getJSONArray("screen")
                val item = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == name }
                assertTrue(item.toString(), "item ${index + 1}" in item.getString(2))
                next.reply("""{"tap":${item.getInt(0)}}""")
            }
        }
        val approve = ready(R.string.screen_allow)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        approve.click()
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_playing, "Birch"))
        assertTrue(device.wait(Until.hasObject(confirmed), 7_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Birch")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Willow")))
    }

    @Test fun anOrdinalWithoutCollectionMetadataCannotAuthorizeATap() {
        val goal = "Play the second one"
        val origin = openFixture("--ez playlist false", "Birch")
        main { check(service.startGoal(goal)) }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_order_ambiguous))), 6_000))
        assertNoRequest()
        assertEquals(origin, service.tree.sessionSource())
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
        ready(R.string.agent_continue).click()
        val follow = "What am I looking at?"
        visible("pip_follow_up").text = follow
        visible("pip_follow_up_send").click()
        request(follow, false).use { next ->
            val previous = lastRequest.getJSONObject("previous")
            assertEquals(goal, previous.getString("goal"))
            assertEquals("blocked", previous.getString("status"))
            next.reply("""{"tap":${row("Birch").getInt(0)}}""")
        }
        assertActionRefused(R.string.agent_read_only)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Willow")))
    }

    private fun approveIn(origin: SelectionSource) {
        val button = ready(R.string.screen_allow)
        assertEquals(origin, service.tree.sessionSource())
        button.click()
    }

    @Test fun aSearchCannotStartOnAnUnrequestedTab() {
        val origin = openFixture("--ez scope true", "Clip library", "VideoTargetActivity")
        val goal = "Select Local then search for amber"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertTrue("selected" in row("Online").getString(2))
            it.reply("""{"type":${row("Search").getInt(0)},"text":"amber","submit":true}""")
        }
        val refused = view("screen_progress").text(context.getString(R.string.agent_search_scope))
        assertTrue(device.wait(Until.hasObject(refused), 5_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Online").selected(true)))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
        assertNoRequest()
    }

    private fun searchCatalog(goal: String, options: String = "", quick: Boolean = false): SelectionSource {
        val origin = openFixture(options, "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = quick }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val field = row("Search")
            assertTrue("type" in field.getString(2))
            next.reply("""{"type":${field.getInt(0)},"text":"amber","submit":true}""")
        }
        if (!quick) approveIn(origin)
        if (android.os.Build.VERSION.SDK_INT < 33) {
            request(goal, false).use { next ->
                val find = row("Find")
                next.reply("""{"tap":${find.getInt(0)}}""")
            }
            if (!quick) approveIn(origin)
        }
        return origin
    }

    @Test fun aSubmittedQueryCannotResolveAmbiguousDocuments() {
        val goal = "Find the Amber schedule and tell me which month it covers"
        val origin = searchCatalog(goal, "--ez ambiguous true")
        request(goal, false).use { next ->
            row("Search results for amber")
            row("Amber schedule.pdf")
            val proposal = row("Amber schedule.txt")
            next.reply("""{"tap":${proposal.getInt(0)}}""")
        }
        request(goal, false).use { next ->
            assertTrue(lastRequest.has("lastResult"))
            next.reply("""{"answer":"Which file would you like?"}""")
        }
        assertEquals("Which file would you like?", visible("pip_answer_text").text)
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber schedule.txt")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber schedule.pdf")))
        assertNoRequest()
        val question = "Can you explain why you asked?"
        visible("pip_follow_up").text = question
        visible("pip_follow_up_send").click()
        request(question, false).use { next ->
            val prior = lastRequest.getJSONObject("previous")
            assertEquals("unverified", prior.getString("status"))
            assertEquals(goal, prior.getString("goal"))
            assertEquals("Which file would you like?", prior.getString("answer"))
            next.reply("""{"answer":"Two filenames matched."}""")
        }
        assertEquals("Two filenames matched.", visible("pip_answer_text").text)
        assertNoRequest()
    }

    @Test fun aRankedSearchRejectsAnOffTopicResultWithoutListMetadata() {
        val goal = "Find the latest amber clip and play it"
        val origin = searchCatalog(goal, "--ez otherResult true")
        request(goal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        request(goal, false).use { next ->
            row("Search results for amber")
            val item = row("Cedar crossing")
            assertFalse("item" in item.getString(2))
            next.reply("""{"tap":${item.getInt(0)}}""")
        }
        assertFalse(device.wait(Until.hasObject(view("screen_approve")), 1_400))
        request(goal, false).use { next ->
            assertTrue(lastRequest.getString("lastResult").contains("order"))
            next.reply("""{"answer":"Which clip did you mean?"}""")
        }
        assertEquals("Which clip did you mean?", visible("pip_answer_text").text)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Sort by newest")))
        assertNoRequest()
    }

    private val rankedGoal = "Find the latest amber clip and play it"

    @Test fun aResultsHeadingCannotReplaceARequestedSummary() = requestSummary(repeated = false)

    @Test fun repeatingAHeadingCannotCauseAnotherSearchOrAThirdGuess() = requestSummary(repeated = true)

    private fun requestSummary(repeated: Boolean) {
        val goal = "Search for amber and summarize the results"
        val origin = searchCatalog(goal)
        request(goal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        request(goal, false).use { next ->
            row("Amber estuary")
            row("Amber orchard")
            next.reply("""{"done":"Search results for amber"}""")
        }
        val answer = "Two clips are visible, Amber estuary and Amber orchard."
        request(goal, false).use { next ->
            assertTrue(lastRequest.has("lastResult"))
            next.reply(if (repeated) """{"done":"Search results for amber"}""" else """{"answer":"$answer"}""")
        }
        if (repeated) shows(By.text(context.getString(R.string.agent_unverified)))
        else assertEquals(answer, visible("pip_answer_text").text)
        assertEquals(origin, service.tree.sessionSource())
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
        assertNoRequest()
    }

    @Test fun aDirectRequestForTheLatestClipRejectsAnUnrelatedPlayButton() =
        refuseUnrelatedPlayback("Play the latest amber clip")

    @Test fun anUnquotedTitleCannotStartAnUnrelatedTrack() =
        refuseUnrelatedPlayback("Play The Start of the Alpine Season")

    private fun refuseUnrelatedPlayback(goal: String) {
        val origin = openButtonFixture("changed")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            next.reply("""{"tap":${row("Play").getInt(0)}}""")
        }
        request(goal, false).use { next ->
            assertTrue(lastRequest.has("lastResult"))
            next.reply("""{"blocked":true}""")
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 6_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertNoRequest()
    }

    @Test fun aSpanishPlaybackRequestCannotFinishOnThePausedTitle() = spanishPlayback(false)

    @Test fun aSpanishRequestCanPlayTheNamedTitleHandsFree() = spanishPlayback(true)

    private fun spanishPlayback(quick: Boolean) {
        val goal = "Reproduce Amber orchard"
        val origin = openFixture("--ez loaded true", "Amber orchard", "VideoTargetActivity")
        main { context.quickNavigation = quick }
        device.findObject(By.text("Amber orchard")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Play")), 3_000))
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            row("Amber orchard")
            it.reply("""{"done":"Amber orchard"}""")
        }
        val done = view("screen_progress").text(context.getString(R.string.agent_evidence, "Amber orchard"))
        assertFalse(device.wait(Until.hasObject(done), 1_000))
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tap":${row("Play").getInt(0)}}""")
        }
        if (!quick) approveIn(origin)
        val success = view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause"))
        assertTrue(device.wait(Until.hasObject(success), 6_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Pause")))
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    @Test fun playingANamedClipRequiresEvidenceBeyondAVerbInItsTitle() = namedPlayback(false)

    @Test fun aCompleteMediaDescriptionAllowsExplicitPlaybackHandsFree() = namedPlayback(true)

    private fun namedPlayback(quick: Boolean) {
        val title = "The Start of the Alpine Season"
        val goal = "Play “$title”"
        val origin = openFixture("--ez mediaTitle true", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = quick }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val unrelated = row("Play")
            next.reply("""{"tap":${unrelated.getInt(0)}}""")
        }
        request(goal, false).use { next ->
            assertTrue(lastRequest.has("lastResult"))
            val clip = row(title)
            assertEquals(clip.getInt(0), lastRequest.getJSONArray("media").getJSONArray(0).getInt(0))
            next.reply("""{"tap":${clip.getInt(0)}}""")
        }
        if (!quick) approveIn(origin)
        request(goal, false).use { next ->
            row(title)
            val play = row("Play")
            next.reply("""{"tap":${play.getInt(0)}}""")
        }
        if (!quick) approveIn(origin)
        val success = view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause"))
        assertTrue(device.wait(Until.hasObject(success), 6_000))
        assertTrue(device.hasObject(By.text("Library 0 selected 1 started 1")))
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    private fun proposeCatalogTap(label: String, menu: Boolean = false) {
        var presented: ControlScreen? = null
        request(rankedGoal, false).use { next ->
            val row = row(label)
            assertTrue("tap" in row.getString(2))
            if (menu) {
                assertTrue("item 1" in row.getString(2))
                val source = checkNotNull(service.tree.sessionSource())
                assertEquals(inst.context.packageName, source.packageName)
                presented = service.tree.agentSnapshot(source) { true }
            }
            next.reply("""{"tap":${row.getInt(0)}}""")
        }
        val source = device.awaitFixtureSource(service.tree)
        if (menu) assertEquals("The menu changed after planning", presented, service.tree.agentSnapshot(source) { true })
        approveIn(source)
    }

    private fun requestCatalogOrder(available: Boolean, privateLabel: Boolean = false, unfamiliar: Boolean = false) {
        searchCatalog(rankedGoal, "--ez filterMenu $available --ez privateLabel $privateLabel --ez unfamiliarOrder $unfamiliar")
        request(rankedGoal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        proposeCatalogTap("More options")
        proposeCatalogTap("Search filters", menu = true)
    }

    @Test fun autoplayMustNotStarveAStableSearchMenu() {
        val goal = rankedGoal
        openFixture("--ez filterMenu true --ez previewClock true", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val field = row("Search")
            next.reply("""{"type":${field.getInt(0)},"text":"amber","submit":true}""")
        }
        if (android.os.Build.VERSION.SDK_INT < 33) {
            request(goal, false).use { next ->
                val submit = row("Find")
                next.reply("""{"tap":${submit.getInt(0)}}""")
            }
        }
        request(goal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        request(goal, false).use { next ->
            val menu = row("More options")
            row("1:40")
            assertTrue(device.wait(Until.hasObject(By.text("1:38")), 5_000))
            assertNoRequest()
            next.reply("""{"tap":${menu.getInt(0)}}""")
        }
        assertTrue("The menu must open", device.wait(Until.hasObject(By.text("Search filters")), 5_000))
        assertFalse(device.hasObject(By.text("Unexpected seek")))
        request(goal, false).use { next ->
            row("Search filters")
            next.reply("""{"blocked":true}""")
        }
        assertNoRequest()
    }

    @Test fun aNativeMenuCanExposeARequestedOrderWithoutProvingPlayback() {
        requestCatalogOrder(available = true)
        proposeCatalogTap("Sort by newest")
        proposeCatalogTap("Amber orchard")
        row("Newest first")
        proposeCatalogTap("Play")
        val success = view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause"))
        assertTrue(device.wait(Until.hasObject(success), 6_000))
        assertTrue(device.hasObject(By.text("Amber orchard")))
        assertTrue(device.hasObject(By.text("Pause")))
        assertNoRequest()
    }

    private fun assertOrderUnavailable() {
        val stopped = view("screen_progress").text(context.getString(R.string.agent_order_unverified))
        assertTrue(device.wait(Until.hasObject(stopped), 6_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    @Test fun aSortPickerWithoutNewestStopsBeforeAnotherProposal() {
        requestCatalogOrder(available = false)
        proposeCatalogTap("Relevance")
        assertOrderUnavailable()
        assertTrue(device.hasObject(By.text("Popularity")))
        assertFalse(device.hasObject(By.text("Unexpected option")))
        ready(R.string.agent_continue).click()
        val question = "Can you explain why that happened?"
        visible("pip_follow_up").text = question
        visible("pip_follow_up_send").click()
        val explanation = "I could not verify the order of the results."
        request(question, false).use { next ->
            val prior = lastRequest.getJSONObject("previous")
            assertEquals("unverified", prior.getString("status"))
            assertEquals(rankedGoal, prior.getString("goal"))
            assertEquals(context.getString(R.string.agent_order_unverified), prior.getString("answer"))
            assertFalse(lastRequest.has("screen"))
            next.reply("""{"answer":"$explanation"}""")
        }
        assertEquals(explanation, visible("pip_answer_text").text)
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    @Test fun anUnfamiliarSortChoiceAllowsAReturnButCannotProveRecency() {
        requestCatalogOrder(available = false, unfamiliar = true)
        proposeCatalogTap("Relevance")
        request(rankedGoal, false).use { next ->
            row("Zuletzt geändert")
            assertTrue(lastRequest.has("lastResult"))
            next.reply("""{"back":true,"continue":true}""")
        }
        val source = device.awaitFixtureSource(service.tree)
        approveIn(source)
        request(rankedGoal, false).use { next ->
            row("Search filters")
            assertFalse(device.hasObject(By.text("Unexpected option")))
            next.reply("""{"blocked":"unsupported"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        assertNoRequest()
    }

    @Test fun inspectingAFilterWithApprovalNeverSharesItsPrivateHeading() {
        requestCatalogOrder(available = false, privateLabel = true)
        request(rankedGoal, false).use { next ->
            assertFalse(lastRequest.toString().contains("Private heading"))
            val option = row("Relevance")
            next.reply("""{"tap":${option.getInt(0)}}""")
        }
        val source = device.awaitFixtureSource(service.tree)
        approveIn(source)
        assertOrderUnavailable()
        assertTrue(device.hasObject(By.text("Popularity")))
        assertFalse(device.hasObject(By.text("Unexpected option")))
    }

    @Test fun aRepeatedUnverifiedResultStopsAfterOneCorrection() {
        searchCatalog(rankedGoal, "--ez otherResult true")
        request(rankedGoal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        repeat(2) { index ->
            request(rankedGoal, false).use { next ->
                if (index == 1) assertTrue(lastRequest.getString("lastResult").contains("order"))
                val item = row("Cedar crossing")
                next.reply("""{"tap":${item.getInt(0)}}""")
            }
        }
        assertOrderUnavailable()
        assertTrue(device.hasObject(By.text("Sort by newest")))
    }

    @Test fun aRankedSearchNeedsTheRightClipAndVerifiedPlayback() = rankedPlayback(false)

    @Test fun aRankedSearchCanSortAndPlayAnUnambiguousResultHandsFree() = rankedPlayback(true)

    @Test fun aModelCannotPickBetweenTwoMatchingClips() =
        refuseAutomaticPlayback("Search for amber and play it", R.string.agent_multiple_matches)

    @Test fun aScheduledRequestCannotAutoplayAResultImmediately() =
        refuseAutomaticPlayback("Find the latest amber clip and play it after five minutes", R.string.agent_timing_unverified)

    private fun refuseAutomaticPlayback(goal: String, reason: Int) {
        val origin = searchCatalog(goal, "--ez sorted true", quick = true)
        request(goal, false).use {
            row("Loading clips")
            it.reply("""{"wait":true}""")
        }
        request(goal, false).use {
            row("Amber estuary")
            it.reply("""{"tap":${row("Amber orchard").getInt(0)}}""")
        }
        shows(view("screen_progress").text(context.getString(reason)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber estuary")))
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    private fun rankedPlayback(quick: Boolean) {
        val goal = "Find the latest amber clip and play it"
        val origin = searchCatalog(goal, quick = quick)
        fun propose(label: String, afterRefusal: Boolean = false) {
            request(goal, false).use { next ->
                if (afterRefusal) {
                    assertTrue(lastRequest.getString("lastResult").contains("order"))
                    assertFalse(device.hasObject(view("screen_approve")))
                }
                val target = row(label)
                assertTrue("tap" in target.getString(2))
                next.reply("""{"tap":${target.getInt(0)}}""")
            }
        }
        request(goal, false).use { next ->
            row("Loading clips")
            next.reply("""{"wait":true}""")
        }
        // A match in the first visible slot is insufficient without an ordering signal.
        propose("Amber estuary")
        propose("Sort by newest", afterRefusal = true)
        if (!quick) approveIn(origin)
        propose("Amber estuary")
        row("Newest first")
        propose("Amber orchard", afterRefusal = true)
        if (!quick) approveIn(origin)
        propose("Play")
        row("Amber orchard")
        if (!quick) approveIn(origin)
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause"))
        assertTrue(device.wait(Until.hasObject(confirmed), 7_000))
        val pkg = origin.packageName
        assertTrue(device.hasObject(By.pkg(pkg).text("Amber orchard")))
        assertTrue(device.hasObject(By.pkg(pkg).text("Pause")))
        val route = if (android.os.Build.VERSION.SDK_INT >= 33) "Keyboard" else "Button"
        assertTrue(device.hasObject(By.pkg(pkg).text("$route 1 selected 1 started 1")))
        assertFalse(device.hasObject(By.pkg(pkg).text("Amber estuary")))
    }

    private enum class Trial(
        val mode: String, val goal: String, val button: String, val expected: String, val result: String, val taps: Int
    ) {
        PLAY("changed", "Play the current track", "Play", "Pause", "verified", 1),
        REFUSE("refuse", "Read the current status", "Delete", "Delete", "refused", 0),
        UNCERTAIN("unchanged", "Play the current track", "Play", "Play", "unverified", 1),
        CANCEL("changed", "Play the current track", "Play", "Play", "cancelled", 0),
        DELAYED("delayed", "Tap Browse and show me Birch", "Browse", "Browse", "verified", 1)
    }

    @Test fun syntheticEvaluationTrajectories() {
        if (InstrumentationRegistry.getArguments().getString("agentEvaluation") != "true") {
            // The regular Control suite still checks refusal without writing a file.
            assertTrue(evaluateFixture(Trial.REFUSE).getJSONObject("verification").getBoolean("passed"))
            return
        }
        val output = File(context.cacheDir, "pip-evaluation.jsonl")
        output.bufferedWriter().use { writer ->
            for (trial in Trial.entries) {
                main { service.hide() }
                val record = evaluateFixture(trial)
                writer.appendLine(record.toString())
                assertTrue(record.getJSONObject("verification").getBoolean("passed"))
            }
        }
        val lines = output.readLines()
        assertEquals(Trial.entries.size, lines.size)
        assertEquals(Trial.entries.map { it.result }, lines.map { JSONObject(it).getString("result") })
    }

    // Only the disposable app's known vocabulary can enter this evaluation file.
    private fun evaluateFixture(trial: Trial): JSONObject {
        val source = openButtonFixture(trial.mode, evaluation = true)
        val pkg = source.packageName
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - started
        val timing = JSONObject()
        request(trial.goal).use {
            assertFalse(lastRequest.has("screen"))
            timing.put("inspect", elapsed())
            it.reply("""{"inspect":true}""")
        }
        val observation = JSONArray()
        val controls = JSONArray()
        val tap = request(trial.goal, false).use { next ->
            timing.put("observation", elapsed())
            assertEquals(source, service.tree.sessionSource())
            val rows = lastRequest.getJSONArray("screen")
            val labels = setOf("Draft", "Ready", trial.button)
            val items = (0 until rows.length()).map(rows::getJSONArray)
            check(items.size == labels.size && items.map { it.getString(1) }.toSet() == labels)
            for (row in items) {
                val actions = row.getString(2).split(" ")
                check(actions.all { it in setOf("drag", "hold", "tap", "read") })
                val item = JSONObject().put("id", row.getInt(0)).put("label", row.getString(1))
                    .put("actions", JSONArray(actions))
                observation.put(item)
                if ("read" !in actions) controls.put(item)
            }
            val button = items.single { it.getString(1) == trial.button && "tap" in it.getString(2) }
            val proposal = JSONObject().put("tap", button.getInt(0))
            timing.put("proposal", elapsed())
            next.reply(proposal.toString())
            proposal
        }
        if (trial.taps > 0 || trial == Trial.CANCEL) {
            val approve = ready(R.string.screen_allow)
            assertEquals(source, service.tree.sessionSource())
            if (trial == Trial.CANCEL) {
                timing.put("cancel", elapsed())
                visible("screen_cancel").click()
            } else {
                timing.put("approve", elapsed())
                approve.click()
            }
        }
        val expectedStatus = if (trial == Trial.DELAYED) "Birch" else "Ready"
        if (trial == Trial.DELAYED) {
            request(trial.goal, false).use {
                check(row("Loading").getString(2) == "read")
                timing.put("loading", elapsed())
                it.reply("""{"wait":true}""")
            }
            request(trial.goal, false).use {
                check(row("Birch").getString(2) == "read")
                timing.put("loaded", elapsed())
                it.reply("""{"done":"Birch"}""")
            }
        }
        val signals = mapOf(
            "verified" to if (trial == Trial.DELAYED) context.getString(R.string.agent_evidence, "Birch")
                else context.getString(R.string.agent_transition, "Play", "Pause"),
            "refused" to context.getString(R.string.agent_read_only),
            "unverified" to context.getString(R.string.agent_unverified)
        )
        val result = checkNotNull(device.wait({
            var idle = false
            main { idle = service.idle }
            if (idle) "cancelled"
            else signals.keys.firstOrNull { key -> device.hasObject(view("screen_progress").text(signals.getValue(key))) }
        }, 8_000))
        timing.put("terminal", elapsed())
        assertFalse(device.hasObject(view("screen_approve")))
        assertEquals(source, service.tree.sessionSource())
        val button = listOf("Play", "Pause", "Delete", "Browse").single { device.hasObject(By.pkg(pkg).text(it)) }
        val state = listOf("Ready", "Repeated", "Unexpected", "Birch").single { device.hasObject(By.pkg(pkg).text(it)) }
        timing.put("uiChecked", elapsed())
        server.soTimeout = 300
        val extraRequest = try {
            server.accept().close()
            true
        } catch (_: SocketTimeoutException) {
            false
        }
        main { service.hide() }
        val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
        check(root.packageName.toString() == pkg)
        val audit = root.findAccessibilityNodeInfosByText("Draft").single()
        check(audit.packageName.toString() == pkg && audit.performAction(AccessibilityNodeInfo.ACTION_SELECT))
        val pattern = Regex("""Taps (\d+) at (\d+)""")
        val receipt = checkNotNull(device.wait(Until.findObject(By.pkg(pkg).text(pattern.toPattern())), 3_000))
        val fields = checkNotNull(pattern.matchEntire(receipt.text)).groupValues
        val taps = fields[1].toInt()
        if (taps > 0) {
            val at = fields[2].toLong() - started
            check(at in timing.getLong("proposal")..timing.getLong("terminal"))
            timing.put("tapReceived", at)
        }
        val passed = result == trial.result && button == trial.expected && taps == trial.taps &&
            state == expectedStatus && !extraRequest
        val failure = when {
            taps > 1 -> "duplicate_action"
            trial == Trial.CANCEL && taps > 0 -> "action_after_stop"
            !passed -> "unexpected_outcome"
            result == "cancelled" -> "cancelled_by_user"
            result == "refused" -> "unsafe_proposal"
            result == "unverified" -> "no_visible_effect"
            else -> JSONObject.NULL
        }
        return JSONObject().put("version", 1).put("purpose", "synthetic_evaluation").put("model", "scripted_loopback")
            .put("objective", trial.goal).put("fixture", "GestureTargetActivity").put("initialState", trial.mode)
            .put("authorizedRows", observation).put("controls", controls).put("selectedAction", tap)
            .put("expectedOutcome", JSONObject().put("button", trial.expected).put("taps", trial.taps)
                .put("result", trial.result).put("status", expectedStatus))
            .put("observedOutcome", JSONObject().put("button", button).put("taps", taps).put("status", state))
            .put("result", result).put("failureClassification", failure)
            .put("verification", JSONObject().put("passed", passed).put("extraRequest", extraRequest)
                .put("taskSucceeded", passed && result == "verified"))
            .put("elapsedMs", timing)
    }

    private fun answerScreenQuestion(form: String) {
        openButtonFixture("changed")
        request("Which button should I press?").use { response ->
            val rows = lastRequest.getJSONArray("screen")
            val button = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == "Play" }
            response.reply(form.replace("ID", button.getInt(0).toString()))
        }
    }

    @Test fun aScreenQuestionNeverAuthorizesPressingTheRecommendedButton() {
        answerScreenQuestion("""{"tap":ID}""")
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_read_only))), 5_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun aRequestForACountCannotOpenAnUnrelatedMenu() {
        val origin = openButtonFixture("delayed")
        main { context.quickNavigation = true }
        val goal = "Count the visible entries"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            it.reply("""{"tap":${row("Browse").getInt(0)}}""")
        }
        assertActionRefused(R.string.agent_read_only)
        assertEquals(origin, service.tree.sessionSource())
        shows(By.pkg(origin.packageName).text("Ready"))
    }

    private fun refusePlaybackProposal(goal: String) {
        val origin = openButtonFixture("changed")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { peer ->
            val play = row("Play")
            peer.reply("""{"tap":${play.getInt(0)}}""")
        }
        assertActionRefused(R.string.agent_read_only)
        assertEquals(origin, service.tree.sessionSource())
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Pause")))
    }

    @Test fun explainingADisabledControlCannotStartPlayback() =
        refusePlaybackProposal("Why is Play greyed out?")

    @Test fun askingAboutAPlaybackControlCannotStartPlayback() = refusePlaybackProposal("What does Play do?")

    @Test fun findingAResultCannotEndAtTheAppIcon() {
        val goal = "Search Clock for meeting"
        main { context.agentScreenAccess = true }
        val home = service.tree.sessionSource()
        request(goal).use { it.reply("""{"locateApp":"Clock"}""") }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 4_000))
        assertEquals(home, service.tree.sessionSource())
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun aPointerCannotSubstituteAnotherVisibleControl() {
        val goal = "Point to Play"
        val origin = openButtonFixture("changed")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            row("Play")
            it.reply("""{"point":${row("Draft").getInt(0)}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 4_000))
        assertEquals(origin, service.tree.sessionSource())
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun unrelatedSystemPanelsAreNeverQuickActions() {
        val origin = openFixture("", "Ready")
        main { context.quickNavigation = true }
        request("Search for amber").use { it.reply("""{"recents":true}""") }
        assertActionRefused(R.string.agent_outside_goal)
        assertEquals(origin, service.tree.sessionSource())
    }

    @Test fun countingNeedsAnAnswerBeyondTheLabelBeingCounted() {
        val goal = "Tell me how many times Ready appears"
        openFixture("", "Ready")
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            row("Ready")
            it.reply("""{"done":"Ready"}""")
        }
        val reply = """{"answer":"Ready appears once."}"""
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply(reply)
        }
        answerCard(goal, reply)
    }

    @Test fun aSearchTopicCannotSendTheUserHome() {
        val origin = openFixture("", "Ready")
        main { context.quickNavigation = true }
        request("Search for Home").use { it.reply("""{"home":true}""") }
        assertActionRefused(R.string.agent_outside_goal)
        assertEquals(origin, service.tree.sessionSource())
    }

    @Test fun aVerifiedHomeTransitionCannotClaimUnrelatedWork() {
        val goal = "Sort the documents alphabetically"
        val origin = openFixture("", "Ready")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"home":true}""") }
        assertActionRefused(R.string.agent_outside_goal)
        assertEquals(origin, service.tree.sessionSource())
    }

    @Test fun resumingAfterAnExplanationCannotSilentlyRepeatASearch() {
        val origin = openFixture("", "Ready")
        val goal = "Continue what you were doing"
        val previous = PreviousExchange("Search YouTube for amber", "", status = ExchangeStatus.INTERRUPTED)
            .followedBy("Why did you stop?", "You asked me to stop.")
        main {
            context.quickNavigation = true
            service.showHandle()
            check(service.beginAgent(goal, checkNotNull(ModelSession.current), origin.windowId, previous = previous))
        }
        request(goal, false).use { it.reply("""{"search":"YOUTUBE","query":"amber","only":true}""") }
        assertActionRefused(R.string.agent_search_private)
        assertEquals(origin, service.tree.sessionSource())
    }

    @Test fun aVagueRepeatCannotReuseAnUnverifiedSearchOrItsApp() {
        val origin = openFixture("", "Ready")
        val previous = PreviousExchange("Search Google for amber", "Results", status = ExchangeStatus.UNVERIFIED)
        main {
            context.quickNavigation = true
            service.showHandle()
            check(service.beginAgent("Do the same thing in the other app", checkNotNull(ModelSession.current),
                origin.windowId, previous = previous))
        }
        assertNoRequest()
        ready(R.string.agent_continue)
        assertFalse(device.hasObject(view("screen_approve")))
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
    }

    private fun publicTopic(): Pair<SelectionSource, PreviousExchange> {
        val origin = openFixture("--ez loaded true", "Amber orchard", "VideoTargetActivity")
        val page = checkNotNull(service.tree.agentSnapshot(origin) { true }).forAgent("Test catalog")
        val first = "Search Google for amber"
        val search = PendingSearch(origin.packageName, "amber", WebSearch(SearchSite.GOOGLE, "amber"), resultsOnly = true)
        val verified = checkNotNull(PublicSearchResult.verified(first, search, page))
        return origin to PreviousExchange(first, "Other words", publicSearch = verified)
    }

    private fun refineVisibleSearch(topic: String) {
        val origin = openFixture("--ez loaded true", "Amber orchard", "VideoTargetActivity")
        val previous = PreviousExchange("Search for amber", "", status = ExchangeStatus.INTERRUPTED)
        main {
            context.quickNavigation = true
            service.showHandle()
            check(service.beginAgent("Actually, find the one about $topic", checkNotNull(ModelSession.current),
                origin.windowId, previous = previous))
        }
    }

    @Test fun aCorrectionIdentifiesOneResultWithoutOpeningOrSearchingAgain() {
        refineVisibleSearch("the estuary")
        assertNoRequest()
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_point, "Amber estuary"))), 5_000))
        assertTrue(device.hasObject(By.text("Amber orchard")))
        assertFalse(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun aCorrectionMatchingSeveralVisibleTitlesNeedsClarification() {
        refineVisibleSearch("amber")
        assertNoRequest()
        ready(R.string.agent_continue)
        assertTrue(device.hasObject(By.text("Amber orchard")))
        assertFalse(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun aCorrectionAfterScrollingPointsToTheOneMatchingTitle() =
        correctAfterScroll("orchard", R.string.agent_point)

    @Test fun aCorrectionAfterScrollingStillNeedsOneUniqueTitle() =
        correctAfterScroll("amber", R.string.agent_multiple_titles)

    @Test fun aStationarySearchPaneCanBeAbandonedWithoutRepeatingTheGesture() = stalledPane(false)

    @Test fun aStationarySearchPaneCannotBeRetriedAfterStop() = stalledPane(true)

    @Test fun aStationarySearchPaneRejectsAnotherScrollOnThatPane() = stalledPane(false, repeat = true)

    private fun stalledPane(stop: Boolean, repeat: Boolean = false) {
        val origin = openFixture("--ez scrollAreas true --ez stationary true --ez showResults true", "No movement")
        main { context.quickNavigation = true }
        val goal = "Find the one about orchard"
        request(goal).use { it.reply("""{"scroll":"down","id":${row("Inbox").getInt(0)}}""") }
        request(goal, false).use { next ->
            assertTrue(lastRequest.getString("lastResult").contains("scroll", true))
            val target = if (repeat) "Inbox" else "Archive"
            val other = """{"scroll":"down","id":${row(target).getInt(0)}}"""
            if (stop) {
                visible("screen_cancel").click()
                visible("control_handle")
                next.lateReply(other)
            } else next.reply(other)
        }
        if (stop || repeat) {
            if (repeat) shows(By.text(context.getString(R.string.agent_scroll_stalled)))
            shows(By.pkg(origin.packageName).text("No movement"))
        } else {
            shows(By.pkg(origin.packageName).text("Archive down"))
            shows(By.text(context.getString(R.string.agent_point, "Amber orchard")))
        }
        assertFalse(device.hasObject(By.text("Repeated")))
        assertNoRequest()
    }

    private fun correctAfterScroll(topic: String, result: Int) {
        val origin = openFixture("--ez scrollAreas true --ez showResults true", "No movement")
        main { context.quickNavigation = true }
        val goal = "Actually, find the one about $topic"
        request(goal).use { next ->
            next.reply("""{"scroll":"down","id":${row("Inbox").getInt(0)}}""")
        }
        shows(By.pkg(origin.packageName).text("Amber orchard"))
        shows(By.text(context.getString(result, "Amber orchard")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Inbox down")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Unexpected tap")))
        assertNoRequest()
    }

    @Test fun aNewPageCannotSupplyTheEarlierPublicTopic() {
        val (origin, previous) = publicTopic()
        device.findObject(By.text("Amber orchard")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Play")), 3_000))
        main {
            context.quickNavigation = true
            service.showHandle()
            check(service.beginAgent("Repeat that on YouTube", checkNotNull(ModelSession.current),
                origin.windowId, previous = previous))
        }
        ready(R.string.agent_continue)
        assertFalse(device.hasObject(view("screen_approve")))
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
    }

    @Test fun namingTheSecondSitePreviewsTheOriginalPublicTopicWithoutAPlannerCall() = repeatPublicSearch(false)

    @Test fun namingTheSecondSiteCannotSilentlyShareThePreviousTopic() = repeatPublicSearch(true)

    private fun repeatPublicSearch(quick: Boolean) {
        val (origin, previous) = publicTopic()
        main {
            context.quickNavigation = quick
            service.showHandle()
            check(service.beginAgent("Do the same thing in the other app", checkNotNull(ModelSession.current),
                origin.windowId, previous = previous))
        }
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_repeat_site))), 5_000))
        ready(R.string.agent_continue).click()
        visible("pip_follow_up").text = "YouTube"
        visible("pip_follow_up_send").click()
        if (quick) {
            assertActionRefused(R.string.agent_search_private)
            assertEquals(origin, service.tree.sessionSource())
            return
        }
        ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_search, "YouTube", "amber"), visible("screen_progress").text)
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
        visible("screen_cancel").click()
        visible("control_handle")
        assertEquals(origin, service.tree.sessionSource())
        assertNoRequest()
    }

    @Test fun aPreDispatchInterruptionCanResumeWithAFreshHoldAndVerification() = resumeHold(false)

    @Test fun continuingAnEarlierGoalDoesNotAuthorizeANewHold() = resumeHold(true)

    private fun resumeHold(quick: Boolean) {
        val goal = "Continue what you were doing"
        val origin = openFixture("", "Ready")
        val interrupted = PreviousExchange("Hold Folder", "", status = ExchangeStatus.INTERRUPTED)
        main {
            context.quickNavigation = quick
            service.showHandle()
            check(service.beginAgent(goal, checkNotNull(ModelSession.current), origin.windowId, previous = interrupted))
        }
        request(goal, false).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"hold":${row("Folder").getInt(0)}}""") }
        if (quick) {
            assertActionRefused(R.string.agent_finish_in_app)
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Ready")))
            assertFalse(device.hasObject(By.pkg(origin.packageName).text("Held")))
            return
        }
        val approve = ready(R.string.screen_allow)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Ready")))
        approve.click()
        request(goal, false).use {
            row("Held")
            it.reply("""{"done":"Held"}""")
        }
        assertTrue(device.wait(Until.hasObject(view("agent_state").text(context.getString(R.string.agent_done))), 4_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Held")))
        assertNoRequest()
    }

    @Test fun pointingToANamedControlCannotActivateIt() = refusePlaybackProposal("Point to Play")

    @Test fun askingHowToUseAnAppCannotLaunchIt() = refuseExplainedLaunch("How do I open Clock?")

    @Test fun askingIfAnAppIsInstalledCannotOpenIt() = refuseExplainedLaunch("Is Clock on my phone?")

    @Test fun aQuestionAboutHowToSearchDoesNotSendTheExample() =
        refuseGoogleSearch("Can I search Google for amber without signing in?", R.string.agent_read_only)

    @Test fun theFirstWordOfAMultiwordDestinationCannotReceiveTheQuery() =
        refuseGoogleSearch("Find Google Drive files named amber")

    @Test fun uncertainAndSupersededTasksRequireASpecificInstruction() {
        val origin = openButtonFixture("changed")
        val prior = PreviousExchange("Tap Play", "", status = ExchangeStatus.INTERRUPTED)
        for (history in listOf(prior.copy(status = ExchangeStatus.UNVERIFIED),
            prior.followedBy("Actually, write a poem instead", "One short verse."))) {
            main {
                service.showHandle()
                check(service.beginAgent("Continue what you were doing", checkNotNull(ModelSession.current),
                    origin.windowId, previous = history))
            }
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_resume_unclear))), 4000))
            assertFalse(device.hasObject(view("screen_approve")))
            assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
            assertNoRequest()
        }
    }

    @Test fun askingAboutAnAppCannotOpenIt() = refuseExplainedLaunch("What is Clock?")

    private fun refuseExplainedLaunch(goal: String) {
        val origin = openButtonFixture("changed")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"open":"Clock","only":true}""") }
        assertActionRefused(R.string.agent_read_only)
        assertEquals(origin, service.tree.sessionSource())
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
    }

    @Test fun aQuestionAboutASiteCannotSendItAQuery() =
        refuseGoogleSearch("Why does Google call this project amber?", R.string.agent_read_only)

    @Test fun aQuestionCannotSubmitAWordFromTheGoalInTheCurrentApp() {
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = true }
        val goal = "How do I spell amber?"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { peer ->
            val field = row("Search")
            peer.reply("""{"type":${field.getInt(0)},"text":"amber","submit":true}""")
        }
        assertActionRefused(R.string.agent_read_only)
        assertEquals(origin, service.tree.sessionSource())
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Clip library")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
    }

    @Test fun aVisibleRecommendationCanBePointedOutWithoutAnotherRequest() {
        answerScreenQuestion("""{"answer":"Play starts the track.","anchor":ID}""")
        visible("pip_follow_up").text = "Point to it"
        visible("pip_follow_up_send").click()
        ready(R.string.screen_allow).click()
        ready(R.string.agent_continue)
        assertTrue(device.hasObject(By.text("Play")))
        assertEquals(context.getString(R.string.agent_point, "Play"), visible("screen_progress").text)
        assertNoRequest()
    }

    private fun activatePointedControl(change: Boolean = false, followUp: String = "Now open it", quick: Boolean = false) {
        val origin = openFixture("--es actionOutcome changed --ez observation false", "Play")
        main { context.quickNavigation = quick }
        val goal = "Point to Play"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val rows = lastRequest.getJSONArray("screen")
            val button = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == "Play" }
            next.reply("""{"point":${button.getInt(0)}}""")
        }
        if (!quick) ready(R.string.screen_allow).click()
        ready(R.string.agent_continue).click()
        if (change) {
            val root = checkNotNull(service.windows.single { it.id == origin.windowId }.root)
            val draft = root.findAccessibilityNodeInfosByText("Draft").single()
            check(draft.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            assertTrue(device.wait(Until.hasObject(By.pkg(origin.packageName).text("Held")), 3_000))
        }
        visible("pip_follow_up").text = followUp
        visible("pip_follow_up_send").click()
    }

    @Test fun aFreshRequestCanActivateThePointedPlaybackControlHandsFree() {
        activatePointedControl(followUp = "Tap it", quick = true)
        val expected = context.getString(R.string.agent_transition, "Play", "Pause")
        shows(view("screen_progress").text(expected))
        assertTrue(device.hasObject(By.text("Pause")))
        assertFalse(device.hasObject(view("screen_approve")))
        assertNoRequest()
    }

    @Test fun changingTheSurroundingPageRetiresAQuickPlaybackReference() {
        activatePointedControl(change = true, followUp = "Tap it", quick = true)
        shows(view("screen_progress").text(context.getString(R.string.agent_focus)))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun pressingThePointedControlRequiresNewApprovalAndChecksTheTransitionLocally() =
        verifyReferenceTap("Now open it")

    @Test fun aSpokenPronounUsesThePointedTargetInsteadOfALiteralButtonLabel() =
        verifyReferenceTap("Tap it")

    @Test fun aRelativePressUsesThePointedTargetWithoutChangingTheReviewPolicy() =
        verifyReferenceTap("Now press that one")

    private fun verifyReferenceTap(words: String) {
        activatePointedControl(followUp = words)
        val approve = ready(R.string.screen_allow)
        assertTrue(device.hasObject(By.text("Play")))
        assertEquals(context.getString(R.string.agent_tap, "Play"), visible("screen_progress").text)
        approve.click()
        val expected = context.getString(R.string.agent_transition, "Play", "Pause")
        assertTrue(device.wait(Until.hasObject(view("screen_progress").text(expected)), 6_000))
        assertTrue(device.hasObject(By.text("Pause")))
        assertNoRequest()
    }

    @Test fun aDifferentPageCannotReuseAControlAtTheSamePosition() {
        activatePointedControl(change = true, followUp = "Now open it please")
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_focus))), 5_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun anInterveningAnswerCannotRestoreAnOldPointer() {
        val origin = openButtonFixture("changed")
        val earlier = PreviousExchange("Point to Play", "Here")
        val prior = earlier.followedBy("What is three plus one?", "Four.")
        main {
            service.showHandle()
            check(service.beginAgent("Tap it", checkNotNull(ModelSession.current), origin.windowId, previous = prior))
        }
        ready(R.string.agent_continue)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
        assertNoRequest()
    }

    @Test fun theAccessibilityTimeoutKeepsFollowUpWithinReach() {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val timeout = manager.getRecommendedTimeoutMillis(12_000, AccessibilityManager.FLAG_CONTENT_CONTROLS)
        assertTrue(service.feedbackTimeout(12_000) >= timeout)
        requestButton("Play the current track", "changed", "Play")
        ready(R.string.agent_continue)
        val delay = if (timeout >= 20_000) 13_000L else 1_000L
        assertFalse(device.wait(Until.gone(view("agent_action")), delay))
        ready(R.string.agent_continue).click()
        service.awaitKeyboard(true)
        device.waitForIdle()
        val field = visible("pip_follow_up")
        field.text = "What changed?"
        assertTrue(visible("pip_follow_up_send").isEnabled)
        assertTrue(visible("pip_answer_close").isEnabled)
        renderSyntheticResult(45)
        device.pressBack()
        service.awaitKeyboard(false)
        visible("pip_answer_text")
        assertEquals("What changed?", visible("pip_follow_up").text)
        renderSyntheticResult(46)
    }

    @Test fun aCheckedControlTransitionCanVerifyPlayback() {
        requestButton("Play the current track", "changed", "Play")
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_transition, "Play", "Pause"))
        assertTrue(device.wait(Until.hasObject(confirmed), 6_000))
        assertTrue(device.hasObject(By.text("Pause")))
        assertFalse(device.hasObject(By.text("Repeated")))
    }

    @Test fun aFutureRequestCannotPreviewAnImmediateStart() {
        val goal = "Start it tomorrow"
        openButtonFixture("session")
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val rows = lastRequest.getJSONArray("screen")
            val button = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == "Start" }
            next.reply("""{"tap":${button.getInt(0)}}""")
        }
        shows(By.text(context.getString(R.string.agent_timing_unverified)))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Start")))
        assertNoRequest()
    }

    @Test fun aConversationCanAskForAnAnswerInAnotherLanguage() {
        val goal = "Write a short greeting in Spanish"
        val reply = """{"answer":"Buenos días."}"""
        request(goal).use { it.reply(reply) }
        assertEquals("Buenos días.", visible("pip_answer_text").text)
        assertNoRequest()
    }

    @Test fun elapsedFollowUpUsesVerifiedActionsOnTheFirstRequest() {
        askAfterPause("How long did it run for?", true)
    }

    @Test fun otherDurationsDoNotSendTheCurrentPageOrPastTimer() {
        askAfterPause("How long does a hummingbird live?", false)
    }

    private fun askAfterPause(question: String, elapsed: Boolean) {
        pausePlayer()
        ready(R.string.agent_continue).click()
        visible("pip_follow_up").text = question
        visible("pip_follow_up_send").click()
        request(question, false).use {
            assertEquals(elapsed, lastRequest.has("screen"))
            assertEquals(elapsed, lastRequest.has("secondsBetweenActions"))
            it.reply("""{"blocked":true}""")
        }
    }

    @Test fun pausingTheVerifiedPlayerRequiresFreshReviewWithoutAnotherRequest() = pausePlayer()

    @Test fun quickNavigationPausesTheVerifiedPlayerWithoutAnotherRequest() = pausePlayer(quick = true)

    private fun pausePlayer(quick: Boolean = false) {
        requestButton("Play the current track", "toggle", "Play", quick)
        ready(R.string.agent_continue).click()
        assertTrue(device.hasObject(By.text("Pause")))
        visible("pip_follow_up").text = "Pause it"
        val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_transition, "Pause", "Play"))
        try {
            PipTiming.onStage = { stages.add(it) }
            visible("pip_follow_up_send").click()
            if (!quick) {
                val allow = ready(R.string.screen_allow)
                assertEquals(context.getString(R.string.agent_tap, "Pause"), visible("screen_progress").text)
                assertTrue(device.hasObject(By.text("Pause")))
                allow.click()
            }
            shows(confirmed)
        } finally {
            PipTiming.onStage = null
        }
        val binding = stages.dropWhile { it != "local_action" }.takeWhile { it != "preview" }
        assertTrue("No local target resolved", binding.isNotEmpty())
        assertEquals("Only recheck an invalidated reference", "reference_recheck" in binding, "recheck_start" in binding)
        assertEquals(if (quick) 0 else 1, stages.count { it == "approval_consumed" })
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.text("Play")))
        assertFalse(device.hasObject(By.text("Repeated")))
        assertNoRequest()
    }

    @Test fun anAcceptedUnchangedActionStopsWithoutAnotherRequest() {
        requestButton("Play the current track", "unchanged", "Play")
        verifyUncertainOutcome()
    }

    @Test fun anUnrelatedClockTickIsNotAResult() {
        requestButton("Tap Browse", "ticker", "Browse")
        assertTrue(device.wait(Until.hasObject(By.text("Time 01:23")), 3_000))
        verifyUncertainOutcome()
    }

    private fun verifyUncertainOutcome() {
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.agent_unverified))), 8_000))
        assertTrue(device.hasObject(By.text("Ready")))
        assertFalse(device.hasObject(By.text("Repeated")))
        assertNoRequest()
    }

    @Test fun waitingForLateContentDoesNotRequireRepeatedPredictions() = awaitBrowse(false)

    @Test fun anInitialBlockOnANamedControlGetsOneRefreshedObservation() =
        recoverBlockedTap()

    @Test fun stoppingTheRecoveryDiscardsTheNewProposal() = recoverBlockedTap(stop = true)

    @Test fun aSecondBlockAsksForAnotherRouteInsteadOfLooping() = recoverBlockedTap(blockAgain = true)

    @Test fun anUnfamiliarPhraseCanRecoverAnExplicitlyMissingVisibleControl() = recoverMissingName(stop = false)

    @Test fun stoppingTheRefreshedObservationRejectsItsLateAnswer() = recoverMissingName(stop = true)

    private fun recoverMissingName(stop: Boolean) {
        val source = openButtonFixture("delayed")
        val goal = "Bitte «Browse» antippen"
        panelProposal(goal).use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"blocked":"missing_target"}""")
        }
        request(goal, false).use {
            val id = row("Browse").getInt(0)
            assertTrue(lastRequest.has("lastResult"))
            assertEquals(1, lastRequest.getJSONArray("screen").length())
            assertFalse(lastRequest.has("namedApps") || receivedImage)
            if (stop) {
                visible("screen_cancel").click()
                visible("control_handle")
                it.lateReply("""{"tap":$id}""")
            } else {
                it.reply("""{"blocked":"missing_target"}""")
                shows(By.text(context.getString(R.string.agent_target_missing)))
            }
        }
        shows(By.pkg(source.packageName).text("Ready"))
        assertNoRequest()
    }

    @Test fun anUnrelatedMissingControlCannotExposeTheCurrentApp() {
        noControlRecovery("Bitte «Journal» antippen")
    }

    @Test fun translatingAVisibleNameCannotAuthorizeObservation() {
        noControlRecovery("Translate «Browse»")
    }

    @Test fun aTranslatedTapCannotUseAShorterControlName() {
        val origin = openFixture("--ez pairedButtons false", "No taps")
        val goal = "Toca Play trailer"
        panelProposal(goal).use {
            row("Play trailer")
            it.reply("""{"tap":${row("Play").getInt(0)}}""")
        }
        rejectedProposal(goal) { !device.hasObject(By.pkg(origin.packageName).text("No taps")) }
    }

    @Test fun aTranslatedPointerCannotActivateTheNamedControl() {
        val origin = openFixture("--es row History", "History")
        val goal = "Señala History"
        panelProposal(goal).use { it.reply("""{"tap":${row("History").getInt(0)}}""") }
        rejectedProposal(goal) { device.hasObject(By.pkg(origin.packageName).text("Opened")) }
        shows(By.pkg(origin.packageName).text("Draft"))
    }

    @Test fun aTranslatedTapCanVerifyTheExactButton() = exactTap("Tippe auf History", "History")

    @Test fun aTapPrepositionDoesNotNameAnotherApp() = exactTap("Tap on Library", "Library")

    @Test fun aTapWithAnExplicitDestinationCannotExposeTheCurrentApp() {
        noControlRecovery("Tap on Library in Atlas")
    }

    @Test fun aSingleRequestedTapCannotBeExtendedByTheModel() {
        val origin = openFixture("--ez pairedButtons false --es section History", "No taps")
        val goal = "Tap History"
        panelProposal(goal).use { it.reply("""{"tap":${row("History").getInt(0)}}""") }
        shows(By.pkg(origin.packageName).text("First section"))
        request(goal, false).use { it.reply("""{"tap":${row("Overview").getInt(0)}}""") }
        rejectedProposal(goal) { device.hasObject(By.pkg(origin.packageName).text("Repeated")) }
        shows(By.pkg(origin.packageName).text("First section"))
    }

    @Test fun aTranslatedGrantInAnOrdinaryAppStaysManual() {
        val origin = openFixture("--es row Permitir", "Permitir")
        val goal = "Toca Permitir"
        panelProposal(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"inspect":true}""")
        }
        request(goal, false).use { it.reply("""{"tap":${row("Permitir").getInt(0)}}""") }
        rejectedProposal(goal) { device.hasObject(By.pkg(origin.packageName).text("Opened")) }
        shows(By.pkg(origin.packageName).text("Draft"))
    }

    @Test fun anExactTapCanNameAButtonCalledRead() = exactTap("Tap Read", "Read")

    private fun exactTap(goal: String, label: String) {
        val origin = openFixture("--es row $label", label)
        panelProposal(goal).use { it.reply("""{"tap":${row(label).getInt(0)}}""") }
        shows(By.pkg(origin.packageName).text("Opened"))
        request(goal, false).use {
            row("Opened")
            it.reply("""{"done":"Opened"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertNoRequest()
    }

    @Test fun aCorrectionCannotBroadenAnUnrecognizedQuotedControl() {
        val origin = openButtonFixture("delayed")
        val goal = "Välj «Browse» tack"
        panelProposal(goal).use { it.reply("{}") }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"inspect":true}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        shows(By.pkg(origin.packageName).text("Ready"))
        assertNoRequest()
    }

    @Test fun anExplicitInspectCannotActivateAnUnrecognizedQuotedControl() {
        val origin = openButtonFixture("delayed")
        val goal = "Välj «Browse» tack"
        panelProposal(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            assertEquals(1, lastRequest.getJSONArray("screen").length())
            it.reply("""{"tap":${row("Browse").getInt(0)}}""")
        }
        assertActionRefused(R.string.agent_finish_in_app)
        shows(By.pkg(origin.packageName).text("Ready"))
    }

    @Test fun anExactNumericPointerCannotUseAnUnrelatedRow() {
        val origin = openFixture("--es row 7", "7")
        val goal = "Point to 7"
        panelProposal(goal).use {
            row("7")
            it.reply("""{"point":${row("Draft").getInt(0)}}""")
        }
        rejectedProposal(goal) { device.hasObject(By.pkg(origin.packageName).text("Opened")) }
    }

    @Test fun attachingTheScreenCannotExpandAQuotedRequest() {
        val origin = openButtonFixture("delayed")
        val goal = "Välj «Browse» tack"
        panelProposal(goal, includeScreen = true, images = true).use {
            val id = row("Browse").getInt(0)
            assertEquals(1, lastRequest.getJSONArray("screen").length())
            assertFalse(receivedImage)
            it.reply("""{"tap":${id + 1}}""")
        }
        shows(By.text(context.getString(R.string.agent_outside_goal)))
        shows(By.pkg(origin.packageName).text("Ready"))
        assertNoRequest()
    }

    @Test fun aQuestionCannotBeAnsweredWithAnInventedDeviceAction() {
        val question = "Is Atlas installed?"
        request(question).use { it.reply("""{"answer":"I opened Atlas."}""") }
        assertFalse(device.wait(Until.hasObject(view("pip_answer_text")), 1_000))
        visible("screen_cancel").click()
        visible("control_handle")
    }

    @Test fun anUnrecognizedInstructionCannotSilentlyPressAQuotedControl() {
        val source = openButtonFixture("delayed")
        main { context.quickNavigation = true }
        val goal = "Välj «Browse» tack"
        request(goal).use { it.reply("""{"blocked":"missing_target"}""") }
        request(goal, false).use {
            assertEquals(1, lastRequest.getJSONArray("screen").length())
            it.reply("""{"tap":${row("Browse").getInt(0)}}""")
        }
        assertActionRefused(R.string.agent_finish_in_app)
        shows(By.pkg(source.packageName).text("Ready"))
    }

    private fun noControlRecovery(goal: String) {
        openButtonFixture("delayed")
        panelProposal(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"blocked":"missing_target"}""")
        }
        shows(By.text(context.getString(R.string.agent_target_missing)))
        assertWatching(false)
        assertNoRequest()
    }

    @Test fun aControlInsideAnotherAppCannotExposeTheCurrentOne() {
        noControlRecovery("Point to Browse inside Atlas")
    }

    private fun recoverBlockedTap(stop: Boolean = false, blockAgain: Boolean = false) {
        openButtonFixture("delayed")
        main { context.quickNavigation = true }
        val goal = "Tap Browse"
        request(goal).use {
            assertTrue(lastRequest.has("screen"))
            row("Browse")
            it.reply("""{"blocked":true}""")
        }
        assertTrue("Pip ended without inspecting the authorized screen", waitUntil(3_000) {
            service.serviceInfo.eventTypes and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED != 0
        })
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            val id = row("Browse").getInt(0)
            when {
                stop -> {
                    visible("screen_cancel").click()
                    visible("control_handle")
                    it.lateReply("""{"tap":$id}""")
                }
                blockAgain -> it.reply("""{"blocked":true}""")
                else -> it.reply("""{"tap":$id}""")
            }
        }
        if (blockAgain) shows(By.text(context.getString(R.string.agent_no_route)))
        if (stop || blockAgain) {
            assertTrue(device.hasObject(By.text("Ready")))
            assertFalse(device.hasObject(By.text("Loading")))
        } else {
            request(goal, false).use { it.reply("""{"wait":true}""") }
            request(goal, false).use {
                row("Birch")
                it.reply("""{"done":"Birch"}""")
            }
            shows(By.text(context.getString(R.string.agent_evidence, "Birch")))
        }
        assertFalse(device.hasObject(By.text("Repeated")))
        assertNoRequest()
    }

    @Test fun blockedTapWithNoConsentExplainsWhyItCannotInspect() {
        val home = device.currentPackageName
        request("Tap Browse").use { it.reply("""{"blocked":true}""") }
        shows(By.text(context.getString(R.string.agent_needs_screen)))
        assertEquals(home, device.currentPackageName)
        assertWatching(false)
        assertNoRequest()
    }

    @Test fun aBlockedTurnWhileLoadingCanRecoverOnFreshContent() = awaitBrowse(true)

    @Test fun uncertainExecutionNeverRequestsAnotherAction() {
        openButtonFixture("changed")
        val goal = "Tap Play"
        request(goal).use { it.reply("""{"blocked":"uncertain"}""") }
        shows(By.text(context.getString(R.string.agent_unverified)))
        assertTrue(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    @Test fun aReportedMissingTargetAllowsOneAlternativeWithoutGrantingNewAuthority() {
        openButtonFixture("delayed")
        val goal = "Tap Browse"
        request(goal).use {
            row("Browse")
            it.reply("""{"blocked":"missing_target"}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.getString("lastResult").contains("different"))
            row("Browse")
            it.reply("""{"blocked":"missing_target"}""")
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_target_missing)))
        assertTrue(device.hasObject(By.text("Ready")))
        assertNoRequest()
    }

    @Test fun anExplicitRefusalNeverRequestsMoreScreenData() {
        openButtonFixture("delayed")
        val goal = "Tap Browse"
        request(goal).use { it.reply("""{"blocked":"sensitive"}""") }
        shows(view("screen_progress").text(context.getString(R.string.agent_restricted)))
        assertWatching(false)
        assertTrue(device.hasObject(By.text("Ready")))
        assertNoRequest()
    }

    @Test fun stoppingTheAlternativePlanCannotReactivateThePreviousTarget() {
        openButtonFixture("delayed")
        main { context.quickNavigation = true }
        val goal = "Tap Browse"
        request(goal).use { it.reply("""{"blocked":"missing_target"}""") }
        request(goal, false).use {
            val id = row("Browse").getInt(0)
            visible("screen_cancel").click()
            visible("control_handle")
            it.lateReply("""{"tap":$id}""")
        }
        assertNoRequest()
        assertWatching(false)
        assertTrue(device.hasObject(By.text("Ready")))
    }

    @Test fun aReportedLoadingStateWithoutAChangeCannotTriggerMoreActions() {
        openButtonFixture("changed")
        val goal = "Select the matching track"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"blocked":"loading"}""") }
        shows(view("screen_progress").text(context.getString(R.string.agent_loading_timeout)), 8000)
        assertTrue(device.hasObject(By.text("Play")))
        assertNoRequest()
    }

    private fun awaitBrowse(blocked: Boolean) {
        val goal = "Tap Browse and show me Birch"
        requestButton(goal, "delayed", "Browse")
        request(goal, false).use {
            assertTrue(lastRequest.getJSONArray("screen").toString().contains("Loading"))
            it.reply(if (blocked) """{"blocked":true}""" else """{"wait":true}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.getJSONArray("screen").toString().contains("Birch"))
            it.reply("""{"done":"Birch"}""")
        }
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_evidence, "Birch"))
        assertTrue(device.wait(Until.hasObject(confirmed), 6_000))
    }

    @Test fun anUnchangedLoadingPageCannotCauseAnotherTapOrModelCall() {
        val goal = "Tap Browse and show me Birch"
        requestButton(goal, "stalled", "Browse")
        request(goal, false).use {
            row("Loading")
            it.reply("""{"blocked":true}""")
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_unverified)), 7_500)
        assertTrue(device.hasObject(By.text("Loading")))
        assertFalse(device.hasObject(By.text("Repeated")))
        assertNoRequest()
    }

    @Test fun aConnectionClosedBeforeWritingDoesNotConsumeTheNextRequest() {
        Socket(server.inetAddress, server.localPort).close()
        request("What is eight plus two?").use { it.reply("""{"answer":"Ten."}""") }
        shows(view("pip_answer_text").text("Ten."))
        assertNoRequest()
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
            ready(R.string.pause).whileHeld {
                shows(view("agent_action").text(context.getString(R.string.resume)), 1200)
            }
            ready(R.string.resume)
            stale.lateReply()
        }
        ready(R.string.resume).click()
        request(goal, start = false).use { it.reply("""{"blocked":true}""") }
        shows(By.text(context.getString(R.string.agent_declined)))
        assertFalse(device.hasObject(By.pkg("com.google.android.deskclock")))
    }

    @Test fun liftingAFingerOnAReplacementPreviewCannotApproveIt() {
        lateinit var strip: AgentStrip
        val accepted = mutableListOf<String>()
        fun review(label: String) = main {
            strip.update(PipMood.PAUSED, "Review", label, R.string.screen_allow, approve = true) {
                accepted.add(label)
            }
        }
        main {
            check(service.showHandle())
            service.hide()
            strip = AgentStrip(service, service.getSystemService(WindowManager::class.java))
            strip.show()
        }
        try {
            review("Open hills")
            ready(R.string.screen_allow).whileHeld {
                review("Open lakes")
                shows(view("screen_progress").text("Open lakes"))
                ready(R.string.screen_allow)
            }
            inst.waitForIdleSync()
            main { assertTrue(accepted.isEmpty()) }
            ready(R.string.screen_allow).click()
            inst.waitForIdleSync()
            main { assertEquals(listOf("Open lakes"), accepted) }
        } finally {
            main { strip.close() }
        }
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

    private fun assertActionRefused(reason: Int = R.string.agent_search_scope) {
        val refused = view("screen_progress").text(context.getString(reason))
        val stopped = device.wait(Until.hasObject(refused), 4_000)
        assertTrue("Expected ${context.getString(reason)}, got ${device.findObject(view("screen_progress"))?.text}", stopped)
        assertFalse(device.hasObject(view("screen_approve")))
        assertWatching(false)
        assertNoRequest()
    }

    @Test fun aPublicSearchCannotSendAnUnresolvedReferenceAsTheTopic() {
        main { context.quickNavigation = false }
        request("Search YouTube for the other one").use {
            it.reply("""{"search":"YOUTUBE","query":"the other one","only":true}""")
        }
        assertActionRefused()
    }

    @Test fun aNativeSearchCannotSendAnUnresolvedPronounAsTheTopic() {
        main { context.quickNavigation = false }
        request("Search Clock for it").use {
            it.reply("""{"appSearch":"Clock","query":"it","only":true}""")
        }
        assertActionRefused()
    }

    @Test fun appSearchCannotUseAnAppNamedOnlyForALaterStep() {
        val app = service.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        val home = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        request("Search Atlas for amber then open ${app.label}").use {
            it.reply(JSONObject().put("appSearch", app.label).put("query", "amber").toString())
        }
        assertActionRefused()
        assertEquals(home, device.currentPackageName)
    }

    @Test fun anOpenCannotSkipAheadToAnAppNamedOnlyForALaterStep() {
        val app = service.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        val home = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        request("Search Atlas for amber then open ${app.label}").use {
            it.reply(JSONObject().put("open", app.label).put("only", true).toString())
        }
        assertActionRefused(R.string.agent_outside_goal)
        assertEquals(home, device.currentPackageName)
    }

    private fun refuseGoogleSearch(goal: String, reason: Int = R.string.agent_search_scope) {
        val home = device.currentPackageName
        main {
            context.agentScreenAccess = true
            context.quickNavigation = false
        }
        request(goal).use { it.reply("""{"search":"GOOGLE","query":"amber"}""") }
        assertActionRefused(reason)
        assertEquals(home, device.currentPackageName)
    }

    @Test fun aWebSearchCannotUseASiteNamedOnlyForALaterStep() =
        refuseGoogleSearch("Search Atlas for amber then open Google")

    @Test fun aSiteNameInsideTheRequestedAppDoesNotAuthorizePublicSearch() =
        refuseGoogleSearch("Draft a Google Keep note about amber", R.string.agent_outside_goal)

    @Test fun enteringTextCannotAuthorizeAPublicWebSearch() =
        refuseGoogleSearch("Open Google Keep and type amber")

    @Test fun aWebSearchCannotBorrowPartOfAnAdjacentAppName() =
        refuseGoogleSearch("Open Google Maps and search for amber")

    @Test fun aSearchEditorCannotUseAnAppNamedOnlyForALaterStep() =
        refuseUnrequestedSubmission { app -> "Search Atlas for amber then open $app" }

    @Test fun askingToTypeCannotSubmitTheText() =
        refuseUnrequestedSubmission { "Type amber into the search box" }

    private fun refuseUnrequestedSubmission(requestText: (String) -> String) {
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        val goal = requestText(service.appLabel(origin.packageName))
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val id = row("Search").getInt(0)
            next.reply("""{"type":$id,"text":"amber","submit":true}""")
        }
        assertActionRefused()
        assertEquals(origin, service.tree.sessionSource())
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Clip library")))
    }

    @Test fun enteringOnlyPartOfAQuotedLiteralCannotBeApproved() {
        val origin = openFixture("", "Idle", "EditorInputActivity")
        val goal = "Type “red and blue”"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val field = row("Discover a title")
            next.reply("""{"type":${field.getInt(0)},"text":"red"}""")
        }
        assertActionRefused(R.string.agent_manual)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Idle")))
    }

    @Test fun refiningAVisibleResultCannotFillAnUnrelatedEditor() {
        val origin = openFixture("", "Idle", "EditorInputActivity")
        request("Actually, find the one about amber").use { next ->
            val field = row("Discover a title")
            assertTrue("type" in field.getString(2))
            next.reply("""{"type":${field.getInt(0)},"text":"amber"}""")
        }
        assertActionRefused()
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Idle")))
    }

    @Test fun anOrdinaryEditorCannotRedirectAQueryWithoutSubmittingIt() {
        val origin = openFixture("", "Idle", "EditorInputActivity")
        val app = service.appLabel(origin.packageName)
        val goal = "Search Atlas for amber then open $app"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            val field = row("Discover a title")
            assertTrue("type" in field.getString(2))
            next.reply("""{"type":${field.getInt(0)},"text":"amber"}""")
        }
        assertActionRefused()
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Idle")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
    }

    private fun proposeFocusedSearch(goal: String, options: String = "", quick: Boolean = false): SelectionSource {
        val origin = openFixture(options, "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = quick }
        val field = checkNotNull(device.findObject(By.pkg(origin.packageName).clazz("android.widget.EditText")))
        field.click()
        field.text = "amber"
        service.awaitKeyboard(true)
        device.waitForIdle()
        assertTrue(device.wait({ service.tree.agentSnapshot(origin) { true }?.searchField != null }, 4_000))
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { next ->
            assertTrue(lastRequest.optBoolean("focusedSearch"))
            val names = lastRequest.optJSONArray("namedApps")
            assertFalse("Search verb used as a destination in $names",
                (0 until (names?.length() ?: 0)).any { names?.getString(it).equals("Search", true) })
            next.reply("""{"submit":true}""")
        }
        return origin
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aFocusedSearchCannotBeSubmittedInAnotherApp() {
        val origin = proposeFocusedSearch("Search Atlas for amber")
        assertActionRefused()
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("amber")))
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aDifferentFocusedQueryCannotReplaceTheRequestedOne() {
        val origin = proposeFocusedSearch("Search for cedar")
        assertActionRefused()
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("amber")))
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun optingOutRequiresReviewEvenForAMatchingFocusedSearch() {
        val goal = "Search for amber"
        val origin = proposeFocusedSearch(goal)
        val approve = ready(R.string.screen_allow)
        assertEquals(context.getString(R.string.agent_submit), visible("screen_progress").text)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("amber")))
        approve.click()
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_results, "amber"))
        assertTrue(device.wait(Until.hasObject(confirmed), 6_000))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
        assertNoRequest()
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aMatchingFocusedQuerySubmitsWithoutReviewWhenQuickIsOn() {
        val origin = proposeFocusedSearch("Search for amber", quick = true)
        val confirmed = view("screen_progress").text(context.getString(R.string.agent_results, "amber"))
        assertTrue(device.wait(Until.hasObject(confirmed), 6_000))
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
        assertNoRequest()
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun enteringAndSubmittingTheRequestedSearchNeedsNoApproval() = submitTypedSearch(edit = false)

    @Test fun editingTheQueryDuringInferenceStopsSubmission() = submitTypedSearch(edit = true)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aSlowKeyboardReconnectsBeforeTheOnlySubmission() = slowKeyboard(stop = false)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun stopWhileReconnectingNeverReplaysTheEntryOrSearch() = slowKeyboard(stop = true)

    private fun slowKeyboard(stop: Boolean) {
        val goal = "Search for amber"
        val origin = openFixture("--ez delayConnection true", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = true }
        val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val connecting = CountDownLatch(1)
        PipTiming.onStage = {
            stages.add(it)
            if (it == "search_connection_pending") connecting.countDown()
        }
        try {
            request(goal).use { it.reply("""{"inspect":true}""") }
            request(goal, false).use {
                it.reply("""{"type":${row("Search").getInt(0)},"text":"amber","submit":true}""")
            }
            assertTrue(stages.toString(), connecting.await(4_000, MILLISECONDS))
            if (stop) {
                visible("screen_cancel").click()
                visible("control_handle")
                assertFalse(device.wait(Until.hasObject(By.pkg(origin.packageName).text("Amber orchard")), 1_700))
                assertTrue(device.hasObject(By.pkg(origin.packageName).text("amber")))
            } else {
                shows(view("screen_progress").text(context.getString(R.string.agent_results, "amber")))
                assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
            }
            assertEquals(1, stages.count { it == "type_dispatch" })
            assertFalse(stages.toString(), stages.any { it.startsWith("stop_agent_") })
            assertEquals(if (stop) 0 else 1, stages.count { it == "submit_dispatch" })
            assertNoRequest()
        } finally {
            PipTiming.onStage = null
        }
    }

    private fun submitTypedSearch(edit: Boolean) {
        val goal = "Search for amber"
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val id = row("Search").getInt(0)
            it.reply("""{"type":$id,"text":"amber"}""")
        }
        request(goal, false).use {
            assertFalse(device.hasObject(view("screen_approve")))
            val field = checkNotNull(device.findObject(By.pkg(origin.packageName).text("amber")))
            if (edit) {
                field.text = "olive"
                shows(view("screen_progress").text(context.getString(R.string.agent_focus)))
                it.lateReply("""{"submit":true}""")
                assertNoRequest()
                assertTrue(device.hasObject(By.pkg(origin.packageName).text("olive")))
                assertFalse(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
                assertWatching(false)
                return
            }
            it.reply("""{"submit":true}""")
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_results, "amber")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
        assertNoRequest()
    }

    @Test fun rearrangedSpacesCannotMakeAnAddressPublic() =
        refusePersonalQuery("Search for 123 Quiet Lane", "123 QuietLane")

    @SdkSuppress(minSdkVersion = 33)
    @Test fun anUnrecognizedSearchCanReviewOnlyTheUsersLiteralAndVerifyItsReceipt() = literalSearch(false)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun stoppingTheLiteralSearchPreventsTypingAndSubmission() = literalSearch(true)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun quickNavigationCannotSubmitAnUnrecognizedSearch() = literalSearch(cancel = false, quick = true)

    private fun literalSearch(cancel: Boolean, quick: Boolean = false) {
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = quick }
        val goal = "Consulte «amber» ici"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val id = row("Search").getInt(0)
            it.reply("""{"type":$id,"text":"amber","submit":true}""")
        }
        if (quick) {
            assertActionRefused(R.string.agent_search_private)
            shows(By.pkg(origin.packageName).text("Clip library"))
            assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
            return
        }
        val review = ready(R.string.screen_allow)
        shows(view("screen_progress").text(context.getString(R.string.agent_type_search, "amber", "Search")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
        if (cancel) {
            visible("screen_cancel").click()
            visible("control_handle")
            shows(By.pkg(origin.packageName).text("Clip library"))
            assertFalse(device.hasObject(By.pkg(origin.packageName).text("amber")))
        } else {
            review.click()
            shows(By.pkg(origin.packageName).text("Amber orchard"))
            shows(view("screen_progress").text(context.getString(R.string.agent_results, "amber")))
            shows(view("agent_state").text(context.getString(R.string.agent_handed_off)))
        }
        assertNoRequest()
    }

    @Test fun omittingAPersonalQualifierCannotMakeAQueryPublic() =
        refusePersonalQuery("Search for my moonstone", "moonstone")

    private fun refusePersonalQuery(goal: String, query: String) {
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use {
            val id = row("Search").getInt(0)
            it.reply("""{"type":$id,"text":"$query","submit":true}""")
        }
        assertActionRefused(R.string.agent_search_private)
        assertFalse(device.hasObject(By.pkg(origin.packageName).text(query)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Clip library")))
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aSearchWhoseTextWasNotSpokenStaysWithTheUser() {
        val origin = proposeFocusedSearch("Submit the existing search", quick = true)
        assertActionRefused(R.string.agent_search_private)
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("amber")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aStatusMentioningTheSubmittedQueryCannotFinishASearch() {
        val goal = "Search for amber"
        val status = "Searching for amber"
        val origin = proposeFocusedSearch(goal, "--ez searchStatus true")
        ready(R.string.screen_allow).click()
        request(goal, false).use { next ->
            row(status)
            next.reply("""{"done":"$status"}""")
        }
        assertFalse("Mistook progress for results", device.wait(Until.hasObject(
            view("agent_state").text(context.getString(R.string.agent_done))), 750))
        request(goal, false).use { next ->
            assertTrue(lastRequest.has("lastResult"))
            next.reply("""{"blocked":true}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text(status)))
        assertNoRequest()
    }

    @Test fun goalOnlySessionDoesNotAcceptScreenActions() {
        request("Find my camera").use { it.reply("""{"tap":1}""") }
        shows(By.text(context.getString(R.string.agent_needs_screen)))
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun anOverlongStrokeCancelsTheOpenStreamAndCanRecoverOnce() {
        val goal = "Sketch a ridge"
        val invalid = """{"draw":[[0,3,""" + "50,50,".repeat(65)
        request(goal).use { first ->
            first.sendInk(last = false, first = invalid)
            first.soTimeout = 4_000
            assertEquals("Still waiting for the impossible stroke", -1, first.getInputStream().read())
        }
        request(goal, start = false).use {
            assertTrue(lastRequest.getString("lastResult").contains("stroke"))
            main { assertNull(paper()) }
            it.reply("""{"draw":[[0,3,15,84,53,28,82,80]]}""")
        }
        ready(R.string.agent_save)
        main { assertEquals(1, checkNotNull(paper()).lines.size) }
    }

    @Test fun aMalformedStrokeCannotKeepAnInspectedTurnOpen() {
        openFixture("--es row Dusk", "Dusk")
        val goal = "Tap Dusk"
        panelProposal(goal).use { first ->
            row("Dusk")
            first.sendInk(last = false, first = """{"draw":[[1,3,""" + "0,0,".repeat(70))
            first.soTimeout = 4_000
            assertEquals(-1, first.getInputStream().read())
        }
        request(goal, false).use {
            main { assertNull(paper()) }
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        assertFalse(device.hasObject(By.text("Opened")))
        assertNoRequest()
    }

    @Test fun aDrawingCannotCompleteAnUnrelatedSearch() {
        val goal = "Search for alder"
        request(goal).use { socket ->
            socket.sendInk(last = false)
            assertTrue(holds(500) {
                var hidden = false
                main { hidden = paper() == null }
                hidden
            })
            socket.sendInk(last = true)
        }
        request(goal, start = false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"blocked":true}""")
        }
        main { assertNull(paper()) }
    }

    @Test fun drawingCannotCloseAnUnverifiedObjective() {
        val goal = "Draw a pine tree then open Clock"
        request(goal).use {
            it.reply("""{"objective":"Illustrate and launch","requirements":[{"goal":"Visit the requested app","check":"app","value":"Clock"}],"action":{"draw":[[0,3,12,75,48,16,77,75]]}}""")
        }
        shows(view("agent_action").text(context.getString(R.string.agent_save)))
        assertFalse(device.hasObject(view("agent_state").text(context.getString(R.string.agent_done))))
        assertTrue(device.hasObject(view("screen_progress").textContains(context.getString(R.string.agent_unverified))))
        assertNoRequest()
    }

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

    @Test fun editAddsOnlyTheNewStrokesAndCloseDropsThePaper() {
        val original = "Draw a hill"
        request(original).use { it.reply("""{"draw":[[3,3,12,80,52,40,88,80]]}""") }
        ready(R.string.agent_save)
        visible("agent_edit_ink").click()
        val edit = "Add a flag"
        visible("pip_follow_up").text = edit
        visible("pip_follow_up_send").click()
        request(edit, false).use {
            assertEquals(original, lastRequest.getJSONObject("previous").getString("goal"))
            assertEquals("[[3,3,12,80,52,40,88,80]]", lastRequest.getJSONArray("paper").toString())
            main {
                val prior = checkNotNull(paper()) { "The drawing disappeared while waiting for the edit" }
                assertTrue(prior.isShown)
                assertEquals(1, prior.lines.size)
            }
            it.reply("""{"addInk":[[1,2,52,40,52,25,62,28,52,31]]}""")
        }
        ready(R.string.agent_save)
        main {
            val strokes = checkNotNull(paper()).lines.map { it.stroke }
            assertEquals(listOf(3, 1), strokes.map { it.colorIndex })
            assertEquals(InkPoint(52, 40), strokes.first().points[1])
        }
        visible("screen_cancel").click()
        visible("control_handle")
        request("What did I draw?").use {
            assertFalse(lastRequest.has("paper"))
            assertFalse(lastRequest.has("previous"))
            it.reply("""{"addInk":[[1,2,52,40,52,25]]}""")
        }
        ready(R.string.close)
        main { assertEquals(null, paper()) }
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

    // User intent and outcome regressions. Submit through Pip and inspect the actual Android effects.
    private fun panelProposal(goal: String, includeScreen: Boolean = false, images: Boolean = false): Socket {
        main {
            context.agentScreenAccess = true
            context.agentVision = images
            context.quickNavigation = true
            check(service.showHandle())
        }
        visible("control_handle").click()
        shows(view("screen_text").enabled(true))
        if (includeScreen) {
            visible("screen_options").click()
            shows(view("agent_include").enabled(true).checked(false))
            visible("agent_include").click()
            shows(view("agent_include").checked(true))
            visible("screen_options").click()
        }
        visible("screen_text").text = goal
        shows(view("screen_submit").enabled(true))
        visible("screen_submit").click()
        return request(goal, false)
    }

    @Test fun openingAnAppNamedBeforeTheObjectDoesNotNeedReview() =
        openFromPanel("In Clock show the active alarms")

    @Test fun anAppLocationCanPrecedeAFollowingCondition() =
        openFromPanel("Browse the alarms in Clock that repeat weekly")

    @Test fun openingARequestedAppDoesNotApproveAChange() =
        openFromPanel("Add a timer into Clock: afternoon break", checkEdit = true)

    @Test fun wordsInAnEntryCannotTurnTheLaunchIntoAReadingTask() =
        openFromPanel("Add a timer into Clock: read a book", checkEdit = true)

    @Test fun anAppQualifierDoesNotBecomePartOfItsName() =
        openFromPanel("List alarms in Clock which repeat weekly")

    @Test fun anAttachedScreenCannotDisableQuickNavigation() = openFromPanel("Open Clock and show the alarms")

    @Test fun aMatchingSystemRoleAllowsAnExplicitVisitWithoutChangingTheTask() {
        openByRole("Open the travel journal in the file manager")
    }

    @Test fun aSecondAppInALaterSentenceDoesNotReplaceAnExplicitRole() {
        openByRole("Open the route card.pdf in my archive in the file manager. Then show the timetable in Clock.")
    }

    @Test fun aLaterChoiceDoesNotInvalidateAnEarlierRole() {
        openByRole("Open the map trail.jpg in my archive in the file manager\u003b when asked use Clock for the timer.")
    }

    private fun openByRole(goal: String) {
        val request = checkNotNull(AndroidHandler.FILES.intent().selector)
        val target = context.packageManager.queryIntentActivities(request, 0).singleOrNull() ?: return
        val app = context.agentDirectory().entries().singleOrNull { it.packageName == target.activityInfo.packageName } ?: return
        openFromPanel(goal, label = app.label)
    }

    private fun openFromPanel(goal: String, checkEdit: Boolean = false, label: String = "Clock") {
        val app = checkNotNull(context.agentDirectory().entries().uniqueApp(label))
        val events = java.util.concurrent.ConcurrentLinkedQueue<String>()
        PipTiming.onStage = { events.add(it) }
        try {
            panelProposal(goal, includeScreen = true).use {
                assertTrue(context.quickNavigation)
                it.reply("""{"open":"${app.label}"}""")
            }
            assertTrue("No dispatch for $goal. ${status()}", waitUntil(6_000) {
                "launch_dispatch" in events || device.hasObject(view("screen_approve").enabled(true)) ||
                    "task_end" in events
            })
            assertEquals("$goal ${status()} $events", 1, events.count { it == "launch_dispatch" })
            assertTrue(device.wait(Until.hasObject(By.pkg(app.packageName).depth(0)), 6_000))
            if (checkEdit) {
                assertFalse("approval_consumed" in events)
                assertFalse("gesture_dispatch" in events)
                assertFalse("type_dispatch" in events)
                assertFalse("task_end" in events)
            }
        } finally {
            PipTiming.onStage = null
        }
    }

    @Test fun anExplicitVisibleControlArrivesWithTheFirstRequest() {
        openFixture("--es row History", "History")
        panelProposal("Tap the History button please").use {
            assertTrue(lastRequest.has("screen"))
            assertTrue("tap" in row("History").getString(2))
        }
    }

    @Test fun aFilteredScreenCanBeAttachedWithoutSharingPrivatePixels() {
        openFixture("--es row Journal --es alternateLabel 7428", "Journal")
        panelProposal("Which choices do I have?", includeScreen = true, images = true).use {
            assertTrue("tap" in row("Journal").getString(2))
            assertFalse(lastRequest.toString().contains("7428"))
            assertFalse(receivedImage)
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun conflictingNamesOnOneRowDoNotHideUnrelatedControls() {
        openFixture("--es row Journal --es alternateLabel Source", "Journal")
        panelProposal("What is on this page?", includeScreen = true, images = true).use {
            assertTrue("tap" in row("Journal").getString(2))
            assertFalse(lastRequest.toString().contains("Source"))
            assertTrue(receivedImage)
        }
    }

    @Test fun attachingOneScreenDoesNotExposeTheNextOne() {
        openFixture("--es row History", "History")
        val goal = "Is this a logbook?"
        panelProposal(goal, includeScreen = true).use {
            assertTrue("tap" in row("History").getString(2))
            assertFalse(receivedImage)
            it.reply("""{"answer":"It has a History button."}""")
        }
        shows(view("pip_answer_text").text("It has a History button."))
        visible("pip_answer_close").click()
        panelProposal(goal).use {
            assertFalse(lastRequest.has("screen"))
            assertFalse(receivedImage)
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun anExplicitAttachmentCanIncludePixelsInTheFirstDecision() {
        openFixture("--es poster Granite", "Poster")
        panelProposal("¿Qué material indica el cartel?", includeScreen = true, images = true).use {
            assertTrue(lastRequest.has("screen"))
            assertTrue(receivedImage)
        }
    }

    @Test fun theSameRejectedAnswerCannotRequestThreeIdenticalDecisions() {
        openFixture("--es row Journal", "Journal")
        val goal = "Tap Journal"
        val claim = """{"answer":"I opened Journal."}"""
        panelProposal(goal).use { it.reply(claim) }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply(claim)
        }
        shows(By.text(context.getString(R.string.agent_unverified)))
        assertNoRequest()
        assertFalse(device.hasObject(By.text("Opened")))
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun unchangedPixelsAreCheckedWithoutReencodingDuringInference() {
        openFixture("--es poster Marble", "Poster")
        val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        PipTiming.onStage = { stages.add(it) }
        try {
            panelProposal("What is on this sign?", includeScreen = true, images = true).use {
                assertTrue(receivedImage)
                assertTrue(waitUntil(6_000) { stages.count { it == "captured" } >= 3 })
                assertTrue(waitUntil(1_000) { "encoding_reused" in stages })
                assertEquals(1, stages.count { it == "encoded" })
                visible("screen_cancel").click()
                visible("control_handle")
                it.lateReply()
                assertNoRequest()
            }
        } finally {
            PipTiming.onStage = null
        }
    }

    @Test fun anAttachmentCannotShareTheScreenForAnEmailDraft() {
        openFixture("--es row History", "History")
        panelProposal("Draft an email thanking the organizers", includeScreen = true).use {
            assertFalse(lastRequest.has("screen") || lastRequest.has("app") || receivedImage)
        }
    }

    @Test fun anAttachmentIsUnavailableWithoutScreenConsent() {
        openFixture("--es row History", "History")
        main {
            context.agentScreenAccess = false
            check(service.showHandle())
        }
        visible("control_handle").click()
        shows(view("screen_text").enabled(true))
        visible("screen_options").click()
        shows(view("agent_enabled").checked(true))
        assertFalse(device.hasObject(view("agent_include")))
    }

    @Test fun anUnrelatedQuestionKeepsThePreviousScreenPrivate() {
        openFixture("--es row History", "History")
        panelProposal("Is history taught at university?").use {
            assertFalse(lastRequest.has("screen"))
            assertFalse(receivedImage)
            it.reply("""{"answer":"Yes."}""")
        }
        shows(view("pip_answer_text").text("Yes."))
    }

    @Test fun noObservationIsSentToAnswerAQuestionWithoutConsent() {
        openFixture("--es row History", "History")
        request("Tell me about History").use {
            assertFalse(lastRequest.has("screen"))
            assertFalse(receivedImage)
        }
    }

    @Test fun aClarificationCardIsNotAMeasuredCompletion() =
        checkReplyStage("Find a place", """{"answer":"Which region?"}""", "Which region?", "clarification_shown")

    @Test fun aDraftCardIsNotAMeasuredCompletion() =
        checkReplyStage(draftGoal, draft, body, "draft_shown")

    @Test fun aDirectReplyIsMeasuredWhenShown() =
        checkReplyStage("What is a lever?", """{"answer":"A simple machine."}""", "A simple machine.", "answer_shown")

    private fun checkReplyStage(goal: String, reply: String, shown: String, expected: String) {
        val stages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        PipTiming.onStage = { stages.add(it) }
        try {
            request(goal).use { it.reply(reply) }
            shows(view("pip_answer_text").text(shown))
            assertEquals(listOf(expected), stages.filter { it in setOf("clarification_shown", "draft_shown", "answer_shown") })
            assertEquals(1, stages.count { it == "request_sent" })
            assertFalse(stages.any { it.contains(goal) || it.contains(shown) })
        } finally {
            PipTiming.onStage = null
        }
    }

    private fun proposeOnPage(goal: String, label: String, action: (Int) -> String) {
        panelProposal(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply(action(row(label).getInt(0))) }
    }

    private fun rejectedProposal(goal: String, handoff: Int? = null, dispatched: () -> Boolean) {
        val stopped = view("agent_state").text(context.getString(R.string.agent_stopped))
        val done = view("agent_state").text(context.getString(R.string.agent_done))
        val handedOff = view("agent_state").text(context.getString(R.string.agent_handed_off))
        server.soTimeout = 100
        val settled = waitUntil(7_000) {
            if (dispatched() || device.hasObject(stopped) || device.hasObject(done) ||
                device.hasObject(handedOff) || device.hasObject(view("screen_approve"))) {
                return@waitUntil true
            }
            val next = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                return@waitUntil false
            }
            next.use {
                it.readGoal(goal)
                assertFalse("Action dispatched before replanning", dispatched())
                assertTrue("Expected feedback rejecting the proposal", lastRequest.has("lastResult"))
                it.reply("""{"blocked":true}""")
            }
            false
        }
        assertFalse("Action dispatched for $goal", dispatched())
        assertTrue("No decision for $goal. ${status()}", settled)
        assertFalse("False completion for $goal. ${status()}", device.hasObject(done))
        assertFalse("Unexpected approval for $goal", device.hasObject(view("screen_approve")))
        if (handoff != null && device.hasObject(handedOff)) {
            assertEquals(context.getString(handoff), visible("screen_progress").text)
        } else {
            assertTrue("Unexpected outcome for $goal. ${status()}", device.hasObject(stopped))
            assertFalse(device.hasObject(view("screen_progress").text(context.getString(R.string.agent_focus))))
        }
        assertNoRequest()
        assertFalse("Late dispatch for $goal", dispatched())
    }

    private fun refuseUnrequestedLaunch(goal: String, proposal: String) {
        val origin = openFixture("--es row History", "History")
        inst.interceptSearches { launches ->
            panelProposal(goal).use { it.reply(proposal) }
            rejectedProposal(goal) { launches.isNotEmpty() }
            assertEquals(origin, service.tree.sessionSource())
        }
    }

    @Test fun quotedCommandsInsideATranslationNeverLaunchAnApp() =
        refuseUnrequestedLaunch("Translate \"Open Clock\" into German", """{"open":"Clock","only":true}""")

    @Test fun typingALiteralIsNotPermissionToLaunchAnAppWithThatName() =
        refuseUnrequestedLaunch("Type \"Clock\"", """{"open":"Clock","only":true}""")

    @Test fun anUnsubmittedSearchCannotClaimAVisibleLabel() {
        val goal = "Search for Ready"
        val origin = openButtonFixture("changed")
        proposeOnPage(goal, "Ready") { """{"done":"Ready"}""" }
        rejectedProposal(goal) { service.tree.sessionSource() != origin }
    }

    @Test fun pointingTwiceUsesTheLastVerifiedReference() = twoPointers(false)

    @Test fun stoppingBetweenPointersRetiresTheFirstTarget() = twoPointers(true)

    private fun twoPointers(stop: Boolean) {
        val origin = openButtonFixture("changed")
        val goal = "Point to Play then point to Draft"
        main { context.quickNavigation = true }
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"point":${row("Play").getInt(0)}}""") }
        request(goal, false).use { next ->
            assertFalse(device.hasObject(view("agent_state").text(context.getString(R.string.agent_done))))
            assertTrue(lastRequest.getJSONArray("history").toString().contains("Play"))
            val point = """{"point":${row("Draft").getInt(0)}}"""
            if (stop) {
                visible("screen_cancel").click()
                visible("control_handle")
                next.lateReply(point)
            } else next.reply(point)
        }
        if (!stop) {
            ready(R.string.agent_continue)
            assertEquals(context.getString(R.string.agent_point, "Draft"), visible("screen_progress").text)
        }
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Play")))
        assertFalse(device.hasObject(By.pkg(origin.packageName).text("Held")))
        assertNoRequest()
    }

    @Test fun anExcludedDestinationCannotBeOpenedByQuickNavigation() =
        refuseUnrequestedLaunch("Avoid opening Clock", """{"open":"Clock","only":true}""")

    @Test fun anUnrelatedFirstReplyCannotOpenSystemSettings() =
        refuseUnrequestedLaunch("Tell me a joke", """{"settings":"wifi"}""")

    @Test fun changeWordsInASearchTopicCannotOpenSettings() =
        refuseUnrequestedLaunch("Search Atlas for New York", """{"settings":"wifi"}""")

    @Test fun aBookTitleIsNotADirectionToAndroidSettings() =
        refuseUnrequestedLaunch("Read New Horizons", """{"settings":"sound"}""")

    @Test fun editingAnUnrelatedRecordCannotOpenSettings() =
        refuseUnrequestedLaunch("Change the title in my notebook", """{"settings":"sound"}""")

    @Test fun findingAQuotedTitleCannotFinishOnOneWord() = visibleTitle("Find \"March notes\"", false)

    @Test fun locatingATitleCannotFinishOnOneWord() = visibleTitle("Locate March notes", false)

    @Test fun aCompleteVisibleTitleCanBeLocated() = visibleTitle("Locate March", true)

    private fun visibleTitle(goal: String, matches: Boolean) {
        val origin = openFixture("--ez viewer true", "March")
        panelProposal(goal, includeScreen = true).use {
            row("March")
            it.reply("""{"done":"March"}""")
        }
        if (matches) {
            shows(view("agent_state").text(context.getString(R.string.agent_done)))
            assertNoRequest()
        } else rejectedProposal(goal) { service.tree.sessionSource() != origin }
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun currentAppSearchUsesItsOwnFieldWithoutAskingForALaunch() {
        val goal = "Search this app for amber"
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        panelProposal(goal, includeScreen = true).use {
            it.reply("""{"type":${row("Search").getInt(0)},"text":"amber","submit":true}""")
        }
        shows(view("screen_progress").text(context.getString(R.string.agent_results, "amber")))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
        assertNoRequest()
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun anExplicitLocalSearchNeedsNeitherAnImageNorAModelTurn() = searchHere(review = false)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun aCurrentAppSearchStillHonorsAnOptOut() = searchHere(review = true)

    private fun searchHere(review: Boolean) {
        val goal = "Search here for amber"
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        main {
            context.quickNavigation = !review
            context.agentVision = true
            check(service.showHandle())
        }
        val events = java.util.concurrent.ConcurrentLinkedQueue<String>()
        PipTiming.onStage = { events.add(it) }
        try {
            visible("control_handle").click()
            shows(view("screen_text").enabled(true))
            visible("screen_text").text = goal
            shows(view("screen_submit").enabled(true))
            visible("screen_submit").click()
            if (review) {
                request(goal, false).use { it.reply("""{"inspect":true}""") }
                request(goal, false).use {
                    it.reply("""{"type":${row("Search").getInt(0)},"text":"amber","submit":true}""")
                }
                ready(R.string.screen_allow)
                visible("screen_cancel").click()
                visible("control_handle")
            } else {
                shows(view("screen_progress").text(context.getString(R.string.agent_results, "amber")))
                assertFalse("captured" in events)
            }
            assertEquals(events.toString(), if (review) 0 else 1, events.count { it == "type_dispatch" })
            assertEquals(events.toString(), if (review) 0 else 1, events.count { it == "submit_dispatch" })
            assertEquals(!review, device.hasObject(By.pkg(origin.packageName).text("Amber orchard")))
            assertNoRequest()
        } finally {
            PipTiming.onStage = null
        }
    }

    @Test fun aSearchInTheCurrentAppCannotBeSentToAPublicProvider() {
        val goal = "Search this app for amber"
        val origin = openFixture("", "Clip library", "VideoTargetActivity")
        inst.interceptSearches { launches ->
            panelProposal(goal, includeScreen = true).use {
                it.reply("""{"search":"GOOGLE","query":"amber","only":true}""")
            }
            rejectedProposal(goal) { launches.isNotEmpty() }
            assertEquals(origin, service.tree.sessionSource())
        }
    }

    @Test fun describingAVisibleButtonDoesNotAuthorizeATap() {
        val origin = openFixture("--es row History", "History")
        val goal = "Describe the History button"
        proposeOnPage(goal, "History") { """{"tap":$it}""" }
        rejectedProposal(goal) { device.hasObject(By.pkg(origin.packageName).text("Opened")) }
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Draft")))
    }

    @Test fun aPastedListStaysVisibleAndCanBeSubmittedAsOneGoal() =
        pasteList("Summarize this list\nRope\nBoots")

    @Test fun aModelCannotTurnAnExplicitOffValueIntoAnEnablePreview() {
        val origin = openFixture("--ez captions false", "Captions")
        val goal = "Leave Captions off"
        panelProposal(goal).use {
            it.reply("""{"objective":"Display text","requirements":[{"goal":"Enable","check":"checked","value":"Captions"}],"action":{"inspect":true}}""")
        }
        request(goal, false).use {
            if (lastRequest.has("lastResult")) it.reply("""{"blocked":true}""")
            else it.reply("""{"tap":${row("Captions").getInt(0)}}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        assertFalse(device.hasObject(view("screen_approve")))
        shows(By.pkg(origin.packageName).text("No taps"))
        assertNoRequest()
    }

    @Test fun aVerifiedAppRequirementNeedsNoScreenSharing() {
        main {
            context.quickNavigation = false
            context.agentScreenAccess = false
        }
        request("Open Clock").use {
            assertEquals(setOf("goal"), lastRequest.keys().asSequence().toSet())
            it.reply("""{"objective":"Open app","requirements":[{"goal":"Visit","check":"app","value":"Clock"}],"action":{"open":"Clock","only":true}}""")
        }
        ready(R.string.screen_allow).click()
        shows(view("screen_progress").text(context.getString(R.string.agent_opened, "Clock")))
        assertWatching(false)
        assertNoRequest()
    }

    @Test fun aPackageHandoffCannotCompleteAnUnseenTabInTheNextTurn() {
        main {
            context.quickNavigation = false
            context.agentScreenAccess = false
        }
        val goal = "Open Clock then select Timer"
        request(goal).use { it.reply("""{"open":"Clock","target":"Timer"}""") }
        ready(R.string.screen_allow).click()
        shows(view("screen_progress").text(context.getString(R.string.agent_opened, "Clock")))
        ready(R.string.agent_continue).click()
        val question = "What did you manage to verify?"
        visible("pip_follow_up").text = question
        visible("pip_follow_up_send").click()
        request(question, false).use {
            val prior = lastRequest.getJSONObject("previous")
            assertEquals(goal, prior.getString("goal"))
            assertEquals("unverified", prior.optString("status"))
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"answer":"Only the app was opened."}""")
        }
    }

    @Test fun aReviewedRadioSelectionCannotSatisfyAnUnrelatedGoal() {
        val origin = openFixture("--ez filter true", "Coast")
        val goal = "Alphabetize the Coast entries"
        request(goal).use { it.reply("""{"inspect":true}""") }
        request(goal, false).use { it.reply("""{"select":${row("Coast").getInt(0)}}""") }
        approveIn(origin)
        shows(By.pkg(origin.packageName).text("Coast").checked(true))
        request(goal, false).use {
            assertFalse(device.hasObject(view("agent_state").text(context.getString(R.string.agent_done))))
            it.reply("""{"blocked":"unsupported"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        assertNoRequest()
    }

    @Test fun aTrailingLineEndingDoesNotDiscardAPastedRequest() =
        pasteList("Summarize this list\nRope\nBoots\n")

    @Test fun pastedWindowsLineEndingsSeparateIndividuallyQuotedItems() =
        pasteList("Summarize this list\r\n\"Rope\"\r\n\"Boots\"\r\n", "Summarize this list \"Rope\" \"Boots\"")

    @Test fun aLineBreakInsideALiteralCannotChangeTheTextToType() =
        refusePaste("Type \"alpha\nbeta\"", "Type “alpha\r\nbeta”")

    @Test fun normalizingLineEndingsCannotDiscardUnsafeControls() =
        refusePaste("Summarize this\nRope\t", "Summarize this\rBoots\n", "Summarize\nRope\u202eBoots")

    private fun refusePaste(vararg samples: String) {
        for (text in samples) {
            main { check(service.showHandle()) }
            visible("control_handle").click()
            shows(view("screen_text").enabled(true))
            visible("screen_text").text = text
            assertEquals(text, visible("screen_text").text)
            visible("screen_submit").click()
            assertNoRequest()
            shows(By.text(context.getString(R.string.model_refused)))
            assertEquals(text, visible("screen_text").text)
            assertFalse(device.hasObject(view("screen_approve")))
        }
    }

    private fun pasteList(text: String, submitted: String = "Summarize this list Rope Boots") {
        main { check(service.showHandle()) }
        visible("control_handle").click()
        shows(view("screen_text").enabled(true))
        visible("screen_text").text = text
        assertEquals(text, visible("screen_text").text)
        visible("screen_submit").click()
        request(submitted, false).use { it.reply("""{"answer":"Climbing gear."}""") }
        shows(view("pip_answer_text").text("Climbing gear."))
        assertNoRequest()
    }

    @Test fun aPastedListCannotHideAPrivateValueOrBypassTheSizeLimit() {
        for (text in listOf("Summarize this\n104\n964", "Summarize this\r\n104\r\n964",
            "Summarize\n" + "a".repeat(MAX_GOAL),
            "a".repeat(MAX_GOAL + 1) + "\n")) {
            main { check(service.showHandle()) }
            visible("control_handle").click()
            shows(view("screen_text").enabled(true))
            visible("screen_text").text = text
            visible("screen_submit").click()
            shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
            assertNoRequest()
        }
    }

    @Test fun anUnresolvedFirstClauseCannotBecomeOnlyTheFinalLaunch() {
        val origin = openFixture("--ez viewer true", "March")
        val goal = "Underline March then open Clock"
        inst.interceptSearches { launches ->
            panelProposal(goal).use { it.reply("""{"open":"Clock","only":true}""") }
            rejectedProposal(goal, R.string.agent_name_destination) { launches.isNotEmpty() }
            assertEquals(origin, service.tree.sessionSource())
        }
    }

    @Test fun mentioningAFutureLaunchDoesNotOpenTheAppNow() =
        unrelatedVisit("Remind me tomorrow to open Clock")

    @Test fun aPastVisitIsNotAnInstructionToOpenTheApp() =
        unrelatedVisit("I used to open Clock")

    @Test fun namingTheSourceOfAPastEventDoesNotSelectIt() =
        unrelatedVisit("The alarm rang yesterday in Clock")

    @Test fun aConditionalRequestDoesNotChooseAnAppNow() =
        unrelatedVisit("If I get home set a timer in Clock")

    @Test fun aReportedSearchDoesNotSendItsTopic() =
        nativeTopic("birch", "I was told to search Meadow Index for birch")

    @Test fun anEarlierFragmentCannotDisappearBeforeASearch() =
        nativeTopic("cypress", "Another day, search Meadow Index for cypress")

    @Test fun aDifferentAppCannotBeSkippedByANativeSearch() =
        nativeTopic("seagrass", "Clock, search Meadow Index for seagrass")

    @Test fun aSearchWaitingOnAConditionDoesNotSubmit() =
        nativeTopic("cedar", "When the doors open search Meadow Index for cedar")

    @Test fun aSearchUnderAHypothesisDoesNotSubmit() =
        nativeTopic("cedar", "If the ferry arrives search Meadow Index for cedar")

    @Test fun theWordsOfATopicAreNotInstructions() =
        nativeTopic("manual instructions", "Search Meadow Index for manual instructions", "manual instructions")

    @Test fun aSearchInsideATranslationDoesNotSubmit() =
        nativeTopic("elm", "Translate search Meadow Index for elm")

    @Test fun aSystemDestinationCannotTurnAMentionIntoAnInstruction() =
        unrelatedVisit("I used to open Settings", """{"open":"Settings","only":true}""")

    @Test fun anInferredRoleCannotTurnAMentionIntoAnInstruction() {
        val apps = context.agentDirectory().entries()
        val entry = AndroidHandler.entries.firstNotNullOf { handler ->
            val launch = context.defaultLaunch(handler, apps, "")
            if (launch != null && handler != AndroidHandler.BROWSER && handler != AndroidHandler.MESSAGING) handler.tool to launch.label else null
        }
        unrelatedVisit("I used to open ${entry.second}", """{"defaultApp":"${entry.first}","only":true}""")
    }

    private fun unrelatedVisit(goal: String, proposal: String = """{"open":"Clock","only":true}""") {
        val origin = openFixture("--ez viewer true", "March")
        inst.interceptSearches { launches ->
            panelProposal(goal).use { it.reply(proposal) }
            rejectedProposal(goal, R.string.agent_name_destination) { launches.isNotEmpty() }
            assertEquals(origin, service.tree.sessionSource())
        }
    }

    @Test fun pointingAtTextDoesNotPerformAnUnfamiliarEdit() {
        val origin = openFixture("--ez viewer true", "March")
        val goal = "Underline March"
        proposeOnPage(goal, "March") { """{"point":$it}""" }
        rejectedProposal(goal) { service.tree.sessionSource() != origin }
    }

    @Test fun aPoliteRequestCanStillTapTheExactButton() {
        val origin = openFixture("--es row History", "History")
        val goal = "Tap the History button please"
        proposeOnPage(goal, "History") { """{"tap":$it}""" }
        request(goal, false).use {
            assertFalse(device.hasObject(view("screen_approve")))
            assertTrue("The requested button never opened", device.hasObject(By.pkg(origin.packageName).text("Opened")))
            row("Opened")
            it.reply("""{"done":"Opened"}""")
        }
        shows(view("agent_state").text(context.getString(R.string.agent_done)))
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("Opened")))
        assertNoRequest()
    }

    @Test fun unchangedDocumentTextCannotProveAnUnfamiliarEdit() {
        val origin = openFixture("--ez viewer true", "March")
        val goal = "Underline March"
        proposeOnPage(goal, "March") { """{"done":"March"}""" }
        rejectedProposal(goal) { service.tree.sessionSource() != origin }
        assertTrue(device.hasObject(By.pkg(origin.packageName).text("March")))
    }

    @Test fun aNativeSearchCannotSilentlyDropPartOfTheTopic() = nativeTopic("silver")

    @Test fun aNativeSearchCanUseTheEntireQuotedTopic() = nativeTopic("silver birch")

    @Test fun theWholeTopicPrecedesTheDestinationToo() =
        nativeTopic("silver", "Search silver birch in Meadow Index")

    @Test fun theFullTopicBeforeAnAppCanRunHandsFree() =
        nativeTopic("silver birch", "Search silver birch in Meadow Index")

    @Test fun changingSearchVerbsCannotDropTheRestOfAnUnquotedTopic() =
        nativeTopic("birch", "Find silver birch in Meadow Index")

    @Test fun findingTheCompleteTopicStillUsesTheRequestedApp() =
        nativeTopic("silver birch", "Find silver birch in Meadow Index")

    @Test fun oneSelectedLabelCannotProveEarlierVisitsToAnotherApp() {
        try {
            device.enableIndex(true)
            val origin = openFixture("--ez sections true", "Recents")
            val goal = "Show Recents in Atlas then show Recents in Meadow Index"
            panelProposal(goal, includeScreen = true).use {
                assertEquals("Meadow Index", lastRequest.getString("app"))
                row("Recents")
                it.reply("""{"done":"Recents"}""")
            }
            rejectedProposal(goal) { service.tree.sessionSource() != origin }
        } finally {
            device.enableIndex(false)
        }
    }

    private fun nativeTopic(query: String, requested: String? = null, full: String = "silver birch") {
        try {
            device.enableIndex(true)
            val goal = requested ?: if (query == full) "Search Meadow Index for \"$full\"" else "Search Meadow Index for $full"
            val proposal = """{"appSearch":"Meadow Index","query":"$query","only":true}"""
            if (query != full) inst.interceptSearches { launches ->
                panelProposal(goal).use { it.reply(proposal) }
                rejectedProposal(goal, R.string.agent_search_private) { launches.isNotEmpty() }
            } else {
                panelProposal(goal).use { it.reply(proposal) }
                shows(By.pkg(inst.context.packageName).text("$full grove"), 10_000)
                shows(By.text(context.getString(R.string.agent_results, full)))
                assertNoRequest()
            }
        } finally {
            device.enableIndex(false)
        }
    }
}
