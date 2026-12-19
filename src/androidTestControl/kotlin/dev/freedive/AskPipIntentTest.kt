package dev.freedive

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

internal fun sendAskPip(goal: String?, extras: String = "", times: Int = 1) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val quoted = goal?.let { " --es $EXTRA_GOAL '" + it.replace("'", "'\\''") + "'" }.orEmpty()
    val start = "am start -n ${inst.targetContext.packageName}/$INBOUND_ALIAS -a $ACTION_ASK_PIP$quoted $extras"
    // UiAutomation splits commands on spaces, so the goal goes through a shell.
    val automation = inst.getUiAutomation(Configurator.getInstance().uiAutomationFlags)
    val (output, input) = automation.executeShellCommandRw("sh")
    ParcelFileDescriptor.AutoCloseOutputStream(input).use {
        it.write((List(times) { start }.joinToString("\n") + "\nexit\n").toByteArray())
    }
    ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
}

internal fun requestGoal(socket: Socket): String {
    socket.soTimeout = 5_000
    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
    val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }
    val size = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
    val json = JSONObject(ByteArray(size) { input.read().toByte() }.decodeToString())
    return JSONObject(json.getJSONArray("messages").getJSONObject(1).getString("content")).getString("goal")
}

class AskPipIntentTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private val before = ModelSession.current
    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val model = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
    private val box = By.res(app.packageName, "model_prompt")

    @Before fun reset() {
        inst.runOnMainSync {
            ModelSession.current = model
            InboundGoals.gate = InboundGate(0, 100)
        }
        device.pressHome()
    }

    @After fun restore() {
        server.close()
        inst.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach(Activity::finish)
            ModelSession.current = before
            InboundGoals.gate = InboundGate()
        }
        device.pressHome()
    }

    private fun home(): ControlActivity {
        checkNotNull(device.wait(Until.findObject(box), 5_000)) { "Pip did not open" }
        var screen: ControlActivity? = null
        inst.runOnMainSync {
            screen = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<ControlActivity>().singleOrNull()
        }
        return checkNotNull(screen).apply { awaitCommandFocus() }
    }

    private fun ControlActivity.text(id: Int): String {
        var value = ""
        inst.runOnMainSync { value = findViewById<TextView>(id).text.toString() }
        return value
    }

    private fun ControlActivity.shown(id: Int): Boolean {
        var value = false
        inst.runOnMainSync { value = findViewById<View>(id).isShown }
        return value
    }

    private fun noRequest(ms: Int) {
        server.soTimeout = ms
        try {
            server.accept().close()
            throw AssertionError("Pip sent a request without Start")
        } catch (_: SocketTimeoutException) {
        }
    }

    private fun callerLabel(): String = try {
        app.getString(R.string.inbound_from, app.packageManager.getApplicationInfo("com.android.shell", 0)
            .loadLabel(app.packageManager))
    } catch (_: PackageManager.NameNotFoundException) {
        app.getString(R.string.inbound_from_app)
    }

    @Test fun onlyTheAliasIsOpenToOtherApps() {
        val manager = app.packageManager
        assertTrue(manager.getActivityInfo(ComponentName(app, INBOUND_ALIAS), 0).exported)
        assertFalse(manager.getActivityInfo(ComponentName(app, InboundGoal::class.java), 0).exported)
        val found = manager.queryIntentActivities(Intent(ACTION_ASK_PIP), 0).single().activityInfo
        assertEquals(INBOUND_ALIAS, found.name)
    }

    @Test fun aGoalFillsTheBoxAndWaitsForStart() {
        assumeTrue(ControlService.connected == null)
        val goal = "Why do leaves change color?"
        sendAskPip("  Why do leaves\nchange color?\u0007 ")
        val screen = home()
        assertEquals(goal, screen.text(R.id.model_prompt))
        assertEquals(callerLabel(), screen.text(R.id.model_status))
        assertTrue(screen.shown(R.id.model_ask))
        assertFalse(screen.shown(R.id.model_stop) || screen.shown(R.id.model_review))
        noRequest(2_000)
        device.findObject(By.res(app.packageName, "model_ask")).click()
        server.soTimeout = 5_000
        server.accept().use { assertEquals(goal, requestGoal(it)) }
    }

    @Test fun extraFlagsAreIgnored() {
        val access = app.agentScreenAccess
        val quick = app.quickNavigation
        sendAskPip("Search for lupins", "--ez dev.freedive.extra.START true --ez dev.freedive.extra.APPROVE true " +
            "--ez auto_start true --ez approve true --es model other --es dev.freedive.extra.MODEL other " +
            "--es android.intent.extra.TEXT Delete --es android.intent.extra.REFERRER_NAME android-app://com.example " +
            "-d https://example.org/goal")
        val screen = home()
        assertEquals("Search for lupins", screen.text(R.id.model_prompt))
        assertEquals(callerLabel(), screen.text(R.id.model_status))
        assertTrue(screen.shown(R.id.model_ask))
        assertFalse(screen.shown(R.id.model_stop) || screen.shown(R.id.model_review))
        noRequest(2_000)
        assertSame(model, ModelSession.current)
        assertEquals(access, app.agentScreenAccess)
        assertEquals(quick, app.quickNavigation)
    }

    @Test fun aTypedDraftIsNotReplaced() {
        sendAskPip(null)
        val screen = home()
        assertEquals("", screen.text(R.id.model_prompt))
        inst.runOnMainSync { screen.findViewById<EditText>(R.id.model_prompt).setText("Open Clock") }
        sendAskPip("Open Calculator")
        assertTrue(device.wait(Until.hasObject(By.text(app.getString(R.string.inbound_kept))), 5_000))
        assertEquals("Open Clock", screen.text(R.id.model_prompt))
    }

    @Test fun aNewerGoalReplacesAnUntouchedOne() {
        sendAskPip("Open Clock")
        val screen = home()
        sendAskPip("Open Calculator")
        assertTrue(device.wait(Until.hasObject(By.res(app.packageName, "model_prompt").text("Open Calculator")), 5_000))
        assertEquals(callerLabel(), screen.text(R.id.model_status))
    }

    @Test fun repeatedRequestsAreDropped() {
        inst.runOnMainSync { InboundGoals.gate = InboundGate(gapMs = 30_000) }
        sendAskPip("Open Clock")
        val screen = home()
        sendAskPip("Open Calculator", times = 2)
        assertTrue(holds(1_500) { screen.text(R.id.model_prompt) == "Open Clock" })
    }

    @Test fun overlongOrBlankGoalsDoNotOpenPip() {
        for (goal in listOf("a".repeat(MAX_GOAL + 1), "\u200B")) {
            sendAskPip(goal)
            assertNull(device.wait(Until.findObject(box), 1_500))
        }
    }

    @Test fun aGoalShortcutFillsTheBoxToo() {
        val shortcut = goalShortcut(app, "Open Clock")
        val intent = requireNotNull(shortcut.intent)
        assertEquals(INBOUND_ALIAS, intent.component?.className)
        assertEquals(setOf(EXTRA_GOAL), intent.extras?.keySet())
        app.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val screen = home()
        assertEquals("Open Clock", screen.text(R.id.model_prompt))
        assertEquals(app.getString(R.string.inbound_from, app.getString(R.string.inbound_shortcut)),
            screen.text(R.id.model_status))
        noRequest(1_000)
    }
}
