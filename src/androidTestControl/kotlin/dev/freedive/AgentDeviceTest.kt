package dev.freedive

import android.app.UiAutomation
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Opt in only on a dedicated, empty device. The host provides a real model through adb reverse.
class AgentDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private lateinit var device: UiDevice
    private var attached = false
    private fun view(id: String) = By.res(context.packageName, id)
    private fun visible(selector: BySelector, seconds: Int = 8): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), seconds * 1000L)) { "Missing $selector" }

    private fun field(id: String): UiObject2 {
        val density = context.resources.displayMetrics.density
        val edge = (36 * density).toInt()
        repeat(10) {
            val match = device.findObject(view(id))
            val center = match?.visibleBounds?.centerY()
            // UI Automator reports fields clipped behind a status or gesture bar as visible.
            if (match != null && center != null && center in edge..device.displayHeight - edge) return match
            val page = device.findObject(By.pkg(context.packageName).clazz("android.widget.ScrollView"))
                ?: return visible(view(id))
            val direction = if (center != null && center < edge) Direction.UP else Direction.DOWN
            if (!page.scroll(direction, if (match == null) .45f else .22f, (500 * density).toInt())) {
                return visible(view(id))
            }
        }
        error("Could not scroll to $id")
    }

    private fun chooseModel() {
        val port = requireNotNull(args.getString("agentPort")?.toIntOrNull())
        require(port in 1..65535)
        val model = requireNotNull(args.getString("agentModel"))
        device.executeShellCommand("am start -W -n ${context.packageName}/dev.freedive.ControlActivity")
        device.awaitPipHome()
        val watch = visible(view("chat_mode_watch").enabled(true))
        if (!watch.isSelected) watch.click()
        visible(view("chat_mode_watch").selected(true))
        if (!device.hasObject(view("control_toggle"))) visible(view("chat_new")).click()
        val picker = view("control_model").enabled(true)
        fun opened() = device.hasObject(view("login_chatgpt")) || device.hasObject(view("model_provider"))
        visible(picker)
        device.waitForIdle(1_200)
        visible(picker).click()
        if (!waitUntil(8_000, ::opened)) {
            // A cold activity can still be animating when the first tap lands.
            check(device.currentPackageName == context.packageName && device.hasObject(view("pip_settings")))
            if (!opened()) device.findObjects(picker).single().click()
            check(waitUntil(8_000, ::opened))
        }
        device.findObject(view("model_provider"))?.click()
        field("model_servers").click()
        field("model_custom").click()
        val prefix = args.getString("agentBase")?.also { require(it.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) }
        field("model_url").text = "http://127.0.0.1:$port" + (prefix?.let { "/$it" } ?: "") + "/v1"
        field("model_list").click()
        visible(By.text(model)).click()
        field("model_apply").click()
        // The home controls are visible before the picker finishes closing.
        visible(view("control_model"))
        device.waitForIdle(1_200)
        visible(view("pip_settings")).click()
        field("pip_sharing").click()
        val images = args.getString("agentVision") == "true"
        val choice = if (images) "agent_vision" else "agent_screen_access"
        val access = field(choice)
        check(access.isEnabled)
        if (!access.isChecked) access.click()
        visible(view(choice).checked(true))
        check(context.agentScreenAccess && context.agentVision == images)
        device.pressBack()
        visible(view("pip_sharing"))
        device.pressBack()
        field("control_toggle").click()
        visible(view("control_handle"))
    }

    private fun enterGoal(request: String, keepScreen: Boolean): Boolean {
        val start = args.getString("agentStart")
        if (keepScreen) check(start == null)
        else if (start == null) device.pressHome()
        else {
            require(start.matches(Regex("[A-Za-z0-9_.]+")))
            val launch = requireNotNull(context.packageManager.getLaunchIntentForPackage(start)) {
                "No launchable app for $start"
            }
            context.startActivity(launch)
            visible(By.pkg(start))
        }
        device.waitForIdle()
        args.getString("agentFixture")?.let { marker ->
            visible(By.pkg(requireNotNull(start)).textContains(marker.replace("%20", " ")))
        }
        visible(view("control_handle")).click()
        visible(view("screen_text").enabled(true))
        if (args.getString("agentCurrentScreen") == "true") {
            visible(view("screen_options")).click()
            visible(view("agent_enabled").checked(true))
            val option = device.findObject(view("agent_include").enabled(true))
            if (option != null) {
                check(!option.isChecked)
                option.click()
                visible(view("agent_include").checked(true))
                attached = true
            }
            visible(view("screen_options")).click()
        }
        val field = visible(view("screen_text").enabled(true))
        field.text = request
        return !keepScreen || field.text == request
    }

    // The host initializes the task after setup. Only its natural language goal crosses over.
    private fun independentGoal(round: String) {
        require(round.matches(Regex("[a-f0-9]{16}")))
        check(context.quickNavigation)
        val supported = setOf("agentRound", "agentPort", "agentModel", "agentVision", "agentCurrentScreen")
        check(args.keySet().none { it.startsWith("agent") && it !in supported })
        device.pressHome()
        device.waitForIdle()
        val goal = File(context.cacheDir, "goal-$round")
        check(!goal.exists())
        instrumentation.sendStatus(2, Bundle().apply { putString("pip_ready", round) })
        try {
            check(waitUntil(180_000) { goal.exists() }) { "Goal was never supplied" }
            timedRequest(1, goal.readText(), expected = null)
        } finally {
            PipTiming.onStage = null
            goal.delete()
        }
    }

    // A chain continues with the same controls a user sees after a result.
    private fun enterFollowUp(request: String) {
        if (!device.hasObject(view("pip_follow_up"))) {
            val edit = device.findObject(view("agent_edit_ink"))
            if (edit != null) edit.click()
            else visible(view("agent_action").text(context.getString(R.string.agent_continue))).click()
        }
        visible(view("pip_follow_up")).text = request
    }

    private fun matchesExpected(text: String, expected: String): Boolean {
        if (expected.isBlank()) return false
        val number = expected.toBigDecimalOrNull() ?: return text.contains(expected, ignoreCase = true)
        // A smaller number can be part of a different answer, including a decimal.
        return Regex("""(?<![\p{L}\d.,+-])[+-]?\d+(?:[.,]\d+)*(?![\p{L}\d])""").findAll(text).any {
            it.value.toBigDecimalOrNull()?.compareTo(number) == 0
        }
    }

    // Measure from the submit handler. Capture the final frame outside the timed interval.
    private fun timedRequest(
        index: Int, request: String, expected: String?, destination: String? = null, followUp: Boolean = false
    ): Boolean {
        val independent = expected == null
        val entered = if (followUp) {
            enterFollowUp(request)
            true
        } else enterGoal(request, independent)
        val submit = if (followUp) R.id.pip_follow_up_send else R.id.screen_submit
        val submitView = view(context.resources.getResourceEntryName(submit))
        val send = visible(if (independent) submitView else submitView.enabled(true))
        if (independent && (!entered || !send.isEnabled)) {
            val report = JSONObject().put("run", index).put("outcome", "input_rejected")
                .put("inputIssue", if (!entered) "field_changed" else "submit_disabled")
                .put("events", JSONArray()).put("modelCalls", 0)
            instrumentation.sendStatus(2, Bundle().apply { putString("freedive_eval", report.toString()) })
            return false
        }
        fun find(id: Int) = WindowInspector.getGlobalWindowViews()
            .firstNotNullOfOrNull { it.findViewById<View>(id)?.takeIf(View::isShown) }
        fun label(id: Int) = (find(id) as? TextView)?.text?.toString()
        var start = 0L
        var calls = 0
        val events = ConcurrentLinkedQueue<JSONArray>()
        instrumentation.runOnMainSync {
            val button = checkNotNull(find(submit))
            calls = ModelSession.current?.requests ?: 0
            start = SystemClock.elapsedRealtime()
            check(button.isEnabled)
            if (independent) {
                PipTiming.onStage = { stage ->
                    val event = JSONArray().put(SystemClock.elapsedRealtime() - start).put(stage)
                    if ((stage == "launch_dispatch" || stage == "gesture_dispatch") && Looper.getMainLooper().isCurrentThread) {
                        event.put(label(R.id.screen_progress))
                    }
                    events.add(event)
                }
            } else check(button.performClick())
        }
        if (independent) send.click()
        var first = 0L
        var feedback = 0L
        var last = ""
        var outcome = "timeout"
        var retries = 0
        var waits = 0
        val done = context.getString(R.string.agent_done)
        val stopped = context.getString(R.string.agent_stopped)
        val handoff = context.getString(R.string.agent_handed_off)
        val retry = context.getString(R.string.agent_retry)
        val wait = context.getString(R.string.agent_wait)
        val waiting = listOf(R.string.agent_starting, R.string.agent_thinking, R.string.agent_seeing)
            .map { context.getString(it) } + retry + wait
        var passed = false
        val manualReview = args.getString("agentReview") == "true"
        val synthetic = args.getString("agentSynthetic") == "true"
        var reviewCenter: String? = null
        var answer: String? = null
        var terminalMessage = ""
        var observedAt = 0L
        while (SystemClock.elapsedRealtime() - start < 90_000L) {
            var ended = false
            instrumentation.runOnMainSync {
                val elapsed = SystemClock.elapsedRealtime() - start
                if (elapsed >= 90_000L) return@runOnMainSync
                val status = label(R.id.agent_state)
                val detail = label(R.id.screen_progress).orEmpty()
                val reply = label(R.id.pip_answer_text)
                outcome = when {
                    status == done -> "done"
                    status == stopped -> "stopped"
                    status == handoff -> "handoff"
                    !manualReview && find(R.id.screen_approve)?.isEnabled == true -> "approval"
                    independent && !reply.isNullOrEmpty() -> when {
                        find(R.id.pip_draft_subject) != null -> "draft"
                        events.any { it.getString(1) == "clarification_shown" } -> "clarification"
                        events.any { it.getString(1) in setOf("answer_shown", "reply_shown") } -> "answer"
                        else -> "unclassified"
                    }
                    !reply.isNullOrEmpty() -> "answer"
                    elapsed > 1000 && ControlService.connected?.idle == true -> "dismissed"
                    else -> "timeout"
                }
                ended = outcome != "timeout"
                if (feedback == 0L && (detail.isNotEmpty() || !reply.isNullOrEmpty())) feedback = elapsed
                if (synthetic && !reply.isNullOrEmpty()) {
                    Log.i("AgentDeviceTest", "Test answer / $reply")
                }
                if (ended && independent) {
                    observedAt = elapsed
                    answer = reply.takeIf { outcome == "answer" }
                    terminalMessage = detail
                }
                passed = expected != null && when (outcome) {
                    "done" -> if (expected.isBlank()) !destination.isNullOrBlank() else matchesExpected(detail, expected)
                    "answer" -> matchesExpected(requireNotNull(reply), expected)
                    else -> false
                }
                if (passed && args.getString("agentDraft") == "true") {
                    passed = find(R.id.pip_draft_copy) != null && find(R.id.pip_draft_open) != null
                }
                if (status != null && detail.isNotEmpty() && last != "$status / $detail") {
                    last = "$status / $detail"
                    if (synthetic) Log.i("AgentDeviceTest", last)
                    if (detail == retry) retries++
                    if (detail == wait) waits++
                    if (first == 0L && (!ended || outcome == "approval") && detail !in waiting) first = elapsed
                }
                if (synthetic && manualReview) {
                    val center = find(R.id.screen_approve)?.takeIf { it.isLaidOut && !it.isLayoutRequested }?.let {
                        val xy = IntArray(2)
                        it.getLocationOnScreen(xy)
                        "${xy[0] + it.width / 2} ${xy[1] + it.height / 2}"
                    }
                    if (center != null && center != reviewCenter) Log.i("AgentDeviceTest", "Review center $center")
                    reviewCenter = center
                }
            }
            if (ended) break
            SystemClock.sleep(16)
        }
        val elapsed = observedAt.takeIf { it > 0L } ?: (SystemClock.elapsedRealtime() - start)
        if (independent) {
            // Stop sampling before driver cleanup. A timeout is not a user interruption.
            PipTiming.onStage = null
            if (outcome == "timeout") instrumentation.runOnMainSync {
                if (find(R.id.screen_cancel)?.performClick() != true) ControlService.connected?.hide()
            }
            val rendered = CountDownLatch(1)
            val deadline = SystemClock.uptimeMillis() + 1_500
            instrumentation.runOnMainSync {
                val result = find(R.id.pip_answer_text) ?: find(R.id.agent_state) ?: run {
                    rendered.countDown()
                    return@runOnMainSync
                }
                // A committed first frame can still contain an invisible or moving answer.
                fun captureWhenReady() {
                    if (!result.isAttachedToWindow || SystemClock.uptimeMillis() >= deadline) return
                    val root = result.rootView
                    when {
                        !result.isLaidOut || root.alpha < 1f || root.translationY != 0f ->
                            result.postOnAnimation(::captureWhenReady)
                        result.isHardwareAccelerated -> {
                            result.viewTreeObserver.registerFrameCommitCallback { rendered.countDown() }
                            result.invalidate()
                        }
                        else -> result.postOnAnimation { result.postOnAnimation { rendered.countDown() } }
                    }
                }
                captureWhenReady()
            }
            if (!rendered.await(2, TimeUnit.SECONDS)) Log.w("AgentDeviceTest", "Terminal draw timed out")
            device.takeScreenshot(File(context.cacheDir, "terminal-${args.getString("agentRound")}.png"))
        }
        // Read the receiving app separately, outside the timed interval.
        args.getString("agentTabPackage")?.let { pkg ->
            require(!expected.isNullOrBlank())
            val label = Regex(Regex.escape(requireNotNull(expected)), RegexOption.IGNORE_CASE).toPattern()
            fun tab() = if (args.getString("agentChecked") == "true") By.pkg(pkg).checked(true)
                else By.pkg(pkg).selected(true)
            passed = passed && device.currentPackageName == pkg && (
                device.hasObject(tab().desc(label)) || device.hasObject(tab().text(label)) ||
                    device.hasObject(tab().hasDescendant(By.text(label))) ||
                    device.hasObject(tab().hasDescendant(By.desc(label)))
                )
        }
        if (passed && destination != null) {
            val visible = args.getString("agentVisible")?.replace("%20", " ")
            val app = By.pkg(destination)
            val target = if (visible == null) app else app.textContains(visible)
            passed = device.wait(Until.hasObject(target), 3_000) && device.currentPackageName == destination
        }
        if (args.getString("agentExactOutput") == "true") {
            val pkg = requireNotNull(destination)
            require(!expected.isNullOrBlank())
            // A matching answer in Pip or a digit button cannot stand in for the app's output.
            passed = passed && outcome == "done" && (device.hasObject(By.pkg(pkg).clickable(false).text(expected)) ||
                device.hasObject(By.pkg(pkg).clickable(false).desc(expected)))
        }
        if (synthetic) renderSyntheticResult(index)
        if (!independent) Log.i("PipTiming", "run=$index firstPreviewMs=$first totalMs=$elapsed verified=$passed " +
            "feedbackMs=$feedback terminal=$outcome")
        val report = JSONObject().put("run", index).put("outcome", outcome).put("verified", passed)
            .put("firstFeedbackMs", feedback).put("firstPreviewMs", first).put("totalMs", elapsed)
            .put("modelCalls", (ModelSession.current?.requests ?: calls) - calls)
            .put("retries", retries).put("waits", waits)
        if (independent) {
            report.remove("verified")
            report.put("attached", attached)
            report.put("plannerAllocations", report.getInt("modelCalls"))
            report.put("modelCalls", events.count { it.getString(1) == "request_sent" })
            report.put("firstPreviewMs", events.firstOrNull { it.getString(1) == "preview" }?.getLong(0))
            report.put("events", JSONArray(events)).put("message", terminalMessage).put("answer", answer)
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("freedive_eval", report.toString()) })
        if (args.getString("agentChain") != "true") {
            instrumentation.runOnMainSync { ControlService.connected?.showHandle() }
        }
        return passed
    }

    @Test fun followARequestOnDevice() {
        assumeTrue(args.getString("agentPort") != null)
        val round = args.getString("agentRound")
        if (round != null || args.getString("agentSynthetic") == "true") checkEmulator()
        val quick = context.quickNavigation
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        val idle = config.waitForIdleTimeout
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 160
        device = UiDevice.getInstance(instrumentation)
        try {
            if (round == null) device.awaitControl() else device.benchmarkControl(true)
            if (round == null) context.quickNavigation = args.getString("agentQuick") != "false"
            chooseModel()
            if (round != null) return independentGoal(round)
            args.getString("agentTrials")?.let { trials ->
                val goals = trials.split(',').map { it.split('=', limit = 2) }
                require(goals.size in 1..30 && goals.all { it.size == 2 && it.all(String::isNotBlank) })
                val packages = args.getString("agentPackages")?.split(',')
                require(packages == null || packages.size == goals.size)
                val chain = args.getString("agentChain") == "true"
                val results = goals.mapIndexed { i, (goal, expected) ->
                    timedRequest(i + 1, goal.replace('_', ' '), expected.replace('_', ' '),
                        packages?.get(i), followUp = chain && i > 0)
                }
                assertTrue("Verified ${results.count { it }}/${results.size}", results.all { it })
                return
            }
            val request = requireNotNull(args.getString("agentGoal")).replace('_', ' ')
            val expectedText = args.getString("agentExpected")?.replace('_', ' ').orEmpty()
            val verified = timedRequest(1, request, expectedText, args.getString("agentDestination"))
            // The suite separates a correctly observed refusal from a failed test.
            if (args.getString("agentEval") != "true") {
                assertTrue("Check the final screen and Pip status", verified)
            }
        } finally {
            instrumentation.runOnMainSync { ControlService.connected?.hide() }
            if (round != null) device.benchmarkControl(false)
            context.quickNavigation = quick
            context.flushControlOptions()
            config.uiAutomationFlags = flags
            config.waitForIdleTimeout = idle
        }
    }
}
