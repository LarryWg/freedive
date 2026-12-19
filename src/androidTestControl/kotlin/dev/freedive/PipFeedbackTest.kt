package dev.freedive

import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

// Haptic cues and flip to stop with a recording motor and a scripted sensor.
class PipFeedbackTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val access = context.agentScreenAccess
    private val haptics = context.pipHaptics
    private val flip = context.flipToStop
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket
    private lateinit var systemHaptics: String
    private val played = mutableListOf<HapticPattern>()
    private val sensor = ScriptedSensor()

    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun view(id: String) = By.res(context.packageName, id)
    private fun visible(id: String) = checkNotNull(device.wait(Until.findObject(view(id)), 6_000)) { "Missing $id" }
    private fun cues(): List<HapticPattern> {
        var copy = emptyList<HapticPattern>()
        main { copy = played.toList() }
        return copy
    }
    private fun expect(vararg cue: PipCue) {
        val expected = cue.map { it.pattern }
        assertTrue("Expected ${cue.toList()}", waitUntil(4_000) { cues() == expected })
    }

    private class ScriptedSensor : MotionSensor {
        var listener: ((Long, Float, Float, Float) -> Unit)? = null
        var starts = 0

        override fun start(sample: (Long, Float, Float, Float) -> Unit): Boolean {
            starts++
            listener = sample
            return true
        }

        override fun stop() {
            listener = null
        }
    }

    @Before fun connect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        systemHaptics = device.executeShellCommand("settings get system haptic_feedback_enabled").trim()
        device.executeShellCommand("settings put system haptic_feedback_enabled 1")
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 8_000 }
        main {
            service.hide()
            service.haptics.motor = HapticMotor { played += it }
            service.flip.sensor = sensor
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            context.agentScreenAccess = false
            context.quickNavigation = false
            context.pipHaptics = true
            context.flipToStop = false
        }
        device.pressHome()
        val launcher = checkNotNull(device.launcherPackageName)
        assertTrue("Home did not take focus", waitUntil(6_000) { service.tree.sessionSource()?.packageName == launcher })
        device.waitForIdle(3_000)
    }

    @After fun restore() {
        if (::server.isInitialized) {
            server.close()
            main {
                service.hide()
                service.flip.sensor = Accelerometer(service)
                service.haptics.motor = PipHaptics(service).motor
                ModelSession.current = previous
                context.quickNavigation = quick
                context.agentScreenAccess = access
                context.pipHaptics = haptics
                context.flipToStop = flip
            }
            val value = systemHaptics.takeIf { it == "0" || it == "1" }
            device.executeShellCommand(
                if (value == null) "settings delete system haptic_feedback_enabled"
                else "settings put system haptic_feedback_enabled $value"
            )
        }
        config.uiAutomationFlags = flags
    }

    private fun request(goal: String): Socket {
        main { check(service.startGoal(goal)) }
        return server.accept().apply {
            soTimeout = 5_000
            val input = getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
            val json = JSONObject(ByteArray(length) { input.read().toByte() }.decodeToString())
            assertEquals(goal, JSONObject(json.getJSONArray("messages").getJSONObject(1).getString("content")).getString("goal"))
        }
    }

    private fun Socket.reply(action: String) {
        val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(action)}}}]}"""
        try {
            getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$json".toByteArray())
        } catch (_: IOException) {
            // Stop may already have closed the request.
        }
    }

    private fun feed(from: Long, until: Long, z: Float) = main {
        var t = from
        while (t < until) {
            sensor.listener?.invoke(t, 0f, 0f, z)
            t += 20
        }
    }

    private fun armed(): Boolean {
        var on = false
        main { on = service.flip.armed }
        return on
    }

    @Test fun approvalThenStopPlayTheirOwnCues() {
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        visible("screen_approve")
        expect(PipCue.APPROVAL)
        visible("screen_cancel").click()
        visible("control_handle")
        expect(PipCue.APPROVAL, PipCue.STOPPED)
    }

    @Test fun aQuickLaunchTicksThenDoubleTicksWhenVerified() {
        assumeTrue("Install the typed debug APK", device.executeShellCommand("pm path dev.freedive").startsWith("package:"))
        val app = context.agentDirectory().entries().single { it.packageName == "dev.freedive" }
        main { context.quickNavigation = true }
        request("Open ${app.label}").use { it.reply("""{"open":"${app.label}"}""") }
        assertTrue(device.wait(Until.hasObject(By.pkg(app.packageName)), 8_000))
        expect(PipCue.PREVIEW, PipCue.DONE)
    }

    @Test fun anAnswerDoubleTicks() {
        request("Why do bees dance?").use { it.reply("""{"answer":"To show the hive where food is."}""") }
        visible("pip_answer_text")
        expect(PipCue.DONE)
    }

    @Test fun cuesStayOffWhenPipOrAndroidTurnsThemOff() {
        main { context.pipHaptics = false }
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        visible("screen_approve")
        visible("screen_cancel").click()
        visible("control_handle")

        main { context.pipHaptics = true }
        device.executeShellCommand("settings put system haptic_feedback_enabled 0")
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        visible("screen_approve")
        visible("screen_cancel").click()
        visible("control_handle")
        assertTrue(holds(500) { cues().isEmpty() })
    }

    @Test fun turningThePhoneFaceDownStopsTheRun() {
        main { context.flipToStop = true }
        assertFalse(armed())
        assertEquals(0, sensor.starts)
        request("Open Clock").use { pending ->
            assertTrue(waitUntil(2_000) { armed() })
            feed(0, 200, 9.81f)
            // A short flip is ignored.
            feed(200, 500, -9.81f)
            feed(500, 700, 9.81f)
            assertTrue(holds(300) { device.hasObject(view("screen_cancel")) })
            feed(700, 1_400, -9.81f)
            val reason = view("screen_progress").text(context.getString(R.string.pip_flip_stopped))
            assertTrue(device.wait(Until.hasObject(reason), 3_000))
            assertFalse(armed())
            assertEquals(null, sensor.listener)
            expect(PipCue.STOPPED)
            pending.reply("""{"open":"Clock"}""")
        }
        assertTrue("A late reply was used", holds(1_000) { !device.hasObject(view("screen_approve")) })
        assertEquals(listOf(PipCue.STOPPED.pattern), cues())
    }

    @Test fun theSensorStaysOffWhenFlipIsOffOrNoRunIsActive() {
        request("Open Clock").use { it.reply("""{"open":"Clock"}""") }
        visible("screen_approve")
        assertFalse(armed())

        main { context.flipToStop = true }
        main { service.syncFlip() }
        assertTrue(armed())
        visible("screen_cancel").click()
        visible("control_handle")
        assertFalse(armed())
        assertEquals(null, sensor.listener)

        request("Why do bees dance?").use { it.reply("""{"answer":"To show the hive where food is."}""") }
        visible("pip_answer_text")
        assertTrue(waitUntil(2_000) { !armed() })
        assertEquals(2, sensor.starts)
    }
}
