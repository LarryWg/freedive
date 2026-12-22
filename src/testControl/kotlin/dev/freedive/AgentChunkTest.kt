package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentChunkTest {
    private fun tab(name: String, i: Int, selected: Boolean = false) = ControlTarget(
        name, ControlNode("0.2.$i", i, "android.widget.FrameLayout", "demo:id/tab_menu_$name".lowercase().replace(' ', '_'), null),
        i * 100, 500, (i + 1) * 100, 600, clickable = !selected, selected = selected
    )

    private fun button(name: String, i: Int) = ControlTarget(
        name, ControlNode("0.4.$i", 20 + i, "android.widget.Button", null, null), 0, 700 + i * 60, 300, 750 + i * 60,
        clickable = true
    )

    private val timer = tab("Timer", 1, selected = true)
    private val alarm = tab("Alarm", 2)
    private val stopwatch = tab("Stopwatch", 3)
    private val clock = ControlScreen("demo.clock", 4, listOf(timer, alarm, stopwatch)).forAgent("Clock")
    private val goal = "Open Clock and show me the stopwatch"

    private fun AgentScreen.next(label: String, goal: String = this@AgentChunkTest.goal, pkg: String = "demo.clock",
        quick: Boolean = true, keyboard: Boolean = false, point: Boolean = false) =
        AgentChunk(listOf(FollowUp(label, point))).next(this, goal, pkg, quick, keyboard)

    private fun screenWith(vararg extra: ControlTarget) =
        clock.source.copy(targets = clock.source.targets + extra).forAgent("Clock")

    @Test fun aNamedTabRunsWithoutAnotherTurnAndFinishesOnSelection() {
        assertEquals(AgentAction.Tap(3, finishOnSelection = true), clock.next("Stopwatch"))
        assertEquals(AgentAction.Point(2), clock.next("Alarm", goal = "Open Clock and show me where Alarm is", point = true))
    }

    @Test fun aLabelOnlyTheScreenNamesReturnsToTheModel() {
        assertNull(clock.next("Alarm"))
        assertNull(clock.next("Stopwatch", goal = "Open Clock"))
    }

    @Test fun anAmbiguousOrMissingLabelReturnsToTheModel() {
        assertNull(screenWith(stopwatch.copy(node = stopwatch.node.copy(path = "0.3.1", source = 9))).next("Stopwatch"))
        assertNull(screenWith(button("Stopwatch", 1)).next("Stopwatch"))
        assertNull(clock.next("Bedtime", goal = "Open Clock and show me Bedtime"))
        assertNull(ControlScreen("demo.clock", 4, listOf(timer, alarm, stopwatch.copy(available = false)))
            .forAgent("Clock").next("Stopwatch"))
    }

    @Test fun reviewManualAndRiskyControlsNeedTheModel() {
        val start = "Open Clock, show me the stopwatch and Start it"
        assertNull(screenWith(button("Start", 1)).next("Start", goal = start))
        assertNull(screenWith(button("Share", 1)).next("Share", goal = "Open Clock and Share"))
        assertNull(screenWith(button("Reset password", 1)).next("Reset password", goal = "Open Clock and Reset password"))
        assertNull(clock.next("Stopwatch", quick = false))
    }

    @Test fun anotherAppAnEditorOrTheKeyboardStopsTheChunk() {
        assertNull(clock.next("Stopwatch", pkg = "demo.other"))
        assertNull(clock.next("Stopwatch", keyboard = true))
        assertNull(clock.copy(source = clock.source.copy(editorSizes = listOf(3))).next("Stopwatch"))
        assertNull(clock.copy(source = clock.source.copy(needsUser = true)).next("Stopwatch"))
        val field = ControlTarget("Search", ControlNode("0.1", 30, "EditText", null, null), 0, 0, 400, 80,
            editor = true, editable = true, editorFocused = true)
        assertNull(screenWith(field).next("Stopwatch"))
    }

    @Test fun aChunkKeepsThreeStepsAndAFailureDropsTheRest() {
        val bedtime = tab("Bedtime", 4)
        val world = tab("World clock", 5)
        val page = screenWith(bedtime, world)
        val all = "Open Clock then Alarm, Stopwatch, Bedtime and World clock"
        val chunk = AgentChunk(listOf("Alarm", "Stopwatch", "Bedtime", "World clock").map(::FollowUp))
        assertEquals(3, chunk.remaining)
        assertEquals(AgentAction.Tap(2), chunk.next(page, all, "demo.clock", true, false))
        assertEquals(AgentAction.Tap(3), chunk.next(page, all, "demo.clock", true, false))
        assertEquals(AgentAction.Tap(4, finishOnSelection = true), chunk.next(page, all, "demo.clock", true, false))
        assertEquals(0, chunk.remaining)
        assertNull(chunk.next(page, all, "demo.clock", true, false))

        val stopped = AgentChunk(listOf(FollowUp("Share"), FollowUp("Stopwatch")))
        assertNull(stopped.next(screenWith(button("Share", 1)), "Share then Stopwatch", "demo.clock", true, false))
        assertEquals(0, stopped.remaining)
        assertNull(stopped.next(clock, goal, "demo.clock", true, false))
    }
}
