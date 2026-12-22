package dev.freedive

import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class AgentGestureTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val idle = config.waitForIdleTimeout
    private lateinit var device: UiDevice
    private lateinit var service: ControlService
    private lateinit var source: SelectionSource
    private lateinit var strip: AgentStrip

    @Before fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        config.waitForIdleTimeout = 140
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.GestureTargetActivity")
        check(device.wait(Until.hasObject(By.text("Ready")), 5_000))
        inst.runOnMainSync {
            check(service.showHandle())
            strip = service.liveStrip()
            strip.update(PipMood.WORKING, "Test", "Waiting for gesture")
        }
        source = device.awaitFixtureSource(service.tree)
    }

    @After fun close() {
        if (::device.isInitialized) {
            inst.runOnMainSync {
                if (::strip.isInitialized) strip.close()
                if (::service.isInitialized) {
                    service.clearCursor()
                    service.hide()
                }
            }
            device.pressHome()
            config.uiAutomationFlags = flags
            config.waitForIdleTimeout = idle
        }
    }

    private fun screen() = checkNotNull(service.tree.agentSnapshot(source) { true })

    private fun openList(persistent: Boolean) {
        device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.GestureTargetActivity " +
            "--ez persistent $persistent")
        check(device.wait(Until.hasObject(By.text("Refresh")), 5_000))
        source = device.awaitFixtureSource(service.tree)
    }

    private fun refreshList() {
        device.findObject(By.text("Refresh")).click()
        device.waitForIdle()
    }

    private fun openItem(observed: ControlScreen): AgentDispatch {
        val button = observed.targets.single { it.label == "Open" }
        return service.tree.agentPerform(source, button, ControlStep.Tap(button.label), observed) { true }
    }

    @Test fun aMissingChildNeedsAFreshObservationBeforeDispatch() {
        openList(persistent = false)
        refreshList()
        assertNull(service.tree.agentSnapshot(source) { true })
        assertTrue(screen().targets.any { it.label == "Refreshed" })
        refreshList()
        val fresh = checkNotNull(service.tree.agentObservation(source) { true })
        assertTrue(fresh.retried)
        assertTrue(fresh.screen.targets.any { it.label == "Refreshed" })
        assertEquals(AgentDispatch.Sent, openItem(fresh.screen))
        assertTrue(device.wait(Until.hasObject(By.text("Opened")), 3_000))
    }

    @Test fun aPersistentMissingChildRejectsObservationAndDispatch() {
        openList(persistent = true)
        val before = screen()
        refreshList()
        assertNull(service.tree.agentObservation(source) { true })
        assertEquals(AgentDispatch.Rejected, openItem(before))
        assertTrue(device.hasObject(By.text("Refreshing")))
    }

    private fun received(start: ((Boolean) -> Unit) -> Unit): Boolean {
        val result = ArrayBlockingQueue<Boolean>(1)
        inst.runOnMainSync { start { result.add(it) } }
        return checkNotNull(result.poll(8, TimeUnit.SECONDS)) { "Gesture never completed" }
    }

    @Test fun swipesMatchTheirDirectionAndDoNotDispatchIfObscuredOrStale() {
        val first = screen()
        assertFalse(received { done ->
            service.agentSwipe(source, first, ScrollDirection.RIGHT, { Rect(service.area) }, { true }, done)
        })
        for (direction in listOf(ScrollDirection.UP, ScrollDirection.LEFT)) {
            val observed = screen()
            assertTrue(direction.name, received { done ->
                service.agentSwipe(source, observed, direction, { strip.bounds }, { true }, done)
            })
            val label = direction.name.lowercase().replaceFirstChar(Char::uppercaseChar)
            assertTrue(device.wait(Until.hasObject(By.text(label)), 3_000))
            device.waitForIdle()
        }
        assertFalse(received { done ->
            service.agentSwipe(source, first, ScrollDirection.DOWN, { strip.bounds }, { true }, done)
        })
        assertTrue(device.hasObject(By.text("Left")))
    }

    @Test fun scopedSwipeStaysInsideOneVisibleRow() {
        val observed = screen()
        val row = observed.targets.single { it.label == "Ready" }
        val duplicate = row.copy(node = row.node.copy(path = "other"))
        assertFalse(observed.copy(targets = observed.targets + duplicate).canAgentSwipe(row))
        for (blocked in listOf(row.copy(editor = true), row.copy(label = "Delete"), row.copy(available = false))) {
            assertFalse(observed.copy(targets = listOf(blocked)).canAgentSwipe(blocked))
        }
        fun swipe(bar: () -> Rect) = received { done ->
            service.agentSwipe(source, observed, ScrollDirection.RIGHT, bar, { true }, done, target = row)
        }
        assertFalse(swipe { Rect(row.left, row.top, row.right, row.bottom) })
        assertTrue(device.hasObject(By.text("Ready")))
        assertTrue(swipe { strip.bounds })
        assertTrue(device.wait(Until.hasObject(By.text("Across")), 3_000))
        assertFalse(swipe { strip.bounds })
    }

    @Test fun pinchMovesTwoFingersInsideOneRowAndStopsWhenStaleOrCovered() {
        val first = screen()
        val row = first.targets.single { it.label == "Ready" }
        assertFalse(first.copy(targets = listOf(row.copy(editor = true))).canAgentZoom(row.copy(editor = true)))
        assertFalse(received { done ->
            service.agentPinch(source, first, row, true, { Rect(row.left, row.top, row.right, row.bottom) }, { true }, done)
        })
        assertFalse(received { done -> service.agentPinch(source, first, row, true, { strip.bounds }, { false }, done) })
        assertTrue(device.hasObject(By.text("Ready")))
        assertTrue(received { done -> service.agentPinch(source, first, row, true, { strip.bounds }, { true }, done) })
        assertTrue(device.wait(Until.hasObject(By.text("Wider")), 3_000))
        device.waitForIdle()
        assertFalse(received { done -> service.agentPinch(source, first, row, false, { strip.bounds }, { true }, done) })
        val after = screen()
        val wider = after.targets.single { it.label == "Wider" }
        assertTrue(received { done -> service.agentPinch(source, after, wider, false, { strip.bounds }, { true }, done) })
        assertTrue(device.wait(Until.hasObject(By.text("Closer")), 3_000))
    }

    @Test fun doubleTapLandsTwiceOnOneVisibleRow() {
        val observed = screen()
        val row = observed.targets.single { it.label == "Ready" }
        assertFalse(received { done ->
            service.agentDoubleTap(source, observed, row, { Rect(row.left, row.top, row.right, row.bottom) }, { true }, done)
        })
        assertTrue(device.hasObject(By.text("Ready")))
        assertTrue(received { done -> service.agentDoubleTap(source, observed, row, { strip.bounds }, { true }, done) })
        assertTrue(device.wait(Until.hasObject(By.text("Twice")), 3_000))
    }

    @Test fun holdAndMoveReleasesOverTheDestinationOnly() {
        val observed = screen()
        val folder = observed.targets.single { it.label == "Folder" }
        val draft = observed.targets.single { it.label == "Draft" }
        assertTrue(observed.canAgentHoldDrag(folder, draft))
        assertFalse(observed.canAgentHoldDrag(draft, folder))
        assertFalse(received { done ->
            service.agentHoldDrag(source, observed, folder, draft, { Rect(service.area) }, { true }, done)
        })
        assertTrue(device.hasObject(By.text("Ready")))
        assertTrue(received { done -> service.agentHoldDrag(source, observed, folder, draft, { strip.bounds }, { true }, done) })
        assertTrue(device.wait(Until.hasObject(By.text("Placed")), 3_000))
    }

    @Test fun dragRequiresAVisibleAndroidDropTarget() {
        val screen = screen()
        val from = screen.targets.single { it.label == "Draft" }
        val to = screen.targets.single { it.label == "Folder" }
        if (Build.VERSION.SDK_INT < 32) {
            assertFalse(screen.canAgentDrag(from, to))
            return
        }
        assertTrue(screen.canAgentDrag(from, to))
        assertFalse(received { done ->
            service.agentDrag(source, screen, from, to, { strip.bounds }, { false }, done)
        })
        assertFalse(received { done ->
            service.agentDrag(source, screen, from, to, { Rect(service.area) }, { true }, done)
        })
        val unsupported = screen.targets.single { it.label == "Ready" }
        assertFalse(received { done ->
            service.agentDrag(source, screen, from, unsupported, { strip.bounds }, { true }, done)
        })
        assertTrue(device.hasObject(By.text("Ready")))
        assertTrue(received { done ->
            service.agentDrag(source, screen, from, to, { strip.bounds }, { true }, done)
        })
        assertTrue(device.wait(Until.hasObject(By.text("Moved")), 3_000))
    }
}
