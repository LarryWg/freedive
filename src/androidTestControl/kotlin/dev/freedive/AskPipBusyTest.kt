package dev.freedive

import android.app.UiAutomation
import android.view.accessibility.AccessibilityEvent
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

class AskPipBusyTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val original = ModelSession.current
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket

    @Before fun connect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 8_000 }
        inst.runOnMainSync {
            service.hide()
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            InboundGoals.gate = InboundGate(0, 100)
        }
        device.pressHome()
        device.waitForIdle()
    }

    @After fun restore() {
        if (::server.isInitialized) {
            server.close()
            inst.runOnMainSync {
                service.hide()
                ModelSession.current = original
                InboundGoals.gate = InboundGate()
            }
        }
        config.uiAutomationFlags = flags
    }

    private fun busy(): Boolean {
        var value = false
        inst.runOnMainSync { value = service.busy }
        return value
    }

    @Test fun aRunningTaskKeepsItsGoal() {
        val goal = "How many legs does a spider have?"
        inst.runOnMainSync { check(service.startGoal(goal)) }
        server.accept().use { socket ->
            assertEquals(goal, requestGoal(socket))
            val message = app.getString(R.string.inbound_busy)
            val automation = inst.getUiAutomation(config.uiAutomationFlags)
            automation.executeAndWaitForEvent({ sendAskPip("Open Calculator") }, { event ->
                event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                    event.text.any { it.toString() == message }
            }, 5_000)
            assertTrue(busy())
            assertFalse(device.hasObject(By.res(app.packageName, "model_prompt")))
            val reply = JSONObject().put("answer", "Eight.").toString()
            val body = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(reply)}}}]}"""
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$body".toByteArray())
        }
        assertTrue(device.wait(Until.hasObject(By.res(app.packageName, "pip_answer_text").text("Eight.")), 6_000))
        assertFalse(device.hasObject(By.res(app.packageName, "model_prompt")))
    }
}
