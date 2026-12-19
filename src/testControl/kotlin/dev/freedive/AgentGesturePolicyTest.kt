package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentGesturePolicyTest {
    private fun row(label: String, key: Int, type: String = "View") =
        ControlTarget(label, ControlNode("0.$key", key, type, null, null), 0, key * 200, 600, key * 200 + 180)

    private val map = row("Harbor map", 1).copy(clickable = true)
    private val photo = row("Tide pool photo", 2)
    private val first = row("Kelp", 3).copy(longClickable = true)
    private val second = row("Coral", 4).copy(longClickable = true)

    private fun screen(vararg targets: ControlTarget) = ControlScreen("dev.example", 7, targets.toList())

    @Test fun zoomStaysOnOneNamedSurface() {
        val ui = screen(map, photo)
        assertTrue(ui.canAgentZoom(map))
        assertTrue(ui.canAgentZoom(photo))
        val list = row("", 5).copy(scrollActions = mapOf(ScrollDirection.DOWN to 1))
        assertTrue(screen(map, list).canAgentZoom(list))
        assertFalse(screen(map, list, list.copy(node = list.node.copy(path = "0.9"))).canAgentZoom(list))
    }

    @Test fun zoomStopsOnEditorsSlidersSensitiveOrChangedTargets() {
        for (blocked in listOf(
            map.copy(editor = true, editable = true), map.copy(checked = false), map.copy(label = "Delete map"),
            row("Volume", 1, "android.widget.SeekBar"), row("Stars", 1, "android.widget.RatingBar"),
            map.copy(available = false), map.copy(draggable = true), map.copy(caption = photo.node)
        )) assertFalse(blocked.toString(), screen(blocked, photo).canAgentZoom(blocked))
        assertFalse(screen(map, map.copy(node = map.node.copy(path = "0.8"))).canAgentZoom(map))
        assertFalse(screen(map, photo.copy(label = "Verify you are human")).canAgentZoom(map))
        assertFalse(screen(map.copy(label = "Harbor"), photo).canAgentZoom(map))
    }

    @Test fun holdAndMoveNeedsALongPressRowAndAnotherVisibleRow() {
        val ui = screen(first, second, photo)
        assertTrue(ui.canAgentHoldDrag(first, second))
        assertTrue(ui.canAgentHoldDrag(first, photo))
        assertFalse(ui.canAgentHoldDrag(photo, first))
        assertFalse(ui.canAgentHoldDrag(first, first))
        assertFalse(ui.canAgentHoldDrag(first, first.copy(node = first.node.copy(path = "0.3.1"))))
        val trash = row("Remove", 6)
        assertFalse(screen(first, trash).canAgentHoldDrag(first, trash))
        val field = row("Note", 6).copy(editor = true, editable = true)
        assertFalse(screen(first, field).canAgentHoldDrag(first, field))
        val slider = row("Brightness", 6, "android.widget.SeekBar").copy(longClickable = true)
        assertFalse(screen(slider, second).canAgentHoldDrag(slider, second))
        assertFalse(screen(first, second, row("I'm not a robot", 7)).canAgentHoldDrag(first, second))
        assertFalse(screen(first, second, second.copy(node = second.node.copy(path = "0.9"))).canAgentHoldDrag(first, second))
    }

    @Test fun manualZoomAndDoubleTapAlwaysNeedReview() {
        val ui = screen(map, photo, row("Delete", 3))
        for (quick in listOf(true, false)) {
            assertEquals(Decision.REVIEW, ui.decision(ControlStep.Pinch("Harbor map", true), model = false, quick = quick))
            assertEquals(Decision.REVIEW, ui.decision(ControlStep.DoubleTap("Tide pool photo"), model = false, quick = quick))
        }
        assertEquals(Decision.MANUAL, ui.decision(ControlStep.DoubleTap("Delete"), model = false, quick = true))
        assertEquals(Decision.MISSING, ui.decision(ControlStep.Pinch("Chart", false), model = false, quick = true))
        assertFalse(listOf(ControlStep.Pinch("Harbor map", true)).validSequence(model = true))
        assertFalse(listOf(ControlStep.DoubleTap("Photo"), ControlStep.Tap("Close")).validSequence(model = false))
    }
}
