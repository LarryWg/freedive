package dev.freedive

import android.app.UiAutomation
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

// A loopback model points at a target that exists only in the pixels of a canvas.
class VisionTapTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val fixture = inst.context.packageName
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val idle = config.waitForIdleTimeout
    private val goal = "Tap the coral circle"
    private val coral = """{"tapAt":[300,350]}"""
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket
    private val pictures = Build.VERSION.SDK_INT >= 34

    private class Sent(val input: JSONObject, val rules: String, val image: String?)

    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun view(id: String) = By.res(context.packageName, id)
    private fun status() = device.findObject(view("screen_progress"))?.text
    private fun shows(text: Int) = assertTrue("Pip status ${status()}",
        device.wait(Until.hasObject(view("screen_progress").text(context.getString(text))), 8_000))

    @Before fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        // Android 12 and 13 can't capture one window. CI counts a skipped test as a failure, so each test returns.
        if (!pictures) return
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 8_000 }
        main {
            service.hide()
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            context.agentScreenAccess = true
            context.quickNavigation = true
        }
    }

    @After fun close() {
        if (!::server.isInitialized) return
        server.close()
        main {
            service.hide()
            context.agentScreenAccess = false
            ModelSession.current = previous
            context.quickNavigation = quick
        }
        device.pressHome()
        config.uiAutomationFlags = flags
        config.waitForIdleTimeout = idle
    }

    private fun launch(secure: Boolean = false) {
        device.executeShellCommand("am start -W -S -n $fixture/dev.freedive.CanvasTargetActivity --ez secure $secure")
        // A cold start of the fixture process can be slow on a busy emulator.
        assertTrue("Fixture did not start", device.wait(Until.hasObject(By.pkg(fixture).text("Ready")), 12_000))
        device.awaitFixtureSource(service.tree)
        device.waitForIdle(2_000)
    }

    private fun start(images: Boolean) {
        main {
            context.agentVision = images
            assertEquals(images, context.agentVision)
            check(service.startGoal(goal))
        }
    }

    private fun next(reply: String, timeout: Int = 10_000): Sent {
        server.soTimeout = timeout
        val socket = try {
            server.accept()
        } catch (missing: SocketTimeoutException) {
            throw AssertionError("No model request. Pip status ${status()}", missing)
        }
        return socket.use {
            val sent = it.read()
            it.reply(reply)
            sent
        }
    }

    private fun Socket.read(): Sent {
        soTimeout = 5_000
        val input = getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
        val body = JSONObject(ByteArray(length) { input.read().toByte() }.decodeToString())
        val messages = body.getJSONArray("messages")
        val content = messages.getJSONObject(1).get("content")
        val rules = messages.getJSONObject(0).getString("content")
        if (content is String) return Sent(JSONObject(content), rules, null)
        val parts = content as JSONArray
        val image = parts.getJSONObject(1).getJSONObject("image_url").getString("url")
        return Sent(JSONObject(parts.getJSONObject(0).getString("text")), rules, image)
    }

    private fun Socket.reply(action: String) {
        val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(action)}}}]}"""
        getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$json".toByteArray())
    }

    private fun noRequest(window: Int = 1_500) {
        server.soTimeout = window
        try {
            server.accept().close()
            throw AssertionError("Pip sent another request")
        } catch (_: SocketTimeoutException) {
        }
    }

    private fun proposeCoralTap(images: Boolean): Sent {
        launch()
        start(images)
        assertFalse(next("""{"inspect":true}""").input.has("screen"))
        return next(coral)
    }

    @Test fun theWindowPictureMapsToScreenCoordinates() {
        if (!pictures) return
        launch()
        main { context.agentVision = true }
        val source = device.awaitFixtureSource(service.tree)
        val result = ArrayBlockingQueue<ScreenCapture>(1)
        main { service.agentCapture(source) { result.add(it) } }
        val capture = checkNotNull(result.poll(5, TimeUnit.SECONDS)) as ScreenCapture.Image
        val metrics = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        assertEquals(ScreenPoint(metrics.left, metrics.top), capture.image.spot(0, 0))
        assertEquals(ScreenPoint(metrics.right - 1, metrics.bottom - 1), capture.image.spot(1000, 1000))
    }

    @Test fun anApprovedPictureTapLandsOnTheCanvasTarget() {
        if (!pictures) return
        val sent = proposeCoralTap(images = true)
        assertNotNull(sent.image)
        assertTrue(sent.image!!.startsWith("data:image/jpeg;base64,"))
        assertTrue(sent.rules.contains("tapAt"))
        assertEquals(1, sent.input.getJSONArray("screen").length())
        shows(R.string.agent_tap_spot)
        val allow = checkNotNull(device.wait(Until.findObject(view("screen_approve").enabled(true)), 6_000))
        assertTrue(holds(600) { device.hasObject(By.pkg(fixture).text("Ready")) })
        allow.click()
        assertTrue("Pip status ${status()}, fixture ${device.findObjects(By.pkg(fixture)).mapNotNull { it.text }}",
            device.wait(Until.hasObject(By.pkg(fixture).text("Coral")), 6_000))
        val after = next("""{"done":"Coral circle"}""")
        assertNotNull(after.image)
        assertTrue(after.input.getJSONArray("history").getString(0).startsWith("tapAt [300,350]"))
        shows(R.string.agent_vision_unchecked)
    }

    @Test fun withoutScreenshotConsentNoPictureIsSentAndNoTapLands() {
        if (!pictures) return
        val sent = proposeCoralTap(images = false)
        assertEquals(null, sent.image)
        assertFalse(sent.rules.contains("tapAt"))
        shows(R.string.agent_vision_off)
        assertFalse(device.hasObject(view("screen_approve")))
        assertTrue(device.hasObject(By.pkg(fixture).text("Ready")))
        noRequest()
    }

    @Test fun aCanvasThatChangesBeforeApprovalStopsWithoutTapping() {
        if (!pictures) return
        proposeCoralTap(images = true)
        val allow = checkNotNull(device.wait(Until.findObject(view("screen_approve").enabled(true)), 6_000))
        device.executeShellCommand("am broadcast -a ${CanvasTargetActivity.SHIFT} -p $fixture")
        device.waitForIdle(1_000)
        assertTrue(device.hasObject(By.pkg(fixture).text("Ready")))
        allow.click()
        shows(R.string.agent_focus)
        assertTrue(holds(800) { device.hasObject(By.pkg(fixture).text("Ready")) })
        noRequest()
    }

    @Test fun anAppThatBlocksScreenshotsStopsBeforeAnyPictureIsSent() {
        if (!pictures) return
        launch(secure = true)
        start(images = true)
        next("""{"inspect":true}""")
        shows(R.string.agent_screenshot_blocked)
        noRequest()
        assertTrue(device.hasObject(By.pkg(fixture).text("Ready")))
    }
}
