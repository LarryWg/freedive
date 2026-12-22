package dev.freedive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OmittedRowsTest {
    private val down = mapOf(ScrollDirection.DOWN to 1)

    private fun node(path: String) = ControlNode(path, path.hashCode(), "View", null, null)

    private fun button(label: String, path: String, top: Int = 0) =
        ControlTarget(label, node(path), 0, top, 600, top + 80, clickable = true)

    private fun list(path: String, top: Int, bottom: Int) =
        ControlTarget("", node(path), 0, top, 600, bottom, scrollActions = down)

    private fun screen(targets: List<ControlTarget>) = ControlScreen("dev.example", 3, targets).forAgent("Files")

    private fun body(page: AgentScreen) = JSONObject(AgentTurn("Open Row 9", page, emptyList(), emptyList())
        .messages(ModelProvider.CUSTOM).getJSONObject(1).getString("content"))

    @Test fun rowsThatDoNotFitAreCounted() {
        val page = screen(List(100) { button("Item $it", "0.$it") })
        assertEquals(AGENT_MAX_ITEMS, page.items.size)
        assertEquals("Item 0", page.items.first().label)
        assertEquals(36, page.omitted)
        assertEquals(36, body(page).getInt("omittedRows"))
        assertNull(page.item(AGENT_MAX_ITEMS + 1))
    }

    @Test fun theMainListComesBeforeToolbars() {
        val toolbar = List(30) { button("Tool $it", "0.0.$it") }
        val rows = List(60) { button("Row $it", "0.1.$it", it * 80) }
        val editor = ControlTarget("Search", node("0.2"), 0, 0, 600, 80, editor = true, editable = true, editorFocused = true)
        val page = screen(toolbar + list("0.1", 0, 4800) + rows + editor)
        assertEquals(AGENT_MAX_ITEMS, page.items.size)
        assertEquals(28, page.omitted)
        assertTrue(rows.all { row -> page.items.any { it.label == row.label } })
        assertTrue(page.items.any { it.label == "Search" })
        assertEquals(listOf("Tool 0", "Tool 1", "List"), page.items.take(3).map { it.label })
        assertEquals((1..page.items.size).toList(), page.items.map { it.id })
    }

    @Test fun aSmallScreenKeepsItsOrderAndSendsNothingExtra() {
        val page = screen(listOf(button("Back", "0.0"), list("0.1", 0, 400), button("Row 1", "0.1.0")))
        assertEquals(listOf("Back", "List", "Row 1"), page.items.map { it.label })
        assertEquals(0, page.omitted)
        val sent = body(page)
        assertFalse(sent.has("omittedRows"))
        assertFalse(sent.has("partlyVisible"))
    }

    @Test fun aRowCutOffByItsListIsReadOnly() {
        val cut = button("Row 5", "0.1.4", 360).copy(available = false)
        val disabled = button("Row 3", "0.1.2", 160).copy(available = false)
        val private = button("Card number 1234", "0.1.5", 360).copy(available = false)
        val page = screen(listOf(list("0.1", 0, 400), button("Row 1", "0.1.0"), disabled, cut, private))
        assertEquals(listOf("Row 5"), page.partial)
        assertTrue(page.items.none { it.label == "Row 5" })
        assertEquals("Row 5", body(page).getJSONArray("partlyVisible").getString(0))
        assertFalse(page.evidence("Row 5"))
        assertTrue(page.items.none { it.target == cut })
    }
}
