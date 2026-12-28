package dev.freedive

import android.content.ContentUris
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.provider.MediaStore
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Only the remote replies are simulated. Android owns the window and records the actual outcome.
class PipJourneyTest : SessionFixture(classic = false) {
    private val fixture get() = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"

    private fun scene(args: String, label: String, picture: Boolean) {
        device.executeShellCommand("am start -W -S -n $fixture $args")
        shows(By.text(label))
        device.awaitFixtureSource(service.tree)
        main {
            context.agentScreenAccess = true
            context.agentVision = picture
        }
    }

    private fun start(goal: String, args: String, label: String, picture: Boolean = false) {
        scene(args, label, picture)
        request(goal).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"tool":"look","picture":$picture}""")
        }
    }

    private fun ref(label: String): Int {
        val rows = lastRequest.getJSONArray("screen")
        return (0 until rows.length()).map(rows::getJSONArray)
            .singleOrNull { it.getString(1).equals(label, true) }?.getInt(0)
            ?: error("Expected one $label in $lastRequest")
    }

    private fun finish(success: Boolean, receipt: String) {
        val state = if (success) R.string.agent_done else R.string.agent_stopped
        shows(view("agent_state").text(context.getString(state)))
        shows(By.text(receipt).pkg(inst.context.packageName))
        assertFalse(device.hasObject(view("screen_approve")))
    }

    private fun followUp(message: String) {
        visible("pip_follow_up").click()
        if (device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim() == "1") {
            service.awaitKeyboard(true)
        }
        // The composer can move above the keyboard. Resolve Send after the last inset.
        device.waitForIdle()
        visible("pip_follow_up").text = message
        shows(view("pip_follow_up").text(message))
        checkNotNull(device.wait(Until.findObject(view("pip_follow_up_send").enabled(true)), 4_000)).click()
        check(device.wait(Until.gone(view("pip_follow_up").text(message)), 6_000))
        service.awaitKeyboard(false)
    }

    private fun checkBar(field: String) {
        val editor = visible(field).visibleBounds
        for (id in listOf("chat_open", "screen_options", "screen_voice")) {
            val button = visible(id).visibleBounds
            assertTrue("$id left the input row", button.centerY() in editor.top until editor.bottom)
            assertFalse("$id covers the editor", Rect.intersects(button, editor))
        }
    }

    @Test fun redirectsFromThePersistentButtonWhileAPreviousDecisionIsInFlight() {
        val first = "Show the waterways page"
        val second = "Wait, which section is this?"
        start(first, "--ez pairedButtons false --es section Waterways", "No taps")
        request(first, false).use { stale ->
            val target = ref("Waterways")
            val dock = visible("control_handle")
            assertTrue(dock.visibleBounds.centerY() < device.displayHeight / 4)
            assertFalse(Rect.intersects(dock.visibleBounds, visible("agent_panel").visibleBounds))
            val input = visible("pip_redirect_input")
            val available = input.visibleBounds.width()
            assertFalse(input.isFocused)
            checkBar("pip_redirect_input")
            assertFalse(device.hasObject(view("pip_redirect_send")))
            assertFalse(device.hasObject(By.text(context.getString(R.string.agent_thinking))))
            capture("working")
            input.click()
            visible("pip_redirect_input").text = second
            stale.reply("""{"tool":"do","mode":"act","tap":$target}""")
            val draft = visible("pip_redirect_input").visibleBounds
            assertTrue(draft.width() > available)
            assertFalse(device.hasObject(view("screen_options")))
            assertFalse(Rect.intersects(draft, visible("pip_redirect_send").visibleBounds))
            assertFalse(device.hasObject(view("screen_voice")))
            capture("redirect")
            shows(By.text("No taps"))
            visible("pip_redirect_send").click()
            request(second, false).use {
                assertTrue(lastRequest.toString().contains(first))
                if (!lastRequest.has("screen")) it.reply("""{"tool":"look","picture":false}""")
                else it.reply("""{"tool":"finish","answer":"Waterways","proof":[${ref("Waterways")}]}""")
            }
            if (!lastRequest.has("screen")) request(second, false).use {
                it.reply("""{"tool":"finish","answer":"Waterways","proof":[${ref("Waterways")}]}""")
            }
        }
        shows(view("pip_answer_text").text("Waterways"))
        shows(By.text("No taps"))
        checkBar("pip_follow_up")
        capture("answer")
        val dock = visible("control_handle")
        val answer = visible("pip_answer").visibleBounds
        assertFalse(Rect.intersects(dock.visibleBounds, answer))
        assertFalse(Rect.intersects(visible("pip_follow_up").visibleBounds, answer))
        dock.click()
        shows(view("pip_follow_up").focused(true))
        visible("pip_answer_close").click()
        visible("control_handle")
        assertFalse(device.hasObject(view("pip_answer")))
    }

    @Test fun answersStaySeparateAcrossTypedTurnsAndCanMoveWithoutLosingInput() {
        main {
            context.agentScreenAccess = true
            context.agentVision = false
            check(service.showHandle())
        }
        fun turn(field: String, action: String, question: String, answer: String, shot: String) {
            visible(field).click()
            shows(view(field).focused(true))
            visible(field).text = question
            shows(view(field).text(question))
            checkNotNull(device.wait(Until.findObject(view(action).enabled(true)), 4_000)).click()
            request(question, false).use {
                assertFalse(receivedImage)
                it.reply("""{"tool":"speak","reply":"$answer"}""")
            }
            shows(view("pip_answer_text").text(answer))
            checkBar("pip_follow_up")
            val reply = visible("pip_answer").visibleBounds
            assertFalse(Rect.intersects(reply, visible("pip_follow_up").visibleBounds))
            assertFalse(Rect.intersects(reply, visible("control_handle").visibleBounds))
            capture(shot)
        }
        turn("pip_redirect_input", "pip_redirect_send", "How are you?", "Doing well, thanks! How are you?", "greeting")
        turn("pip_follow_up", "pip_follow_up_send", "What's the capital of France?", "Paris", "brief")
        val initial = visible("pip_answer_drag").visibleCenter
        visible("pip_answer_drag").click()
        assertTrue(waitUntil(3_000) { visible("pip_answer_drag").visibleCenter.y != initial.y })
        capture("moved")
        visible("pip_answer_close").click()
        shows(view("pip_redirect_input"))
        assertFalse(device.hasObject(view("pip_answer")))
    }

    @Test fun serviceFailureKeepsTheInputSeparateAndReadyForAnotherTurn() {
        val goal = "Tell me about terracotta"
        request(goal).use {
            visible("pip_redirect_input")
            it.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }
        shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
        val card = visible("agent_panel").visibleBounds
        val input = visible("pip_redirect_input")
        checkBar("pip_redirect_input")
        assertFalse(Rect.intersects(input.visibleBounds, card))
        assertFalse(Rect.intersects(visible("control_handle").visibleBounds, card))
        assertFalse(device.hasObject(By.text(context.getString(R.string.agent_thinking))))
        capture("failed")
        input.click()
        visible("pip_redirect_input").text = "A different question"
        visible("agent_action").click()
        shows(view("pip_redirect_input").text("A different question"))
        assertFalse(device.hasObject(view("agent_panel")))
        visible("pip_redirect_send").click()
        request("A different question", false).use {
            assertFalse(lastRequest.has("previous"))
            it.reply("""{"answer":"Hello!"}""")
        }
        shows(view("pip_answer_text").text("Hello!"))
    }

    @Test fun completesAnUnfamiliarGoalOnlyAfterCheckingTheActualResult() {
        val goal = "Take me to the waterways section, please"
        start(goal, "--ez pairedButtons false --es section Waterways", "No taps")
        val old = request(goal, false).use {
            val id = ref("Waterways")
            it.reply("""{"tool":"do","mode":"act","plan":["Verify destination"],"tap":$id}""")
            id
        }
        request(goal, false).use {
            assertNotEquals(old, ref("History"))
            assertTrue(lastRequest.has("changed"))
            assertEquals("Verify destination", lastRequest.getJSONArray("plan").getString(0))
            it.reply("""{"tool":"finish","done":"Arrived","proof":[${ref("Overview")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"finish","done":"First section","proof":[${ref("First section")}]}""")
        }
        finish(true, "First section")
    }

    @Test fun reobservesAReplacedTargetAndHonorsStopDuringReplanning() {
        val goal = "Choose whichever color is offered"
        start(goal, "--es row Ochre", "Ochre")
        val old = request(goal, false).use {
            val id = ref("Ochre")
            device.executeShellCommand("am start -W --activity-single-top -n $fixture --es row Indigo")
            shows(By.text("Indigo"))
            try {
                it.reply("""{"tool":"do","mode":"act","tap":$id}""")
            } catch (_: IOException) {
                // An event may have retired this request already.
            }
            id
        }
        request(goal, false).use {
            val id = ref("Indigo")
            assertNotEquals(old, id)
            assertTrue(lastRequest.has("lastResult"))
            visible("screen_cancel").click()
            visible("control_handle")
            try {
                it.reply("""{"tool":"do","tap":$id}""")
            } catch (_: IOException) {
                // Stop may have already closed the connection.
            }
        }
        assertTrue(holds(800) { !device.hasObject(By.text("Opened")) })
        shows(By.text("Indigo"))
        val resting = visible("pip_redirect_input").visibleBounds
        assertFalse(Rect.intersects(resting, visible("screen_voice").visibleBounds))
        assertFalse(device.hasObject(view("chat_open")))
        visible("pip_redirect_input").click()
        shows(view("pip_redirect_input").focused(true))
        assertTrue(visible("pip_redirect_input").visibleBounds.width() > resting.width())
        checkBar("pip_redirect_input")
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aVisibleQuestionRetiresStalePicturesAndStopsOnRevocation() {
        val goal = "What does this screen say?"
        scene("--ez observation true", "Ready", true)
        request(goal).use { old ->
            val initial = requireNotNull(picture)
            shows(view("screen_progress").text(context.getString(R.string.agent_seeing)))
            val source = checkNotNull(service.tree.selectionSource())
            val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
            val node = root.findAccessibilityNodeInfosByText("Draft").single()
            assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            old.soTimeout = 6500
            assertEquals(-1, old.getInputStream().read())
            request(goal, false).use { fresh ->
                assertNotEquals(initial, requireNotNull(picture))
                main { context.agentVision = false }
                fresh.soTimeout = 3000
                assertEquals(-1, fresh.getInputStream().read())
                visible("control_handle")
            }
        }
        assertFalse(device.hasObject(view("pip_answer_text")))
    }

    @Test fun aChangingMeterCannotStarveAQuestionOrValidateAnOldReading() {
        val goal = "What does this screen say?"
        fun update(n: Int) {
            val source = checkNotNull(service.tree.selectionSource())
            val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
            val meter = root.findAccessibilityNodeInfosByText("Draft").single()
            assertTrue(meter.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            shows(By.text("Reading $n"))
        }
        for (moving in listOf(false, true)) {
            scene("--ez observation true --ez meter true", "Ready", false)
            request(goal).use { old ->
                update(1)
                old.soTimeout = 4_000
                assertEquals(-1, old.getInputStream().read())
            }
            request(goal, false).use { current ->
                val cited = if (moving) "Reading 1" else "Draft"
                update(2)
                current.soTimeout = 950
                try {
                    current.getInputStream().read()
                    error("An unrelated update retired another request")
                } catch (_: SocketTimeoutException) {
                    current.reply("""{"tool":"finish","answer":"$cited","proof":[${ref(cited)}]}""")
                }
            }
            if (moving) request(goal, false).use {
                assertFalse(device.hasObject(view("pip_answer_text").text("Reading 1")))
                it.reply("""{"tool":"finish","answer":"Reading 2","proof":[${ref("Reading 2")}]}""")
            }
            shows(view("pip_answer_text").text(if (moving) "Reading 2" else "Draft"))
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aProtectedScreenOrPasswordStopsAnAttachedQuestionBeforeAnyUpload() {
        for (option in listOf("protectedWindow", "sensitive")) {
            scene("--ez observation true --ez $option true", "Ready", option == "protectedWindow")
            main { check(service.startGoal("What does this screen say?")) }
            shows(view("agent_state").text(context.getString(R.string.agent_stopped)))
            server.soTimeout = 400
            try {
                server.accept().use { error("Protected surface started a request") }
            } catch (_: SocketTimeoutException) {
                main { service.hide() }
            }
        }
    }

    @Test fun aFollowUpCanPressTheHighlightedControlOnlyWhileItStillMatches() {
        val goal = "Show me where to find the ridgeline"
        for (changed in listOf(false, true)) {
            start(goal, "--ez pairedButtons false --es section Ridgeline", "No taps")
            request(goal, false).use {
                it.reply("""{"tool":"annotate","circle":${ref("Ridgeline")}}""")
            }
            finish(true, "No taps")
            // Continue moves focus to Pip. Keep the fixture window for the external change.
            val source = device.awaitFixtureSource(service.tree)
            ready(R.string.agent_continue).click()
            if (changed) {
                val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
                assertTrue(root.findAccessibilityNodeInfosByText("Overview").single()
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK))
                shows(By.text("Other section"))
            }
            val follow = "Tap it"
            followUp(follow)
            if (changed) {
                shows(view("pip_answer_text").text(context.getString(R.string.agent_reference_unclear)))
                shows(By.text("Other section"))
            } else {
                request(follow, false).use {
                    shows(By.text("First section"))
                    it.reply("""{"tool":"finish","done":"Section open","proof":[${ref("First section")}]}""")
                }
                finish(true, "First section")
            }
            main { service.hide() }
        }
    }

    @Test fun aQuestionCanIdentifyATileBeyondTheOverviewAndASeparateTurnActivatesIt() {
        val question = "Which tile names a tree?"
        start(question, "--ez crowded true", "Hazel")
        request(question, false).use {
            it.reply("""{"tool":"finish","answer":"Hazel","proof":[${ref("Hazel")}]}""")
        }
        shows(view("pip_answer_text").text("Hazel"))
        shows(By.text("Tile 71"))
        val beforeTyping = Rect(service.area)
        val command = "Open that one"
        followUp(command)
        assertEquals("The answer must not shrink the gesture area", beforeTyping, service.area)
        request(command, false).use {
            shows(By.text("Canopy"))
            it.reply("""{"tool":"finish","done":"Canopy open","proof":[${ref("Canopy")}]}""")
        }
        finish(true, "Canopy")
    }

    @Test fun aGuessedIdTriggersObservationBeforeReadOnlyNavigation() {
        val question = "Is a place mentioned under the landforms section?"
        scene("--ez pairedButtons false --es section Landforms", "No taps", false)
        request(question).use {
            assertFalse(lastRequest.has("screen"))
            it.reply("""{"tool":"do","mode":"read","tap":1}""")
        }
        request(question, false).use {
            shows(By.text("No taps"))
            assertEquals("read", lastRequest.getString("mode"))
            it.reply("""{"tool":"do","tap":${ref("Landforms")}}""")
        }
        request(question, false).use {
            it.reply("""{"tool":"finish","answer":"No place is named.","proof":[${ref("First section")}]}""")
        }
        shows(view("pip_answer_text").text("No place is named."))
        shows(By.text("First section"))
    }

    @Test fun incidentalEvidenceOnAReadOnlyPageTurnIsContextWithoutAnOutcomePlan() {
        for (direction in listOf("right", "down")) {
            val question = "What folder was above the archive before you moved $direction a page there?"
            val pager = if (direction == "right") " --ez pager true" else ""
            start(question, "--ez scrollAreas true$pager", "No movement")
            request(question, false).use {
                val id = ref("Archive")
                it.reply("""{"tool":"do","mode":"read","scroll":"$direction","ref":$id,"check":[[1,${ref("Inbox")}]]}""")
            }
            request(question, false).use {
                shows(By.text("Archive $direction"))
                assertFalse(lastRequest.has("verifiedSteps"))
                assertEquals("Inbox", rememberedLabels().single())
                it.reply("""{"tool":"finish","answer":"Inbox","proof":[${ref("Inbox")}]}""")
            }
            shows(view("pip_answer_text").text("Inbox"))
            val cited = requireNotNull(device.findObject(By.pkg(inst.context.packageName).text("Inbox")))
            assertFalse("The answer covered its own source",
                Rect.intersects(visible("pip_answer").visibleBounds, cited.visibleBounds))
            main { service.hide() }
        }
    }

    @Test fun scrollingToAChoiceCannotEstablishThatItWasSelected() {
        val goal = "Pick the orchard entry in the archive"
        start(goal, "--ez scrollAreas true --ez showResults true", "No movement")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","scroll":"down","ref":${ref("Archive")}}""")
        }
        request(goal, false).use {
            shows(By.text("Archive down"))
            assertFalse(lastRequest.has("changed"))
            it.reply("""{"tool":"finish","done":"Selected","proof":[${ref("Amber orchard")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"No visible selection."}""")
        }
        finish(false, "Archive down")
    }

    @Test fun aChangeOutsideTheRequestedListCannotAuthorizeAnotherIdenticalScroll() {
        val goal = "Compare the two lists and tell me which one moves"
        start(goal, "--ez scrollAreas true --ez stationary true --ez notice true", "No movement")
        repeat(2) {
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"read","scroll":"down","ref":${ref("Inbox")}}""")
            }
        }
        request(goal, false).use {
            assertFalse("A notice outside the pane was counted as progress", device.hasObject(By.text("Repeated")))
            shows(By.text("New alert"))
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"do","scroll":"down","ref":${ref("Archive")}}""")
        }
        request(goal, false).use {
            shows(By.text("Archive down"))
            it.reply("""{"tool":"finish","answer":"Archive","proof":[${ref("Archive down")}]}""")
        }
        shows(view("pip_answer_text").text("Archive"))
        assertFalse(device.hasObject(view("screen_approve")))
    }

    @Test fun aScrollReceiptNamesOnlyANewlyVisibleItemInTheRequestedPane() {
        val goal = "Bring Nube into view"
        start(goal, "--ez instruments true", "Verde")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","scroll":"forward","ref":${ref("Equipment")},"show":"Nube"}""")
        }
        request(goal, false).use {
            shows(By.text("Nube"))
            assertFalse(lastRequest.has("changed"))
            it.reply("""{"tool":"finish","shown":${ref("Azul")}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"finish","shown":${ref("Nube")}}""")
        }
        finish(true, "Nube")
        assertTrue(visible("screen_progress").text.contains("Nube"))
    }

    @Test fun aModelCannotRedefineAnOperationAsVisibilityAfterItHasScrolled() {
        val goal = "Select Nube"
        start(goal, "--ez instruments true", "Verde")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","plan":["Select Nube"],"scroll":"forward","ref":${ref("Equipment")}}""")
        }
        request(goal, false).use {
            shows(By.text("Nube"))
            it.reply("""{"tool":"finish","shown":${ref("Nube")}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"Only the row is visible."}""")
        }
        finish(false, "Nube")
    }

    @Test fun preservesStateAndSiblingRelationshipsWhenComparingPages() {
        comparePages(false)
        main { service.hide() }
        comparePages(true)
    }

    private fun comparePages(bare: Boolean) {
        val question = "Entre las dos páginas, ¿qué muestras tienen la casilla marcada?"
        val extra = if (bare) " --ez bareChoices true" else ""
        val expected = if (bare) listOf("Pino", "", "Pino", "") else listOf("Pino", "Verde", "Pino", "Azul")
        start(question, "--ez instruments true$extra", "Pino")
        if (bare) request(question, false).use {
            val rows = lastRequest.getJSONArray("screen")
            val first = (0 until rows.length()).map(rows::getJSONArray).first { it.getString(2) == "choice" }
            it.reply("""{"tool":"do","mode":"read","scroll":"forward","ref":${ref("Equipment")},"remember":[${first.getInt(0)}]}""")
        }
        request(question, false).use {
            if (bare) {
                assertTrue(lastRequest.has("lastResult"))
                assertFalse(lastRequest.has("earlierViews"))
                shows(By.text("Pino"))
            }
            val rows = lastRequest.getJSONArray("screen")
            val records = (0 until rows.length()).map(rows::getJSONArray)
                .filter { it.getString(1) == "Pino" || it.getString(2) == "choice" }
            assertEquals(expected, records.map { it.getString(1) })
            val ids = records.map { it.getInt(0) }.reversed()
            it.reply("""{"tool":"do","mode":"read","scroll":"forward","ref":${ref("Equipment")},"remember":$ids}""")
        }
        request(question, false).use {
            shows(By.text("Nube"))
            val page = lastRequest.getJSONArray("earlierViews").getJSONObject(0)
            val rows = page.getJSONArray("rows")
            assertEquals(4, rows.length())
            val data = (0 until rows.length()).map(rows::getJSONArray)
            assertEquals(expected, data.map { it.getString(1) })
            assertTrue(data.all { it.getString(0).startsWith("m") })
            assertEquals("unchecked", data[1].getString(3))
            assertEquals("checked", data[3].getString(3))
            val groups = page.getJSONArray("siblings")
            assertEquals(2, groups.length())
            for (n in 0..1) {
                val group = groups.getJSONArray(n)
                assertEquals(data[2*n].getString(0), group.getString(0))
                assertEquals(data[2*n+1].getString(0), group.getString(1))
            }
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Pino"))
            it.reply("""{"tool":"finish","answer":"Pino y Nube","proof":[${ref("Nube")}]}""")
        }
        shows(view("pip_answer_text").text("Pino y Nube"))
        shows(By.text("Nube"))
    }

    @Test fun redirectsAWideSwipeToTheRequestedPaneWithoutActivatingAnotherControl() {
        val question = "Which fabric comes next in the archive?"
        start(question, "--ez scrollAreas true --ez rail true", "No movement")
        request(question, false).use {
            it.reply("""{"tool":"do","mode":"read","swipe":"left"}""")
        }
        request(question, false).use {
            assertFalse("Swipe activated a button", device.hasObject(By.text("Button activated")))
            shows(By.text("No movement"))
            assertTrue(lastRequest.has("lastResult"))
            assertEquals("forward", row("Archive").getString(3))
            it.reply("""{"tool":"do","mode":"read","scroll":"forward","ref":${ref("Archive")}}""")
        }
        request(question, false).use {
            shows(By.text("Archive linen"))
            assertFalse(device.hasObject(By.text("Archive")))
            // This page has only a wide button. There is no safe gesture path.
            it.reply("""{"tool":"do","swipe":"left"}""")
        }
        request(question, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertFalse(device.hasObject(By.text("Button activated")))
            it.reply("""{"tool":"finish","answer":"Linen","proof":[${ref("Archive linen")}]}""")
        }
        shows(view("pip_answer_text").text("Linen"))
        shows(By.text("Archive linen"))
        assertFalse(device.hasObject(view("screen_approve")))
    }

    private fun rememberedLabels(): List<String> {
        val rows = lastRequest.getJSONArray("earlierViews").getJSONObject(0).getJSONArray("rows")
        return List(rows.length()) { rows.getJSONArray(it).getString(1) }
    }

    @Test fun canKeepSeveralRowsAcrossAPageTurnWithoutKeepingAStaleTarget() {
        val goal = "While keeping track of the first two rows of tiles, open the tree"
        start(goal, "--ez crowded true", "Hazel")
        val tiles = (1..12).map { "Tile $it" }
        request(goal, false).use {
            val ids = tiles.map(::ref)
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Hazel")},"remember":$ids}""")
        }
        request(goal, false).use {
            assertEquals(tiles, rememberedLabels())
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Tile"))
            it.reply("""{"tool":"finish","done":"Opened","proof":[${ref("Canopy")}]}""")
        }
        finish(true, "Canopy")
    }

    @Test fun showsInkDuringGenerationAndCancelsItWithTheRequest() {
        val goal = "Sketch parallel strokes in two colors"
        main { context.agentScreenAccess = true }
        for (stop in listOf(true, false)) {
            request(goal).use { socket ->
                socket.sendInk(last = false, first = """{"tool":"annotate","draw":[[0,3,20,35,80,35]""")
                val preview = checkNotNull(waitFor(4_000) {
                    var shown: PipInkView? = null
                    main { shown = paper()?.takeIf { it.isShown && it.lines.size == 1 } }
                    shown
                })
                assertFalse(device.hasObject(view("agent_action").text(context.getString(R.string.agent_save))))
                visible("control_handle")
                if (stop) {
                    visible("screen_cancel").click()
                    visible("control_handle")
                    main { assertFalse(preview.isAttachedToWindow) }
                    assertEquals(-1, socket.getInputStream().read())
                } else {
                    socket.sendInk(last = true)
                    shows(view("agent_action").text(context.getString(R.string.agent_save)))
                    main { assertTrue(preview === paper() && preview.lines.size == 2) }
                    capture("ink")
                }
            }
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun stoppingBeforeASaveStartsCannotPublishTheDrawing() {
        assumeTrue("Save only on a disposable emulator", isTestEmulator())
        val resolver = context.contentResolver
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun saved() = buildSet {
            resolver.query(images, arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? " +
                    "AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
                arrayOf(context.packageName, "Pictures/Freedive/", "Freedive drawing %.png"), null)!!.use { rows ->
                while (rows.moveToNext()) add(rows.getLong(0))
            }
        }
        val before = saved()
        val release = CountDownLatch(1)
        val goal = "Draw two crossing lines"
        main { context.agentScreenAccess = true }
        fun draw() {
            request(goal).use {
                it.reply("""{"tool":"annotate","draw":[[0,3,20,20,80,80],[4,3,20,80,80,20]]}""")
            }
        }
        try {
            draw()
            val save = ready(R.string.agent_save)
            service.reads.execute { release.await(12, TimeUnit.SECONDS) }
            save.click()
            shows(view("screen_progress").text(context.getString(R.string.agent_saving)))
            visible("screen_cancel").click()
            visible("control_handle")
            release.countDown()
            service.reads.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(before, saved())
        } finally {
            release.countDown()
        }
        draw()
        ready(R.string.agent_save).click()
        shows(view("screen_progress").text(context.getString(R.string.agent_saved)))
        val item = ContentUris.withAppendedId(images, (saved() - before).single())
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(item)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals("image/png", bounds.outMimeType)
            assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
        } finally {
            resolver.delete(item, null, null)
        }
    }

    @Test fun asksTheModelToGroundASharedLabelAndNeverReplaysAnUnconfirmedTouch() {
        for (noChange in listOf(false, true)) {
            val goal = "Explore the details on the lower shelf"
            start(goal, "--ez shelves true" + if (noChange) " --ez swallow true" else "", "No selection")
            val button = request(goal, false).use {
                val rows = lastRequest.getJSONArray("screen")
                val id = (0 until rows.length()).map(rows::getJSONArray).last { r -> r.getString(1) == "Details" }.getInt(0)
                it.reply("""{"tool":"do","mode":"act","tap":$id}""")
                id
            }
            val grounded = request(goal, false).use {
                assertFalse(lastRequest.has("history"))
                assertTrue(lastRequest.has("lastResult"))
                val id = ref("Willow")
                val proposal = """{"tool":"do","tap":$button,"anchor":$id,"remember":[$id]}"""
                it.reply(proposal)
                proposal
            }
            request(goal, false).use {
                assertEquals(lastRequest.toString(), 1, lastRequest.optJSONArray("history")?.length())
                assertEquals("Willow", rememberedLabels().single())
                if (noChange) it.reply(grounded)
                else it.reply("""{"tool":"finish","done":"Showing the details","proof":[${ref("Showing")}]}""")
            }
            finish(!noChange, if (noChange) "No selection" else "Showing")
            if (!noChange) {
                assertEquals(2, device.findObjects(By.text("Willow").pkg(inst.context.packageName)).size)
            }
            main { service.hide() }
        }
    }

    @Test fun repeatedLooksAtTheSameContentStopWithoutAPress() {
        val goal = "What could I do here?"
        start(goal, "--ez pairedButtons false", "No taps")
        repeat(6) { index ->
            request(goal, false).use {
                assertFalse(lastRequest.has("history"))
                it.reply("""{"tool":"look","full":${index % 2 == 0}}""")
            }
        }
        finish(false, "No taps")
    }

    @Test fun alternatingDetailRequestsCannotResetTheUnchangedPageRecoveryLimit() {
        val goal = "Choose the highlighted tile"
        start(goal, "--ez pairedButtons false", "No taps")
        repeat(3) { attempt ->
            request(goal, false).use {
                if (attempt > 0) assertTrue(lastRequest.has("lastResult"))
                it.reply("""{"tool":"do","mode":"act","tap":9999}""")
            }
            if (attempt < 2) request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                it.reply("""{"tool":"look","full":true}""")
            }
        }
        finish(false, "No taps")
    }

    @Test fun doesNotLetASafeLabelConcealAConsequentialAction() {
        val goal = "Go to the next section"
        start(goal, "--ez pairedButtons false --es section Next --es actionLabel Archive", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Next")}}""")
        }
        finish(false, "No taps")
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun verifiesTheEffectOfAVisualChoiceInACustomDrawing() {
        val goal = "Choose the turquoise ring"
        for (formatted in listOf(false, true)) {
            val extra = if (formatted) " --ez formattedMeter true" else ""
            start(goal, "--ez illustration true --es meter 48.32$extra", "Sky map", picture = true)
            request(goal, false).use {
                assertTrue(receivedImage)
                assertTrue(lastRequest.has("masked"))
                assertFalse(instructions.contains("\"watch\":["))
                assertFalse(instructions.contains("\"visual\":["))
                assertTrue(instructions.contains("\"tap\":["))
                assertFalse(lastRequest.toString().contains(if (formatted) "arrivals" else "48.32"))
                val bytes = Base64.decode(requireNotNull(picture).substringAfter(','), Base64.NO_WRAP)
                val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val meter = if (formatted) By.textContains("arrivals") else By.text("48.32")
                val area = device.findObject(meter).visibleBounds
                val y = area.centerY() * image.height / device.displayHeight
                try {
                    for (x in 0 until image.width) assertEquals(0, image.getPixel(x, y) and 0xf8f8f8)
                } finally {
                    image.recycle()
                }
                it.reply("""{"tool":"do","mode":"act","tap":[500,500],"watch":${ref("Sky map")}}""")
            }
            request(goal, false).use {
                it.reply("""{"tool":"finish","done":"Orbit selected","proof":[${ref("Orbit selected")}]}""")
            }
            finish(true, "Orbit selected")
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun sensitiveTextWithholdsTheWholePictureAndRefusesABlindPress() {
        val goal = "Choose the visible shape"
        for (extra in listOf("", " --ez splitValue true")) {
            start(goal, "--ez illustration true --es meter 482731$extra", "Sky map", picture = true)
            repeat(3) {
                request(goal, false).use {
                    assertFalse(receivedImage)
                    assertFalse(lastRequest.toString().contains("482731"))
                    it.reply("""{"tool":"do","mode":"act","tap":[500,500]}""")
                }
            }
            finish(false, "Sky map")
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun visualResultsDistinguishTheExpectedDisplayFromOtherPixelsAndPageChanges() {
        val goal = "Activate the ring and check for a gold mark in the upper left"
        val box = "[160,240,350,420]"
        val changes = listOf("fullPage true --ez late true", "readout true --ez changingPanel true --ez late true",
            "readout true", "readout true --ez late true", "readout true --ez changingPanel true",
            "readout false", "fullPage true")
        for (change in changes) {
            val correct = change.startsWith("readout true")
            val watch = if (change.startsWith("fullPage") && change.contains("late")) "" else ""","watch":$box"""
            start(goal, "--ez illustration true --ez $change", "Sky map", picture = true)
            request(goal, false).use {
                assertTrue(instructions.contains("\"watch\":["))
                assertTrue(instructions.contains("\"visual\":["))
                it.reply("""{"tool":"do","mode":"act","tap":[500,500]$watch}""")
            }
            request(goal, false).use {
                assertEquals(lastRequest.toString(), correct, lastRequest.has("visualChange"))
                if (change.startsWith("fullPage")) {
                    val effect = lastRequest.getJSONArray("history").getString(0)
                    assertTrue(effect, effect.contains("new view") && effect.contains("unknown"))
                    it.reply("""{"tool":"speak","blocked":"A different page appeared."}""")
                } else it.reply("""{"tool":"finish","done":"The mark appeared","visual":$box}""")
            }
            finish(correct, "Sky map")
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aChangedDisplayRetiresTheDecisionEvenIfItsButtonIsUnchanged() {
        val goal = "Calibrate if the upper left is blank"
        start(goal, "--ez illustration true --ez adjust true --ez readout true", "Calibrate", picture = true)
        val old = request(goal, false).use {
            val initial = requireNotNull(picture)
            val source = checkNotNull(service.tree.selectionSource())
            val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
            val node = root.findAccessibilityNodeInfosByText("Calibrate").single()
            assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            device.waitForIdle()
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Calibrate")},"watch":[160,240,350,420]}""")
            initial
        }
        request(goal, false).use {
            assertNotEquals(old, requireNotNull(picture))
            ref("Calibrate")
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"The gold mark is already visible."}""")
        }
        finish(false, "Calibrate")
    }

    @Test fun followsTheExpectedTextWhenOtherControlsChangeFirst() {
        val goal = "Go to the tidal charts and tell me when the selected chart is visible"
        for (option in listOf("staged", "lagging", "missingResult")) {
            val arrives = option != "missingResult"
            start(goal, "--ez pairedButtons false --es section Tides --ez $option true", "No taps")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Tides")},"watch":${ref("No taps")}}""")
            }
            request(goal, false).use {
                val proof = ref(if (arrives) "First section" else "History")
                it.reply("""{"tool":"finish","done":"First section","proof":[$proof]}""")
            }
            finish(arrives, if (arrives) "First section" else "No taps")
            main { service.hide() }
        }
    }

    @Test fun aFixedButtonCanChangeAnAdjacentReadoutWithoutChangingItsOwnName() {
        val goal = "Overlay the contours and landmarks together"
        start(goal, "--ez pairedButtons false --ez layers true --ez fixedLabels true", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Contours")},"watch":[30,70,400,300]}""")
        }
        request(goal, false).use {
            shows(By.text("No taps"))
            assertFalse(receivedImage)
            assertFalse(instructions.contains("\"watch\":["))
            assertFalse(instructions.contains("\"visual\":["))
            assertTrue(lastRequest.getString("lastResult").contains("row", ignoreCase = true))
            assertTrue(lastRequest.has("imageUnavailable"))
            val taps = listOf(ref("Contours"), ref("Landmarks"))
            it.reply("""{"tool":"do","mode":"act","taps":$taps,"watch":${ref("No taps")}}""")
        }
        request(goal, false).use {
            assertEquals(lastRequest.toString(), 2, lastRequest.getJSONArray("history").length())
            it.reply("""{"tool":"finish","done":"Both visible","proof":[${ref("Lines Icons")}]}""")
        }
        finish(true, "Lines Icons")
    }

    @Test fun waitingForAResultCanVerifyALateValueWithoutRepeatingTheTap() {
        val goal = "Show me the tidal charts when ready"
        start(goal, "--ez pairedButtons false --es section Tides --ez lagging true", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Tides")}}""")
        }
        request(goal, false).use {
            ref("History")
            it.reply("""{"tool":"look","wait":true}""")
        }
        request(goal, false).use {
            val proof = ref("First section")
            assertEquals(1, lastRequest.getJSONArray("history").length())
            it.reply("""{"tool":"finish","done":"Here it is","proof":[$proof]}""")
        }
        finish(true, "First section")
    }

    @Test fun aSequenceChecksEachResultAndDropsTheRestOnAnUnexpectedChange() {
        val goal = "Layer the contours and landmarks"
        for (change in listOf("replace", "newTitle", null)) {
            val args = "--ez pairedButtons false --ez layers true" + (change?.let { " --ez $it true" } ?: "")
            start(goal, args, "No taps")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","taps":[${ref("Contours")},${ref("Landmarks")}],"watch":${ref("No taps")}}""")
            }
            request(goal, false).use {
                assertEquals(if (change != null) 1 else 2, lastRequest.getJSONArray("history").length())
                if (change != null) {
                    ref(if (change == "replace") "Unexpected" else "Different atlas")
                    it.reply("""{"tool":"speak","blocked":"The map changed."}""")
                } else {
                    it.reply("""{"tool":"finish","done":"Both visible","proof":[${ref("Lines Icons")}]}""")
                }
            }
            finish(change == null, if (change != null) "Lines" else "Lines Icons")
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aLateControlBeforeCaptureAppearsWithItsMatchingPictureOnTheFirstTurn() {
        val goal = "What does this screen say?"
        scene("--ez pairedButtons false --ez deferred true --ez actionable true", "Updates", true)
        val source = checkNotNull(service.tree.selectionSource())
        val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
        val status = root.findAccessibilityNodeInfosByText("Updates").single()
        val previous = PipTiming.onStage
        try {
            PipTiming.onStage = { stage ->
                if (stage == "screen_ready") {
                    PipTiming.onStage = previous
                    service.captureInterval.begin(source.windowId, android.os.SystemClock.uptimeMillis())
                    check(status.performAction(AccessibilityNodeInfo.ACTION_SELECT))
                }
            }
            request(goal).use {
                val id = ref("Encoding")
                assertTrue(receivedImage)
                it.reply("""{"tool":"finish","answer":"Encoding","proof":[$id]}""")
            }
            shows(view("pip_answer_text").text("Encoding"))
        } finally {
            PipTiming.onStage = previous
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aDistantStatusLineCanChangeDuringInferenceButNearbyOrAmbiguousControlsNeedAFreshDecision() {
        val goal = "Bring up the waterways section"
        val cases = listOf(
            "" to true, "--ez actionable true" to false,
            "--es flatStatus Waterways" to false, "--es flatStatus Encoding --ez adjacent true" to false,
            "--es flatStatus Encoding" to true
        )
        for ((extra, allowed) in cases) {
            start(goal, "--ez pairedButtons false --es section Waterways --ez deferred true $extra",
                "Updates", picture = true)
            request(goal, false).use {
                val source = checkNotNull(service.tree.selectionSource())
                val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
                val updates = root.findAccessibilityNodeInfosByText("Updates").single()
                assertTrue(updates.performAction(AccessibilityNodeInfo.ACTION_SELECT))
                if ("Waterways" in extra) {
                    assertTrue(waitUntil(3000) { device.findObjects(By.text("Waterways")).size == 2 })
                } else shows(By.text("Encoding"))
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Waterways")}}""")
            }
            request(goal, false).use {
                if (!allowed) {
                    assertFalse(lastRequest.has("history"))
                    assertTrue(lastRequest.has("lastResult"))
                    it.reply("""{"tool":"speak","blocked":"The controls changed."}""")
                } else {
                    assertTrue(lastRequest.toString(), lastRequest.has("history"))
                    it.reply("""{"tool":"finish","done":"Open","proof":[${ref("First section")}]}""")
                }
            }
            finish(allowed, if (allowed) "First section" else "No taps")
            main { service.hide() }
        }
    }

    @Test fun aLatePanelCanBeInspectedWithoutRepeatingTheOriginalPress() {
        val goal = "Select the terrace section"
        for (option in listOf("extend", "late")) {
            start(goal, "--ez expand true --ez $option true", "No selection")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Sections")}}""")
            }
            request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                if (option == "extend") ref("Summits")
                assertFalse(lastRequest.getJSONArray("screen").toString().contains("Terraces"))
                it.reply("""{"tool":"look","wait":true}""")
            }
            request(goal, false).use {
                assertEquals(1, lastRequest.getJSONArray("history").length())
                it.reply("""{"tool":"do","tap":${ref("Terraces")}}""")
            }
            request(goal, false).use {
                it.reply("""{"tool":"finish","done":"Terraces shown","proof":[${ref("Terraces visible")}]}""")
            }
            finish(true, "Terraces visible")
            main { service.hide() }
        }
    }

    private fun startSpectrum(goal: String, extra: String = "") {
        start(goal, "--ez pairedButtons false --ez spectrum true $extra", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Animate spectrum")},"watch":${ref("No taps")}}""")
        }
    }

    private fun nextBand(from: Int, reading: String = "Band ${from + 1}") {
        val source = checkNotNull(service.tree.selectionSource())
        val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
        val display = root.findAccessibilityNodeInfosByText("Band $from").single()
        assertTrue(display.performAction(AccessibilityNodeInfo.ACTION_SELECT))
        shows(By.text(reading))
    }

    @Test fun aMovingDisplayNeedsFreshProofOfStateAndCannotCreditARevertedReading() {
        val goal = "Set the spectrum in motion"
        for (last in listOf("Band 3", "No taps", "Band 2")) {
            val moving = last == "Band 3"
            startSpectrum(goal, if (last == "No taps") "--ez resetReading true" else "")
            request(goal, false).use {
                val proof = listOf(ref("Band 1"), ref("Freeze graph"))
                nextBand(1)
                it.reply("""{"tool":"finish","done":"Band 1 is showing","proof":$proof}""")
            }
            request(goal, false).use {
                val state = ref("Freeze graph")
                ref("Band 2")
                assertTrue(lastRequest.toString(), lastRequest.has("lastResult"))
                assertEquals(lastRequest.toString(), listOf(state).toString(), lastRequest.optJSONArray("changed")?.toString())
                if (last != "Band 2") nextBand(2, last)
                it.reply("""{"tool":"finish","done":"The spectrum is moving at Band 2","proof":[$state]}""")
            }
            if (!moving) request(goal, false).use {
                if (last == "No taps") assertFalse(lastRequest.has("changed"))
                it.reply("""{"tool":"speak","blocked":"The display stopped changing."}""")
            }
            finish(moving, last)
            assertFalse(visible("screen_progress").text.orEmpty().contains("Band 2"))
            if (moving) shows(view("screen_progress").text(context.getString(R.string.pip_updating, "Freeze graph")))
            main { service.hide() }
        }
    }

    @Test fun changingValuesCannotKeepFailedVerificationAlive() {
        val goal = "Turn on the spectrum display and tell me the exact band"
        startSpectrum(goal)
        for (band in 1..3) request(goal, false).use {
            val proof = ref("Band $band")
            nextBand(band)
            it.reply("""{"tool":"finish","done":"Showing band $band","proof":[$proof]}""")
        }
        finish(false, "Band 4")
        shows(By.text("Freeze graph"))
    }

    @Test fun anUnrelatedCounterCannotAdvanceAnInertSequence() {
        val goal = "Layer the contours and landmarks"
        start(goal, "--ez pairedButtons false --ez layers true --ez ticker true", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","taps":[${ref("Contours")},${ref("Landmarks")}],"watch":${ref("Quiet")}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.optJSONArray("history")?.length() ?: 0 <= 1)
            assertFalse(lastRequest.has("changed"))
            it.reply("""{"tool":"speak","blocked":"I could not verify a related result."}""")
        }
        finish(false, "No taps")
    }

    @Test fun takesAConditionalRouteAcrossViewsAndReplansIfTheLandmarkIsMissing() {
        val goal = "Could you bring up the terraces in the sections list?"
        for (matches in listOf(true, false)) {
            start(goal, "--ez expand true --ez extend true", "No selection")
            val landmark = if (matches) "Summits" else "Ridges"
            request(goal, false).use {
                val id = ref("Sections")
                it.reply("""{"tool":"do","mode":"act","strategy":"Choose a section","tap":$id,"then":[{"expect":"$landmark","tap":"Terraces"}]}""")
            }
            if (!matches) request(goal, false).use {
                assertEquals(1, lastRequest.getJSONArray("history").length())
                assertTrue(lastRequest.getString("lastResult").contains("not sent"))
                ref("No selection")
                it.reply("""{"tool":"do","tap":${ref("Terraces")},"strategy":"Use the actual list"}""")
            }
            request(goal, false).use {
                assertEquals(2, lastRequest.getJSONArray("history").length())
                assertEquals(if (matches) "Choose a section" else "Use the actual list",
                    lastRequest.getString("currentStrategy"))
                it.reply("""{"tool":"finish","done":"Terraces shown","proof":[${ref("Terraces visible")}]}""")
            }
            finish(true, "Terraces visible")
            main { service.hide() }
        }
    }

    @Test fun aNewPanelAllowsNavigationButItsChoicesDoNotProveTheOutcome() {
        val goal = "Show the view for the terraces from the list of sections"
        start(goal, "--ez expand true", "No selection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Sections")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"finish","done":"Terraces shown","proof":[${ref("Terraces")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"do","tap":${ref("Terraces")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"finish","done":"Terraces shown","proof":[${ref("Terraces visible")}]}""")
        }
        finish(true, "Terraces visible")
    }

    @Test fun anUnrelatedBannerCannotAdvanceASequenceOrProveTheResult() {
        val goal = "Layer the contours and landmarks"
        for (notice in listOf("banner", "rotateNotice")) {
            start(goal, "--ez pairedButtons false --ez layers true --ez $notice true", "No taps")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","taps":[${ref("Contours")},${ref("Landmarks")}]}""")
            }
            val changed = if (notice == "banner") "New issue available" else "More news"
            request(goal, false).use {
                assertEquals(1, lastRequest.getJSONArray("history").length())
                it.reply("""{"tool":"finish","done":"Looks good","proof":[${ref(changed)}]}""")
            }
            finish(false, changed)
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aFloatingControlOverACardUsesTheTopNativeNode() {
        val goal = "Press the magnifying glass over the map"
        val configurations = mapOf(
            "" to "open",
            "--ez edgeMask true --es purpose edit_item" to "open",
            "--ez edgeMask false" to "stop",
            "--es purpose submit_purchase" to "stop",
            "--ez nested true" to "ambiguous"
        )
        for ((flags, expected) in configurations) {
            val options = "--ez icons true --ez floating true $flags"
            start(goal, options, "Waiting", picture = true)
            request(goal, false).use {
                assertTrue(receivedImage)
                val target = device.findObject(By.clazz("android.widget.ImageButton").pkg(inst.context.packageName))
                    .visibleBounds
                val x = target.centerX() * 1000 / device.displayWidth
                val y = target.centerY() * 1000 / device.displayHeight
                it.reply("""{"tool":"do","mode":"act","tap":[$x,$y]}""")
            }
            if (expected != "stop") request(goal, false).use {
                if (expected == "ambiguous") {
                    assertFalse(lastRequest.has("history"))
                    assertTrue(lastRequest.has("lastResult"))
                    it.reply("""{"tool":"speak","blocked":"I cannot separate those controls."}""")
                } else {
                    assertTrue(lastRequest.toString(), lastRequest.has("history"))
                    it.reply("""{"tool":"finish","done":"Search visible","proof":[${ref("Lookup active")}]}""")
                }
            }
            finish(expected == "open", if (expected == "open") "Lookup" else "Waiting")
            main { service.hide() }
        }
    }

    @Test fun anUnlabelledRowNeedsAnUnambiguousCaptionAndNoCompetingAction() {
        val goal = "Bring up Mallow's details"
        val scene = "--ez icons true --ez embedded true --ez card true"
        for (plain in listOf(true, false)) {
            start(goal, scene + if (plain) " --ez captionsOnly true" else "", "Waiting")
            request(goal, false).use {
                assertEquals(plain, row("Mallow").getString(3).contains("tap"))
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Mallow")}}""")
            }
            request(goal, false).use {
                assertEquals(plain, lastRequest.has("history"))
                if (plain) it.reply("""{"tool":"finish","done":"Opened","proof":[${ref("Details shown")}]}""")
                else it.reply("""{"tool":"speak","blocked":"There are competing actions in this row."}""")
            }
            finish(plain, if (plain) "Opened parent" else "Waiting")
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun usesTheNestedIconWithoutOpeningOrHoldingTheContainingRow() {
        val goal = "Bring up the magnifier for Mallow"
        for (option in listOf(" --ez card true", "")) {
            start(goal, "--ez icons true --ez embedded true$option", "Waiting", picture = true)
            fun propose(): String {
                assertTrue(receivedImage)
                val rows = lastRequest.getJSONArray("screen")
                val icon = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(2) == "icon" }
                val box = icon.getJSONArray(4)
                val x = (box.getInt(0) + box.getInt(2)) / 2
                val y = (box.getInt(1) + box.getInt(3)) / 2
                val tap = if (option.isBlank()) icon.getInt(0).toString() else "[$x,$y]"
                return """{"tool":"do","mode":"act","tap":$tap}"""
            }
            request(goal, false).use { it.reply(propose()) }
            var response = request(goal, false)
            // A fading scroll bar can obscure the edge of this icon. Reinspect once before any dispatch.
            if (!lastRequest.has("history")) {
                response.use {
                    assertTrue(lastRequest.has("lastResult"))
                    shows(By.text("Waiting"))
                    it.reply(propose())
                }
                response = request(goal, false)
            }
            response.use {
                assertEquals(1, lastRequest.getJSONArray("history").length())
                it.reply("""{"tool":"finish","done":"Lookup active","proof":[${ref("Lookup active")}]}""")
            }
            finish(true, "Lookup")
            main { service.hide() }
        }
    }

    // A moving dialog may require a fresh proposal. Never repeat after any Android attempt.
    private fun afterPanelAction(goal: String, prior: Int, proposal: () -> String): Socket {
        var response = request(goal, false)
        val attempts = AtomicInteger()
        val previous = PipTiming.onStage
        PipTiming.onStage = { if (it == "native_attempt") attempts.incrementAndGet() }
        fun sent() = lastRequest.optJSONArray("history")?.length() ?: 0
        try {
            repeat(3) { index ->
                response.use {
                    assertEquals(prior, sent())
                    assertEquals(0, attempts.get())
                    if (index > 0) {
                        assertTrue(lastRequest.getBoolean("foregroundPanel"))
                        assertTrue(lastRequest.getString("lastResult").contains("No action was sent."))
                    }
                    it.reply(proposal())
                }
                response = request(goal, false)
                if (sent() == prior + 1) {
                    assertEquals(1, attempts.get())
                    return response
                }
            }
            error("No confirmed action after refreshed observations")
        } catch (error: Throwable) {
            response.close()
            throw error
        } finally {
            PipTiming.onStage = previous
        }
    }

    @Test fun aLateModalRetiresAnInFlightDecisionAndNeedsNewEvidenceOnReturn() {
        val goal = "Choose Dusk for this draft"
        start(goal, "--ez observation true --ez picker true --es row Palette", "Palette")
        request(goal, false).use { old ->
            ref("Palette")
            val source = checkNotNull(service.tree.selectionSource())
            val root = checkNotNull(service.windows.single { it.id == source.windowId }.root)
            val trigger = root.findAccessibilityNodeInfosByText("Draft").single()
            assertTrue(trigger.performAction(AccessibilityNodeInfo.ACTION_SELECT))
            shows(By.text("Choose a palette"))
            old.soTimeout = 4_000
            assertEquals(-1, old.getInputStream().read())
        }
        afterPanelAction(goal, 0) {
            assertTrue(lastRequest.getBoolean("foregroundPanel"))
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Draft"))
            assertFalse(lastRequest.has("history"))
            """{"tool":"do","mode":"act","tap":${ref("Dusk")}}"""
        }.use {
            assertEquals(1, lastRequest.getJSONArray("history").length())
            it.reply("""{"tool":"finish","done":"Selected","proof":[${ref("Draft")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"finish","done":"Selected","proof":[${ref("Dusk selected")}]}""")
        }
        finish(true, "Dusk selected")
    }

    @Test fun followsANativeDialogAcrossAFieldEditAndChecksTheResultOnTheOriginalPage() {
        val goal = "Give this collection the label Watercolors"
        for (panel in listOf(" --ez inline true --ez reflow true", " --ez inline true", "")) {
            start(goal, "--ez collection true$panel", "Empty collection")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
            }
            afterPanelAction(goal, 1) {
                if (panel.isEmpty()) assertFalse(lastRequest.has("changed"))
                """{"tool":"do","ref":${ref("Label")},"type":"Watercolors"}"""
            }.use {
                val rows = lastRequest.getJSONArray("screen")
                assertFalse(rows.toString().contains("Watercolors"))
                assertFalse(lastRequest.has("lastResult"))
                it.reply("""{"tool":"do","tap":${ref("Apply")}}""")
            }
            request(goal, false).use {
                it.reply("""{"tool":"finish","done":"Label applied","proof":[${ref("Watercolors")}]}""")
            }
            finish(true, "Watercolors")
            main { service.hide() }
        }
    }

    @Test fun returningToAnUnchangedParentCannotProveTheEditWasSaved() {
        val goal = "Call the collection Watercolors"
        start(goal, "--ez collection true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        afterPanelAction(goal, 1) {
            """{"tool":"do","ref":${ref("Label")},"type":"Watercolors"}"""
        }.use {
            it.reply("""{"tool":"do","tap":${ref("Cancel")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"finish","done":"Saved","proof":[${ref("Empty collection")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"The label is still missing."}""")
        }
        finish(false, "Empty collection")
    }

    @Test fun aDraftSpansRepeatedFieldsWithoutExposingValuesOrLosingTheFirstEdit() {
        val goal = "Leave Aspen on the West card and Tamarack on the East card as drafts"
        start(goal, "--ez cards true", "East")
        fun field(title: String): Int {
            val groups = lastRequest.getJSONArray("siblings")
            val card = ref(title)
            val group = (0 until groups.length()).map { i ->
                val ids = groups.getJSONArray(i)
                (0 until ids.length()).map(ids::getInt)
            }.single { card in it }
            return group.single { it != card }
        }
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","plan":["West","East"],"type":"Aspen","ref":${field("West")},"anchor":${ref("West")}}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Aspen"))
            it.reply("""{"tool":"do","check":[[1,${field("West")}]],"type":"Tamarack","ref":${field("East")},"anchor":${ref("East")},"leave":true}""")
        }
        request(goal, false).use {
            assertEquals(1, lastRequest.getJSONArray("verifiedSteps").getInt(0))
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("Tamarack"))
            it.reply("""{"tool":"finish","entry":true}""")
        }
        finish(true, "Tamarack")
        val items = device.findObjects(By.clazz("android.widget.EditText").pkg(inst.context.packageName))
        assertEquals(listOf("Tamarack", "Aspen"), items.sortedBy { it.visibleBounds.top }.map { it.text })
    }

    @Test fun aReplacementEditorWithIdenticalTextAndLabelCannotInheritTheDraft() {
        val goal = "Give this collection the label Rosewood"
        start(goal, "--ez collection true --ez inline true --ez reflow true --ez replaceField true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Rosewood"}""")
        }
        finish(false, "Empty collection")
        shows(By.clazz("android.widget.EditText").text("Rosewood"))
    }

    @Test fun aDialogWithAPrivateFieldStopsAtTheFirstReadWithoutAnotherRequest() {
        val goal = "Name the collection Aspen"
        for (option in listOf("personField", "privateId")) {
            start(goal, "--ez collection true --ez $option true", "Empty collection")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
            }
            finish(false, "Edit collection")
            shows(view("screen_progress").text(context.getString(R.string.pip_private_field)))
            assertFalse(device.hasObject(By.text("Aspen")))
            val timeout = server.soTimeout
            try {
                server.soTimeout = 300
                server.accept().use { error("A private dialog was sent") }
            } catch (_: SocketTimeoutException) {
                main { service.hide() }
            } finally {
                server.soTimeout = timeout
            }
        }
    }

    @Test fun anEditWhichChangesASecondFieldStopsBeforeApply() {
        val goal = "Name the collection Sundial"
        for (extra in listOf(" --ez prefilled true", "")) {
            start(goal, "--ez collection true --ez inline true --ez linked true$extra", "Empty collection")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
            }
            request(goal, false).use {
                assertFalse(lastRequest.toString().contains("Stonebridge"))
                it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Sundial"}""")
            }
            finish(false, "Empty collection")
            shows(By.clazz("android.widget.EditText").text("Unrequested"))
            main { service.hide() }
        }
    }

    @Test fun dismissingTheKeyboardPreservesTheFieldCheckBeforeApply() {
        val goal = "Label this collection Northwind"
        start(goal, "--ez collection true --ez inline true --ez keyboard true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        request(goal, false).use {
            assertTrue(waitUntil(4000) { service.keyboardVisible() })
            it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Northwind"}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.toString(), lastRequest.optBoolean("keyboardVisible"))
            it.reply("""{"tool":"do","key":"hide_keyboard"}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.toString(), lastRequest.optBoolean("keyboardVisible"))
            it.reply("""{"tool":"do","tap":${ref("Apply")}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.toString(), lastRequest.has("changed"))
            it.reply("""{"tool":"finish","done":"Label applied","proof":[${ref("Northwind")}]}""")
        }
        finish(true, "Northwind")
    }

    @Test fun aDraftOnlyGoalUsesTheActualFieldAndNeverTapsApply() {
        val goal = "Put Far North in the label field and leave it there"
        for (edit in listOf(false, true)) {
            start(goal, "--ez collection true", "Empty collection")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
            }
            request(goal, false).use {
                it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Far North","leave":true}""")
            }
            request(goal, false).use {
                val field = By.clazz("android.widget.EditText").pkg(inst.context.packageName)
                assertFalse(lastRequest.getJSONArray("screen").toString().contains("Far North"))
                if (edit) device.findObject(field).text = "Near Pole"
                try {
                    it.reply("""{"tool":"finish","entry":true}""")
                } catch (closed: IOException) {
                    if (!edit) throw closed
                }
            }
            finish(!edit, if (edit) "Near Pole" else "Far North")
            shows(By.text("Edit collection").pkg(inst.context.packageName))
            shows(By.clazz("android.widget.EditText").pkg(inst.context.packageName))
            main { service.hide() }
        }
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun discoveringASearchKeyDoesNotTurnADraftIntoPermissionToSubmit() {
        val goal = "Leave Far North in the label field"
        start(goal, "--ez collection true --ez searchAction true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Far North","leave":true}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.optBoolean("searchKey"))
            it.reply("""{"tool":"do","tap":${ref("Apply")}}""")
        }
        finish(false, "Edit collection")
        shows(By.clazz("android.widget.EditText").text("Far North"))
    }

    @Test fun enteredTextIsNotEvidenceOfAnAppliedChange() {
        val goal = "Apply a label named Far North"
        start(goal, "--ez collection true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"do","ref":${ref("Label")},"type":"Far North"}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"finish","entry":true}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"The label is still a draft."}""")
        }
        finish(false, "Edit collection")
        shows(By.clazz("android.widget.EditText").text("Far North"))
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test fun aNamedIconInTheAppDrawerHasAVerifiableDestination() {
        val app = typedApp()
        val label = app.label
        val goal = "Go into $label and tell me which labels are visible"
        main {
            context.agentScreenAccess = true
            check(service.showHandle())
        }
        visible("control_handle")
        // A recently used app can also appear as a suggestion on the home screen.
        device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2,
            device.displayHeight / 8, 18)
        shows(By.text(label))
        device.waitForIdle()
        val source = checkNotNull(waitFor(4_000) {
            service.tree.selectionSource()?.takeIf { window ->
                service.tree.agentSnapshot(window) { true }?.targets?.any { it.label == label } == true
            }
        })
        service.tree.settledFixture(source)
        request(goal).use { it.reply("""{"tool":"look","picture":false}""") }
        request(goal, false).use {
            // A launcher can show both a suggestion and a grid cell for the same app.
            val screen = lastRequest.getJSONArray("screen")
            val rows = (0 until screen.length()).map(screen::getJSONArray).associate { row ->
                row.getInt(0) to row.getString(1)
            }
            val groups = lastRequest.getJSONArray("siblings")
            val anchored = (0 until groups.length()).map(groups::getJSONArray).firstNotNullOfOrNull { group ->
                val ids = (0 until group.length()).map(group::getInt)
                val cell = ids.singleOrNull { rows[it] == label } ?: return@firstNotNullOfOrNull null
                val sibling = ids.firstOrNull { id -> cell != id && rows.values.count { it == rows[id] } == 1 }
                sibling?.let { cell to it }
            }
            if (anchored == null) it.reply("""{"tool":"do","mode":"read","tap":${ref(label)}}""")
            else it.reply("""{"tool":"do","mode":"read","tap":${anchored.first},"anchor":${anchored.second}}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.toString(), lastRequest.getJSONArray("history").getString(0)
                .contains("foreground verified"))
            assertEquals(app.packageName, device.currentPackageName)
            val rows = lastRequest.getJSONArray("screen")
            val cited = (0 until rows.length()).map(rows::getJSONArray).first { it.getString(1).isNotBlank() }
            val answer = org.json.JSONObject.quote(cited.getString(1))
            it.reply("""{"tool":"finish","answer":$answer,"proof":[${cited.getInt(0)}]}""")
        }
        visible("pip_answer_text")
    }

    @Test fun aBlankLaunchWaitsForUsableRowsAndStopRetiresALateResult() = withSearchFixture {
        val goal = "Which region is listed in Meadow Index?"
        main { context.agentVision = false }
        for (stop in listOf(false, true)) {
            request(goal).use {
                it.reply("""{"tool":"do","mode":"read","open":"Meadow Index"}""")
            }
            if (stop) {
                device.awaitFixtureSource(service.tree)
                visible("screen_cancel").click()
                visible("control_handle")
                shows(By.text("Southern basin"))
                server.soTimeout = 500
                try {
                    server.accept().use { error("A stopped task asked the planner to read a late result") }
                } catch (_: SocketTimeoutException) {
                    assertFalse(device.hasObject(view("pip_answer_text")))
                }
            } else {
                request(goal, false).use {
                    assertFalse(lastRequest.getBoolean("picture"))
                    it.reply("""{"tool":"finish","answer":"Southern basin","proof":[${ref("Southern basin")}]}""")
                }
                shows(view("pip_answer_text").text("Southern basin"))
                main { service.hide() }
                device.pressBack()
                device.pressHome()
                device.waitForIdle()
            }
        }
    }

    @Test fun aNativeQueryChecksTheRealResultsAndRetiresPreviousScreenData() = withSearchFixture {
        val goal = "Search Meadow Index for cedar"
        val previous = PreviousExchange("Which shade is active?", "Sunlit ochre",
            earlier = listOf(PreviousExchange("Which label?", "Archipelago")))
        val origin = checkNotNull(service.tree.sessionSource())
        main {
            check(service.showHandle())
            check(service.beginAgent(goal, checkNotNull(ModelSession.current), origin.windowId, previous = previous))
        }
        request(goal, false).use {
            assertEquals(previous.answer, lastRequest.getJSONObject("previous").getString("answer"))
            it.reply("""{"tool":"do","mode":"act","open":"Meadow Index","search":"cedar","resultsOnly":true}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.toString().contains("Archipelago"))
            assertFalse(lastRequest.toString().contains("Sunlit ochre"))
            assertEquals(previous.goal, lastRequest.getJSONObject("previous").getString("goal"))
            // The title alone must be insufficient even after the result row is on screen.
            shows(By.text("cedar grove").pkg(inst.context.packageName))
            it.reply("""{"tool":"finish","done":"Results found","proof":[${ref("Search results for cedar")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            val proof = listOf(ref("Search results for cedar"), ref("cedar grove"))
            it.reply("""{"tool":"finish","done":"Results visible","proof":$proof}""")
        }
        finish(true, "cedar grove")
        shows(view("screen_progress").text(context.getString(R.string.agent_results, "cedar")))
        assertTrue(waitUntil(3_000) {
            val visibleResult = device.findObject(By.text("cedar grove")).visibleBounds
            listOf("agent_panel", "pip_redirect_input", "control_handle").none {
                Rect.intersects(visible(it).visibleBounds, visibleResult)
            }
        })
    }

    @Test fun anAppNameInQuotedTextIsNotTheRequestedDestination() = withSearchFixture {
        val other = typedApp().label
        val goal = "In Meadow Index, look up «$other»"
        request(goal).use {
            it.reply("""{"tool":"do","mode":"act","open":"$other"}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.has("history"))
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"do","open":"Meadow Index","mode":"act","search":"$other","resultsOnly":true}""")
        }
        request(goal, false).use {
            val proof = listOf(ref("Search results for $other"), ref("$other grove"))
            it.reply("""{"tool":"finish","done":"Results visible","proof":$proof}""")
        }
        finish(true, "$other grove")
    }

    @Test fun nativeSearchDoesNotProveThatAnItemWasChosen() = withSearchFixture {
        val goal = "Search Meadow Index for alder, select a match, then open its details"
        request(goal).use {
            it.reply("""{"tool":"do","mode":"act","open":"Meadow Index","search":"alder","plan":["Choose an item","Open details"]}""")
        }
        request(goal, false).use {
            val proof = listOf(ref("Search results for alder"), ref("alder grove"))
            it.reply("""{"tool":"finish","check":[[1,${proof.first()}]],"done":"Item selected","proof":$proof}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertFalse(lastRequest.has("verifiedSteps"))
            it.reply("""{"tool":"speak","blocked":"The result is plain text."}""")
        }
        finish(false, "alder grove")
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun anUnlabeledSearchKeyCannotSubmitPartOfAPersonalQuery() {
        val goal = "Search for my moonstone"
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.EditorInputActivity")
        shows(By.text("Idle"))
        device.awaitFixtureSource(service.tree)
        main { context.agentScreenAccess = true }
        request(goal).use { it.reply("""{"tool":"look","picture":false}""") }
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","ref":${ref("Discover a title")},"type":"moonstone"}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.toString(), lastRequest.optBoolean("searchKey"))
            it.reply("""{"tool":"do","key":"search"}""")
        }
        finish(false, "Idle")
        assertFalse(device.hasObject(By.text("Searching")))
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test fun aVerifiedQueryKeepsItsResultsUsableWithoutRevealingAnExistingDraft() {
        val goal = "Search for shale and open Plateau 3"
        start(goal, "--ez touchList true --ez occupied true", "Plateau 3", picture = true)
        request(goal, false).use {
            assertFalse(receivedImage)
            assertFalse(lastRequest.toString().contains("Retained draft"))
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("gesture"))
            it.reply("""{"tool":"speak","blocked":"An earlier search is present."}""")
        }
        finish(false, "Retained draft")
        main { service.hide() }
        start(goal, "--ez touchList true", "Plateau 3", picture = true)
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","type":"shale","ref":${ref("Search")}}""")
        }
        var after = request(goal, false)
        if (lastRequest.optBoolean("keyboardVisible")) {
            after.use { it.reply("""{"tool":"do","key":"hide_keyboard"}""") }
            after = request(goal, false)
        }
        after.use {
            assertTrue(lastRequest.toString(), receivedImage && lastRequest.has("masked"))
            assertFalse(lastRequest.getJSONArray("screen").toString().contains("shale"))
            val bytes = Base64.decode(checkNotNull(picture).substringAfter(','), Base64.DEFAULT)
            val pixels = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val top = checkNotNull(device.findObject(By.text("shale"))).visibleCenter.y
            val y = top * pixels.height / device.displayHeight
            assertTrue((0 until pixels.width).all { x -> pixels.getPixel(x, y) and 0xffffff == 0 })
            pixels.recycle()
            assertTrue(lastRequest.toString(), lastRequest.getJSONArray("screen").toString().contains("gesture"))
            it.reply("""{"tool":"do","tap":${ref("Plateau 3")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"finish","done":"Region 3","proof":[${ref("Region 3")}]}""")
        }
        finish(true, "Region 3")
    }

    @Test fun aPrivateSearchCannotBeShortenedToSendASubstring() {
        val goal = "Search for my moonstone"
        start(goal, "--ez collection true --ez search true", "Empty collection")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Add a label")}}""")
        }
        request(goal, false).use {
            it.reply("""{"tool":"do","ref":${ref("Search")},"type":"moonstone"}""")
        }
        finish(false, "Edit collection")
        assertFalse(device.hasObject(By.text("moonstone")))
    }

    @Test fun aModelCannotTurnAdviceIntoAPressOrUseAnOpenOnlyTurnToEdit() {
        val surface = "--ez pairedButtons false --es section Glacier"
        for (mode in listOf("open", "act")) {
            val goal = if (mode == "open") "Bring up the available sections" else "Which section should I choose?"
            start(goal, surface, "No taps")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"$mode","tap":${ref("Glacier")}}""")
            }
            if (mode == "open") request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                assertFalse(lastRequest.has("history"))
                it.reply("""{"tool":"speak","blocked":"No launch requested."}""")
            }
            finish(false, "No taps")
            main { service.hide() }
        }
    }

    @Test fun openingASectionDoesNotVerifyAnEditEvenIfAHeadingChanged() {
        val goal = "Put a new track in the list and then reorder it"
        start(goal, "--ez sections true --ez heading true", "Recent activity")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","plan":["Add a track","Reorder"],"tap":${ref("Tracks")}}""")
        }
        request(goal, false).use {
            val empty = ref("Nothing here yet")
            it.reply("""{"tool":"finish","done":"Added","check":[[1,$empty]],"proof":[$empty]}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.toString(), lastRequest.has("verifiedSteps"))
            val selected = ref("Tracks")
            it.reply("""{"tool":"finish","done":"Done","check":[[1,$selected]],"proof":[$selected]}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.toString(), lastRequest.has("verifiedSteps"))
            it.reply("""{"tool":"speak","blocked":"I could only switch sections."}""")
        }
        finish(false, "Nothing here yet")
    }

    @Test fun switchingTabsCanVerifyTheSelectionButCannotStandInForAnotherOutcome() {
        for (select in listOf(true, false)) {
            val goal = if (select) "Switch over to Tracks" else "Create an untitled track"
            val outcome = if (select) "Tracks" else "Create a track"
            start(goal, "--ez sections true --ez heading true", "Recent activity")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","plan":["$outcome"],"tap":${ref("Tracks")}}""")
            }
            request(goal, false).use {
                it.reply("""{"tool":"finish","done":"Done","proof":[${ref("Tracks")}]}""")
            }
            if (!select) request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                it.reply("""{"tool":"speak","blocked":"I could only switch sections."}""")
            }
            finish(select, "Nothing here yet")
            main { service.hide() }
        }
    }

    @Test fun changingFromReadingToActingCannotReuseAReadingAsProofOfProgress() {
        val goal = "Display both map layers"
        start(goal, "--ez pairedButtons false --ez layers true", "No taps")
        request(goal, false).use {
            val seen = ref("Contours")
            it.reply("""{"tool":"do","mode":"read","plan":["Lines visible","Icons visible"],"check":[[1,$seen]],"tap":999}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"do","mode":"act","tap":${ref("Landmarks")}}""")
        }
        request(goal, false).use {
            assertFalse(lastRequest.toString(), lastRequest.has("verifiedSteps"))
            it.reply("""{"tool":"finish","done":"Both layers are visible","proof":[${ref("Icons")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"speak","blocked":"The other layer is still off."}""")
        }
        finish(false, "Icons")
    }

    @Test fun aSecondChoiceThatRevertsTheFirstReopensItsPlanStep() {
        val goal = "Show rivers and hills together"
        for (exclusive in listOf(false, true)) {
            val restriction = if (exclusive) " --ez exclusive true" else ""
            start(goal, "--ez overlays true$restriction", "Rivers")
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","plan":["Rivers","Hills"],"tap":${ref("Rivers")}}""")
            }
            request(goal, false).use {
                shows(By.text("Rivers").checked(true))
                it.reply("""{"tool":"do","check":[[1,${ref("Rivers")}]],"tap":${ref("Hills")}}""")
            }
            request(goal, false).use {
                shows(By.text("Rivers").checked(!exclusive))
                shows(By.text("Hills").checked(true))
                assertEquals(!exclusive, lastRequest.has("verifiedSteps"))
                it.reply("""{"tool":"finish","done":"Both visible","proof":[${ref("Hills")}]}""")
            }
            if (exclusive) request(goal, false).use {
                assertTrue(lastRequest.has("lastResult"))
                it.reply("""{"tool":"speak","blocked":"The app turned rivers off."}""")
            }
            finish(!exclusive, "Hills")
            main { service.hide() }
        }
    }

    @Test fun aPlanCannotLoseAnUnfinishedOutcomeWhenTheModelChangesItsMind() {
        val goal = "I would like both map layers visible"
        start(goal, "--ez pairedButtons false --ez layers true", "No taps")
        request(goal, false).use {
            it.reply("""{"tool":"do","mode":"act","plan":["Show lines","Show icons"],"taps":[${ref("Contours")},${ref("Landmarks")}],"watch":${ref("No taps")}}""")
        }
        request(goal, false).use {
            shows(By.text("Landmarks"))
            it.reply("""{"tool":"finish","plan":["Show lines"],"done":"Both visible","proof":[${ref("Lines")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            assertEquals(2, lastRequest.getJSONArray("plan").length())
            val row = ref("Lines")
            it.reply("""{"tool":"finish","check":[[1,$row]],"done":"Both visible","proof":[${ref("Contours visible")}]}""")
        }
        request(goal, false).use {
            assertTrue(lastRequest.has("lastResult"))
            it.reply("""{"tool":"do","check":[[1,${ref("Lines")}]],"tap":${ref("Landmarks")}}""")
        }
        request(goal, false).use {
            assertEquals(1, lastRequest.getJSONArray("verifiedSteps").getInt(0))
            it.reply("""{"tool":"finish","done":"Both visible","proof":[${ref("Lines Icons")}]}""")
        }
        finish(true, "Lines Icons")
    }
}
