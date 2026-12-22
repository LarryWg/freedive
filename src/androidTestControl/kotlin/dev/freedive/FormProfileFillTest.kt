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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

// A loopback model asks for placeholders. Only the phone ever holds the saved values.
class FormProfileFillTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val idle = config.waitForIdleTimeout
    private val name = "Alex Example"
    private val email = "alex@example.com"
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket
    private lateinit var sent: JSONObject

    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun status() = device.findObject(By.res(context.packageName, "screen_progress"))?.text

    @Before fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 8_000 }
        check(FormProfile.save(context, mapOf(ProfileField.NAME to name, ProfileField.EMAIL to email)))
        main {
            service.hide()
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            context.agentScreenAccess = true
            context.quickNavigation = true
        }
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.FormFixtureActivity")
        check(device.wait(Until.hasObject(By.text("Delivery details")), 5_000))
        device.awaitFixtureSource(service.tree)
        device.waitForIdle(2_000)
    }

    @After fun close() {
        if (::server.isInitialized) {
            server.close()
            main {
                service.hide()
                ModelSession.current = previous
                context.quickNavigation = quick
            }
            FormProfile.clear(context)
            device.pressHome()
        }
        config.uiAutomationFlags = flags
        config.waitForIdleTimeout = idle
    }

    // Every body that leaves the phone is checked for the saved values.
    private fun next(goal: String): Socket {
        val socket = server.accept()
        socket.soTimeout = 5_000
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
        val body = ByteArray(length) { input.read().toByte() }.decodeToString()
        assertFalse(body, body.contains(name, ignoreCase = true) || body.contains(email, ignoreCase = true))
        val messages = JSONObject(body).getJSONArray("messages")
        sent = JSONObject(messages.getJSONObject(1).getString("content"))
        sent.put("rules", messages.getJSONObject(0).getString("content"))
        assertEquals(goal, sent.getString("goal"))
        return socket
    }

    private fun Socket.reply(action: String) = use {
        val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(action)}}}]}"""
        getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$json".toByteArray())
    }

    private fun proposeFor(goal: String, label: String, text: String) {
        main { check(service.startGoal(goal)) }
        next(goal).reply("""{"inspect":true}""")
        val turn = next(goal)
        val rows = sent.getJSONArray("screen")
        val id = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(1) == label }.getInt(0)
        assertTrue(sent.getString("rules").contains("{name}, {email}"))
        turn.reply("""{"type":$id,"text":"$text"}""")
    }

    private fun stopsWith(message: String) =
        assertTrue("Pip status ${status()}", device.wait(Until.hasObject(By.text(message)), 6_000))

    @Test fun aPlaceholderIsTypedAfterApprovalWithoutLeavingThePhone() {
        val goal = "Fill in my email"
        proposeFor(goal, "Email", "{email}")
        val preview = context.getString(R.string.agent_type, email, "Email")
        assertTrue("Pip status ${status()}", device.wait(Until.hasObject(By.text(preview)), 6_000))
        checkNotNull(device.wait(Until.findObject(By.res(context.packageName, "screen_approve").enabled(true)), 6_000)).click()
        assertTrue(device.wait(Until.hasObject(By.res("android", "text2").text(email)), 6_000))
        val after = next(goal)
        val history = sent.getJSONArray("history").join("\n")
        assertTrue(history, history.contains(context.getString(R.string.agent_type, "{email}", "Email")))
        after.reply("""{"blocked":true}""")
        assertFalse(device.hasObject(By.text(name)))
    }

    @Test fun anUnknownPlaceholderStopsAndNamesTheField() {
        proposeFor("Fill in my fax", "Email", "{fax}")
        stopsWith(context.getString(R.string.profile_unknown, "fax"))
        assertFalse(device.hasObject(By.res(context.packageName, "screen_approve")))
        assertFalse(device.hasObject(By.text(email)))
    }

    @Test fun anEmptyProfileFieldStopsAndNamesIt() {
        proposeFor("Fill in my city", "City", "{city}")
        stopsWith(context.getString(R.string.profile_missing, context.getString(R.string.profile_city)))
        assertFalse(device.hasObject(By.res(context.packageName, "screen_approve")))
    }

    @Test fun aSearchFieldRefusesProfileValues() {
        proposeFor("Search for my email", "Search", "{email}")
        stopsWith(context.getString(R.string.profile_refused))
        assertFalse(device.hasObject(By.res(context.packageName, "screen_approve")))
        assertFalse(device.hasObject(By.text(email)))
    }
}
