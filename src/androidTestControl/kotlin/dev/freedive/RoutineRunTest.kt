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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

// Saved steps run on the phone. The first model request comes only after a step stops matching.
class RoutineRunTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = ModelSession.current
    private val quick = context.quickNavigation
    private val access = context.agentScreenAccess
    private val kept = context.keepTaskHistory
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var server: ServerSocket

    private fun main(block: () -> Unit) = inst.runOnMainSync(block)

    @Before fun connect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 12_000 }
        main {
            service.hide()
            ModelSession.current = ModelSession(PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test"), null)
            context.agentScreenAccess = true
            context.quickNavigation = true
        }
    }

    @After fun restore() {
        if (::server.isInitialized) {
            server.close()
            main {
                service.hide()
                ModelSession.current = previous
                context.quickNavigation = quick
                context.agentScreenAccess = access
            }
        }
        context.routines.delete(1)
        context.taskHistory.clear()
        context.keepTaskHistory = kept
        config.uiAutomationFlags = flags
    }

    private fun Socket.readTurn(): JSONObject {
        soTimeout = 5_000
        val input = getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
        val json = JSONObject(ByteArray(length) { input.read().toByte() }.decodeToString())
        return JSONObject(json.getJSONArray("messages").getJSONObject(1).getString("content"))
    }

    private fun Socket.reply(action: String) {
        val json = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":${JSONObject.quote(action)}}}]}"""
        getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$json".toByteArray())
    }

    @Test fun savedStepsRunWithoutAModelRequestUntilOneDiffers() {
        val target = inst.context.packageName
        val goal = "Open the example page"
        context.keepTaskHistory = true
        context.taskHistory.clear()
        context.taskHistory.add(TaskRecord(goal, System.currentTimeMillis(), 2_000, TaskOutcome.DONE, null, "Example", 2,
            listOf("Tap “Open”", "Tap “Later”"),
            listOf(RoutineStep(RoutineKind.TAP, "Open", target), RoutineStep(RoutineKind.TAP, "Later", target))))
        val routine = checkNotNull(context.taskHistory.load().first().toRoutine("Example page", 1))
        assertEquals(2, routine.steps.size)
        assertTrue(context.routines.add(routine))
        val saved = context.routines.load().single { it.id == 1L }

        device.executeShellCommand("am start -W -S -n $target/dev.freedive.GestureTargetActivity --ez persistent true")
        assertTrue(device.wait(Until.hasObject(By.text("Ready")), 5_000))
        service.awaitKeyboard(false)
        main { check(service.startGoal(saved.goal, saved.steps)) }
        server.accept().use { socket ->
            val turn = socket.readTurn()
            assertEquals(goal, turn.getString("goal"))
            assertTrue("The saved tap did not run first", device.hasObject(By.text("Opened")))
            val history = turn.getJSONArray("history").let { list -> (0 until list.length()).map(list::getString) }
            assertTrue(history.toString(), history.any { it.startsWith("Tap “Open”") })
            assertTrue(history.toString(), history.any { it.startsWith("Saved routine ran 1 of 2 steps") })
            socket.reply("""{"done":"Opened"}""")
        }
        assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "agent_state")
            .text(context.getString(R.string.agent_done))), 6_000))
        val record = context.taskHistory.load().first()
        assertEquals(listOf(RoutineStep(RoutineKind.TAP, "Open", target)), record.moves)
    }
}
